// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.safeDelete

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.refactoring.safeDelete.SafeDeleteHandler
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.RefactoringAction
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.refactoring.runRefactoringTest
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.psi.psiUtil.getNonStrictParentOfType
import java.io.File

/**
 * The safe delete of the element at the caret, of the class that the `elementClass` value of the configuration names.
 * The safe delete runs on the EDT.
 */
class SafeDeleteAction(
    /** Replaces the interactive safe delete when set: the headless suite runs the same data through the headless safe delete. */
    private val headlessRunner: ((PsiElement, JsonObject) -> Unit)? = null,
) : RefactoringAction {
    override fun runRefactoring(rootDir: VirtualFile, mainFile: PsiFile, elementsAtCaret: List<PsiElement>, config: JsonObject) {
        @Suppress("UNCHECKED_CAST")
        val elementClass = Class.forName(config.getString("elementClass")) as Class<PsiElement>
        val element = runReadAction { elementsAtCaret.single().getNonStrictParentOfType(elementClass)!! }
        runInEdtAndWait {
            headlessRunner?.let { return@runInEdtAndWait it(element, config) }
            val project = mainFile.project
            with(KotlinSafeDeleteSettings) {
                project.ALLOW_LIFTING_ACTUAL_PARAMETER_TO_EXPECTED = config.get("liftParameterToExpected")?.asBoolean ?: true
            }
            SafeDeleteHandler.invoke(project, arrayOf(element), null, true, null)
        }
    }
}

/**
 * The file filter of the safe delete tests in several modules: the expected files `<name>.k2.kt` are left out.
 */
fun isSafeDeleteExpectedFile(file: VirtualFile): Boolean {
    if (!file.isDirectory && file.extension == "kt") {
        if (file.name.endsWith(".k2.kt")) return false
    }
    return !KotlinTestUtils.isMultiExtensionName(file.name)
}

/**
 * Runs the safe delete test of the JSON configuration file [path] in several modules with [action].
 * When the `enabledInK2` value of the configuration is `false`, the test must fail, and it fails when the safe delete passes.
 * [alternativeConflictsFile] is the name of the conflicts file that replaces `conflicts.txt` when it exists.
 */
fun doMultiModuleSafeDeleteTest(
    fixture: KotlinMultiModuleFixture,
    path: String,
    fileFilter: (VirtualFile) -> Boolean,
    alternativeConflictsFile: String?,
    action: SafeDeleteAction,
) {
    val config = loadTestConfiguration(File(path))

    val isEnabled = config.get("enabledInK2")?.asBoolean != false

    val results = runCatching {
        fixture.doTest(File(path).parent, fileFilter = fileFilter) { rootDir, _ ->
            runRefactoringTest(path, config, rootDir, fixture.project, action, alternativeConflictsFile)
        }
    }

    results.fold(
        onSuccess = { require(isEnabled) { "This test passes and should be enabled!" } },
        onFailure = { exception -> if (isEnabled) throw exception }
    )
}
