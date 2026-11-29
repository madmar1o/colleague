package com.mad.edt.colleague.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.llm.CancellationFlag;
import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.ToolCall;
import com.mad.edt.colleague.llm.ToolSpec;

/**
 * An unlimited step budget means the loop must not stop at the default twelve
 * rounds. Different tool-call arguments keep the loop guard from mistaking the
 * work for a repeated call.
 */
class AgentLoopUnlimitedBudgetTest {

    private static final String READ_FILE = "read_file";

    private static final class ScriptedProvider implements ILLMProvider {

        private final List<ChatResult> script;
        final List<ChatRequest> seen = new ArrayList<>();
        private int next;

        ScriptedProvider(final ChatResult... theScript) {
            script = List.of(theScript);
        }

        @Override
        public String getId() {
            return "stub";
        }

        @Override
        public ProviderConfig getConfig() {
            return null;
        }

        @Override
        public ChatResult chat(final ChatRequest theRequest) {
            return chatStream(theRequest, chunk -> { }, chunk -> { });
        }

        @Override
        public ChatResult chatStream(final ChatRequest theRequest,
            final Consumer<String> theOnContent, final Consumer<String> theOnThinking) {
            seen.add(theRequest);
            return script.get(Math.min(next++, script.size() - 1));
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

    private static final class StubTool implements IToolExecutor {

        @Override
        public String getName() {
            return READ_FILE;
        }

        @Override
        public ToolSpec getSpec() {
            return new ToolSpec(READ_FILE, "reads a file", null);
        }

        @Override
        public String execute(final String theArgumentsJson) {
            return "file body";
        }
    }

    private static ChatResult toolRound(final int theIndex) {
        return new ChatResult("", null, "stub", "tool_calls", 1, 1,
            List.of(new ToolCall("t" + theIndex, READ_FILE, "{\"i\":" + theIndex + "}")));
    }

    private static ChatResult textRound(final String theText) {
        return new ChatResult(theText, null, "stub", "stop", 1, 1, List.of());
    }

    private static LoopGuard guardOff() {
        return new LoopGuard(0, 0, 0);
    }

    @Test
    @DisplayName("unlimited budget runs past the default twelve rounds")
    void unlimitedBudgetRunsPastDefault() throws Exception {
        final ChatResult[] script = new ChatResult[16];
        for(int i = 0; i < 15; i++) {
            script[i] = toolRound(i);
        }
        script[15] = textRound("done");
        final ScriptedProvider provider = new ScriptedProvider(script);

        final AgentLoop loop = new AgentLoop(provider, List.of(new StubTool()), "stub",
            AgentLoop.UNLIMITED_STEPS, new CancellationFlag(), AgentObserver.NOOP, guardOff());
        final AgentAnswer answer = loop.run("sys", "task");

        Assertions.assertTrue(answer.isCompleted());
        Assertions.assertEquals("done", answer.getText());
        Assertions.assertEquals(16, answer.getSteps(),
            "fifteen tool rounds plus the final answer round, past the default twelve");
        Assertions.assertEquals(15, answer.getExecutedToolCalls(),
            "every tool round executed");
        Assertions.assertEquals(16, provider.seen.size(),
            "fifteen tool rounds plus the final text round");
    }
}
