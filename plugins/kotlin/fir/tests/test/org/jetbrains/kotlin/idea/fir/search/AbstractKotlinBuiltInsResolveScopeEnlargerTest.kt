// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.search

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.parentOfType
import com.intellij.testFramework.common.timeoutRunBlocking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.configureMultiPlatformModuleStructure
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.jetbrains.kotlin.psi.KtElement
import kotlin.time.Duration.Companion.minutes

/**
 * Checks that the resolve scope of the reference at the caret contains the file of the resolved built-in declaration.
 */
abstract class AbstractKotlinBuiltInsResolveScopeEnlargerTest {
    private val myFixture by kotlinLightMultiplatformCodeInsightFixture()

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ timeoutRunBlocking(timeout = 1.minutes) { doTest(it) } }, javaClass, testDataFilePath)
    }

    private suspend fun doTest(testPath: String) {
        withContext(Dispatchers.EDT) {
            val virtualFile = myFixture.configureMultiPlatformModuleStructure(testPath).mainFile
            require(virtualFile != null)
            myFixture.configureFromExistingVirtualFile(virtualFile)
        }
        readAction {
            val element = myFixture.file.findElementAt(myFixture.editor.caretModel.offset)?.parentOfType<KtElement>()!!
            val resolved = element.mainReference?.resolve() as PsiNamedElement
            assert(element.resolveScope.contains(resolved.containingFile.virtualFile))
        }
    }
}
