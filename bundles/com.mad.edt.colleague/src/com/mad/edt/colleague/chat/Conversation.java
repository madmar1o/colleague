package com.mad.edt.colleague.chat;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import com.mad.edt.colleague.llm.CancellationFlag;
import com.mad.edt.colleague.llm.ChatMessage;
import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.LLMException;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.PromptTokens;
import com.mad.edt.colleague.llm.Summarizer;

/**
 * Stateful conversation: keeps the message history and replays it with every
 * new question, attaching the per-turn workspace context and answering with
 * usage statistics appended. Runs on a background thread; not reentrant.
 * This is the conversation logic the chat UI drives, kept free of workbench
 * types so its rules can be pinned by direct tests.
 */
public final class Conversation {

    /**
     * How many messages the history holds before the oldest turns are
     * compacted into a digest. A hard cap on replayed history keeps prompt
     * cost predictable for a local model.
     */
    public static final int MAX_HISTORY_MESSAGES = 40;

    /**
     * Length of the verbatim tail the message-count cap keeps. The cap is a
     * ceiling on the size of the replayed list, so when it bites it asks for
     * this many newest messages back; the token budget may still ask for
     * fewer, never for more.
     */
    private static final int KEEP_RECENT_MESSAGES = 26;

    /**
     * Share of the model window a prompt may fill before the history is
     * compacted ahead of the request. The remaining thirty percent pays for
     * the generated answer and absorbs the error of the character-based
     * token estimate: compacting exactly at the window edge would let the
     * runtime cut the oldest turns in silence.
     */
    public static final int COMPACT_AT_PERCENT = CompactionPolicy.TAIL_BUDGET_PERCENT;

    /**
     * Prefix of the per-turn workspace context message; the token estimate
     * counts it because it travels with every request.
     */
    private static final String CONTEXT_PREFIX = "Workspace context:\n";

    /**
     * First line of the digest message that replaces compacted turns: the
     * model is told outright that earlier conversation was summarized
     * instead of being handed the summary as if it were a live turn.
     */
    public static final String DIGEST_MARKER = "[earlier conversation compacted]";

    private final ILLMProvider provider;
    private final String systemPrompt;
    private final Summarizer summarizer;
    private final List<ChatMessage> history = new ArrayList<>();

    /**
     * Whether the last finished turn was cut by the runtime's context
     * window; the chat panel reads it to label such an answer incomplete.
     */
    private boolean lastTurnTruncated;

    private ContextSnapshot lastContextSnapshot;

    /**
     * @param theProvider endpoint to talk to
     * @param theSystemPrompt assistant role instructions, may be {@code null}
     */
    public Conversation(final ILLMProvider theProvider, final String theSystemPrompt) {
        this(theProvider, theSystemPrompt, null);
    }

    /**
     * @param theProvider endpoint to talk to
     * @param theSystemPrompt assistant role instructions, may be {@code null}
     * @param theSummarizer writer of the digest of folded turns,
     *        {@code null} to keep the deterministic snippet cut
     */
    public Conversation(final ILLMProvider theProvider, final String theSystemPrompt,
        final Summarizer theSummarizer) {
        provider = theProvider;
        systemPrompt = theSystemPrompt;
        summarizer = theSummarizer;
    }

    /**
     * Asks the model one question with surrounding project context attached,
     * and appends both sides to the history.
     *
     * @param theModel model name, {@code null} for the provider default
     * @param theContext project/resource description, may be {@code null}
     * @param theQuestion question text
     * @return formatted reply (answer plus usage statistics)
     * @throws LLMException when the endpoint fails
     */
    public String ask(final String theModel, final String theContext, final String theQuestion)
        throws LLMException {
        return ask(theModel, theContext, theQuestion, chunk -> { });
    }

    /**
     * Asks the model with a live feed of generated text chunks.
     *
     * @param theModel model name, {@code null} for the provider default
     * @param theContext project/resource description, may be {@code null}
     * @param theQuestion question text
     * @param theOnDelta receives answer chunks as they are generated
     * @return formatted reply (answer plus usage statistics)
     * @throws LLMException when the endpoint fails
     */
    public String ask(final String theModel, final String theContext, final String theQuestion,
        final Consumer<String> theOnDelta) throws LLMException {
        return ask(theModel, theContext, theQuestion, theOnDelta, chunk -> { });
    }

