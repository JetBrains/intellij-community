// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.psi.PsiExpression
import com.intellij.psi.PsiLocalVariable
import com.intellij.refactoring.introduceParameter.IntroduceParameterProcessor
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceLambdaParameterHandler
import org.jetbrains.kotlin.idea.k2.refactoring.introduceParameter.KotlinFirIntroduceParameterHandler
import org.jetbrains.kotlin.idea.refactoring.introduce.ExtractionRefactoring
import org.jetbrains.kotlin.idea.refactoring.introduce.doExtractionTestIfNotDisabledByFileDirective
import org.jetbrains.kotlin.idea.refactoring.introduce.doIntroduceJavaParameterTest
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.IntroduceParameterDescriptor
import org.jetbrains.kotlin.idea.refactoring.introduce.introduceParameter.KotlinIntroduceParameterHelper
import org.jetbrains.kotlin.idea.refactoring.selectElement
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.util.findElementByCommentPrefix
import org.jetbrains.kotlin.idea.util.ElementKind
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach

abstract class AbstractK2IntroduceParameterTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [test] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it with [doIntroduceParameterTest], [doIntroduceFunctionalParameterTest]
     * or [doIntroduceJavaParameterTest].
     */
    protected fun runTest(testDataFilePath: String, test: (String) -> Unit) {
        KotlinTestUtils.runTest({ test(it) }, javaClass, testDataFilePath)
    }

    protected fun doIntroduceParameterTest(path: String) {
        doIntroduceKotlinParameterTest(fixture, path, DESCRIPTOR.sdk, asLambda = false)
    }

    protected fun doIntroduceFunctionalParameterTest(path: String) {
        doIntroduceKotlinParameterTest(fixture, path, DESCRIPTOR.sdk, asLambda = true)
    }

    protected fun doIntroduceJavaParameterTest(path: String) {
        doIntroduceJavaParameterTest(fixture, path, DESCRIPTOR.sdk, ::introduceJavaParameter)
    }

    /** Runs the refactoring that [processor] is built for. A twin test runs it on another engine, which needs [expression] and [localVariable]. */
    protected open fun introduceJavaParameter(processor: IntroduceParameterProcessor, expression: PsiExpression?, localVariable: PsiLocalVariable?) {
        processor.run()
    }

    @AfterEach
    fun invalidateProjectCaches() {
        fixture.project.invalidateCaches()
    }

    companion object {
        private val DESCRIPTOR = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(DESCRIPTOR)
    }
}

/**
 * Introduces a parameter for the selection in the main file [path], and compares the result with the expected files.
 * When [asLambda] is `true`, the parameter is a lambda. The `// TARGET:` directive marks the target declaration.
 * The `// SINGLE_REPLACE`, `// WITH_DEFAULT_VALUE:` and `// NAME:` directives configure the parameter.
 */
@OptIn(KaAllowAnalysisOnEdt::class)
private fun doIntroduceKotlinParameterTest(fixture: JavaCodeInsightTestFixture, path: String, sdk: Sdk?, asLambda: Boolean) {
    doExtractionTestIfNotDisabledByFileDirective(fixture, path, sdk) { file ->
        file as KtFile
        val fileText = runReadAction { file.text }

        open class TestIntroduceParameterHelperImpl : KotlinIntroduceParameterHelper<KtNamedDeclaration> {
            override fun configure(descriptor: IntroduceParameterDescriptor<KtNamedDeclaration>): IntroduceParameterDescriptor<KtNamedDeclaration> = with(descriptor) {
                val singleReplace = InTextDirectivesUtils.isDirectiveDefined(fileText, "// SINGLE_REPLACE")
                val withDefaultValue = InTextDirectivesUtils.getPrefixedBoolean(fileText, "// WITH_DEFAULT_VALUE:") ?: true
                val name = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// NAME:") ?: newParameterName

                copy(
                    newParameterName = name,
                    occurrencesToReplace = if (singleReplace) listOf(originalOccurrence) else occurrencesToReplace,
                    withDefaultValue = withDefaultValue
                )
            }
        }

        val helper = TestIntroduceParameterHelperImpl()
        val handler = if (asLambda) KotlinFirIntroduceLambdaParameterHandler(helper) else KotlinFirIntroduceParameterHandler(helper)
        val target = runReadAction { file.findElementByCommentPrefix("// TARGET:") as? KtNamedDeclaration }

        ExtractionRefactoring {
            with(handler) {
                if (target != null) {
                    selectElement(fixture.editor, file, false, listOf(ElementKind.EXPRESSION)) { element ->
                        allowAnalysisOnEdt {
                            invoke(fixture.project, fixture.editor, element as KtExpression, target)
                        }
                    }
                } else {
                    invoke(fixture.project, fixture.editor, file, null)
                }
            }
        }
    }
}
