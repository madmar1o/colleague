package com.mad.edt.colleague.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.mad.edt.colleague.llm.ChatMessage;
import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.CancellationFlag;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.ToolCall;
import com.mad.edt.colleague.llm.ToolSpec;

/**
 * An investigation turn of a plugin whose tools are all observers: listing
 * configurations, reading a guide, asking for applications. Nothing in such a
 * turn can change the workspace, so "you changed nothing" is not evidence of a
 * loop - the evidence of a loop is the same call coming back again. The guard
 * must therefore let a turn of distinct observation rounds run to its natural
 * answer, and only ever hint at idleness instead of killing the turn.
 */
class AgentLoopReadOnlyTurnTest {

    /** serves one scripted round per call, repeating the last one */
    private static final class ScriptedProvider implements ILLMProvider {

        private final List<ChatResult> ourScript;
        final List<ChatRequest> seen = new ArrayList<>();
        private int ourNext;

        ScriptedProvider(final ChatResult... theScript) {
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
            seen.add(theRequest);
            return ourScript.get(Math.min(ourNext++, ourScript.size() - 1));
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

    /** an observer tool of the kind the plugin registers for real */
    private static final class ObserverTool implements IToolExecutor {

        private final String ourName;

        ObserverTool(final String theName) {
            ourName = theName;
        }

        @Override
        public String getName() {
            return ourName;
        }

        @Override
        public ToolSpec getSpec() {
            return new ToolSpec(ourName, "an observer stub", null);
        }

        @Override
        public String execute(final String theArgumentsJson) {
            return "observed " + theArgumentsJson;
        }
    }

    private static ChatResult round(final Object... theNameArgsPairs) {
        final List<ToolCall> calls = new ArrayList<>();
        for(int pair = 0; pair < theNameArgsPairs.length; pair += 2) {
            calls.add(new ToolCall("t" + pair, (String) theNameArgsPairs[pair],
                (String) theNameArgsPairs[pair + 1]));
        }
        return new ChatResult("", null, "stub", "tool_calls", 1, 1, calls);
    }

    private static ChatResult textRound(final String theText) {
        return new ChatResult(theText, null, "stub", "stop", 1, 1, List.of());
    }

    /**
     * Counts the nudge messages the loop injected over the whole turn. The
     * last request carries the full conversation, so it shows every message
     * the loop added, without counting the same one once per round.
     */
    private static int nudgeCount(final List<ChatRequest> theRequests) {
        final ChatRequest last = theRequests.get(theRequests.size() - 1);
        int found = 0;
        for(final ChatMessage message : last.getMessages()) {
            final String content = message.getContent();
            if(content != null && content.contains("without changing anything")) {
                found++;
            }
        }
        return found;
    }

    @Test
    @DisplayName("a turn of distinct observation rounds reaches its answer")
    void observationTurnIsNotStoppedAsLooping() throws Exception {
        // the shape of a real turn from the field: five rounds of distinct
        // read-only calls, several of them inside one round
        final ScriptedProvider provider = new ScriptedProvider(
            round("mcp_edt_list_configurations", "{\"type\":\"all\"}"),
            round("mcp_edt_list_configurations", "{\"projectName\":\"Smoke\",\"type\":\"all\"}",
                "mcp_edt_get_applications", "{\"projectName\":\"Smoke\"}"),
            round("mcp_edt_list_configurations", "{\"type\":\"client\"}",
                "mcp_edt_get_tool_guide", "{\"toolName\":\"list_configurations\"}"),
            round("mcp_edt_get_tool_guide", "{\"toolName\":\"run_tests\"}",
                "mcp_edt_list_projects", "{}"),
            round("mcp_edt_list_configurations", "{\"projectName\":\"Smoke\"}",
                "mcp_edt_get_applications", "{\"projectName\":\"Smoke\",\"type\":\"all\"}"),
            textRound("Here is what I found about the configurations."));
        final LoopGuard guard = LoopGuard.fromDefaults();
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new ObserverTool("mcp_edt_list_configurations"),
                new ObserverTool("mcp_edt_get_applications"),
                new ObserverTool("mcp_edt_get_tool_guide"),
                new ObserverTool("mcp_edt_list_projects")),
            "stub", 12, new CancellationFlag(), AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "which configurations can run the tests?");

        Assertions.assertTrue(answer.isCompleted(),
            "distinct observation rounds are progress, the guard must not cut them off: "
                + answer.getText());
        Assertions.assertEquals("Here is what I found about the configurations.", answer.getText());
        Assertions.assertEquals(6, provider.seen.size(),
            "the turn ends when the model answers, not earlier");
        Assertions.assertTrue(nudgeCount(provider.seen) <= 1,
            "idleness may be hinted at most once in a turn, never repeated: "
                + nudgeCount(provider.seen));
    }

    @Test
    @DisplayName("idleness alone never ends the turn, the repeated call does")
    void idleAloneDoesNotStopTheTurn() throws Exception {
        // the same observation over and over: the repeated-call trigger has to
        // be the one that stops it, so the stop text names the repeating call
        final ScriptedProvider provider = new ScriptedProvider(
            round("mcp_edt_list_configurations", "{}"),
            round("mcp_edt_list_configurations", "{}"),
            round("mcp_edt_list_configurations", "{}"),
            round("mcp_edt_list_configurations", "{}"));
        final LoopGuard guard = LoopGuard.fromDefaults();
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new ObserverTool("mcp_edt_list_configurations")),
            "stub", 12, new CancellationFlag(), AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "list the configurations");

        Assertions.assertFalse(answer.isCompleted());
        Assertions.assertTrue(answer.getText().contains("mcp_edt_list_configurations"),
            "the stop text must name the call that repeated: " + answer.getText());
        Assertions.assertEquals(3, provider.seen.size(),
            "the repeated call stops the turn on its third round");
    }
}
