// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.test.common.kotlin.LightClassBehaviorTestBase
import org.junit.jupiter.api.Test

@TestApplication
class FirLightClassBehaviorTest : LightClassBehaviorTestBase {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testIdentifierOffsets() {
        checkIdentifierOffsets(myFixture)
    }

    @Test
    fun testPropertyAccessorOffsets() {
        checkPropertyAccessorOffsets(myFixture)
    }

    @Test
    fun testFunctionModifierListOffset() {
        checkFunctionModifierListOffsets(myFixture)
    }

    @Test
    fun testPropertyAccessorModifierListOffsets() {
        checkPropertyAccessorModifierListOffsets(myFixture)
    }

    @Test
    fun testLocalClassCaching() {
        checkLocalClassCaching(myFixture)
    }

    @Test
    fun testAnnotationsOnClassCaching() {
        annotationsOnClassCaching(myFixture)
    }

    @Test
    fun testThrowsList() {
        checkThrowsList(myFixture)
    }

    @Test
    fun testFinalModifierOnEnumMembers() {
        checkFinalModifierOnEnumMembers(myFixture)
    }

    @Test
    fun testComparatorInheritor() {
        checkComparatorInheritor(myFixture)
    }


    @Test
    fun testBoxedReturnTypeWhenOverridingNonPrimitive() {
        checkBoxedReturnTypeWhenOverridingNonPrimitive(myFixture)
    }

    @Test
    fun testAnnotationOnPsiType() {
        checkAnnotationOnPsiType(myFixture)
    }

    @Test
    fun testAnnotationOnPsiTypeArgument() {
        checkAnnotationOnPsiTypeArgument(myFixture)
    }

    @Test
    fun testUpperBoundWildcardForCtor() {
        checkUpperBoundWildcardForCtor(myFixture)
    }

    @Test
    fun testUpperBoundWildcardForEnum() {
        checkUpperBoundWildcardForEnum(myFixture)
    }

    @Test
    fun testUpperBoundWildcardForVar() {
        checkUpperBoundWildcardForVar(myFixture)
    }

    @Test
    fun testUpperBoundForRecursiveTypeParameter() {
        checkUpperBoundForRecursiveTypeParameter(myFixture)
    }

    @Test
    fun testDefaultValueOfAnnotation_Kotlin() {
        checkDefaultValueOfAnnotation_Kotlin(myFixture)
    }

    @Test
    fun testDefaultValueOfAnnotation_Java() {
        checkDefaultValueOfAnnotation_Java(myFixture)
    }

    @Test
    fun testAnnotationParameterReference() {
        checkAnnotationParameterReference(myFixture)
    }

    @Test
    fun testContainingFile() {
        checkContainingFile(myFixture)
    }

    @Test
    fun testContainingFileInFacadeFiles() {
        checkContainingFileInFacadeFiles(myFixture)
    }
}