    /**
     * Asks the model with a live feed of generated text, keeping the model's
     * reasoning pass on a separate channel so the caller can present it apart
     * from the final answer.
     *
     * @param theModel model name, {@code null} for the provider default
     * @param theContext project/resource description, may be {@code null}
     * @param theQuestion question text
     * @param theOnDelta receives answer chunks as they are generated
     * @param theOnThinking receives reasoning chunks as they are generated
     * @return formatted reply (answer plus usage statistics)
     * @throws LLMException when the endpoint fails
     */
    public String ask(final String theModel, final String theContext, final String theQuestion,
        final Consumer<String> theOnDelta, final Consumer<String> theOnThinking)
        throws LLMException {
        return ask(theModel, theContext, theQuestion, theOnDelta, theOnThinking, null);
    }

    /**
     * Asks the model with the cancellation latch of the caller's turn wired
     * into the request: stopping the turn stops the streamed read loop.
     * When the endpoint dies in the middle of an answer, the question and
     * the text that reached the delta feed stay in the history, noted as cut
     * short; an endpoint that never produced anything leaves no trace.
     *
     * @param theModel model name, {@code null} for the provider default
     * @param theContext project/resource description, may be {@code null}
     * @param theQuestion question text
     * @param theOnDelta receives answer chunks as they are generated
     * @param theOnThinking receives reasoning chunks as they are generated
     * @param theCancellation shared stop flag, {@code null} for none
     * @return formatted reply (answer plus usage statistics)
     * @throws LLMException when the endpoint fails
     */
    public String ask(final String theModel, final String theContext, final String theQuestion,
        final Consumer<String> theOnDelta, final Consumer<String> theOnThinking,
        final CancellationFlag theCancellation) throws LLMException {
        final String model = theModel != null ? theModel : provider.getConfig().getDefaultModel();
        if(model == null || model.isEmpty()) {
            // the model is a user setting, not a guess: without a saved one
            // the request would carry a made-up name and the endpoint would
            // answer with an error the user cannot connect to their settings
            throw new LLMException("No model selected for provider '"
                + provider.getConfig().getId()
                + "': pick one in the settings and save the provider");
        }
        final boolean compacted = compactForPrompt(theContext, theQuestion);
        final ChatRequest.Builder request = ChatRequest.builder(model);
        if(systemPrompt != null && !systemPrompt.isEmpty()) {
            request.addMessage(ChatMessage.system(systemPrompt));
        }
        final ChatMessage contextMessage = theContext != null && !theContext.isEmpty()
            ? ChatMessage.system(CONTEXT_PREFIX + theContext) : null;
        for(final ChatMessage message : history) {
            request.addMessage(message);
        }
        if(contextMessage != null) {
            request.addMessage(contextMessage);
        }
        request.addMessage(ChatMessage.user(theQuestion));
        request.think(wantsVisibleReasoning(theModel));
        if(theCancellation != null) {
            request.cancellation(theCancellation);
        }

        final long startedAt = System.nanoTime();
        final StringBuilder streamedAnswer = new StringBuilder();
        final ChatResult result;
        try {
            result = provider.chatStream(request.build(), chunk -> {
                streamedAnswer.append(chunk);
                theOnDelta.accept(chunk);
            }, theOnThinking);
        } catch (final LLMException ex) {
            // an endpoint that dies mid-answer leaves the text already shown
            // to the user through the delta feed: the memory keeps the
            // question and that same text with a note, so the next turn
            // still knows what was said; an endpoint that produced nothing
            // leaves no trace: there is no half-said thing to remember
            if(streamedAnswer.length() > 0) {
                rememberExchange(contextMessage, theQuestion, streamedAnswer
                    + "\n[the answer was cut short: " + ex.getMessage() + "]");
            }
            throw ex;
        }
        final long elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L;

        rememberExchange(contextMessage, theQuestion, result.getContent());
        lastTurnTruncated = result.truncated();
        lastContextSnapshot = measurePrompt(theContext, theQuestion, compacted,
            result.truncated());

        return result.getContent()
            + String.format("%n--- %d/%d tokens, %d ms", Integer.valueOf(result.getPromptTokens()),
                Integer.valueOf(result.getCompletionTokens()), Long.valueOf(elapsedMs));
    }

