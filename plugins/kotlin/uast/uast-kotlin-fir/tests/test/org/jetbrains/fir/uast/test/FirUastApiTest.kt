// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.fir.uast.test.env.kotlin.AbstractFirUastTest
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.test.TestMetadata
import org.jetbrains.uast.UFile
import org.jetbrains.uast.test.common.kotlin.UastApiTestBase
import org.junit.jupiter.api.Test
import java.nio.file.Path

@TestRoot("uast")
abstract class FirUastApiTest : AbstractFirUastTest() {

    override val testBasePath: Path
        get() = testDataDirectory.toPath()
    override fun check(filePath: String, file: UFile) {
        // Bogus
    }

    private val whitelist : Set<String> = setOf(
    )

    override fun isExpectedToFail(filePath: String, fileContent: String): Boolean {
        return filePath in whitelist || super.isExpectedToFail(filePath, fileContent)
    }

    @TestApplication
    @TestMetadata("uast-kotlin-fir/tests/testData/declaration")
    @TestDataPath("\$PROJECT_ROOT")
    class Declaration : FirUastApiTest(), UastApiTestBase {
        @Test
        @TestMetadata("retention.kt")
        fun testRetention() {
            doCheck("retention.kt", ::checkCallbackForRetention)
        }

        @Test
        @TestMetadata("returns.kt")
        fun testReturnJumpTargets() {
            doCheck("returns.kt", ::checkReturnJumpTargets)
        }

        @Test
        @TestMetadata("breakAndContinue.kt")
        fun testBreakAndContinueJumpTargets() {
            doCheck("breakAndContinue.kt", ::checkBreakAndContinueJumpTargets)
        }
    }

    @TestApplication
    @TestMetadata("uast-kotlin/tests/testData")
    @TestDataPath("\$PROJECT_ROOT")
    class Legacy : FirUastApiTest(), UastApiTestBase {
        @Test
        @TestMetadata("AnnotationParameters.kt")
        fun testAnnotationParameters() {
            doCheck("AnnotationParameters.kt", ::checkCallbackForAnnotationParameters)
        }

        @Test
        @TestMetadata("StringTemplateInClass.kt")
        fun testStringTemplateInClass() {
            doCheck("StringTemplateInClass.kt", ::checkCallbackForStringTemplateInClass)
        }

        @Test
        @TestMetadata("StringTemplateWithVar.kt")
        fun testStringTemplateWithVar() {
            doCheck("StringTemplateWithVar.kt", ::checkCallbackForStringTemplateWithVar)
        }

        @Test
        @TestMetadata("NameContainingFile.kt")
        fun testNameContainingFile() {
            doCheck("NameContainingFile.kt", ::checkCallbackForNameContainingFile)
        }

        @Test
        @TestMetadata("DefaultImpls.kt")
        fun testDefaultImpls() {
            doCheck("DefaultImpls.kt", ::checkCallbackForDefaultImpls)
        }

        @Test
        @TestMetadata("ParameterPropertyWithAnnotation.kt")
        fun testParameterPropertyWithAnnotation() {
            doCheck("ParameterPropertyWithAnnotation.kt", ::checkCallbackForParameterPropertyWithAnnotation)
        }

        @Test
        @TestMetadata("TypeInAnnotation.kt")
        fun testTypeInAnnotation() {
            doCheck("TypeInAnnotation.kt", ::checkCallbackForTypeInAnnotation)
        }

        @Test
        @TestMetadata("ElvisType.kt")
        fun testElvisType() {
            doCheck("ElvisType.kt", ::checkCallbackForElvisType)
        }

        @Test
        @TestMetadata("IfStatement.kt")
        fun testIfStatement() {
            doCheck("IfStatement.kt", ::checkCallbackForIfStatement)
        }

        @Test
        @TestMetadata("WhenStringLiteral.kt")
        fun testWhenStringLiteral() {
            doCheck("WhenStringLiteral.kt", ::checkCallbackForWhenStringLiteral)
        }

        @Test
        @TestMetadata("WhenAndDestructing.kt")
        fun testWhenAndDestructing() {
            doCheck("WhenAndDestructing.kt", ::checkCallbackForWhenAndDestructing)
        }

