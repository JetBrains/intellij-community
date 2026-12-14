// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.codeInsight.daemon.ProblemHighlightFilter
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingLevelManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.utils.io.deleteRecursively
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.minutes

@TestApplication
class K2HighlightingOutsideSourceSetTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    @Test
    fun testFileOutsideSourceSet(): Unit = timeoutRunBlocking(1.minutes) {
        withTempDirectory { tempDirPath ->
            // no `<error>`/`<warning>` outside of source root
            val tempFilePath = tempDirPath.resolve("outsideSourceSet.kt").apply {
                writeText(
                    """class <symbolName>Foo</symbolName> {
                        val <symbolName textAttributesKey="KOTLIN_INSTANCE_PROPERTY">field</symbolName>: UnresolvedClass = createUnresolved()

                        fun <symbolName>foo</symbolName>() {
                            val <symbolName>x</symbolName> = <symbolName textAttributesKey="KOTLIN_INSTANCE_PROPERTY">field</symbolName>
                        }
                    }""")
            }

            val project = myFixture.project
            val virtualFile = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(tempFilePath)!!
            val ktFile = readAction { PsiManager.getInstance(project).findFile(virtualFile) } as KtFile

            withContext(Dispatchers.EDT) { myFixture.openFileInEditor(virtualFile) }
            assertTrue(readAction { ProblemHighlightFilter.shouldHighlightFile(ktFile) }, "File outside source set should be highlighted")

            val highlightingLevelManager = HighlightingLevelManager.getInstance(project)
            assertFalse(readAction { highlightingLevelManager.shouldInspect(ktFile) }, "Inspections should be skipped outside of a content root")
            DumbModeTestUtils.runInDumbModeSynchronously(project) {
                assertFalse(
                    runReadAction { highlightingLevelManager.shouldInspect(ktFile) },
                    "Inspections should be skipped outside of a content root during indexing",
                )
            }

            val data = withContext(Dispatchers.EDT) {
                ExpectedHighlightingData(myFixture.editor.document, true, false, false).apply {
                    checkSymbolNames()
                    init()
                }
            }
            (myFixture as CodeInsightTestFixtureImpl).collectAndCheckHighlighting(data)
        }
    }

    private suspend fun withTempDirectory(block: suspend (Path) -> Unit) {
        val path = Files.createTempDirectory("test")
        try {
            block(path)
        } finally {
            path.deleteRecursively()
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
