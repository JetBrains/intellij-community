// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import org.jetbrains.annotations.TestOnly
import org.junit.jupiter.api.Assumptions.abort
import java.io.File
import java.nio.file.Path
import kotlin.io.path.extension

/** Checks inspection warnings through the selected host. */
@TestOnly
interface KotlinInspectionFixture {
    /**
     * Checks the PROBLEM and HIGHLIGHT directives at the caret.
     * Leaves compiler errors and quick fixes for the existing IDE tests.
     */
    fun checkWarnings(testFile: File)
}

/** Skips tests with unsupported directives, selections, or file types. */
@TestOnly
fun skipUnsupportedWarningTestData(testFile: Path, data: InspectionWarningTestData) {
    val unsupportedDirective = data.directiveNames.firstOrNull { it !in SUPPORTED_WARNING_DIRECTIVES }
        ?: "WITH_STDLIB".takeIf { data.stdlibVersion != null }
    if (unsupportedDirective != null) {
        abort<Unit>("The warning fixture does not support $unsupportedDirective in $testFile")
    }
    if (data.hasSelection || testFile.extension != "kt") {
        abort<Unit>("The warning fixture needs a Kotlin file without a selection: $testFile")
    }
}

private val SUPPORTED_WARNING_DIRECTIVES = setOf(
    "PROBLEM", "HIGHLIGHT", "FIX", "NO_FIX", "HOST_EDITOR", "WITH_STDLIB", "ERROR", "K2_ERROR", "AFTER_ERROR", "K2_AFTER_ERROR"
)
