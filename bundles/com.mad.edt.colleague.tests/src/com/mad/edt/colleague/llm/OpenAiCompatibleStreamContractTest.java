package com.mad.edt.colleague.llm;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mad.edt.colleague.http.HttpCallResult;
import com.mad.edt.colleague.http.HttpCallSpec;

/**
 * Pins the frame contract of the HTTP chat-completions streaming dialect:
 * server-sent events with {@code data:} prefixes, reasoning carried in
 * {@code delta.reasoning_content}, ordinary text in {@code delta.content},
 * the {@code [DONE]} sentinel skipped, usage taken from the final frame.
 */
class OpenAiCompatibleStreamContractTest {

    private static final String DONE_FRAME = "data: [DONE]";
    private static final String MODEL = "gw-model";

    private static ProviderConfig config() {
        return ProviderConfig.builder("test", LLMProviderType.OPENAI_COMPATIBLE)
            .baseUrl("http://gateway.test/v1")
            .readTimeoutMs(1_000)
            .build();
    }

    @Test
    @DisplayName("reasoning deltas and content deltas are kept apart")
    void reasoningAndContentAreSplit() throws LLMException {
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"model\":\"gw-x\",\"choices\":[{\"delta\":{\"role\":\"assistant\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"hmm \"}}]}",
            "",
            "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"alright\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\" there\"},"
                + "\"finish_reason\":\"stop\"}],"
                + "\"usage\":{\"prompt_tokens\":2,\"completion_tokens\":3}}",
            DONE_FRAME);
        final List<String> thinkingFrames = new ArrayList<>();
        final List<String> contentFrames = new ArrayList<>();

        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        final ChatResult result = provider.chatStream(
            ChatRequest.builder(MODEL).addMessage(ChatMessage.user("hi")).build(),
            contentFrames::add, thinkingFrames::add);

        Assertions.assertEquals(List.of("hmm ", "alright"), thinkingFrames);
        Assertions.assertEquals(List.of("Hi", " there"), contentFrames);
        Assertions.assertEquals("Hi there", result.getContent());
        Assertions.assertEquals("hmm alright", result.getThinking());
        Assertions.assertEquals("gw-x", result.getModel());
        Assertions.assertEquals("stop", result.getFinishReason());
        Assertions.assertEquals(2, result.getPromptTokens());
        Assertions.assertEquals(3, result.getCompletionTokens());
        Assertions.assertTrue(transport.isStreamClosed());
    }

    @Test
    @DisplayName("a gateway that spells reasoning plainly still feeds the thinking stream")
    void plainReasoningKeyIsAccepted() throws LLMException {
        // real gateways use "reasoning" in the delta where others use
        // "reasoning_content"; both spellings must feed the thinking callback
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"think \"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"Hi\"}}]}",
            "this gateway line is not JSON at all",
            "data: {\"choices\":[{\"delta\":{\"reasoning\":\"more\"}}]}",
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",
            DONE_FRAME);
        final List<String> thinkingFrames = new ArrayList<>();
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        final ChatResult result = provider.chatStream(
            ChatRequest.builder(MODEL).addMessage(ChatMessage.user("hi")).build(),
            piece -> { }, thinkingFrames::add);

        Assertions.assertEquals(List.of("think ", "more"), thinkingFrames);
        Assertions.assertEquals("think more", result.getThinking());
    }

    @Test
    @DisplayName("a buffered answer keeps the plain reasoning field as thinking")
    void bufferedPlainReasoning() throws LLMException {
        final RecordingHttpTransport transport = RecordingHttpTransport.answering(
            HttpCallResult.ofBody(200, "{\"model\":\"gw-x\",\"choices\":[{\"message\":"
                + "{\"role\":\"assistant\",\"content\":\"yes\",\"reasoning\":\"because\"},"
                + "\"finish_reason\":\"stop\"}],\"usage\":{\"prompt_tokens\":4,"
                + "\"completion_tokens\":2}}"));
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        final ChatResult result = provider.chat(
            ChatRequest.builder(MODEL).addMessage(ChatMessage.user("q")).build());

        Assertions.assertEquals("yes", result.getContent());
        Assertions.assertEquals("because", result.getThinking());
    }

    @Test
    @DisplayName("a tool call the model wrote as plain xml text is recovered")
    void xmlToolCallTextIsRecovered() throws LLMException {
        // some local runtimes leave the chat template markup in the answer
        // text instead of raising it as structured tool calls
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"choices\":[{\"delta\":{\"content\":\"Looking.\\n<tool_call>\\n"
                + "<function=mcp_edt_list_projects>\\n<parameter=format>\\ntext\\n</parameter>"
                + "\\n</function>\\n</tool_call>\"}}]}",
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",
            DONE_FRAME);
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        final ChatResult result = provider.chatStream(
            ChatRequest.builder(MODEL).addMessage(ChatMessage.user("hi")).build(),
            piece -> { }, piece -> { });

        Assertions.assertFalse(result.getToolCalls().isEmpty(),
            "the xml text must become a tool call");
        final ToolCall call = result.getToolCalls().get(0);
        Assertions.assertEquals("mcp_edt_list_projects", call.getName());
        final JsonObject args = JsonParser.parseString(call.getArgumentsJson()).getAsJsonObject();
        Assertions.assertEquals("text", args.get("format").getAsString());
        Assertions.assertEquals("Looking.", result.getContent().trim());
    }

    @Test
    @DisplayName("xml tool calls split across deltas are merged and typed")
    void xmlToolCallsAcrossDeltasAreMerged() throws LLMException {
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"choices\":[{\"delta\":{\"content\":\"<tool_call>\\n"
                + "<function=search_code>\\n<parameter=pattern>common</parameter>\"}}]}",
            "data: {\"choices\":[{\"delta\":{\"content\":\"\\n<parameter=maxResults>10"
                + "</parameter>\\n</function>\\n</tool_call>\"}}]}",
            "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}",
            DONE_FRAME);
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        final ChatResult result = provider.chatStream(
            ChatRequest.builder(MODEL).addMessage(ChatMessage.user("hi")).build(),
            piece -> { }, piece -> { });

        Assertions.assertEquals(1, result.getToolCalls().size());
        final ToolCall call = result.getToolCalls().get(0);
        Assertions.assertEquals("search_code", call.getName());
        final JsonObject args = JsonParser.parseString(call.getArgumentsJson()).getAsJsonObject();
        Assertions.assertEquals("common", args.get("pattern").getAsString());
        Assertions.assertEquals(10, args.get("maxResults").getAsInt());
        Assertions.assertEquals("", result.getContent().trim());
    }

    @Test
    @DisplayName("the stream goes to chat/completions under the versioned base URL")
    void requestShape() throws LLMException {
        final RecordingHttpTransport transport = RecordingHttpTransport.streaming(200,
            "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}",
            DONE_FRAME);
        final OpenAiCompatibleLLMProvider provider =
            new OpenAiCompatibleLLMProvider(config(), transport);
        provider.chatStream(ChatRequest.builder(MODEL)
            .addMessage(ChatMessage.user("ping")).build(), piece -> { }, piece -> { });

        final HttpCallSpec call = transport.getOnlyCall();
        Assertions.assertEquals("http://gateway.test/v1/chat/completions", call.getUrl());
        final JsonObject body = JsonParser.parseString(call.getJsonBody()).getAsJsonObject();
        Assertions.assertTrue(body.get("stream").getAsBoolean());
        Assertions.assertEquals(MODEL, body.get("model").getAsString());
    }
}
