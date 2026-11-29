package com.mad.edt.colleague.agent;

import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.CancellationFlag;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.ToolCall;
import com.mad.edt.colleague.llm.ToolSpec;

/**
 * Regression for multi-tool rounds: a loop verdict from one call must not be lost
 * because another call in the same round returned no verdict.
 */
class AgentLoopLoopGuardMultiToolTest {

    private static final String READ_FILE = "read_file";
    private static final String WRITE_FILE = "write_file";

    private static final class ScriptedProvider implements ILLMProvider {

        private final List<ChatResult> ourScript;
        private int ourIndex;

        private ScriptedProvider(final ChatResult... theScript) {
            ourScript = List.of(theScript);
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
            return ourScript.get(Math.min(ourIndex++, ourScript.size() - 1));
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

        private final String ourName;
        private final boolean ourChangesState;

        private StubTool(final String theName, final boolean theChangesState) {
            ourName = theName;
            ourChangesState = theChangesState;
        }

        @Override
        public String getName() {
            return ourName;
        }

        @Override
        public boolean changesState() {
            return ourChangesState;
        }

        @Override
        public ToolSpec getSpec() {
            return new ToolSpec(ourName, "a stub tool", null);
        }

        @Override
        public String execute(final String theArgumentsJson) {
            return "ok";
        }
    }

    private static ChatResult callRound(final ToolCall... theCalls) {
        return new ChatResult("", null, "stub", "tool_calls", 1, 1, List.of(theCalls));
    }

    private static ChatResult textRound(final String theText) {
        return new ChatResult(theText, null, "stub", "stop", 1, 1, List.of());
    }

    @Test
    @DisplayName("STOP verdict from one call in a multi-tool round stops the turn")
    void stopsWhenRepeatedCallSharesRoundWithHealthyCall() throws Exception {
        final ToolCall repeated = new ToolCall("c1", READ_FILE, "{\"path\":\"a\"}");
        final ToolCall healthy = new ToolCall("c2", WRITE_FILE, "{\"path\":\"b\"}");
        final ScriptedProvider provider = new ScriptedProvider(
            callRound(repeated),
            callRound(repeated),
            callRound(repeated, healthy), // third identical read -> STOP
            textRound("should not reach"));
        final LoopGuard guard = new LoopGuard(2, 99, 99);
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new StubTool(READ_FILE, false), new StubTool(WRITE_FILE, true)),
            "stub", 20, new CancellationFlag(), AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "task");

        Assertions.assertFalse(answer.isCompleted(),
            "a turn the guard stopped is not a completed answer");
        Assertions.assertFalse(answer.getText().contains("should not reach"),
            "the turn must stop before the model continues after a STOP verdict");
        Assertions.assertTrue(answer.getText().toLowerCase().contains("loop"),
            "the answer must name the guard as the reason: " + answer.getText());
        Assertions.assertFalse(answer.getText().contains("Step budget exhausted"),
            "the guard stopped this turn, not the budget: " + answer.getText());
    }
}
