// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.refactoring.copy

import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.refactoring.copy.CopyHandler
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.refactoring.loadTestConfiguration
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinMultiFileTestCase
import java.io.File

abstract class AbstractMultiModuleCopyTest : KotlinMultiFileTestCase() {

    override fun getTestRoot(): String = "/copyMultiModule/"

    override fun getTestDataDirectory() = KotlinRoot.DIR.resolve("refactorings/kotlin.refactorings.tests.k2/testData")

    fun doTest(path: String) {
        val config = loadTestConfiguration(File(path))

        isMultiModule = true

        doTestCommittingDocuments { rootDir, _ ->
            AbstractCopyTest.runCopyRefactoring(path, config, rootDir, project, ::copyElements)
        }
    }

    protected open fun copyElements(elements: Array<PsiElement>, targetDirectory: PsiDirectory?) {
        CopyHandler.doCopy(elements, targetDirectory)
    }
}