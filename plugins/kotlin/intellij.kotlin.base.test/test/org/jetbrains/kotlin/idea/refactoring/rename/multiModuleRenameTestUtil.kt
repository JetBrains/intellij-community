// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.rename

import com.google.gson.JsonObject
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiManager
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.base.util.getString
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleFixture
import java.io.File

/**
 * Runs the rename test of the JSON configuration file [path] in several modules.
 * [runRename] renames the element with every automatic renamer. A test that renames with another engine gives its own function.
 * The rename runs on the EDT, because the rename of a marked element opens an editor for the marker and releases it after the rename.
 * When the `enabledInK2` value of the configuration is `false`, the test must fail, and it fails when the rename passes.
 */
fun doMultiModuleRenameTest(
    fixture: KotlinMultiModuleFixture,
    path: String,
    runRename: (Project, String, PsiElement?, JsonObject, Boolean, Boolean) -> Unit = ::runRenameProcessor,
) {
    val renameParamsObject = loadTestConfiguration(File(path))

    val file = renameParamsObject.getString("file")
    val newName = renameParamsObject.getString("newName")
    val isEnabled = renameParamsObject.get("enabledInK2")?.asBoolean != false

    val results = runCatching {
        fixture.doTest(File(path).parent) { rootDir, _ ->
            val project = fixture.project
            val mainFile = rootDir.findFileByRelativePath(file)!!
            val psiFile = runReadAction { PsiManager.getInstance(project).findFile(mainFile)!! }

            val renameType = renameParamsObject.getString("type")

            runInEdtAndWait {
                when (RenameType.valueOf(renameType)) {
                    RenameType.FILE -> runRename(project, newName, psiFile, renameParamsObject, true, true)
                    RenameType.MARKED_ELEMENT -> doRenameMarkedElement(renameParamsObject, psiFile, runRename)
                    else -> throw AssertionError("Unexpected rename type: $renameType")
                }
            }
        }
    }

    results.fold(
        onSuccess = { require(isEnabled) { "This test passes and should be enabled!" } },
        onFailure = { exception -> if (isEnabled) throw exception }
    )
}
