// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.fir.quickfix

import com.intellij.codeInsight.daemon.QuickFixBundle
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleJava9ProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleJava9ProjectDescriptor.ModuleDescriptor
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleJava9ProjectDescriptor.ModuleDescriptor.M2
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleJava9ProjectDescriptor.ModuleDescriptor.M3
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleJava9ProjectDescriptor.ModuleDescriptor.MAIN
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class KotlinAddRequiredModuleTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = KotlinMultiModuleJava9ProjectDescriptor)

    private val messageM2 = QuickFixBundle.message("module.info.add.requires.name", "M_TWO")

    @BeforeEach
    fun setUp() {
        moduleInfo("module M_TWO { exports pkgA; }", M2)
        addJavaFile("pkgA/A.java", "package pkgA; public class A {}", M2)
    }

    @AfterEach
    fun tearDown() {
        WriteCommandAction.runWriteCommandAction(myFixture.project) {
            KotlinMultiModuleJava9ProjectDescriptor.deleteTestFiles(mainSourceRoot())
        }
    }

    // IGNORE_K2 KTIJ-38114
    fun _testAddRequiresToModuleInfo() {
        moduleInfo("module MAIN {}", MAIN)
        val editedFile = addKotlinFile(
            "pkgB/B.kt",
            """
                package pkgB
                import pkgA.A
                class B(a: /*|*/A)
                """,
            MAIN
        )
        myFixture.configureFromExistingVirtualFile(editedFile)

        findActionAndExecute(messageM2)
        assertNoErrors()

        checkModuleInfo(
            """
                module MAIN {
                    requires M_TWO;
                }
                """
        )
    }

    @Test
    fun testNoIdeaModuleDependency() {
        moduleInfo("module M_THREE {}", M3)
        val editedFile = addKotlinFile(
            "pkgB/B.kt",
            """
                package pkgB
                import pkgA.A
                class B(a: /*|*/A)
                """,
            M3
        )
        myFixture.configureFromExistingVirtualFile(editedFile)

        val actions = myFixture.filterAvailableIntentions(messageM2)
        assertThat(actions).isEmpty()
    }

    // IGNORE_K2 KTIJ-38114
    fun _testAddRequiresToInfoForJavaModule() {
        moduleInfo("module MAIN {}", MAIN)
        val editedFile = addKotlinFile(
            "test.kt",
            """
                fun test() {
                    java.util.logging./*|*/FileHandler()   // <-- error; "add 'requires java.logging'" quick fix expected
                }
                """,
            MAIN
        )
        myFixture.configureFromExistingVirtualFile(editedFile)

        findActionAndExecute(QuickFixBundle.message("module.info.add.requires.name", "java.logging"))

        assertNoErrors()
        checkModuleInfo(
            """
                module MAIN {
                    requires java.logging;
                }
                """
        )
    }

    private fun assertNoErrors() {
        myFixture.checkHighlighting(false, false, false)
    }

    private fun findActionAndExecute(message: String) {
        val action = myFixture.findSingleIntention(message)
        assertNotNull(action)
        myFixture.launchAction(action)
    }

    private fun mainSourceRoot(): VirtualFile = ModuleRootManager.getInstance(myFixture.module).getSourceRoots(false).single()

    private fun addFile(path: String, text: String, module: ModuleDescriptor = MAIN): VirtualFile =
        VfsTestUtil.createFile(KotlinMultiModuleJava9ProjectDescriptor.sourceRoot(module, mainSourceRoot()), path, text)

    private fun addKotlinFile(path: String, @Language("kotlin") text: String, module: ModuleDescriptor = MAIN): VirtualFile =
        addFile(path, text.toTestData(), module)

    private fun addJavaFile(path: String, @Language("java") text: String, module: ModuleDescriptor = MAIN): VirtualFile =
        addFile(path, text.toTestData(), module)

    private fun moduleInfo(@Language("JAVA") text: String, module: ModuleDescriptor = MAIN): VirtualFile =
        addFile("module-info.java", text.toTestData(), module)

    private fun checkModuleInfo(@Language("JAVA") text: String) = myFixture.checkResult("module-info.java", text.toTestData(), false)

    companion object {
        private val projectFixture = kotlinProjectFixture(KotlinMultiModuleJava9ProjectDescriptor)
    }
}

private const val IDENTIFIER_CARET = "CARET"
private const val COMMENT_CARET_CHAR = "/*|*/"
private const val COMMENT_CARET = "/*CARET*/"
private val ADDITIONAL_CARET_MARKERS = arrayOf(IDENTIFIER_CARET, COMMENT_CARET_CHAR, COMMENT_CARET)

private fun String.toTestData(): String =
    ADDITIONAL_CARET_MARKERS.fold(trimIndent()) { result, marker -> result.replace(marker, EditorTestUtil.CARET_TAG, ignoreCase = true) }
