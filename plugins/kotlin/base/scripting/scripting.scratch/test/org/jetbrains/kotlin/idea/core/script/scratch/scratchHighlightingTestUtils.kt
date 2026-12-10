// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.scratch

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.core.script.modules.KotlinScriptEntityProvider
import org.jetbrains.kotlin.idea.highlighter.ALLOW_ERRORS
import org.jetbrains.kotlin.idea.highlighter.CHECK_SYMBOL_NAMES
import org.jetbrains.kotlin.idea.highlighter.checkHighlighting
import org.jetbrains.kotlin.idea.test.Directives
import org.junit.jupiter.api.Assertions.assertNotNull
import java.io.File
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Compares the highlighting of the scratch with [goldenFileName] in the highlighting test data.
 * The check runs on the EDT, because the meta info checker opens the file in an editor.
 */
internal fun KotlinScratchFile.checkMetaInfoHighlighting(goldenFileName: String, allowErrors: Boolean = false) {
    timeoutRunBlocking(1.minutes) {
        withContext(Dispatchers.EDT) {
            val psiFile = checkNotNull(getPsiFile()) { "no PSI file for the scratch: $virtualFile" }

            val directives = Directives().apply {
                put(CHECK_SYMBOL_NAMES, null)
                put(HIGHLIGHTER_ATTRIBUTES_KEY, null)
                if (allowErrors) put(ALLOW_ERRORS, null)
            }

            checkHighlighting(psiFile, File(SCRATCH_HIGHLIGHTING_TEST_DATA, goldenFileName), directives, project)
        }
    }
}

/**
 * Waits until the configuration reloads end that the scratch launched in [scope].
 */
internal fun awaitConfigurationReloads(scope: CoroutineScope) {
    val job = scope.coroutineContext.job
    timeoutRunBlocking(SCRIPT_ENTITY_TIMEOUT_SECONDS.seconds) {
        job.children.toList().joinAll()
    }
}

/**
 * Checks that the scratch has a `KotlinScriptEntity`. Call it after [awaitConfigurationReloads].
 */
internal fun KotlinScratchFile.assertScriptEntity() {
    assertNotNull(
        KotlinScriptEntityProvider.provide(project, virtualFile),
        "the scratch never got a KotlinScriptEntity, so highlighting would not reflect its configuration",
    )
}

internal const val SCRIPT_ENTITY_TIMEOUT_SECONDS: Int = 30

private const val HIGHLIGHTER_ATTRIBUTES_KEY = "HIGHLIGHTER_ATTRIBUTES_KEY"

private val SCRATCH_HIGHLIGHTING_TEST_DATA: File =
    KotlinRoot.DIR.resolve("base/scripting/scripting.scratch/testData/highlighting")