    /**
     * @return {@code true} when the last finished turn ended because the
     *         runtime's context window ran out and cut the oldest prompt
     *         text away; the chat panel shows the user that the answer is
     *         only as complete as the surviving tail of the prompt
     */
    public boolean wasLastTurnTruncated() {
        return lastTurnTruncated;
    }

    /**
     * @return the context measurement of the last finished turn - prompt
     *         estimate, threshold, window, history size, digest and
     *         compaction/truncation marks - {@code null} while no turn has
     *         completed in this conversation
     */
    public ContextSnapshot lastContextSnapshot() {
        return lastContextSnapshot;
    }

    /**
     * Puts one finished exchange - context message, question and answer -
     * into the memory and trims it, the way every completed turn does.
     *
     * @param theContextMessage turn's workspace context message, may be {@code null}
     * @param theQuestion user side of the exchange
     * @param theAnswer assistant side of the exchange
     */
    private void rememberExchange(final ChatMessage theContextMessage, final String theQuestion,
        final String theAnswer) {
        if(theContextMessage != null) {
            history.add(theContextMessage);
        }
        history.add(ChatMessage.user(theQuestion));
        history.add(ChatMessage.assistant(theAnswer));
        trimHistory();
    }

    /**
     * Discards the accumulated conversation.
     */
    public void reset() {
        history.clear();
    }

    /**
     * @return the endpoint this conversation talks to
     */
    public ILLMProvider getProvider() {
        return provider;
    }

    /**
     * @return assistant role instructions, may be {@code null}
     */
    public String getSystemPrompt() {
        return systemPrompt;
    }

    /**
     * Appends an exchange produced outside {@link #ask} (for example by the
     * agent loop) so follow-up questions keep the memory of it.
     *
     * @param theQuestion user side of the exchange
     * @param theAnswer assistant side of the exchange
     */
    public void noteExchange(final String theQuestion, final String theAnswer) {
        history.add(ChatMessage.user(theQuestion));
        history.add(ChatMessage.assistant(theAnswer));
        trimHistory();
    }

    /**
     * @return a snapshot of the conversation so far, for re-rendering views
     */
    public List<ChatMessage> snapshotHistory() {
        return List.copyOf(history);
    }

    /**
     * Seeds the memory from a transcript restored after a restart: whatever
     * this conversation held is replaced by the stored dialog, oldest first.
     * The cap on replayed history is not applied here - trimming would fold
     * away exactly the restored turns the user expects to continue from;
     * the next finished exchange trims as usual.
     *
     * @param theMessages stored dialog to continue from, may be empty
     */
    public void restoreHistory(final List<ChatMessage> theMessages) {
        history.clear();
        if(theMessages != null) {
            history.addAll(theMessages);
        }
    }

    /**
     * Reasoning-capable models produce their chain of thought in a separate
     * stream field; the assistant history keeps only the final answer, so the
     * reasoning pass is requested and shown to the user collapsed apart from
     * the answer. The provider is the only side that knows the capability:
     * model names say nothing reliable about it.
     *
     * @param theModel model name, may be {@code null}
     * @return {@code true} when the reasoning pass must be requested
     */
    private boolean wantsVisibleReasoning(final String theModel) {
        final String name = theModel == null ? provider.getConfig().getDefaultModel() : theModel;
        return name != null && provider.supportsThinking(name);
    }

