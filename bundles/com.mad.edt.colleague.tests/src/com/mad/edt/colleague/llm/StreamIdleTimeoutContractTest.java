package com.mad.edt.colleague.llm;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Pins the stream watchdog: an endpoint that sends headers and a few frames
 * and then goes silent must have its connection closed and the turn failed
 * with an idle message, long before the read budget for headers would run
 * out. A stream that keeps producing frames is never cut.
 */
class StreamIdleTimeoutContractTest {

    private static ProviderConfig config(final int theIdleMs) {
        return ProviderConfig.builder("test", LLMProviderType.OPENAI_COMPATIBLE)
            .baseUrl("http://gateway.test/v1")
            .readTimeoutMs(60_000)
            .streamIdleTimeoutMs(theIdleMs)
            .build();
    }

    @Test
    @DisplayName("a stalled stream is closed and the turn fails with an idle message")
    void stalledStreamFailsFast() {
        final RecordingHttpTransport transport = RecordingHttpTransport.stalling(200,
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"The\"}}]}");
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(400), transport);
        final long startedAt = System.currentTimeMillis();
        final LLMException failure = Assertions.assertThrows(LLMException.class,
            () -> provider.chatStream(
                ChatRequest.builder("gw-model").addMessage(ChatMessage.user("hi")).build(),
                piece -> { }, piece -> { }));
        final long elapsed = System.currentTimeMillis() - startedAt;
        Assertions.assertTrue(elapsed < 30_000, "failed only after " + elapsed + " ms");
        Assertions.assertTrue(failure.getMessage().contains("no data"), failure.getMessage());
        Assertions.assertTrue(transport.isStreamClosed(),
            "the stalled connection must be released");
    }

    @Test
    @DisplayName("a stream that keeps sending frames is never cut by the idle watchdog")
    void activeStreamSurvives() throws LLMException {
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"choices\":[{\"delta\":{\"content\":\"a\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"b\"},"
                + "\"finish_reason\":\"stop\"}]}",
            "data: [DONE]");
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(400), transport);
        final ChatResult result = provider.chatStream(
            ChatRequest.builder("gw-model").addMessage(ChatMessage.user("hi")).build(),
            piece -> { }, piece -> { });
        Assertions.assertEquals("ab", result.getContent());
    }
}
