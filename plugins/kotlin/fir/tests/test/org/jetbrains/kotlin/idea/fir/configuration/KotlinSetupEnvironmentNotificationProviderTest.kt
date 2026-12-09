// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.configuration

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.configuration.KotlinSetupEnvironmentNotificationProvider
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinSetupEnvironmentNotificationProviderTest {
    private val myFixture by lightJavaCodeInsightFixture(projectFixture)

    @Test
    fun testFileUnderSrcMainKotlin(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/main/kotlin/TestKotlin.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = true)
    }

    @Test
    fun testFileUnderSrcTestKotlin(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/test/kotlin/TestKotlin.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = true)
    }

    @Test
    fun testFileNotUnderSrcMainKotlin(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/main/kotlin_smth.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = false)
    }

    /**
     * Tests the edge case where a Kotlin file is under `src/main/kotlin/` structure
     * but the content root is set to `main`, making its parent `projectParent.name == "src"`.
     *
     * **Directory structure:**
     * ```
     * app
     * └── src/                    ← projectParent (parent of content root)
     *     └── main/               ← content root (set by this test)
     *         └── kotlin/
     *             └── App.kt
     * ```
     *
     * This is a specific scenario that the [org.jetbrains.kotlin.idea.configuration.KotlinSetupEnvironmentNotificationProvider.fileIsUnderKotlinSourceRoot]
     * function must handle correctly. Even though `projectParent.name == "src"`, the file should still be recognized
     * as being under a valid Kotlin source root structure.
     *
     * **Important:** This test modifies the module state temporarily. The original content
     * entries are saved and restored in a finally block to prevent affecting other tests.
     */
    @Test
    fun testFileUnderSrcWhenProjectParentIsSrc(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/main/kotlin/App.kt"  // src/ already exists in temp dir
        createKotlinFile(kotlinFileRelativePath)

        val psiFile = myFixture.configureFromTempProjectFile(kotlinFileRelativePath)
        val virtualFile = psiFile.virtualFile
        val mainDir = virtualFile.parent?.parent ?: return@timeoutRunBlocking

        val originalEntries = ModuleRootManager.getInstance(myFixture.module).contentEntries.toList()

        try {
            // Set content root to "main" directory so that its parent "src" becomes projectParent
            ModuleRootModificationUtil.updateModel(myFixture.module) { model ->
                model.contentEntries.forEach { model.removeContentEntry(it) }
                model.addContentEntry(mainDir)
            }

            assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = true)
        } finally {
            // Restore the original content entries so other tests are not affected
            ModuleRootModificationUtil.updateModel(myFixture.module) { model ->
                model.contentEntries.forEach { model.removeContentEntry(it) }
                originalEntries.forEach { original ->
                    model.addContentEntry(original.file!!)
                }
            }
        }
    }

    @Test
    fun testFileUnderSrcCommonMainKotlin(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/commonMain/kotlin/TestKotlin.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = true)
    }

    @Test
    fun testFileUnderSrcJsMainKotlin(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        val kotlinFileRelativePath = "/jsMain/kotlin/TestKotlin.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = true)
    }

    @Test
    fun testFileNotUnderKotlinSourceRoot(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // File with .kt extension but in /resources instead of /kotlin - should not be recognized
        val kotlinFileRelativePath = "/main/resources/TestKotlin.kt"
        createKotlinFile(kotlinFileRelativePath)
        assertFileIsUnderSourceRoots(kotlinFileRelativePath, fileShouldBeUnderSourceRoots = false)
    }

    private suspend fun createKotlinFile(kotlinFileRelativePath: String) {
        val kotlinFile = myFixture.addFileToProject(kotlinFileRelativePath, "")
        withContext(Dispatchers.EDT) { myFixture.openFileInEditor(kotlinFile.virtualFile) }
    }

    private suspend fun assertFileIsUnderSourceRoots(kotlinFileRelativePath: String, fileShouldBeUnderSourceRoots: Boolean) {
        val selectedEditor = withContext(Dispatchers.EDT) { FileEditorManager.getInstance(myFixture.project).selectedEditor }
        val selectedFile = selectedEditor?.file ?: error("file $kotlinFileRelativePath has to be in the editor")
        assertEquals(
            fileShouldBeUnderSourceRoots,
            readAction { KotlinSetupEnvironmentNotificationProvider().fileIsUnderKotlinSourceRoot(selectedFile, myFixture.project) }
        )
    }

    companion object {
        private val projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_LATEST)
    }
}