    /**
     * Folds the oldest turns that no longer fit the message cap into the
     * digest kept at the front: silently discarding them would leave the
     * model without any trace of what the conversation was about, while the
     * digest costs one short system message. Every later compaction merges
     * its share into that same digest so there is always exactly one. The
     * cap is a safety net on the size of the replayed list, not the policy:
     * how much of the history stays verbatim is decided by the token budget
     * alone, so a run of short turns is trimmed exactly like the dialog of
     * long ones that fills the same window.
     */
    private void trimHistory() {
        if(history.size() > MAX_HISTORY_MESSAGES) {
            // the cap asks for an exact fold, not a floor: the token scan
            // would happily keep more messages than the list is allowed to hold
            foldExact(history.size() - KEEP_RECENT_MESSAGES);
        }
    }

    /**
     * Folds exactly the given prefix: used by the message-count cap, which
     * is a ceiling on the size of the replayed list and therefore names the
     * boundary itself instead of letting the token scan pick one.
     *
     * @param theFoldUntil exclusive end index of the prefix to fold
     * @return {@code true}, the caller only asks when there is something to fold
     */
    private boolean foldExact(final int theFoldUntil) {
        if(theFoldUntil <= 0) {
            return false;
        }
        foldOldest(theFoldUntil);
        return true;
    }

    /**
     * Rebuilds the digest before a request when the prompt estimated at the
     * moment of sending would fill more than {@link CompactionPolicy#TAIL_BUDGET_PERCENT}
     * percent of the model window. The estimate comes from
     * {@link PromptTokens}: the same character-length upper bound the request
     * builder uses to size the runtime window, counting the system prompt,
     * the replayed history, this turn's workspace context and the question.
     * Compacting at seventy percent leaves the rest of the window for the
     * generated answer and for the error of the character-based estimate, so
     * the runtime never has to cut the oldest turns away on its own. The
     * fold is computed once against the whole prompt, oldest exchange first,
     * and the newest exchange always stays verbatim.
     *
     * @param theContext project/resource description attached to this turn,
     *        may be {@code null}
     * @param theQuestion question text, may be {@code null}
     * @return {@code true} when this call folded at least one oldest
     *         exchange into the digest before sending
     */
    private boolean compactForPrompt(final String theContext, final String theQuestion) {
        if(estimatedPromptTokens(theContext, theQuestion) <= promptTokenLimit()) {
            return false;
        }
        final StringBuilder pending = new StringBuilder();
        if(systemPrompt != null) {
            pending.append(systemPrompt);
        }
        if(theContext != null && !theContext.isEmpty()) {
            pending.append(CONTEXT_PREFIX).append(theContext);
        }
        if(theQuestion != null) {
            pending.append(theQuestion);
        }
        // one exchange at least: a prompt that is over budget while its
        // tail already fits can only be shrunk by folding the digest too
        return foldToBudget(Integer.valueOf(pending.length()),
            history.size() % 2 == 0 && isDigest(history.get(0)) ? 3 : 2);
    }

    /**
     * @return the token count a prompt may fill before compaction: seventy
     *         percent of the window the provider is asked to load, or of the
     *         conservative local default when the endpoint does not declare
     *         a window
     */
    private int promptTokenLimit() {
        return CompactionPolicy.tokenBudget(effectiveWindowTokens());
    }

    /**
     * @return the context window the prompt is budgeted against: the one the
     *         provider declares, or the conservative local default when it
     *         declares none
     */
    private int effectiveWindowTokens() {
        final int window = provider != null && provider.getConfig() != null
            ? provider.getConfig().getContextWindowTokens() : 0;
        return window > 0 ? window : ProviderConfig.DEFAULT_LOCAL_CONTEXT_TOKENS;
    }

    /**
     * @param theContext project/resource description attached to this turn,
     *        may be {@code null}
     * @param theQuestion question text, may be {@code null}
     * @return estimated token count of the request this turn would send
     */
    private int estimatedPromptTokens(final String theContext, final String theQuestion) {
        int characters = systemPrompt != null ? systemPrompt.length() : 0;
        if(theContext != null && !theContext.isEmpty()) {
            characters += CONTEXT_PREFIX.length() + theContext.length();
        }
        if(theQuestion != null) {
            characters += theQuestion.length();
        }
        for(final ChatMessage message : history) {
            characters += message.getContent().length();
        }
        return PromptTokens.estimateForCharacters(characters);
    }

