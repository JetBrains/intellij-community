// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.editor.ScrollType
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.LightJavaCodeInsightFixtureTestCase5
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.analysis.api.diagnostics.diagnostics
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.ProjectDescriptorWithStdlibSources
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes

/**
 * Checks that the Kotlin diagnostic highlighting reports the same compiler diagnostics when the priority range covers only a part of the
 * file, and when it covers the whole file.
 *
 * Inside the priority range, the highlighting collects the direct diagnostics of each element.
 * Outside it, the highlighting collects the diagnostics of the whole file.
 * Both results are also compared with the diagnostics of the whole file, which the test queries itself,
 * so a diagnostic that both ways of the highlighting miss also fails the test.
 * The other modes of the registry key `kotlin.highlighting.diagnostics.mode` must report the same diagnostics as well.
 */
@TestApplication
internal class KotlinPriorityRangeDiagnosticsTest : LightJavaCodeInsightFixtureTestCase5(
    ProjectDescriptorWithStdlibSources.getInstanceWithStdlibSources()
) {
    override fun getTestDataPath(): String = ""

    @Test
    fun leafAndContainerDiagnostics() = timeoutRunBlocking {
        val expected = diagnostics("Sample.kt", SAMPLE, VisibleRange.WHOLE_FILE)
        val actual = diagnostics("Sample.kt", SAMPLE, VisibleRange.MIDDLE_LINES)
        assertEquals(expected, actual)
        for (mode in OTHER_MODES) {
            assertEquals(expected, withDiagnosticsMode(mode) { diagnostics("Sample.kt", SAMPLE, VisibleRange.MIDDLE_LINES) }, "Mode: $mode")
        }
        assertEquals(fileFactoryNames(), actual.factoryNames())
        assertTrue(isPartialVisibleRange(), "The visible range must cover only a part of the sample")
        for (factoryName in listOf("NON_VARARG_SPREAD", "REPEATED_MODIFIER", "MUST_BE_INITIALIZED", "DEPRECATION")) {
            assertTrue(actual.any { "[$factoryName]" in it }, "The sample must produce $factoryName, but got: $actual")
        }
    }

    @Test
    fun inBlockModification() = timeoutRunBlocking {
        fixture.configureByText("Modified.kt", SAMPLE.replace("val local = 1", "val local = 1\n<caret>"))
        setVisibleRange(VisibleRange.MIDDLE_LINES)
        fixture.doHighlighting()
        runInEdtAndWait { fixture.type("val wrong: Int = \"\"") }
        val actual = fixture.doHighlighting().compilerDiagnostics()
        val text = fixture.editor.document.text

        val expected = diagnostics("Modified.kt", text, VisibleRange.WHOLE_FILE)
        assertEquals(expected, actual)
        assertTrue(actual.any { "INITIALIZER_TYPE_MISMATCH" in it }, "The typed code must produce a diagnostic: $actual")
    }

    @Test
    fun checkerTestData() = checkTestData("checker")

    @Test
    fun highlighterMetaInfoTestData() = checkTestData("highlighterMetaInfo")

    private fun checkTestData(directory: String) = timeoutRunBlocking(timeout = 30.minutes) {
        val files = IDEA_TEST_DATA_DIR.resolve(directory).walkTopDown()
            .filter { it.isFile && it.name.endsWith(".kt") && !it.name.endsWith(".fir.kt") }
            .sortedBy { it.path }
            .toList()

        val mismatches = mutableListOf<String>()
        var diagnosticCount = 0
        var partialVisibleRangeCount = 0
        for (file in files) {
            val text = file.readText().replace(MARKUP_TAG, "")
            val expected = diagnostics("Sample.kt", text, VisibleRange.WHOLE_FILE)
            diagnosticCount += expected.size
            val actual = diagnostics("Sample.kt", text, VisibleRange.MIDDLE_LINES)
            if (isPartialVisibleRange()) partialVisibleRangeCount++
            if (actual != expected) {
                mismatches += "${file.path}:\n  expected: ${expected - actual.toSet()}\n  actual: ${actual - expected.toSet()}"
            }

            for (mode in OTHER_MODES) {
                val modeActual = withDiagnosticsMode(mode) { diagnostics("Sample.kt", text, VisibleRange.MIDDLE_LINES) }
                if (modeActual != expected) {
                    mismatches += "${file.path} ($mode):\n  expected: ${expected - modeActual.toSet()}\n  actual: ${modeActual - expected.toSet()}"
                }
            }

            val fileFactoryNames = fileFactoryNames()
            if (actual.factoryNames() != fileFactoryNames) {
                mismatches += "${file.path} (the diagnostics of the whole file):\n" +
                        "  missing: ${fileFactoryNames - actual.factoryNames()}\n  extra: ${actual.factoryNames() - fileFactoryNames}"
            }
        }

        assertTrue(files.isNotEmpty(), "No test data in $directory")
        assertTrue(diagnosticCount > 0, "The test data of $directory must produce diagnostics")
        assertTrue(partialVisibleRangeCount > files.size / 2, "The visible range must cover only a part of most files")
        assertTrue(mismatches.isEmpty(), mismatches.joinToString("\n"))
    }

    private fun diagnostics(fileName: String, text: String, visibleRange: VisibleRange): List<String> {
        fixture.configureByText(fileName, text)
        runInEdtAndWait {
            val editor = fixture.editor
            editor.caretModel.moveToOffset(editor.document.getLineStartOffset(editor.document.lineCount / 2))
        }

        setVisibleRange(visibleRange)
        return fixture.doHighlighting().compilerDiagnostics()
    }

    private fun <T> withDiagnosticsMode(mode: String, action: () -> T): T {
        val disposable = Disposer.newDisposable()
        try {
            Registry.get("kotlin.highlighting.diagnostics.mode")
                .setValue(MODES.joinToString(separator = "|", prefix = "[", postfix = "]") { if (it == mode) "$it*" else it }, disposable)
            return action()
        } finally {
            Disposer.dispose(disposable)
        }
    }

    private fun setVisibleRange(visibleRange: VisibleRange) {
        runInEdtAndWait {
            EditorTestUtil.setEditorVisibleSize(fixture.editor, 80, visibleRange.lineCount)
            fixture.editor.scrollingModel.scrollToCaret(ScrollType.CENTER)
        }
    }

    private fun isPartialVisibleRange(): Boolean = runInEdtAndGet {
        fixture.editor.calculateVisibleRange().length < fixture.editor.document.textLength
    }

    /**
     * Returns the factory names of the diagnostics of the whole file which the highlighting shows.
     */
    private fun fileFactoryNames(): Set<String> = runReadAction {
        // The fixture returns the injected file when the caret is inside an injection.
        val file = InjectedLanguageManager.getInstance(fixture.project).getTopLevelFile(fixture.file) as KtFile
        analyze(file) {
            file.diagnostics().map { it.factoryName }.filterNot { it in HIDDEN_FACTORY_NAMES }.toSet()
        }
    }

    private fun List<String>.factoryNames(): Set<String> = mapTo(HashSet()) { it.substringAfterLast(":[").removeSuffix("]") }

    private fun List<HighlightInfo>.compilerDiagnostics(): List<String> =
        filter { (it.toolId as? Class<*>)?.name == DIAGNOSTIC_VISITOR }
            .map { "${it.startOffset}:${it.endOffset}:${it.severity}:${it.description}" }
            .sorted()

    /**
     * The height of the visible part of the editor.
     */
    private enum class VisibleRange(val lineCount: Int) {
        /**
         * A few lines around the caret, so the priority range covers only a part of the file.
         */
        MIDDLE_LINES(5),

        /**
         * All lines of the file, so the priority range covers the whole file.
         */
        WHOLE_FILE(100_000),
    }

    private companion object {
        const val DIAGNOSTIC_VISITOR = "org.jetbrains.kotlin.idea.highlighting.visitor.KotlinDiagnosticHighlightVisitor"

        /**
         * The diagnostics which the highlighting does not show, as inspections report them.
         */
        val HIDDEN_FACTORY_NAMES = setOf("UNUSED_EXPRESSION", "UNUSED_LAMBDA_EXPRESSION")

        /**
         * The options of the registry key `kotlin.highlighting.diagnostics.mode`.
         */
        val MODES = listOf("file", "hybrid", "direct")

        /**
         * The modes besides the default `hybrid` one.
         */
        val OTHER_MODES = MODES - "hybrid"

        val MARKUP_TAG = Regex(
            "</?(error|warning|weak_warning|info|text_attr|symbolName|caret|selection|EOLError|EOLWarning|inject|lineMarker)(\\s[^>]*)?/?>"
        )

        /**
         * Diagnostics on leaves, on containers, and on nested elements which their containers own.
         */
        val SAMPLE = """
            @file:JvmName("SampleKt")
            package sample

            import kotlin.collections.Missing

            fun spread(vararg values: Int) = values.size
            fun single(values: IntArray) = values.size
            fun useSpread(array: IntArray) = spread(*array) + single(*array)

            public public class Repeated

            val notInitialized: Int

            open class Base(value: Int)

            @Deprecated("Use another function")
            fun old() {}

            class Derived : Base("wrong") {
                val member: Int
                val unreachable: Int = return

                init {
                    throw IllegalStateException()
                    println()
                }

                fun function() {
                    val local = 1
                    old()
                    class Local { val x: String = 1 }
                    val anonymous = object { val y: String = 2 }
                }

                companion object {
                    val inCompanion: Int = ""
                }

                inner class Inner : Missing
            }

            enum class Color(val code: Int) {
                RED(""),
                GREEN(2) {
                    val wrong: String = 3
                };
            }
        """.trimIndent()
    }
}
