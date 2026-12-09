// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.debugger.evaluate

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.completion.test.COMPLETION_TEST_DATA_BASE
import org.jetbrains.kotlin.idea.completion.test.KotlinJdkAndLibraryProjectDescriptorOnJdk18
import org.jetbrains.kotlin.idea.completion.test.testCompletion
import org.jetbrains.kotlin.idea.completion.test.withCompletionExcludedPackages
import org.jetbrains.kotlin.idea.debugger.core.CodeFragmentContextTuner
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.platform.jvm.JvmPlatforms
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtPsiFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class CodeFragmentCompletionInLibraryTest {
    companion object {
        private val LIBRARY_SRC = COMPLETION_TEST_DATA_BASE.resolve("codeFragmentInLibrarySource/customLibrary/")

        private val projectFixture = kotlinProjectFixture(KotlinJdkAndLibraryProjectDescriptorOnJdk18)
    }

    private val myFixture: LightJavaCodeInsightTestFixture
            by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinJdkAndLibraryProjectDescriptorOnJdk18)

    private val mockLibraryFacility = MockLibraryFacility(source = LIBRARY_SRC)

    @BeforeEach
    fun setUpMockLibrary(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        withContext(Dispatchers.EDT) {
            mockLibraryFacility.setUp(myFixture.module)
        }
    }

    @AfterEach
    fun tearDownMockLibrary(): Unit = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            mockLibraryFacility.tearDown(myFixture.module)
        }
    }

    @Test
    fun testCompletionInCustomLibrary() {
        testCompletionInLibraryCodeFragment("<caret>", "EXIST: parameter")
    }

    @Test
    fun testSecondCompletionInCustomLibrary() {
        testCompletionInLibraryCodeFragment("Ch<caret>", "EXIST: CharRange", "EXIST: Char", "INVOCATION_COUNT: 2")
    }

    @Test
    fun testExtensionCompletionInCustomLibrary() {
        testCompletionInLibraryCodeFragment("3.extOn<caret>", "EXIST: extOnInt")
    }

    @Test
    fun testJavaTypesCompletion() {
        testCompletionInLibraryCodeFragment("Hash<caret>", "EXIST: HashMap", "EXIST: HashSet")
    }

    private fun testCompletionInLibraryCodeFragment(fragmentText: String, vararg completionDirectives: String): Unit =
        timeoutRunBlocking(timeout = 1.minutes) {
            withCompletionExcludedPackages {
                setupFixtureByCodeFragment(fragmentText)
                val directives = completionDirectives.joinToString(separator = "\n") { "//$it" }
                // The lookup is a popup that lives on the EDT, so the completion and the check of its items run in one EDT block.
                withContext(Dispatchers.EDT) {
                    testCompletion(directives,
                                   JvmPlatforms.unspecifiedJvmPlatform, { completionType, count -> myFixture.complete(completionType, count) })
                }
            }
        }

    private suspend fun setupFixtureByCodeFragment(fragmentText: String) {
        val project = myFixture.project
        val codeFragment = readAction {
            val sourceFile = findLibrarySourceDir().findChild("customLibrary.kt")!!
            val ktFile = PsiManager.getInstance(project).findFile(sourceFile) as KtFile
            val fooFunctionFromLibrary = ktFile.declarations.first() as KtFunction

            val contextTuner = CodeFragmentContextTuner.getInstance()
            val contextElement = contextTuner.tuneContextElement(fooFunctionFromLibrary.bodyBlockExpression)

            val psiFactory = KtPsiFactory(project)
            val codeFragment = psiFactory.createExpressionCodeFragment(fragmentText, contextElement)
            codeFragment.forceResolveScope(GlobalSearchScope.allScope(project))
            codeFragment
        }

        myFixture.configureFromExistingVirtualFile(codeFragment.virtualFile)
    }

    private fun findLibrarySourceDir(): VirtualFile {
        return StandardFileSystems.local().findFileByPath(LIBRARY_SRC.absolutePath)!!
    }
}
