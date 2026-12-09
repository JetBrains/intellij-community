// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.uast.test.common.kotlin.UastApiFixtureTestBase
import org.junit.jupiter.api.Test

@TestApplication
class FirUastApiFixtureTest : UastApiFixtureTestBase {
    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = descriptor)

    @Test
    fun testAssigningArrayElementType() {
        checkAssigningArrayElementType(myFixture)
    }

    @Test
    fun testArgumentForParameter_smartcast() {
        checkArgumentForParameter_smartcast(myFixture)
    }

    @Test
    fun testCallableReferenceWithGeneric() {
        checkCallableReferenceWithGeneric(myFixture)
    }

    @Test
    fun testCallableReferenceWithGeneric_convertedToSAM() {
        checkCallableReferenceWithGeneric_convertedToSAM(myFixture, isK2 = true)
    }

    @Test
    fun testDivByZero() {
        checkDivByZero(myFixture)
    }

    @Test
    fun testDetailsOfDeprecatedHidden() {
        checkDetailsOfDeprecatedHidden(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHidden() {
        checkTypesOfDeprecatedHidden(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHiddenSuspend() {
        checkTypesOfDeprecatedHiddenSuspend(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHiddenProperty_noAccessor() {
        checkTypesOfDeprecatedHiddenProperty_noAccessor(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHiddenProperty_getter() {
        checkTypesOfDeprecatedHiddenProperty_getter(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHiddenProperty_setter() {
        checkTypesOfDeprecatedHiddenProperty_setter(myFixture)
    }

    @Test
    fun testTypesOfDeprecatedHiddenProperty_accessors() {
        checkTypesOfDeprecatedHiddenProperty_accessors(myFixture)
    }

    @Test
    fun testTypeOfUnresolvedErrorInThrowExpression() {
        checkTypeOfUnresolvedErrorInThrowExpression(myFixture)
    }

    @Test
    fun testReifiedTypeNullability() {
        checkReifiedTypeNullability(myFixture)
    }

    @Test
    fun testReifiedTypeNullability_generic() {
        checkReifiedTypeNullability_generic(myFixture)
    }

    @Test
    fun testInheritedGenericTypeNullability() {
        checkInheritedGenericTypeNullability(myFixture)
    }

    @Test
    fun testInheritedGenericTypeNullability_propertyAndAccessor() {
        checkInheritedGenericTypeNullability_propertyAndAccessor(myFixture)
    }

    @Test
    fun testGenericTypeNullability_reified() {
        checkGenericTypeNullability_reified(myFixture)
    }

    @Test
    fun testGenericParameterSubtype() {
        checkGenericParameterSubtype(myFixture)
    }

    @Test
    fun testImplicitReceiverType() {
        checkImplicitReceiverType(myFixture)
    }

    @Test
    fun testSubstitutedReceiverType() {
        checkSubstitutedReceiverType(myFixture)
    }

    @Test
    fun testJavaStaticMethodReceiverType() {
        checkJavaStaticMethodReceiverType(myFixture)
    }

    @Test
    fun testUnderscoreOperatorForTypeArguments() {
        checkUnderscoreOperatorForTypeArguments(myFixture)
    }

    @Test
    fun testCallKindOfSamConstructor() {
        checkCallKindOfSamConstructor(myFixture)
    }

    @Test
    fun testExpressionTypeOfForEach() {
        checkExpressionTypeOfForEach(myFixture)
    }

    @Test
    fun testExpressionTypeFromIncorrectObject() {
        checkExpressionTypeFromIncorrectObject(myFixture)
    }

    @Test
    fun testExpressionTypeForCallToInternalOperator() {
        checkExpressionTypeForCallToInternalOperator(myFixture)
    }

    @Test
    fun testExpressionTypeForConstructorDelegationCall() {
        checkExpressionTypeForConstructorDelegationCall(myFixture)
    }

    @Test
    fun testFlexibleFunctionalInterfaceType() {
        checkFlexibleFunctionalInterfaceType(myFixture)
    }

    @Test
    fun testInvokedLambdaBody() {
        checkInvokedLambdaBody(myFixture)
    }

    @Test
    fun testInvokedLambdaViaFunctionCall() {
        checkInvokedLambdaViaFunctionCall(myFixture)
    }

    @Test
    fun testImplicitReceiver() {
        checkImplicitReceiver(myFixture)
    }

    @Test
    fun testImplicitReceiver_extensionFunction() {
        checkImplicitReceiver_extensionFunction(myFixture)
    }

    @Test
    fun testImplicitReceiver_insideInterface() {
        checkImplicitReceiver_insideInterface(myFixture)
    }

    @Test
    fun testImplicitReceiver_interfaceHierarchy() {
        checkImplicitReceiver_interfaceHierarchy(myFixture)
    }

    @Test
    fun testImplicitReceiver_interfaceHierarchy_smartcast() {
        checkImplicitReceiver_interfaceHierarchy_smartcast(myFixture)
    }

    @Test
    fun testLambdaImplicitParameters() {
        checkLambdaImplicitParameters(myFixture)
    }

    @Test
    fun testLambdaBodyAsParentOfDestructuringDeclaration() {
        checkLambdaBodyAsParentOfDestructuringDeclaration(myFixture)
    }

    @Test
    fun testUnclosedLazyValueBody() {
        checkUnclosedLazyValueBody(myFixture)
    }

    @Test
    fun testIdentifierOfNullableExtensionReceiver() {
        checkIdentifierOfNullableExtensionReceiver(myFixture)
    }

    @Test
    fun testReceiverTypeOfExtensionFunction() {
        checkReceiverTypeOfExtensionFunction(myFixture)
    }

    @Test
    fun testReceiverTypeOfExtensionFunction_superType() {
        checkReceiverTypeOfExtensionFunction_superType(myFixture)
    }

    @Test
    fun testSourcePsiOfLazyPropertyAccessor() {
        checkSourcePsiOfLazyPropertyAccessor(myFixture)
    }

    @Test
    fun testTextRangeOfLocalVariable() {
        checkTextRangeOfLocalVariable(myFixture)
    }

    @Test
    fun testNameReferenceVisitInConstructorCall() {
        checkNameReferenceVisitInConstructorCall(myFixture)
    }

    @Test
    fun testNoArgConstructorSourcePsi() {
        checkNoArgConstructorSourcePsi(myFixture)
    }

    @Test
    fun testDataClassCopy() {
        checkDataClassCopy(myFixture)
    }

    @Test
    fun testNullLiteral() {
        checkNullLiteral(myFixture)
    }

    @Test
    fun testStringConcatInAnnotationValue() {
        checkStringConcatInAnnotationValue(myFixture)
    }

    @Test
    fun testLocalPropertyInitializerEvaluate_String() {
        checkLocalPropertyInitializerEvaluation_String(myFixture)
    }

    @Test
    fun testLocalPropertyInitializerEvaluate_Numeric() {
        checkLocalPropertyInitializerEvaluation_Numeric(myFixture)
    }

    @Test
    fun testEnumAsAnnotationAttributeValueEvaluation() {
        checkEnumAsAnnotationAttributeValueEvaluation(myFixture)
    }

    @Test
    fun testJavaConstantEvaluation() {
        checkJavaConstantEvaluation(myFixture)
    }

    @Test
    fun testAnnotationOnMemberWithValueClassInSignature() {
        checkAnnotationOnMemberWithValueClassInSignature(myFixture)
    }

    @Test
    fun testAnnotationOnPropertyWithValueClassInSignature() {
        checkAnnotationOnPropertyWithValueClassInSignature(myFixture)
    }

    @Test
    fun testAnnotationOnJvmSynthetic() {
        checkAnnotationOnJvmSynthetic(myFixture)
    }

    @Test
    fun testAnnotationOnReifiedInlineAndBackToUAnnotation() {
        checkAnnotationOnReifiedInlineAndBackToUAnnotation(myFixture)
    }

    @Test
    fun testTypealiasAnnotation() {
        checkTypealiasAnnotation(myFixture)
    }

    @Test
    fun testAttributeValueWithExtraParenthesis() {
        checkAttributeValueWithExtraParenthesis(myFixture)
    }

    @Test
    fun testMathPi() {
        checkMathPi(myFixture)
    }
}