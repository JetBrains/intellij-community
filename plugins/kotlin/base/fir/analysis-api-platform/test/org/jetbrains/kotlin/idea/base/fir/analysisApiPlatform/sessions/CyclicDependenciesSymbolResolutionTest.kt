// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.fir.analysisApiPlatform.sessions

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.rootManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.resolveSuccessfulCall
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.analysis.api.types.builtinTypes
import org.jetbrains.kotlin.idea.base.analysis.api.utils.analyzeInModalWindow
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture.FileWithText
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.addModuleDependency
import org.jetbrains.kotlin.idea.test.findSourceKtFile
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.kotlinMultiModuleTestProjectFixture
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * [CyclicDependenciesSymbolResolutionTest] ensures that sessions with cyclic dependencies can not only be created (which
 * [AbstractLocalSessionInvalidationTest] already ensures), but also that these sessions' dependency symbol providers don't run into any
 * stack overflow errors.
 *
 * A corresponding (or replacement) test on the Analysis API side does not exist yet, because the Analysis API test infrastructure does not
 * support cyclic module dependencies, which makes this strictly an issue of JPS project structures.
 */
@TestApplication
class CyclicDependenciesSymbolResolutionTest {
    companion object {
        private val projectFixture = kotlinMultiModuleTestProjectFixture()
    }

    private val fixture by kotlinMultiModuleTestFixture(projectFixture, "")

    @Test
    fun `test that function symbols from cyclic dependencies can be resolved`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val moduleA = fixture.createModuleInTmpDir("a") {
            listOf(
                FileWithText("a.kt", "fun foo(): Int = bar()")
            )
        }
        val moduleB = fixture.createModuleInTmpDir("b") {
            listOf(
                FileWithText("b.kt", "fun bar(): Int = foo()")
            )
        }

        withContext(Dispatchers.EDT) {
            moduleA.addKotlinStdlib()
            moduleB.addKotlinStdlib()
        }

        moduleA.addModuleDependency(moduleB)
        moduleB.addModuleDependency(moduleA)

        val fileA = moduleA.findSourceKtFile("a.kt")
        // `analyzeInModalWindow` asserts the EDT.
        withContext(Dispatchers.EDT) {
            analyzeInModalWindow(fileA, "test") {
                fileA.getFirstFunctionDeclaration().getBodyCallExpression().assertCalleeNameAndType(fileA, "bar", builtinTypes.int)
            }
        }

        val fileB = moduleB.findSourceKtFile("b.kt")
        withContext(Dispatchers.EDT) {
            analyzeInModalWindow(fileB, "test") {
                fileB.getFirstFunctionDeclaration().getBodyCallExpression().assertCalleeNameAndType(fileB, "foo", builtinTypes.int)
            }
        }
    }

    /** Adds the Kotlin standard library of the light descriptor to this module, as `addKotlinStdlib` of `AbstractMultiModuleTest` does. */
    private fun Module.addKotlinStdlib() = runWriteAction {
        val modifiableModel = rootManager.modifiableModel
        KotlinWithJdkAndRuntimeLightProjectDescriptor.JDK_AND_RUNTIME_LIGHT_PROJECT_DESCRIPTOR.configureModule(this, modifiableModel)
        modifiableModel.commit()
    }

    private fun KtFile.getFirstFunctionDeclaration(): KtNamedFunction = declarations.firstNotNullOf { it as? KtNamedFunction }

    private fun KtNamedFunction.getBodyCallExpression(): KtCallExpression = bodyExpression!! as KtCallExpression

    @OptIn(KaExperimentalApi::class)
    context(_: KaSession)
    private fun KtCallExpression.assertCalleeNameAndType(file: KtFile, expectedName: String, expectedType: KaType) {
        val ktFunction = file.declarations.first() as KtNamedFunction
        val ktCall = ktFunction.bodyExpression!! as KtCallExpression

        val ktCallee = ktCall.calleeExpression as KtSimpleNameExpression
        assertEquals(expectedName, ktCallee.getReferencedName())

        val callableSymbol = ktCall.resolveSuccessfulCall()!!.symbol
        assertEquals(expectedType, callableSymbol.returnType)
    }
}
