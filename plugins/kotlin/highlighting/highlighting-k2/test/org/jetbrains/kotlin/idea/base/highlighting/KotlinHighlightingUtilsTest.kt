// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.highlighting

import com.intellij.codeInsight.daemon.SyntheticPsiFileSupport
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.idea.highlighting.notUnderContentRoot
import org.jetbrains.kotlin.idea.highlighting.shouldHighlightFile
import org.jetbrains.kotlin.psi.KtExpressionCodeFragment
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class KotlinHighlightingUtilsTest {
    companion object {
        private val projectFixture = projectFixture()
    }

    // testFileUnderContentRoot adds a content root to the module, so each test gets a new module.
    private val moduleFixture = projectFixture.moduleFixture()

    private val project get() = projectFixture.get()

    // The new module starts a dumb mode, and `shouldHighlightFile` checks the files in another way during indexing.
    @BeforeEach
    fun waitForIndexes() {
        IndexingTestUtil.waitUntilIndexesAreReady(project)
    }

    private fun createKotlinFileAtPath(path: String): KtFile {
        val file = File(project.basePath, path.replace("/", File.separator))
        file.parentFile.mkdirs()
        file.writeText("")
        val filePath = file.toPath()
        val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(filePath)
            ?: error("Failed to find virtual file at ${filePath}")
        return runReadAction { PsiManager.getInstance(project).findFile(virtualFile) } as? KtFile ?: error("Returned file was not a KtFile")
    }

    @Test
    fun testSnippetFile() {
        val file = LightVirtualFile("AIAssistantSnippet", KotlinLanguage.INSTANCE, "")
        val psiFile = runReadAction { PsiManager.getInstance(project).findFile(file) } as? KtFile
            ?: error("Returned snippet file was not a KtFile")
        assertTrue(runReadAction { psiFile.shouldHighlightFile() })
    }

    @Test
    fun testFileOutsideContentRoot() {
        val file = createKotlinFileAtPath("Main.kt")
        assertFalse(runReadAction { file.shouldHighlightFile() })
        assertTrue(runReadAction { file.notUnderContentRoot() })
    }

    @Test
    fun testFileUnderContentRoot() {
        val file = createKotlinFileAtPath("src/main/kotlin/Main.kt")
        val containingFolder = file.virtualFile.parent
        WriteAction.runAndWait<Throwable> {
            ModuleRootManager.getInstance(ModuleManager.getInstance(project).modules.first()).modifiableModel.apply {
                addContentEntry(containingFolder).addSourceFolder(containingFolder, false)
            }.commit()
        }
        assertTrue(runReadAction { file.shouldHighlightFile() })
        assertFalse(runReadAction { file.notUnderContentRoot() })
    }

    @Test
    fun testMarkedAsOutsider() {
        val file = createKotlinFileAtPath("src/main/kotlin/Main.kt")
        SyntheticPsiFileSupport.markFile(file.virtualFile)
        assertTrue(runReadAction { file.shouldHighlightFile() })
    }

    @Test
    fun testCodeFragmentWithoutContext() {
        val codeFragment = runReadAction { KtExpressionCodeFragment(project, "Test.kt", "", null, null) }
        assertFalse(runReadAction { codeFragment.shouldHighlightFile() })
    }

    @Test
    fun testCodeFragmentWithContext() {
        val codeFragment = runReadAction {
            val context = KtExpressionCodeFragment(project, "Test.kt", "", null, null)
            KtExpressionCodeFragment(project, "Test.kt", "", null, context)
        }
        assertTrue(runReadAction { codeFragment.shouldHighlightFile() })
    }
}
