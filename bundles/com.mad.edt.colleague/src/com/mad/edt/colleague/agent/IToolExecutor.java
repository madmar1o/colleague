package com.mad.edt.colleague.agent;

import com.mad.edt.colleague.llm.ToolSpec;

/**
 * A tool the agent loop can execute. Implementations must be safe to call
 * from the loop thread and should bound their own output size.
 */
public interface IToolExecutor {

    /**
     * @return whether one run of this tool only observes state and can run
     *         side by side with other calls of the same round: several reads
     *         and searches then cost their slowest member instead of their
     *         sum. Anything that may write must stay serial ({@code false}).
     */
    default boolean isParallelSafe() {
        return false;
    }

    /**
     * @return whether running this tool can change the workspace: writes,
     *         edits and board moves report {@code true}, readers and
     *         searches {@code false}. The loop guard counts rounds without a
     *         state change to tell a stalling turn from a working one.
     */
    default boolean changesState() {
        return false;
    }

    /**
     * @return tool name, matches the name advertised to the model
     */
    String getName();

    /**
     * @return declaration shown to the model
     */
    ToolSpec getSpec();

    /**
     * Executes the tool.
     *
     * @param theArgumentsJson JSON object with arguments as emitted by the model
     * @return textual result fed back to the model
     * @throws ToolExecutionException any failure is converted to an error result message
     */
    String execute(String theArgumentsJson) throws ToolExecutionException;
}
