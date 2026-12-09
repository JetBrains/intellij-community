// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.documentation

import com.intellij.lang.documentation.ide.IdeDocumentationTargetProvider
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.platform.backend.documentation.impl.computeDocumentationBlocking
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class QuickDocJarTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testWithSources_showsDefaults() {
        val classesRoot = JarFileSystem.getInstance().refreshAndFindFileByPath("$IDEA_TEST_DATA_DIR/lib/HasDefaults.jar!/")
        PsiTestUtil.addProjectLibrary(myFixture.module, "mylib", listOf(classesRoot), listOfNotNull(classesRoot?.findFileByRelativePath("/main/kotlin")))

        val psiFile = myFixture.addFileToProject("my/great/app/MyFile.kt", """
            package my.great.app
            import com.example.HasDefaults

            fun myFunction() {
              HasDefaults.met<caret>hod(
            }
        """.trimIndent())
        myFixture.configureFromExistingVirtualFile(psiFile.virtualFile)

        val target = runReadAction {
            IdeDocumentationTargetProvider.getInstance(myFixture.project)
                .documentationTargets(myFixture.editor, myFixture.file, myFixture.editor.caretModel.offset)
                .firstOrNull()
        } ?: error("No documentation target found")
        val html = computeDocumentationBlocking(runReadAction { target.createPointer() })?.html
        checkNotNull(html)
        assertFalse(html.contains("..."))
        assertTrue(html.contains("A_DEFAULT"))
        assertTrue(html.contains("B_DEFAULT"))
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
