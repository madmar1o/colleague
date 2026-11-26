package com.mad.edt.colleague.chat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.llm.ChatMessage;
import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.LLMException;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.LLMProviderType;

/**
 * Pins the model-written digest: the summarizer port replaces the snippet
 * cut, its failure falls back to the deterministic cut without breaking the
 * history, and the digest swap is atomic - the history keeps its old shape
 * until a new digest actually exists, and one turn never triggers a chain
 * of summarizations.
 */
class ConversationCompactionSummaryTest {

    /** A small window: a handful of these exchanges crosses its token budget. */
    private static final int WINDOW = 4_096;

    /** One exchange big enough that a handful of them cross the compact threshold. */
    private static final int CHARS = 1_000;

    private static String text(final int theChars) {
        final StringBuilder builder = new StringBuilder(theChars);
        for(int index = 0; index < theChars; index++) {
            builder.append('x');
        }
        return builder.toString();
    }

    private static final class FakeProvider implements ILLMProvider {

        private final List<ChatRequest> seen = new ArrayList<>();

        @Override
        public String getId() {
            return "fake";
        }

        @Override
        public ProviderConfig getConfig() {
            return ProviderConfig.builder("fake", LLMProviderType.OPENAI_COMPATIBLE)
                .baseUrl("http://fake.invalid")
                .defaultModel("stub").contextWindowTokens(WINDOW).build();
        }

        @Override
        public ChatResult chat(final ChatRequest theRequest) {
            return chatStream(theRequest, chunk -> { }, chunk -> { });
        }

        @Override
        public ChatResult chatStream(final ChatRequest theRequest, final Consumer<String> theOnContent,
            final Consumer<String> theOnThinking) {
            seen.add(theRequest);
            return new ChatResult("answer", null, "stub", "stop", 1, 1, List.of());
        }

        @Override
        public boolean supportsThinking(final String theModel) {
            return false;
        }

        @Override
        public List<String> listModels() {
            return List.of("stub");
        }

        @Override
        public boolean isAvailable() {
            return true;
        }
    }

    /** Feeds the conversation enough turns to force one compaction. */
    private static void seed(final Conversation theConversation, final int theExchanges) {
        for(int index = 0; index < theExchanges; index++) {
            theConversation.noteExchange("question " + index + ' ' + text(CHARS),
                "answer " + index + ' ' + text(CHARS));
        }
    }

    @Test
    void summarizerOutputBecomesTheDigestAndSeesTheFoldedTurns() throws Exception {
        final FakeProvider provider = new FakeProvider();
        final List<List<ChatMessage>> foldedSeen = new ArrayList<>();
        final List<String> oldBodies = new ArrayList<>();
        final Conversation conversation = new Conversation(provider, "role",
            (theOldBody, theFolded, theBudgetChars) -> {
                foldedSeen.add(new ArrayList<>(theFolded));
                oldBodies.add(theOldBody);
                return "MODEL DIGEST of " + theFolded.size() + " messages";
            });
        seed(conversation, 6);

        conversation.ask("stub", null, "next question " + text(CHARS));

        final List<ChatMessage> history = conversation.snapshotHistory();
        final ChatMessage digest = history.get(0);
        assertTrue(digest.getContent().startsWith(Conversation.DIGEST_MARKER),
            "the front message must stay a digest");
        assertTrue(digest.getContent().contains("MODEL DIGEST"), digest.getContent());
        assertFalse(foldedSeen.isEmpty(), "the summarizer was never asked");
        // the folded messages really are the old turns, not the tail
        assertTrue(foldedSeen.get(0).stream().anyMatch(m -> m.getContent().contains("question 0")),
            "the summarizer was not handed the oldest turns");
        // BDD4: the digest swap is one operation - the summarizer is handed
        // the history exactly as it was, and only its result replaces it
        assertEquals(oldBodies.get(0), "", "the first fold has no earlier digest to merge");
    }

    @Test
    void summarizerFailureFallsBackToTheDeterministicCut() throws Exception {
        final FakeProvider provider = new FakeProvider();
        final Conversation conversation = new Conversation(provider, "role",
            (theOldBody, theFolded, theBudgetChars) -> {
                throw new IllegalStateException("summarizer endpoint is down");
            });
        seed(conversation, 6);

        conversation.ask("stub", null, "next question " + text(CHARS));

        final List<ChatMessage> history = conversation.snapshotHistory();
        final ChatMessage digest = history.get(0);
        assertTrue(digest.getContent().startsWith(Conversation.DIGEST_MARKER),
            "fallback must still produce a digest");
        assertTrue(digest.getContent().contains("Q: question 0"), digest.getContent());
        assertTrue(digest.getContent().contains("A: answer 0"), digest.getContent());
        // BDD3: the history stays valid - one digest at the front, the newest
        // exchange verbatim, no half-folded hole in the middle
        assertEquals(1, countDigests(history));
        assertEquals("next question " + text(CHARS), history.get(history.size() - 2).getContent());
        assertTrue(history.get(history.size() - 1).getContent().startsWith("answer"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void oneTurnSummarizesOnceAndNeverRecurses() throws Exception {
        final FakeProvider provider = new FakeProvider();
        final int[] calls = new int[1];
        final Conversation conversation = new Conversation(provider, "role",
            (theOldBody, theFolded, theBudgetChars) -> {
                calls[0]++;
                return "MODEL DIGEST";
            });
        seed(conversation, 12);

        conversation.ask("stub", null, "next question " + text(CHARS));

        assertEquals(1, calls[0], "one turn must summarize once, not per folded chunk");
        assertEquals(1, countDigests(conversation.snapshotHistory()));
        // the summarizer is a port: the conversation provider is asked about
        // the user turn only, and that request carries no tools and no thinking
        for(final ChatRequest request : provider.seen) {
            assertTrue(request.getTools().isEmpty());
            assertEquals(Boolean.FALSE, request.getThink());
        }
    }

    private static int countDigests(final List<ChatMessage> theHistory) {
        int count = 0;
        for(final ChatMessage message : theHistory) {
            if(ChatMessage.ROLE_SYSTEM.equals(message.getRole())
                && message.getContent().startsWith(Conversation.DIGEST_MARKER)) {
                count++;
            }
        }
        return count;
    }
}
