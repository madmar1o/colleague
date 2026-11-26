package com.mad.edt.colleague.llm;

import java.util.List;

import com.mad.edt.colleague.chat.CompactionPolicy;

/**
 * Writes the digest of folded-away turns with the model itself, through the
 * very endpoint the conversation runs on. A summary is a background task,
 * not a user turn: it advertises no tools, asks for no reasoning pass, and
 * gets a generation budget of the same share of the window as the digest
 * body it is asked to produce, so the summarization request cannot cost
 * more than the history it is compacting.
 */
public final class ProviderSummarizer implements Summarizer {

    /**
     * Instructions for the digest writer. The notes are replayed to the same
     * model later, so they are addressed to it as its own memory: short
     * lines, facts and names kept, nothing left to infer.
     */
    private static final String INSTRUCTIONS = String.join("\n",
        "You keep the memory of a conversation that has outgrown its context window.",
        "Compress the material below into short notes for your own later use.",
        "Keep every fact, name, identifier, file path, number and decision that was",
        "established; drop phrasing, politeness and anything that was only asked.",
        "One note per line, oldest first. Do not answer the questions, do not comment,",
        "do not invent anything that is not in the material.");

    private final ILLMProvider provider;

    /**
     * @param theProvider endpoint the conversation runs on; the digest is
     *        written by its default model
     */
    public ProviderSummarizer(final ILLMProvider theProvider) {
        provider = theProvider;
    }

    /**
     * {@inheritDoc}
     *
     * <p>An empty answer is reported as a failure on purpose: a digest of
     * nothing would silently erase the folded turns, and the caller falls
     * back to the deterministic cut, which at least keeps their shape.</p>
     */
    @Override
    public String summarize(final String theOldBody, final List<ChatMessage> theFolded,
        final int theBudgetChars) throws LLMException {
        final String material = CompactionPolicy.summarizeMaterial(theOldBody, theFolded);
        if(material.isEmpty()) {
            return "";
        }
        final String model = provider.getConfig().getDefaultModel();
        // the budget is counted in characters, the ceiling in tokens: one
        // token is at least one character, so the character count is a safe
        // upper bound for what the model may generate
        final ChatRequest request = ChatRequest.builder(model)
            .addMessage(ChatMessage.system(INSTRUCTIONS))
            .addMessage(ChatMessage.user(material))
            .think(Boolean.FALSE)
            .maxTokens(theBudgetChars)
            .temperature(0.2)
            .build();
        final ChatResult result = provider.chat(request);
        final String content = result.getContent() == null ? "" : result.getContent().strip();
        if(content.isEmpty()) {
            throw new LLMException("the digest writer returned an empty summary");
        }
        return content;
    }
}
