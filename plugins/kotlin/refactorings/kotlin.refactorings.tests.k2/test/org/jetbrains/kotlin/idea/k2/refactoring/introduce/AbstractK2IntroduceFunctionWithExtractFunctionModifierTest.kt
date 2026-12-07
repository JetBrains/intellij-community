// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.refactoring.introduce

import com.intellij.psi.util.parentOfType
import org.jetbrains.kotlin.analysis.api.KaExperimentalApi
import org.jetbrains.kotlin.analysis.api.resolution.function
import org.jetbrains.kotlin.analysis.api.resolution.single
import org.jetbrains.kotlin.analysis.api.resolution.tryResolveCall
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractFunctionDescriptorModifier
import org.jetbrains.kotlin.idea.k2.refactoring.extractFunction.ExtractableCodeDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.util.findAnnotation
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtAnnotated
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtLambdaArgument
import org.jetbrains.kotlin.test.util.invalidateCaches
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach

private val MY_COMPOSABLE_CLASS_ID = ClassId(FqName("com.example"), FqName("MyComposable"), false)

/**
 * Extracts functions as [AbstractK2IntroduceFunctionTest] does, with [MyComposeExtractFunctionDescriptorModifier] registered.
 * The modifier adds `@MyComposable` to a function that it extracts from a composable context.
 */
abstract class AbstractK2IntroduceFunctionWithExtractFunctionModifierTest {
    private val fixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)

    /**
     * Runs [doK2ExtractFunctionTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doK2ExtractFunctionTest(fixture, it, DESCRIPTOR.sdk) }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun registerDescriptorModifier() {
        ExtractFunctionDescriptorModifier.EP_NAME.point.registerExtension(
            MyComposeExtractFunctionDescriptorModifier(), fixture.testRootDisposable
        )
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

private class MyComposeExtractFunctionDescriptorModifier : ExtractFunctionDescriptorModifier {
    @OptIn(KaExperimentalApi::class)
    private fun KtLambdaArgument.isComposable(): Boolean {
        val callExpression = parent as KtCallExpression
        val lambdaExpression = getLambdaExpression() ?: return false
        analyze(callExpression) {
            val call = callExpression.tryResolveCall()?.single?.function ?: return false
            val parameterTypeForLambda = call.valueArgumentMapping[lambdaExpression]?.returnType ?: return false
            return parameterTypeForLambda.annotations.classIds.any { it == MY_COMPOSABLE_CLASS_ID }
        }
    }

    override fun modifyDescriptor(descriptor: ExtractableCodeDescriptor): ExtractableCodeDescriptor {
        val sourceFunction = descriptor.extractionData.targetSibling
        if (sourceFunction is KtAnnotated) {
            sourceFunction.findAnnotation(MY_COMPOSABLE_CLASS_ID)?.let {
                return descriptor.copy(
                    renderedAnnotations = descriptor.renderedAnnotations + "@${MY_COMPOSABLE_CLASS_ID.asFqNameString()}\n"
                )
            }
        }
        val outsideLambda = descriptor.extractionData.commonParent.parentOfType<KtLambdaArgument>(true) ?: return descriptor
        return if (outsideLambda.isComposable()) {
            descriptor.copy(renderedAnnotations = descriptor.renderedAnnotations + "@${MY_COMPOSABLE_CLASS_ID.asFqNameString()}\n")
        } else {
            descriptor
        }
    }
}