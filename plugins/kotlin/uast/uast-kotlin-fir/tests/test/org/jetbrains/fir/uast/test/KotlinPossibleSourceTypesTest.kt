// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.platform.uast.testFramework.common.PossibleSourceTypesTestBase
import com.intellij.platform.uast.testFramework.common.allUElementSubtypes
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.fir.uast.test.env.kotlin.AbstractFirUastTest
import org.jetbrains.uast.UCallableReferenceExpression
import org.jetbrains.uast.UClass
import org.jetbrains.uast.UField
import org.jetbrains.uast.UFile
import org.jetbrains.uast.UMethod
import org.jetbrains.uast.UQualifiedReferenceExpression
import org.jetbrains.uast.USimpleNameReferenceExpression
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class KotlinPossibleSourceTypesTest : AbstractFirUastTest(), PossibleSourceTypesTestBase {

    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    override fun check(filePath: String, file: UFile) {
        val psiFile = file.sourcePsi
        for (uastType in allUElementSubtypes) {
            checkConsistencyWithRequiredTypes(psiFile, uastType)
        }
        checkConsistencyWithRequiredTypes(psiFile, UClass::class.java, UMethod::class.java, UField::class.java)
        checkConsistencyWithRequiredTypes(
            psiFile,
            USimpleNameReferenceExpression::class.java,
            UQualifiedReferenceExpression::class.java,
            UCallableReferenceExpression::class.java
        )
    }

    @Test
    fun testAnnotationComplex(): Unit = doCheck("AnnotationComplex.kt")

    @Test
    fun testAnnotationParameters(): Unit = doCheck("AnnotationParameters.kt")

    // KTIJ-38551
    fun _testAnonymous() = doCheck("Anonymous.kt")

    // KTIJ-38551
    fun _testBitwise() = doCheck("Bitwise.kt")

    @Test
    fun testClassAnnotation(): Unit = doCheck("ClassAnnotation.kt")

    // KTIJ-38551
    fun _testConstructors() = doCheck("Constructors.kt")

    @Test
    fun testConstructorDelegate(): Unit = doCheck("ConstructorDelegate.kt")

    @Test
    fun testDefaultImpls(): Unit = doCheck("DefaultImpls.kt")

    @Test
    fun testDefaultParameterValues(): Unit = doCheck("DefaultParameterValues.kt")

    @Test
    fun testDelegate(): Unit = doCheck("Delegate.kt")

    @Test
    fun testDeprecatedHidden(): Unit = doCheck("DeprecatedHidden.kt")

    // KTIJ-38551
    fun _testDestructuringDeclaration() = doCheck("DestructuringDeclaration.kt")

    @Test
    fun testElvis(): Unit = doCheck("Elvis.kt")

    @Test
    fun testEnumValueMembers(): Unit = doCheck("EnumValueMembers.kt")

    @Test
    fun testEnumValuesConstructors(): Unit = doCheck("EnumValuesConstructors.kt")

    // KTIJ-38551
    fun _testIfStatement() = doCheck("IfStatement.kt")

    @Test
    fun testInnerClasses(): Unit = doCheck("InnerClasses.kt")

    // KTIJ-38551
    fun _testLambdaReturn() = doCheck("LambdaReturn.kt")

    // KTIJ-38551
    fun _testLambdas() = doCheck("Lambdas.kt")

    // KTIJ-38551
    fun _testLocalDeclarations() = doCheck("LocalDeclarations.kt")

    // KTIJ-38551
    fun _testLocalVariableWithAnnotation() = doCheck("LocalVariableWithAnnotation.kt")

    @Test
    fun testParameterPropertyWithAnnotation(): Unit = doCheck("ParameterPropertyWithAnnotation.kt")

    @Test
    fun testParametersWithDefaultValues(): Unit = doCheck("ParametersWithDefaultValues.kt")

    @Test
    fun testParametersDisorder(): Unit = doCheck("ParametersDisorder.kt")

    @Test
    fun testPropertyAccessors(): Unit = doCheck("PropertyAccessors.kt")

    @Test
    fun testPropertyInitializer(): Unit = doCheck("PropertyInitializer.kt")

    @Test
    fun testPropertyInitializerWithoutSetter(): Unit = doCheck("PropertyInitializerWithoutSetter.kt")

    @Test
    fun testPropertyWithAnnotation(): Unit = doCheck("PropertyWithAnnotation.kt")

    @Test
    fun testReceiverFun(): Unit = doCheck("ReceiverFun.kt")

    @Test
    fun testReified(): Unit = doCheck("Reified.kt")

    @Test
    fun testReifiedParameters(): Unit = doCheck("ReifiedParameters.kt")

    @Test
    fun testReifiedReturnType(): Unit = doCheck("ReifiedReturnType.kt")

    @Test
    fun testQualifiedConstructorCall(): Unit = doCheck("QualifiedConstructorCall.kt")

    @Test
    fun testSimple(): Unit = doCheck("Simple.kt")

    @Test
    fun testStringTemplate(): Unit = doCheck("StringTemplate.kt")

    // KTIJ-38551
    fun _testStringTemplateComplex() = doCheck("StringTemplateComplex.kt")

    // KTIJ-38551
    fun _testStringTemplateComplexForUInjectionHost() = doCheck("StringTemplateComplexForUInjectionHost.kt")

    @Test
    fun testSuperCalls(): Unit = doCheck("SuperCalls.kt")

    @Test
    fun testSuspend(): Unit = doCheck("Suspend.kt")

    @Test
    fun testTryCatch(): Unit = doCheck("TryCatch.kt")

    // KTIJ-38551
    fun _testTypeReferences() = doCheck("TypeReferences.kt")

    @Test
    fun testUnexpectedContainer(): Unit = doCheck("UnexpectedContainerException.kt")

    // KTIJ-38551
    fun _testWhenAndDestructing() = doCheck("WhenAndDestructing.kt")

    // KTIJ-38551
    fun _testWhenIs() = doCheck("WhenIs.kt")

    @Test
    fun testWhenStringLiteral(): Unit = doCheck("WhenStringLiteral.kt")
}