// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.navigation

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.jetbrains.kotlin.idea.KotlinFileType
import org.jetbrains.kotlin.idea.navigation.KotlinClsCustomNavigationPolicy
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.invalidateLibraryCache
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KotlinClsCustomNavigationPolicyTest {
    companion object {
        private val projectFixture = lightJavaProjectFixture(KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())
    }

    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @TestDisposable
    lateinit var testRootDisposable: Disposable

    @BeforeEach
    fun setUp() {
        invalidateLibraryCache(myFixture.project)
    }

    @Test
    fun testCustomNavigationTarget() {
        val file = myFixture.configureByText(
            KotlinFileType.INSTANCE,
            """
                fun customTarget() {}
                fun usage() {
                    <caret>println()
                }
            """.trimIndent(),
        ) as KtFile
        val (customTarget, compiledDeclaration) = runReadActionBlocking {
            val customTarget = file.declarations.single { it.name == "customTarget" }
            val compiledDeclaration = assertInstanceOf(
                KtDeclaration::class.java,
                myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve(),
            )
            assertTrue(compiledDeclaration.containingKtFile.isCompiled)
            customTarget to compiledDeclaration
        }

        val policy = object : KotlinClsCustomNavigationPolicy {
            override fun getNavigationElement(declaration: KtDeclaration) =
                customTarget.takeIf { declaration == compiledDeclaration }
        }
        val extensionPoint = ExtensionPointName<KotlinClsCustomNavigationPolicy>(
            "org.jetbrains.kotlin.clsCustomNavigationPolicy"
        ).point
        extensionPoint.registerExtension(policy, testRootDisposable)
        assertSame(customTarget, runReadActionBlocking { compiledDeclaration.navigationElement })
    }
}
