package com.mad.edt.colleague.chat;

import java.util.ArrayList;
import java.util.List;

import com.mad.edt.colleague.llm.ChatMessage;
import com.mad.edt.colleague.llm.PromptTokens;
import com.mad.edt.colleague.llm.ToolCall;

/**
 * Pure rules of history compaction: how much of the history keeps its
 * verbatim tail, and what a folded prefix turns into. Kept free of any
 * endpoint or workbench type so the numbers behind "the chat forgot" can be
 * pinned by direct tests and reused by the conversation, the agent loop and
 * the model-written digest alike.
 */
public final class CompactionPolicy {

    /**
     * Share of the model window the replayed history may fill before the
     * oldest turns are folded away. The same seventy percent the outgoing
     * prompt is budgeted against: folding to a tighter share than the
     * request threshold would throw away verbatim turns the window could
     * still have carried, because the share left over pays for the
     * generated answer, not for a second copy of the history.
     */
    public static final int TAIL_BUDGET_PERCENT = 70;

    /**
     * Share of the model window the digest body gets. One tenth: the digest
     * replaces a whole folded prefix, so it must stay far cheaper than what
     * it replaces, and a day of repeated compactions must not grow it back
     * into a second full history.
     */
    public static final int DIGEST_BUDGET_PERCENT = 10;

    /**
     * Most of one compacted message that may reach a digest line. A short
     * window into the turn is enough to remember what the conversation was
     * about; longer quotes are what the digest would blow its budget on.
     */
    private static final int MAX_SNIPPET_CHARS = 120;

    /** Ceiling for one line the model is asked to summarize from. */
    private static final int SUMMARIZE_LINE_CHARS = 200;

    /** Ceiling for the whole folded material handed to a summarizer. */
    private static final int SUMMARIZE_MATERIAL_CHARS = 6_000;

    private CompactionPolicy() {
        // utility
    }

    /**
     * Finds the exclusive index the history prefix must be folded up to so
     * that the verbatim tail, counted together with the text about to be
     * sent, stays inside the token budget. The scan runs from the newest
     * message backwards, so the surviving tail is as long as the budget
     * allows, and it stops at whole exchanges: a question whose answer was
     * folded away (or an answer whose question is gone) is noise at best and
     * a prompt the runtime rejects at worst.
     *
     * @param theHistory history to fold, oldest first, may start with a digest
     * @param theWindowTokens model context window the budget is taken from
     * @param thePendingChars characters of the text that will travel with the
     *        replayed history (system prompt, this turn's context, question),
     *        {@code null} means none
     * @param theMinFoldUntil smallest exclusive index that must be folded, used
     *        by the caller when a size cap, or a prompt that is over budget while
     *        the tail already fits, demands that memory go anyway
     * @return exclusive end index of the prefix to fold: {@code 0} when
     *         nothing has to go, never more than {@code history.size() - 2},
     *         so the newest exchange always survives verbatim
     */
    public static int foldUntilIndex(final List<ChatMessage> theHistory, final int theWindowTokens,
        final Integer thePendingChars, final int theMinFoldUntil) {
        final int budget = tokenBudget(theWindowTokens);
        final int pending = PromptTokens
            .estimateForCharacters(thePendingChars == null ? 0 : thePendingChars.intValue());
        // priced exactly the way the outgoing prompt is priced: one estimate
        // over all replayed text plus one copy of the request template, so
        // the scan and the prompt can never disagree about whether this turn
        // needs compaction, and a run of short turns is not charged a
        // template each (which would fold memory the window could still carry)
        int tailCharacters = 0;
        int fitsFrom = -1;
        for(int index = theHistory.size() - 1; index >= 0; index--) {
            tailCharacters += theHistory.get(index).getContent().length();
            if(PromptTokens.estimateForCharacters(tailCharacters) + pending > budget) {
                break;
            }
            fitsFrom = index;
        }
        if(fitsFrom < 0) {
            // not even the newest exchange fits the budget: folding cannot make
            // this request any smaller, so the newest exchange stays
            fitsFrom = theHistory.size();
        }
        // the caller can still demand a fold: a prompt over budget with a tail
        // that already fits means the digest and the pending turn are what
        // overflow, and only dropping another oldest exchange helps
        // the caller can demand a floor: the message-count cap asks for a
        // tail of a fixed length whatever the turns weigh, and its index is
        // counted from the end of the list, where exchanges are whole
        return snapToExchangeStart(theHistory,
            Math.max(fitsFrom, Math.min(theMinFoldUntil, theHistory.size() - 2)));
    }

