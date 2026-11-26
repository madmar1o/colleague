import java.io.PrintStream;
import java.nio.file.Paths;
import java.util.Set;

import org.junit.platform.launcher.Launcher;
import org.junit.platform.launcher.LauncherDiscoveryRequest;
import org.junit.platform.launcher.core.LauncherFactory;
import org.junit.platform.launcher.listeners.SummaryGeneratingListener;
import org.junit.platform.launcher.listeners.TestExecutionSummary;

import static org.junit.platform.engine.discovery.DiscoverySelectors.selectClasspathRoots;
import static org.junit.platform.launcher.core.LauncherDiscoveryRequestBuilder.request;

/**
 * Runs the pure-Java unit tests of the core bundle outside the Tycho
 * eclipse-test-plugin harness: the chat/llm/agent rules have no workbench
 * types in them, so a plain JVM run gives the red-green loop in seconds
 * instead of a full reactor build. The canonical reactor run stays the gate;
 * this is only the fast local feedback. See tools/ci/quick_test.ps1.
 */
public final class QuickTestLauncher {

    private QuickTestLauncher() {
        // entry point
    }

    /**
     * Discovers and runs the tests.
     *
     * @param theArgs args[0] classes root directory holding compiled tests
     * @throws Exception never, failures are reported through the exit code
     */
    public static void main(final String[] theArgs) throws Exception {
        final LauncherDiscoveryRequest discovery = request()
            .selectors(selectClasspathRoots(
                Set.of(Paths.get(theArgs[0]).toAbsolutePath())))
            .build();
        final Launcher launcher = LauncherFactory.create();
        final SummaryGeneratingListener listener = new SummaryGeneratingListener();
        launcher.execute(discovery, listener);
        final TestExecutionSummary summary = listener.getSummary();
        final PrintStream out = System.out;
        summary.getFailures().forEach(failure -> {
            out.println("FAILED " + failure.getTestIdentifier().getDisplayName()
                + " :: " + failure.getException());
            failure.getException().printStackTrace(out);
        });
        out.println("tests: found " + summary.getTestsFoundCount()
            + " succeeded " + summary.getTestsSucceededCount()
            + " failed " + summary.getTestsFailedCount());
        System.exit(summary.getTestsFailedCount() == 0 ? 0 : 1);
    }
}