        @Test
        @TestMetadata("BrokenMethod.kt")
        fun testBrokenMethod() {
            doCheck("BrokenMethod.kt", ::checkCallbackForBrokenMethod)
        }

        @Test
        @TestMetadata("EnumValuesConstructors.kt")
        fun testEnumValuesConstructors() {
            doCheck("EnumValuesConstructors.kt", ::checkCallbackForEnumValuesConstructors)
        }

        @Test
        @TestMetadata("EnumValueMembers.kt")
        fun testEnumValueMembers() {
            doCheck("EnumValueMembers.kt", ::checkCallbackForEnumValueMembers)
        }

        @Test
        @TestMetadata("SuperCalls.kt")
        fun testSuperCalls() {
            doCheck("SuperCalls.kt", ::checkCallbackForSuperCalls)
        }

        @Test
        @TestMetadata("Anonymous.kt")
        fun testAnonymous() {
            doCheck("Anonymous.kt", ::checkCallbackForAnonymous)
        }

        @Test
        @TestMetadata("TypeAliases.kt")
        fun testTypeAliases() {
            doCheck("TypeAliases.kt", ::checkCallbackForTypeAliases)
        }

        @Test
        @TestMetadata("AnnotationComplex.kt")
        fun testAnnotationComplex() {
            doCheck("AnnotationComplex.kt", ::checkCallbackForAnnotationComplex)
        }

        @Test
        @TestMetadata("ParametersDisorder.kt")
        fun testParametersDisorder() {
            doCheck("ParametersDisorder.kt", ::checkCallbackForParametersDisorder)
        }

        @Test
        @TestMetadata("Lambdas.kt")
        fun testLambdas() {
            doCheck("Lambdas.kt", ::checkCallbackForLambdas)
        }

        @Test
        @TestMetadata("LocalDeclarations.kt")
        fun testLocalDeclarations() {
            doCheck("LocalDeclarations.kt", ::checkCallbackForLocalDeclarations)
        }

        @Test
        @TestMetadata("Elvis.kt")
        fun testElvis() {
            doCheck("Elvis.kt", ::checkCallbackForElvis)
        }

        @Test
        @TestMetadata("TypeReferences.kt")
        fun testTypeReferences() {
            doCheck("TypeReferences.kt", ::checkCallbackForTypeReferences)
        }

        @Test
        @TestMetadata("ReifiedReturnType.kt")
        fun testReifiedReturnType() {
            doCheck("ReifiedReturnType.kt", ::checkCallbackForReifiedReturnType)
        }

        @Test
        @TestMetadata("ReifiedParameters.kt")
        fun testReifiedParameters() {
          doCheck("ReifiedParameters.kt", ::checkCallbackForReifiedParameters)
        }

        @Test
        @TestMetadata("LambdaParameters.kt")
        fun testLambdaParameters() {
            doCheck("LambdaParameters.kt", ::checkCallbackForLambdaParameters)
        }

        @Test
        @TestMetadata("ComplicatedTypes.kt")
        fun testComplicatedTypes() {
            doCheck("ComplicatedTypes.kt", ::checkCallbackForComplicatedTypes)
        }

        @Test
        @TestMetadata("SAM.kt")
        fun testSAM() {
            doCheck("SAM.kt") { uFilePath, uFile ->
                checkCallbackForSAM(uFilePath, uFile, "java.lang.String", "java.lang.String")
            }
        }

        @Test
        @TestMetadata("Simple.kt")
        fun testSimple() {
            doCheck("Simple.kt", ::checkCallbackForSimple)
        }

        @Test
        @TestMetadata("StringTemplateComplexForUInjectionHost.kt")
        fun testStringTemplateComplexForUInjectionHost() {
            doCheck("StringTemplateComplexForUInjectionHost.kt", ::checkCallbackForComplexStrings)
        }

        @Test
        @TestMetadata("WhenIs.kt")
        fun testWhenIs() {
            doCheck("WhenIs.kt", ::checkSwitchYieldTargets)
        }
    }
}
