// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.copy

import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleFixture
import java.io.File

/**
 * Runs the copy test of the JSON configuration file [path] in several modules with [runCopyRefactoring].
 * [copyElements] copies the elements. It moves to the EDT itself.
 */
fun doMultiModuleCopyTest(
    fixture: KotlinMultiModuleFixture,
    path: String,
    copyElements: (Array<PsiElement>, PsiDirectory?) -> Unit,
) {
    val config = loadTestConfiguration(File(path))

    fixture.doTest(File(path).parent) { rootDir, _ ->
        runCopyRefactoring(path, config, rootDir, fixture.project, copyElements)
    }
}
