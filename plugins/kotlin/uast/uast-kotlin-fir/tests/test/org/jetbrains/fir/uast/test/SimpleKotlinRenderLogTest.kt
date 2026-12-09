// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.fir.uast.test.env.kotlin.AbstractFirUastTest
import org.jetbrains.uast.UElement
import org.jetbrains.uast.UFile
import org.jetbrains.uast.test.kotlin.AbstractKotlinRenderLogTest
import org.jetbrains.uast.test.kotlin.TEST_KOTLIN_MODEL_PATH
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestApplication
class SimpleKotlinRenderLogTest : AbstractFirUastTest(), AbstractKotlinRenderLogTest {
    override fun checkLeak(node: UElement) {
    }

    override val testBasePath: Path = TEST_KOTLIN_MODEL_PATH

    override fun check(fileName: String, file: UFile) {
        super<AbstractKotlinRenderLogTest>.check(testName, file)
    }

    @Test
    fun testLocalDeclarations(): Unit = doCheck("LocalDeclarations.kt")

    @Test
    fun testSimple(): Unit = doCheck("Simple.kt")

    @Test
    fun testWhenIs(): Unit = doCheck("WhenIs.kt")

    @Test
    fun testWhenElse(): Unit = doCheck("WhenElse.kt")

    @Test
    fun testDefaultImpls(): Unit = doCheck("DefaultImpls.kt")

    @Test
    fun testBitwise(): Unit = doCheck("Bitwise.kt")

    @Test
    fun testElvis(): Unit = doCheck("Elvis.kt")

    @Test
    fun testPropertyAccessors(): Unit = doCheck("PropertyAccessors.kt")

    @Test
    fun testPropertyInitializer(): Unit = doCheck("PropertyInitializer.kt")

    @Test
    fun testPropertyInitializerWithoutSetter(): Unit = doCheck("PropertyInitializerWithoutSetter.kt")

    @Test
    fun testAnnotationParameters(): Unit = doCheck("AnnotationParameters.kt")

    @Test
    fun testEnumValueMembers(): Unit = doCheck("EnumValueMembers.kt")

    @Test
    fun testEnumValuesConstructors(): Unit = doCheck("EnumValuesConstructors.kt")

    @Test
    fun testStringTemplate(): Unit = doCheck("StringTemplate.kt")

    @Test
    fun testStringTemplateComplex(): Unit = doCheck("StringTemplateComplex.kt")

    @Test
    fun testStringTemplateComplexForUInjectionHost(): Unit = doCheck("StringTemplateComplexForUInjectionHost.kt")

    @Test
    fun testQualifiedConstructorCall(): Unit = doCheck("QualifiedConstructorCall.kt")

    @Test
    fun testLocalVariableWithAnnotation(): Unit = doCheck("LocalVariableWithAnnotation.kt")

    @Test
    fun testPropertyWithAnnotation(): Unit = doCheck("PropertyWithAnnotation.kt")

    @Test
    fun testIfStatement(): Unit = doCheck("IfStatement.kt")

    @Test
    fun testInnerClasses(): Unit = doCheck("InnerClasses.kt")

    // KTIJ-38566
    fun _testSimpleScript() = doCheck("SimpleScript.kt") { testName, file -> check(testName, file, false) }

    @Test
    fun testDestructuringDeclaration(): Unit = doCheck("DestructuringDeclaration.kt")

    @Test
    fun testDefaultParameterValues(): Unit = doCheck("DefaultParameterValues.kt")

    @Test
    fun testParameterPropertyWithAnnotation(): Unit = doCheck("ParameterPropertyWithAnnotation.kt")

    @Test
    fun testParametersWithDefaultValues(): Unit = doCheck("ParametersWithDefaultValues.kt")

    @Test
    fun testUnexpectedContainerException(): Unit = doCheck("UnexpectedContainerException.kt")

    @Test
    fun testWhenStringLiteral(): Unit = doCheck("WhenStringLiteral.kt")

    // KTIJ-38566
    fun _testWhenAndDestructing() = doCheck("WhenAndDestructing.kt") { testName, file -> check(testName, file, false) }

    @Test
    fun testSuperCalls(): Unit = doCheck("SuperCalls.kt")

    @Test
    fun testConstructors(): Unit = doCheck("Constructors.kt")

    @Test
    fun testReceiverFun(): Unit = doCheck("ReceiverFun.kt")

    @Test
    fun testAnonymous(): Unit = doCheck("Anonymous.kt")

    @Test
    fun testAnnotationComplex(): Unit = doCheck("AnnotationComplex.kt")

    // KTIJ-38566
    fun _testParametersDisorder() = doCheck("ParametersDisorder.kt") { testName, file ->
        // disabled due to inconsistent parents for 2-receivers call (KT-22344)
        check(testName, file, false)
    }

    @Test
    fun testLambdas(): Unit = doCheck("Lambdas.kt")

    @Test
    fun testTypeReferences(): Unit = doCheck("TypeReferences.kt")

    @Test
    fun testDelegate(): Unit = doCheck("Delegate.kt")

    @Test
    fun testConstructorDelegate(): Unit = doCheck("ConstructorDelegate.kt")

    @Test
    fun testLambdaReturn(): Unit = doCheck("LambdaReturn.kt")

    @Test
    fun testReified(): Unit = doCheck("Reified.kt")

    @Test
    fun testReifiedReturnType(): Unit = doCheck("ReifiedReturnType.kt")

    // KTIJ-38566
    fun _testReifiedParameters() = doCheck("ReifiedParameters.kt")

    @Test
    fun testSuspend(): Unit = doCheck("Suspend.kt")

    @Test
    fun testDeprecatedHidden(): Unit = doCheck("DeprecatedHidden.kt")

    @Test
    fun testTryCatch(): Unit = doCheck("TryCatch.kt")

    @Test
    fun testAnnotatedExpressions(): Unit = doCheck("AnnotatedExpressions.kt")

    @Test
    fun testNonTrivialIdentifiers(): Unit = doCheck("NonTrivialIdentifiers.kt")

    @Test
    fun testTypeAliasExpansionWithOtherAliasInArgument(): Unit = doCheck("TypeAliasExpansionWithOtherAliasInArgument.kt")

    @Test
    fun testComments(): Unit = doCheck("Comments.kt")

    @Test
    fun testBrokenDataClass(): Unit = doCheck("BrokenDataClass.kt")
}