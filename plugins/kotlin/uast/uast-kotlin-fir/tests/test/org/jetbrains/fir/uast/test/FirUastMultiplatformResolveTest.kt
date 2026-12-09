// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.fir.uast.test

import com.intellij.openapi.application.runReadAction
import com.intellij.platform.uast.testFramework.env.findUElementByTextFromPsi
import com.intellij.psi.PsiClassType
import com.intellij.psi.PsiType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.idea.test.KotlinMultiPlatformProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinMultiPlatformProjectDescriptor.PlatformDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightMultiplatformCodeInsightFixture
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.uast.UCallExpression
import org.jetbrains.uast.toUElementOfType
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
class FirUastMultiplatformResolveTest {

    private val myFixture by kotlinLightMultiplatformCodeInsightFixture(KotlinMultiPlatformProjectDescriptor.COMMON_ONLY)

    @Test
    fun testExpectClassSuperTypeCall() {
        doTest(
            $$"""
                class ParsingException(position: Int, message: String) : Exception("Invalid input at $position: $message")
                """.trimIndent(),
            $$"""
                Exception("Invalid input at $position: $message")
                """.trimIndent(),
        )
    }

    @Test
    fun testExpectClassConstructorCall() {
        doTest(
            """fun fail(): Nothing = throw IllegalStateException("Something went wrong")""",
            """IllegalStateException("Something went wrong")""",
        )
    }

    @Test
    fun testGenericExpectClassConstructorCall() {
        doTest(
            "fun cache(): HashMap<String, Int> = HashMap()",
            "HashMap()",
        )
    }

    @Test
    fun testTopLevelFunctionWithoutJvmFacade() {
        doTest(
            "fun scope() = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)",
            "CoroutineScope(kotlinx.coroutines.Dispatchers.Default)",
        )
    }

    @Test
    fun testReifiedTypeOfCall() {
        doTest(
            """
                import kotlin.reflect.typeOf

                inline fun <reified T> kType() = typeOf<T>()
                """.trimIndent(),
            "typeOf<T>()",
        )
    }

    @Test
    fun testImplicitDelegationCallOfSecondaryConstructor() {
        configureCommonFile("class Sample { constructor() }")

        runReadAction {
            val delegationCall = PsiTreeUtil.findChildOfType(myFixture.file, KtConstructorDelegationCall::class.java)
            assertNotNull(delegationCall, "No constructor delegation call")
            val call = delegationCall.toUElementOfType<UCallExpression>()
            assertNotNull(call, "The constructor delegation call is not converted to UAST")
            checkResolvedMethod(call!!, "the implicit constructor delegation call")
        }
    }

    private fun doTest(@Language("kotlin") fileText: String, @Language("kotlin") callText: String) {
        configureCommonFile(fileText)
        runReadAction {
            val call = myFixture.file.findUElementByTextFromPsi<UCallExpression>(callText)
            checkResolvedMethod(call, "'$callText'")
        }
    }

    private fun configureCommonFile(@Language("kotlin") fileText: String) {
        val sourceRoot = PlatformDescriptor.COMMON.sourceRoot() ?: error("No source root for ${PlatformDescriptor.COMMON}")
        val virtualFile = VfsTestUtil.createFile(sourceRoot, "main.kt", fileText)
        myFixture.configureFromExistingVirtualFile(virtualFile)
    }

    private fun checkResolvedMethod(call: UCallExpression, callDescription: String) {
        val method = call.resolve()
        assertNotNull(method, "$callDescription is not resolved")
        method!!

        resolveClassReference(method.returnType)
        for (parameter in method.parameterList.parameters) {
            resolveClassReference(parameter.type)
        }
        assertNotNull(method.containingFile, "${method::class.simpleName} for $callDescription has no containing file")
    }

    private fun resolveClassReference(type: PsiType?) {
        (type as? PsiClassType)?.resolve()
    }
}
