// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script.notifications

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class KotlinScriptMoveTest {
    companion object {
        private val projectFixture = kotlinProjectFixture()
    }

    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)
    private val project get() = myFixture.project
    private val module get() = myFixture.module

    @Test
    fun `test empty script is moved by file processor`(): Unit = onEdt {
        val sourceRoot = runWriteAction { myFixture.tempDirFixture.findOrCreateDir("src/main/kotlin") }
        PsiTestUtil.addSourceRoot(module, sourceRoot)
        val script = myFixture.addFileToProject("src/main/kotlin/empty.kts", "") as KtFile
        val target = runWriteAction { myFixture.tempDirFixture.findOrCreateDir("scripts") }
        val targetDirectory = PsiManager.getInstance(project).findDirectory(target) ?: error("Target directory must have PSI")

        moveKotlinScriptFile(project, script, targetDirectory)

        assertNotNull(target.findChild("empty.kts"))
        assertNull(sourceRoot.findFileByRelativePath("empty.kts"))
    }

    @Test
    fun `test move targets start with recommended module root`(): Unit = onEdt {
        val moduleRoot = addModuleContentRoot()
        val sourceRoot = addSourceRoot("module/src/main/kotlin")
        val resourcesRoot = addResourceRoot("module/src/main/resources")
        myFixture.addFileToProject("module/src/main/kotlin/script.kts", "")

        val targets = createKotlinScriptMoveTargets(project, sourceRoot.findChild("script.kts") ?: error("Script file must exist"))

        assertEquals(3, targets.size)
        val rootTarget = targets[0] as KotlinScriptMoveTarget.Directory
        assertTrue(rootTarget.isRecommended)
        assertEquals(moduleRoot, rootTarget.directory.virtualFile)
        assertFalse(rootTarget.text.contains(moduleRoot.path))

        val resourcesTarget = targets[1] as KotlinScriptMoveTarget.Directory
        assertFalse(resourcesTarget.isRecommended)
        assertEquals(resourcesRoot, resourcesTarget.directory.virtualFile)
        assertSame(KotlinScriptMoveTarget.SelectDirectory, targets[2])
    }

    @Test
    fun `test move targets omit resources when module has no resources root`(): Unit = onEdt {
        val moduleRoot = addModuleContentRoot()
        val sourceRoot = addSourceRoot("module/src/main/kotlin")
        myFixture.addFileToProject("module/src/main/kotlin/script.kts", "")

        val targets = createKotlinScriptMoveTargets(project, sourceRoot.findChild("script.kts") ?: error("Script file must exist"))

        assertEquals(2, targets.size)
        val rootTarget = targets[0] as KotlinScriptMoveTarget.Directory
        assertTrue(rootTarget.isRecommended)
        assertEquals(moduleRoot, rootTarget.directory.virtualFile)
        assertSame(KotlinScriptMoveTarget.SelectDirectory, targets[1])
    }

    @Test
    fun `test script prefers test resources root`(): Unit = onEdt {
        addModuleContentRoot()
        val sourceRoot = addSourceRoot("module/src/test/kotlin", isTestSource = true)
        addResourceRoot("module/src/main/resources")
        val testResourcesRoot = addResourceRoot("module/src/test/resources", isTestResource = true)
        myFixture.addFileToProject("module/src/test/kotlin/script.kts", "")

        val targets = createKotlinScriptMoveTargets(project, sourceRoot.findChild("script.kts") ?: error("Script file must exist"))

        val resourcesTarget = targets.filterIsInstance<KotlinScriptMoveTarget.Directory>().single { !it.isRecommended }
        assertEquals(testResourcesRoot, resourcesTarget.directory.virtualFile)
    }

    private fun addModuleContentRoot(): VirtualFile {
        val root = createDirectory("module")
        PsiTestUtil.addContentRoot(module, root)
        return root
    }

    private fun addSourceRoot(relativePath: String, isTestSource: Boolean = false): VirtualFile {
        val root = createDirectory(relativePath)
        PsiTestUtil.addSourceRoot(module, root, isTestSource)
        return root
    }

    private fun addResourceRoot(relativePath: String, isTestResource: Boolean = false): VirtualFile {
        val root = createDirectory(relativePath)
        val rootType = if (isTestResource) JavaResourceRootType.TEST_RESOURCE else JavaResourceRootType.RESOURCE
        PsiTestUtil.addSourceRoot(module, root, rootType)
        return root
    }

    private fun createDirectory(relativePath: String): VirtualFile =
        runWriteAction { myFixture.tempDirFixture.findOrCreateDir(relativePath) }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }
}
