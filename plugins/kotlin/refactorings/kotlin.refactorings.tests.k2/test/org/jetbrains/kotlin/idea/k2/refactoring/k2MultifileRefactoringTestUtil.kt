// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring

import com.google.gson.JsonObject
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.isFile
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.idea.refactoring.doMultifileRefactoringTest
import org.jetbrains.kotlin.idea.test.KotlinTestUtils

/**
 * Runs [doMultifileRefactoringTest] with the K2 expected files.
 * An expected file `<name>.k2.kt` replaces the expected file `<name>.kt`.
 */
internal fun doK2MultifileRefactoringTest(
    fixture: JavaCodeInsightTestFixture,
    path: String,
    isEnabled: (JsonObject) -> Boolean,
    runRefactoring: (path: String, config: JsonObject, rootDir: VirtualFile) -> Unit,
) {
    doMultifileRefactoringTest(fixture, path, isEnabled, ::isK2ExpectedFile, ::k2ProjectFileName, runRefactoring)
}

private fun isK2ExpectedFile(file: VirtualFile): Boolean {
    if (file.isFile && file.extension == "kt") {
        if (file.name.endsWith(".k2.kt")) return true
        val k2CounterPart = file.parent.findChild("${file.nameWithoutExtension}.k2.kt")
        if (k2CounterPart?.isFile == true) return false
    }
    return !KotlinTestUtils.isMultiExtensionName(file.name)
}

private fun k2ProjectFileName(file: VirtualFile): String = file.name.replace(".k2.kt", ".kt")