    /**
     * Measures what the finished turn actually sent after all the shaping,
     * compaction included, so the panel can show the user the numbers behind
     * a possible "the chat forgot".
     *
     * @param theContext turn's workspace context, may be {@code null}
     * @param theQuestion question text
     * @param theCompacted whether this turn folded older exchanges
     * @param theRuntimeTruncated whether the runtime cut the prompt on its own
     * @return the snapshot describing this turn
     */
    private ContextSnapshot measurePrompt(final String theContext, final String theQuestion,
        final boolean theCompacted, final boolean theRuntimeTruncated) {
        return new ContextSnapshot(estimatedPromptTokens(theContext, theQuestion),
            promptTokenLimit(), effectiveWindowTokens(), history.size(),
            !history.isEmpty() && isDigest(history.get(0)), theCompacted, theRuntimeTruncated);
    }

    /**
     * Folds the history prefix down to the given exclusive end index into
     * one digest message kept at the front, merging any earlier digest, so
     * there is always exactly one digest and the retained tail stays
     * verbatim. The digest is written by the {@link Summarizer} port when
     * one is wired in; its failure, or the absence of one, falls back to the
     * deterministic snippet cut rather than dropping the folded turns. The
     * swap is atomic: the history keeps its old shape until the new digest
     * text exists, and a summarization is never triggered by a summarization.
     *
     * @param theFoldUntil exclusive index the prefix is folded up to, at
     *        least one and at most the history size
     */
    private void foldOldest(final int theFoldUntil) {
        final int from = isDigest(history.get(0)) ? 1 : 0;
        final String oldBody = from == 1 ? digestBody(history.get(0)) : "";
        final List<ChatMessage> folded = List.copyOf(history.subList(from, theFoldUntil));
        final int budget = digestBodyBudgetChars();
        String body;
        try {
            body = summarizer == null ? null : summarizer.summarize(oldBody, folded, budget);
        } catch (final Exception ex) {
            // a digest writer that is down must not cost the user the answer
            // they asked for: the deterministic cut is still a memory of the
            // folded turns, only a blunter one
            body = null;
        }
        if(body == null || body.isBlank()) {
            body = CompactionPolicy.fallbackDigestBody(oldBody, folded, budget);
        }
        // the old digest (index 0) is cleared with the fold too: its notes
        // already went into body, and re-inserting at index 0 keeps exactly
        // one digest at the front
        history.subList(0, theFoldUntil).clear();
        history.add(0, ChatMessage.system(DIGEST_MARKER + "\n" + body.strip()));
    }

    /**
     * @return the character ceiling for one digest body at the window this
     *         conversation is budgeted against
     */
    private int digestBodyBudgetChars() {
        return CompactionPolicy.digestBudgetChars(effectiveWindowTokens());
    }

    /**
     * Folds as little of the oldest history as the token budget demands: the
     * verbatim tail is the longest run of whole exchanges that still fits, so
     * the conversation keeps the memory it can afford and no more, and never
     * less than the caller's floor asks for.
     *
     * @param theHistory history as it stands
     * @param thePendingChars characters that will travel with the replayed
     *        history, may be {@code null}
     * @param theMinFoldUntil smallest index that must fold: one exchange when
     *        the prompt is over budget while the tail already fits
     * @return {@code true} when at least one oldest exchange was folded
     */
    private boolean foldToBudget(final Integer thePendingChars, final int theMinFoldUntil) {
        final int foldUntil = CompactionPolicy.foldUntilIndex(history,
            effectiveWindowTokens(), thePendingChars, theMinFoldUntil);
        if(foldUntil <= 0) {
            return false;
        }
        foldOldest(foldUntil);
        return true;
    }

    private static boolean isDigest(final ChatMessage theMessage) {
        return ChatMessage.ROLE_SYSTEM.equals(theMessage.getRole())
            && theMessage.getContent().startsWith(DIGEST_MARKER);
    }

    private static String digestBody(final ChatMessage theDigest) {
        final int lineEnd = theDigest.getContent().indexOf('\n');
        return lineEnd < 0 ? "" : theDigest.getContent().substring(lineEnd + 1);
    }
}