    /**
     * Builds the deterministic digest: the notes of an earlier digest first,
     * then one line per folded turn. Questions and answers keep their sides,
     * an agent turn announces its tool calls by name and count so the fact
     * that the agent <em>did</em> something outlives the fold, and the
     * bodies of tool results are left out - they are re-fetched by the agent
     * when they matter again, and repeating them is what would blow the
     * digest budget. When the notes do not fit the budget the oldest
     * exchanges are written out in full and the rest is counted in one note:
     * the shape of the folded conversation stays readable at either end of
     * the budget, and the count tells the model that memory was dropped
     * rather than that it was kept.
     *
     * @param theOldBody notes of an earlier digest, empty when there was none
     * @param theFolded folded prefix, oldest first
     * @param theBudgetChars ceiling for the returned body
     * @return the digest body, without the marker line
     */
    public static String fallbackDigestBody(final String theOldBody, final List<ChatMessage> theFolded,
        final int theBudgetChars) {
        final List<String> lines = digestLines(theOldBody, theFolded);
        final StringBuilder body = new StringBuilder();
        int index = 0;
        while(index < lines.size()) {
            final int joined = body.length() == 0 ? lines.get(index).length()
                : body.length() + 1 + lines.get(index).length();
            if(joined > theBudgetChars) {
                break;
            }
            body.append(lines.get(index)).append('\n');
            index++;
        }
        final int dropped = lines.size() - index;
        if(dropped > 0) {
            // the count is part of the digest, not an extra: it is what
            // tells the model that memory was dropped rather than kept
            body.append("+ ").append(dropped).append(" older notes folded away");
        }
        return body.toString().strip();
    }

    /**
     * Flattens the folded turns into the material a summarizer is handed:
     * the earlier digest notes plus one line per turn, questions, answers
     * and tool-call names, without tool result bodies. Bounded so the
     * summarization request itself cannot fill the window it is meant to
     * free.
     *
     * @param theOldBody notes of an earlier digest, may be empty
     * @param theFolded folded prefix, oldest first
     * @return the material to summarize
     */
    public static String summarizeMaterial(final String theOldBody, final List<ChatMessage> theFolded) {
        final StringBuilder material = new StringBuilder();
        if(theOldBody != null && !theOldBody.isEmpty()) {
            material.append(theOldBody.strip()).append('\n');
        }
        for(final ChatMessage message : theFolded) {
            if(!isDigestSide(message)) {
                // tool result bodies are re-fetched by the agent when they
                // matter again; per-turn context notes travel with every
                // turn anyway, so repeating them is only noise
                continue;
            }
            material.append(sideLabel(message))
                .append(fold(message.getContent(), SUMMARIZE_LINE_CHARS)).append('\n');
            final List<ToolCall> calls = toolCallsOf(message);
            if(!calls.isEmpty()) {
                material.append(toolLine(calls)).append('\n');
            }
        }
        return keepNewestLines(material.toString().strip(), SUMMARIZE_MATERIAL_CHARS);
    }

    /**
     * @param theWindowTokens model context window
     * @return the token count the replayed history may fill before the
     *         oldest turns are folded
     */
    public static int tokenBudget(final int theWindowTokens) {
        return theWindowTokens * TAIL_BUDGET_PERCENT / 100;
    }

    /**
     * @param theWindowTokens model context window
     * @return the character ceiling for one digest body
     */
    public static int digestBudgetChars(final int theWindowTokens) {
        return theWindowTokens * DIGEST_BUDGET_PERCENT / 100;
    }

    /**
     * Writes one line per folded turn, oldest first: a question, an answer,
     * and the tool-call line of an agent turn right after the answer that
     * called them. Line length is scaled down when the budget is too small
     * for the full snippet, so a tight window still keeps the oldest
     * exchanges instead of keeping nothing at all.
     *
     * @param theOldBody notes of an earlier digest, may be empty
     * @param theFolded folded prefix, oldest first
     * @return the digest lines, oldest first
     */
    private static List<String> digestLines(final String theOldBody, final List<ChatMessage> theFolded) {
        final List<String> lines = new ArrayList<>();
        if(theOldBody != null && !theOldBody.isEmpty()) {
            for(final String earlier : theOldBody.strip().split("\n")) {
                lines.add(earlier);
            }
        }
        for(final ChatMessage message : theFolded) {
            if(!isDigestSide(message)) {
                continue;
            }
            lines.add(sideLabel(message) + snippet(message.getContent()));
            final List<ToolCall> calls = toolCallsOf(message);
            if(!calls.isEmpty()) {
                lines.add(toolLine(calls));
            }
        }
        return lines;
    }

