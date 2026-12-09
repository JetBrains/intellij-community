// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.fir.actions

import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.ex.MarkupModelEx
import com.intellij.openapi.editor.ex.RangeHighlighterEx
import com.intellij.openapi.editor.impl.DocumentMarkupModel
import com.intellij.openapi.editor.impl.event.MarkupModelListener
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.jetbrains.kotlin.idea.codeInsight.KotlinCodeInsightSettings
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

@TestApplication
class K2AutoImportHighlightingFlickeringTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, defaultDescriptor = descriptor)

    @Test
    fun `test highlighting does not flicker during auto-import`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
        // type in the editor some not-imported class name along with some other unresolved references
        // and check that after that class was auto-imported, all other "unresolved references" diagnostics remain untouched
        @Language("kotlin")
        val fileText = """
            class AutoI {
                fun foo() {
                    <caret>
                }
            }
        """.trimIndent()
        withCustomCompilerOptions(fileText, myFixture.project, myFixture.module) {
            val fixture = myFixture as CodeInsightTestFixtureImpl
            fixture.canChangeDocumentDuringHighlighting(true)
            val settings = KotlinCodeInsightSettings.getInstance()
            val oldSetting = settings.addUnambiguousImportsOnTheFly
            try {
                settings.addUnambiguousImportsOnTheFly = true

                fixture.configureByText("x.kt", fileText)

                // assert no highlighters for "moduleA" ever got removed from the editor
                timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
                    val markupModel = DocumentMarkupModel.forDocument(myFixture.editor.document, myFixture.project, true) as MarkupModelEx
                    markupModel.addMarkupModelListener(myFixture.testRootDisposable, object : MarkupModelListener {
                        override fun beforeRemoved(highlighter: RangeHighlighterEx) {
                            val s = textHighlighted(highlighter)
                            assertFalse(
                                "moduleA" == s,
                                "Highlighting must not spuriously remove highlighting during auto-import because it leads to flickers in the editor"
                            )
                        }
                    })
                }

                assertThat(fixture.doHighlighting(HighlightSeverity.ERROR)).isEmpty()

                fixture.type("FileInputStream(moduleA)")

                val errors = fixture.doHighlighting(HighlightSeverity.ERROR)
                assertThat(errors).isNotEmpty()
                assertTrue(errors.any { info -> "moduleA" == textHighlighted(info.highlighter) })

                AppExecutorUtil.getAppExecutorService().submit {
                    DaemonCodeAnalyzerImpl.waitForLazyQuickFixesUnderCaret(myFixture.project, myFixture.editor)
                }.get()

                runReadAction {
                    val imports = (myFixture.file as KtFile).importDirectives
                    assertTrue(imports.any { directive -> directive.text.contains("java.io.FileInputStream") }, fixture.file.text)
                }

                val errors2 = fixture.doHighlighting(HighlightSeverity.ERROR)
                assertTrue(errors2.any { info -> "moduleA" == textHighlighted(info.highlighter) })
            } finally {
                settings.addUnambiguousImportsOnTheFly = oldSetting
            }
        }
    }

    private fun textHighlighted(highlighter: RangeHighlighterEx): String =
        highlighter.textRange.substring(myFixture.editor.document.text + " ".repeat(1000))

    companion object {
        private val descriptor = KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance()
        private val projectFixture = kotlinProjectFixture(descriptor)
    }
}
