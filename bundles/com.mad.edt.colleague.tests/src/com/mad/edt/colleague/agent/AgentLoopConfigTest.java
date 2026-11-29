package com.mad.edt.colleague.agent;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.mad.edt.colleague.llm.CancellationFlag;
import com.mad.edt.colleague.llm.ChatRequest;
import com.mad.edt.colleague.llm.ChatResult;
import com.mad.edt.colleague.llm.ILLMProvider;
import com.mad.edt.colleague.llm.ProviderConfig;
import com.mad.edt.colleague.llm.ToolCall;
import com.mad.edt.colleague.llm.ToolSpec;
import com.mad.edt.colleague.settings.AgentConfig;

/**
 * The agent loop reads its per-turn limits from a config snapshot: a small
 * tool-result cut must actually truncate the tool message the model sees, not
 * fall back to the hardcoded default.
 */
class AgentLoopConfigTest {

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

    private static final class LongTool implements IToolExecutor {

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
            return "0123456789ABCDEFGHIJ"; // 20 chars
        }
    }

    private static ChatResult toolRound() {
        return new ChatResult("", null, "stub", "tool_calls", 1, 1,
            List.of(new ToolCall("t1", READ_FILE, "{}")));
    }

    private static ChatResult textRound(final String theText) {
        return new ChatResult(theText, null, "stub", "stop", 1, 1, List.of());
    }

    @Test
    @DisplayName("tool result is truncated by config tool-result-chars, not the default")
    void toolResultTruncatedByConfig(@TempDir final Path theDir) throws Exception {
        final Path file = theDir.resolve("config.yml");
        Files.writeString(file, "tool-result-chars: 10\n", StandardCharsets.UTF_8);
        final AgentConfig config = AgentConfig.load(file);

        final ScriptedProvider provider = new ScriptedProvider(toolRound(), textRound("done"));
        final AgentLoop loop = new AgentLoop(provider, List.of(new LongTool()), "stub", 4,
            new CancellationFlag(), AgentObserver.NOOP, config);

        loop.run("sys", "task");

        Assertions.assertEquals(2, provider.seen.size(), "tool round + answer round");
        final ChatRequest second = provider.seen.get(1);
        final String toolContent = second.getMessages().get(second.getMessages().size() - 1).getContent();
        Assertions.assertEquals("0123456789...[truncated]", toolContent,
            "the model must see the config cut, not the 4000-char default");
    }
}