    /**
     * @param theMessage one folded message
     * @return {@code true} when it is a question or an answer, the only
     *         turns worth a line of their own in a digest
     */
    private static boolean isDigestSide(final ChatMessage theMessage) {
        return ChatMessage.ROLE_USER.equals(theMessage.getRole())
            || ChatMessage.ROLE_ASSISTANT.equals(theMessage.getRole());
    }

    /**
     * @param theMessage a question or an answer
     * @return the digest label naming which side of the exchange it is
     */
    private static String sideLabel(final ChatMessage theMessage) {
        return ChatMessage.ROLE_USER.equals(theMessage.getRole()) ? "Q: " : "A: ";
    }

    /**
     * @param theMessage one folded message
     * @return the tool calls it announces, empty when it carries none
     */
    private static List<ToolCall> toolCallsOf(final ChatMessage theMessage) {
        final List<ToolCall> calls = theMessage.getToolCalls();
        return calls == null ? List.of() : calls;
    }

    /**
     * @param theCalls tool calls of one folded agent turn
     * @return one line naming each tool once with the number of its calls
     */
    private static String toolLine(final List<ToolCall> theCalls) {
        final List<String> names = new ArrayList<>();
        final List<Integer> counts = new ArrayList<>();
        for(final ToolCall call : theCalls) {
            final String name = call.getName() == null ? "?" : call.getName();
            final int at = names.indexOf(name);
            if(at < 0) {
                names.add(name);
                counts.add(Integer.valueOf(1));
            } else {
                counts.set(at, Integer.valueOf(counts.get(at).intValue() + 1));
            }
        }
        final StringBuilder line = new StringBuilder("tool:");
        for(int index = 0; index < names.size(); index++) {
            line.append(' ').append(names.get(index))
                .append('(').append(counts.get(index)).append(" calls)");
        }
        return line.toString();
    }

    /**
     * @param theContent folded message text
     * @return a single short line for the digest
     */
    private static String snippet(final String theContent) {
        return fold(theContent, MAX_SNIPPET_CHARS);
    }

    /**
     * @param theContent text to flatten
     * @param theMaxChars ceiling for the line
     * @return the text with line breaks folded into spaces, cut to the ceiling
     */
    private static String fold(final String theContent, final int theMaxChars) {
        final String flattened = theContent.strip().replaceAll("\\s*[\r\n]+\\s*", " ");
        return flattened.length() <= theMaxChars ? flattened
            : flattened.substring(0, theMaxChars) + "...";
    }

    /**
     * Drops whole lines from the front until the text fits the budget, so an
     * over-budget block of material loses its oldest notes rather than its
     * newest ones.
     *
     * @param theBody notes, oldest line first
     * @param theBudgetChars ceiling for the returned text
     * @return the body inside the budget
     */
    private static String keepNewestLines(final String theBody, final int theBudgetChars) {
        if(theBody.length() <= theBudgetChars) {
            return theBody;
        }
        final String[] lines = theBody.split("\n");
        final StringBuilder kept = new StringBuilder();
        for(int index = lines.length - 1; index >= 0; index--) {
            final int joined = kept.length() == 0 ? lines[index].length()
                : kept.length() + 1 + lines[index].length();
            if(joined > theBudgetChars) {
                break;
            }
            kept.insert(0, lines[index]);
            if(kept.length() < lines[index].length()) {
                break;
            }
            kept.insert(0, '\n');
        }
        final String result = kept.toString().strip();
        return result.isEmpty()
            ? ContextBudget.trimMiddle(theBody, theBudgetChars) : result;
    }

    /**
     * Moves a fold boundary forward to the start of the exchange it landed
     * inside. An exchange starts at a user message and runs through the
     * answers, tool calls and tool results that belong to it; folding into
     * the middle of one leaves a question without its answer in the replayed
     * tail. Forward, never back: the boundary the budget scan produced is
     * the longest tail that fits, and moving it backwards would fold less
     * than that budget allows.
     *
     * @param theHistory history being folded
     * @param theIndex raw boundary from the budget scan
     * @return the same index, or a later one at the exchange edge
     */
    private static int snapToExchangeStart(final List<ChatMessage> theHistory, final int theIndex) {
        int index = Math.max(0, theIndex);
        while(index < theHistory.size()
            && !ChatMessage.ROLE_USER.equals(theHistory.get(index).getRole())) {
            index++;
        }
        return Math.min(index, Math.max(0, theHistory.size() - 2));
    }
}
