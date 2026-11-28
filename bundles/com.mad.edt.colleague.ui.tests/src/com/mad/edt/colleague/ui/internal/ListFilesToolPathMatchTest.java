package com.mad.edt.colleague.ui.internal;

import java.util.Locale;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * The listing tool prints workspace-relative paths that start with the project
 * name, so a pattern copied from that listing must match against the same
 * full path. Matching only the project-relative part makes every prefixed
 * pattern return nothing, which is what the agent kept hitting.
 */
class ListFilesToolPathMatchTest {

    private static final String PROJECT = "YAXUNIT_ERPUH";
    private static final String RELATIVE = "src/CommonModules/ОМ_СтроковыеФункцииКлиентСервер/Module.bsl";

    @Test
    @DisplayName("a pattern copied from the printed listing matches the file")
    void prefixedPatternMatchesThePrintedPath() {
        final String needle = (PROJECT + "/" + RELATIVE)
            .toLowerCase(Locale.ROOT);
        Assertions.assertTrue(WorkspaceTools.ListFilesTool
            .matchesWorkspacePath(PROJECT, RELATIVE, needle));
    }

    @Test
    @DisplayName("a project-relative pattern still matches")
    void relativePatternStillMatches() {
        final String needle = "commonmodules/ом_строковые".toLowerCase(Locale.ROOT);
        Assertions.assertTrue(WorkspaceTools.ListFilesTool
            .matchesWorkspacePath(PROJECT, RELATIVE, needle));
    }

    @Test
    @DisplayName("an unrelated pattern does not match")
    void unrelatedPatternDoesNotMatch() {
        Assertions.assertFalse(WorkspaceTools.ListFilesTool
            .matchesWorkspacePath(PROJECT, RELATIVE, "catalogs"));
    }
}
