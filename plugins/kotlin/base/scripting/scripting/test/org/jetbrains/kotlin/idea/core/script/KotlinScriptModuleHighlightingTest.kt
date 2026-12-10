// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.core.script

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.highlighter.ALLOW_ERRORS
import org.jetbrains.kotlin.idea.highlighter.CHECK_SYMBOL_NAMES
import org.jetbrains.kotlin.idea.highlighter.checkHighlighting
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

/** Checks which scripts see the classes of the module that contains them: a content root `module` with one source folder `module/src`. */
@TestApplication
class KotlinScriptModuleHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptor = DESCRIPTOR)
    private val project get() = myFixture.project
    private val module get() = myFixture.module

    @Test
    fun testRegularScriptInSourceFolder() = checkScript("module/src/script.kts", allowErrors = true)

    @Test
    fun testRegularScriptOutsideSourceFolders() = checkScript("module/script.kts")

    @Test
    fun testTeamcityScriptInSourceFolder() = checkScript("module/src/.teamcity/settings.kts")

    @Test
    fun testTeamcityScriptOutsideSourceFolders() = checkScript("module/.teamcity/settings.kts")

    private fun checkScript(path: String, allowErrors: Boolean = false) {
        onEdt {
            PsiTestUtil.addContentRoot(module, createDirectory("module"))
            PsiTestUtil.addSourceRoot(module, createDirectory("module/src"))
        }
        myFixture.addFileToProject("module/src/Alpha.kt", "class Alpha")
        val script = myFixture.addFileToProject(path, "Alpha()")

        runBlocking {
            KotlinScriptService.getInstance(project).load(script.virtualFile)
        }

        val directives = Directives().apply {
            put(CHECK_SYMBOL_NAMES, null)
            put(HIGHLIGHTER_ATTRIBUTES_KEY, null)
            if (allowErrors) put(ALLOW_ERRORS, null)
        }
        onEdt {
            checkHighlighting(script, TEST_DATA.resolve("${myFixture.getTestName(true)}.kts.highlighting"), directives, project)
        }
    }

    private fun createDirectory(relativePath: String): VirtualFile =
        runWriteAction { myFixture.tempDirFixture.findOrCreateDir(relativePath) }

    private fun onEdt(action: () -> Unit) {
        timeoutRunBlocking(1.minutes) { withContext(Dispatchers.EDT) { action() } }
    }

    private companion object {
        val DESCRIPTOR: LightProjectDescriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstanceFullJdk()
        val projectFixture = kotlinProjectFixture(DESCRIPTOR)
        const val HIGHLIGHTER_ATTRIBUTES_KEY = "HIGHLIGHTER_ATTRIBUTES_KEY"
        val TEST_DATA: File = KotlinRoot.DIR.resolve("base/scripting/scripting/testData/highlighting")
    }
}
