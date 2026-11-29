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
 * How the loop guard behaves from inside a real turn. A model that repeats
 * the same call must be stopped by the guard, not by the step budget: the
 * answer says the turn was stopped for looping, the conversation stays
 * resumable, and the model gets exactly one nudge message before that. A
 * turn that makes progress - different calls, writes landing - must run to
 * its natural end without the guard touching it.
 */
class AgentLoopLoopGuardTest {

    private static final String READ_FILE = "read_file";
    private static final String WRITE_FILE = "write_file";

    /** serves the scripted rounds, repeating the last one, and records requests */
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

    /** a tool the scripted rounds can call, optionally state-changing */
    private static final class StubTool implements IToolExecutor {

        private final String ourName;
        private final boolean ourChangesState;

        StubTool(final String theName, final boolean theChangesState) {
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
            return "stub result";
        }
    }

    private static ChatResult callRound(final String theName, final String theArgs) {
        return new ChatResult("", null, "stub", "tool_calls", 1, 1,
            List.of(new ToolCall("t1", theName, theArgs)));
    }

    private static ChatResult textRound(final String theText) {
        return new ChatResult(theText, null, "stub", "stop", 1, 1, List.of());
    }

    private static List<ChatMessage> nudgesOf(final ChatRequest theRequest) {
        final List<ChatMessage> found = new ArrayList<>();
        for(final ChatMessage message : theRequest.getMessages()) {
            final String content = message.getContent();
            if(content != null && (content.contains("You are repeating")
                || content.contains("answered this turn"))) {
                found.add(message);
            }
        }
        return found;
    }

    @Test
    @DisplayName("a repeated call gets one nudge, the next repeat stops the turn")
    void repeatedCallGetsOneNudgeThenStops() throws Exception {
        final ScriptedProvider provider = new ScriptedProvider(
            callRound(READ_FILE, "{}"), callRound(READ_FILE, "{}"),
            callRound(READ_FILE, "{}"), callRound(READ_FILE, "{}"));
        final LoopGuard guard = new LoopGuard(2, 2, 100);
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new StubTool(READ_FILE, false)), "stub", 12, new CancellationFlag(),
            AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "task");

        Assertions.assertFalse(answer.isCompleted());
        Assertions.assertTrue(answer.getText().toLowerCase().contains("loop"),
            "the answer must name the guard as the reason: " + answer.getText());
        Assertions.assertFalse(answer.getText().contains("Step budget exhausted"),
            "the guard stopped this turn, not the budget: " + answer.getText());
        Assertions.assertEquals(3, provider.seen.size(),
            "the guard ends the turn at the third repeat, long before the budget");

        Assertions.assertTrue(nudgesOf(provider.seen.get(1)).isEmpty(),
            "the first repeat only executes, the nudge comes after it");
        final List<ChatMessage> nudge = nudgesOf(provider.seen.get(2));
        Assertions.assertEquals(1, nudge.size(),
            "the round after the second repeat must see exactly one nudge message");
        Assertions.assertTrue(nudge.get(0).getContent().contains(READ_FILE),
            "the nudge names the repeating call");
    }

    @Test
    @DisplayName("a repeated answer text is nudged once and the turn then finishes")
    void repeatedAnswerIsNudgedOnce() throws Exception {
        // the answer counter lives across turns of one session: the first
        // identical answer completes its turn, the second one spends the
        // nudge and gets one more round to change its mind
        final ScriptedProvider provider = new ScriptedProvider(
            textRound("I will try again"), textRound("I will try again"),
            textRound("done for real"));
        final LoopGuard guard = new LoopGuard(100, 2, 100);
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new StubTool(READ_FILE, false)), "stub", 12, new CancellationFlag(),
            AgentObserver.NOOP, guard);

        final AgentAnswer first = loop.run("sys", "task");
        Assertions.assertTrue(first.isCompleted(),
            "the first answer is not a repeat yet, the turn ends normally");
        Assertions.assertEquals("I will try again", first.getText());

        final AgentAnswer answer = loop.run("sys", "again");

        Assertions.assertTrue(answer.isCompleted(),
            "after the nudge the model finished, so the turn is complete");
        Assertions.assertEquals("done for real", answer.getText());
        Assertions.assertEquals(1, nudgesOf(provider.seen.get(2)).size(),
            "the nudge goes into the conversation, not into the answer");
    }

    @Test
    @DisplayName("a turn that makes progress is never cut short by the guard")
    void progressingTurnIsNotCutShort() throws Exception {
        final ScriptedProvider provider = new ScriptedProvider(
            callRound(READ_FILE, "{\"path\":\"a\"}"), callRound(WRITE_FILE, "{\"path\":\"b\"}"),
            callRound(READ_FILE, "{\"path\":\"c\"}"), callRound(WRITE_FILE, "{\"path\":\"d\"}"),
            callRound(READ_FILE, "{\"path\":\"e\"}"), callRound(WRITE_FILE, "{\"path\":\"f\"}"),
            callRound(READ_FILE, "{\"path\":\"g\"}"), callRound(WRITE_FILE, "{\"path\":\"h\"}"),
            callRound(READ_FILE, "{\"path\":\"i\"}"), textRound("all done"));
        final LoopGuard guard = new LoopGuard(2, 2, 3);
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new StubTool(READ_FILE, false), new StubTool(WRITE_FILE, true)),
            "stub", 12, new CancellationFlag(), AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "task");

        Assertions.assertTrue(answer.isCompleted(),
            "nine rounds of alternating reads and writes are progress, not a loop");
        Assertions.assertEquals("all done", answer.getText());
        Assertions.assertEquals(10, provider.seen.size());
    }

    @Test
    @DisplayName("the guard stops the turn while the budget would have allowed more")
    void guardStopsBeforeTheBudget() throws Exception {
        final ScriptedProvider provider = new ScriptedProvider(callRound(READ_FILE, "{}"));
        final LoopGuard guard = new LoopGuard(2, 2, 100);
        final AgentLoop loop = new AgentLoop(provider,
            List.of(new StubTool(READ_FILE, false)), "stub", 12, new CancellationFlag(),
            AgentObserver.NOOP, guard);

        final AgentAnswer answer = loop.run("sys", "task");

        Assertions.assertEquals(3, answer.getSteps(),
            "the guard fires on the third round, nine rounds before the budget");
        Assertions.assertFalse(answer.isCompleted());
        Assertions.assertFalse(answer.getConversation().isEmpty(),
            "the stopped conversation stays resumable like a budget stop");
    }
}
