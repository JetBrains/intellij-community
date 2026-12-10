// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.base.injection

import com.intellij.injected.editor.EditorWindow
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.injection.Injectable
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.InjectionTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.util.Processor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.intellij.plugins.intelliLang.Configuration
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction
import org.intellij.plugins.intelliLang.inject.InjectLanguageAction.FixPresenter
import org.intellij.plugins.intelliLang.inject.UnInjectLanguageAction
import org.intellij.plugins.intelliLang.inject.config.BaseInjection
import org.intellij.plugins.intelliLang.inject.config.InjectionPlace
import org.intellij.plugins.intelliLang.references.FileReferenceInjector
import org.jetbrains.annotations.Nls
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.analysis.api.permissions.KaAllowAnalysisOnEdt
import org.jetbrains.kotlin.analysis.api.permissions.allowAnalysisOnEdt
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue

/**
 * Creates a [KotlinInjectionTester] for one test on [codeInsightFixture]. Declare it as an instance field.
 * The tester names the files of a test after the test method, as `getTestName(true)` of a JUnit 3 test does.
 */
@TestOnly
fun kotlinInjectionTester(codeInsightFixture: TestFixture<out CodeInsightTestFixture>): TestFixture<KotlinInjectionTester> =
    testFixture("kotlinInjectionTester") { context ->
        val fixture = codeInsightFixture.init()
        val testName = PlatformTestUtil.getTestName(context.extensionContext.requiredTestMethod.name, true)
        initialized(KotlinInjectionTester(fixture, testName)) {}
    }

/**
 * Checks the language injections of Kotlin code on [fixture].
 *
 * Each check configures the files and reads the PSI on the calling thread. It runs the inject and uninject actions on the EDT.
 * The K2 injection uses analysis, so the actions on the EDT run in [allowAnalysisOnEdt] where the injection needs it.
 */
@TestOnly
class KotlinInjectionTester(
    /**
     * The code-insight fixture of the test.
     */
    val fixture: CodeInsightTestFixture,
    /**
     * The file name of the test without an extension.
     */
    val testName: String,
) {
    /**
     * An injected fragment: its [range] in the injected file, its [hostRange] in the host, and the [prefix] and [suffix] of the fragment.
     */
    data class ShredInfo(
        val range: TextRange,
        val hostRange: TextRange,
        val prefix: String = "",
        val suffix: String = ""
    )

    /**
     * The injection fixture of [fixture].
     */
    val injectionFixture: InjectionTestFixture
        get() = InjectionTestFixture(fixture)

    /**
     * Configures [text] as the Kotlin file of the test, and [javaText] as its Java file, then checks the injection at the caret.
     *
     * [languageId] is the expected injected language. When [unInjectShouldBePresent] is set, the uninject action must be available.
     * [shreds] are the expected fragments of the injection, and [injectedText] is the expected text of the injected file.
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    fun doInjectionPresentTest(
        @Language("kotlin") text: String, @Language("Java") javaText: String? = null,
        languageId: String? = null, unInjectShouldBePresent: Boolean = true,
        shreds: List<ShredInfo>? = null,
        injectedText: String? = null
    ): Unit = timeoutRunBlocking {
        if (javaText != null) {
            fixture.configureByText("$testName.java", javaText.trimIndent())
        }

        fixture.configureByText("$testName.kt", text.trimIndent())

        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt {
                checkInjectionPresent(languageId, unInjectShouldBePresent)
            }
        }

        if (shreds != null) {
            val actualShreds = readAction {
                val injectedLanguageManager = InjectedLanguageManager.getInstance(fixture.project)
                val host = injectedLanguageManager.getInjectionHost(fixture.file.viewProvider)
                buildList {
                    injectedLanguageManager.enumerate(host) { _, placesInFile ->
                        addAll(placesInFile.map {
                            ShredInfo(it.range, it.rangeInsideHost, it.prefix, it.suffix)
                        })
                    }
                }
            }

            assertEquals(shreds.sortedBy { it.range.startOffset }, actualShreds.sortedBy { it.range.startOffset })
        }

        if (injectedText != null) {
            val actualInjectedText = readAction { injectionFixture.injectedElement?.containingFile?.text }
            assertEquals(injectedText, actualInjectedText, "injected file text")
        }
    }

    /**
     * Returns `true` when the inject language action is available at the caret. Call it on the EDT.
     */
    fun isInjectLanguageActionAvailable(): Boolean =
        InjectLanguageAction().isAvailable(fixture.project, fixture.editor, fixture.file)

    /**
     * The injected file of the editor of [fixture], or `null` when the caret is not in an injection.
     */
    val injectedFile: PsiFile?
        get() = (fixture.editor as? EditorWindow)?.injectedFile

    private fun checkInjectionPresent(languageId: String?, unInjectShouldBePresent: Boolean) {
        assertFalse(
            isInjectLanguageActionAvailable(),
            "Injection action is available. There's probably no injection at caret place"
        )

        if (languageId != null) {
            val injectedFile = injectedFile
            assertEquals(languageId, injectedFile?.language?.id, "Wrong injection language")
        }

        if (unInjectShouldBePresent) {
            assertTrue(
                UnInjectLanguageAction().isAvailable(fixture.project, fixture.editor, fixture.file),
                "UnInjection action is not available. There's no injection at caret place or some other troubles."
            )
        }
    }

    /**
     * Configures [text] as the Kotlin file of the test, and checks that the caret is not in an injection.
     */
    fun assertNoInjection(@Language("kotlin") text: String): Unit = timeoutRunBlocking {
        fixture.configureByText("$testName.kt", text.trimIndent())

        withContext(Dispatchers.EDT) {
            assertTrue(
                isInjectLanguageActionAvailable(),
                "Injection action is not available. There's probably some injection but nothing was expected."
            )
        }
    }

    /**
     * Configures [before], removes the injection at the caret, and compares the file with [after].
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    fun doRemoveInjectionTest(@Language("kotlin") before: String, @Language("kotlin") after: String): Unit = timeoutRunBlocking {
        fixture.setCaresAboutInjection(false)

        fixture.configureByText("$testName.kt", before.trimIndent())

        withContext(Dispatchers.EDT) {
            assertTrue(UnInjectLanguageAction().isAvailable(fixture.project, fixture.editor, fixture.file))
            allowAnalysisOnEdt {
                UnInjectLanguageAction.invokeImpl(fixture.project, fixture.editor, fixture.file)
            }
        }

        fixture.checkResult(after.trimIndent())
    }

    /**
     * Configures [before], injects a file reference at the caret, and compares the file with [after].
     */
    fun doFileReferenceInjectTest(@Language("kotlin") before: String, @Language("kotlin") after: String) {
        doTest(FileReferenceInjector(), before, after)
    }

    /**
     * Configures [before], injects [injectable] at the caret with the source modification allowed, and compares the file with [after].
     */
    fun doTest(injectable: Injectable, @Language("kotlin") before: String, @Language("kotlin") after: String): Unit = timeoutRunBlocking {
        val configuration = Configuration.getProjectInstance(fixture.project).advancedConfiguration
        val allowed = configuration.isSourceModificationAllowed

        configuration.isSourceModificationAllowed = true
        try {
            fixture.configureByText("$testName.kt", before.trimIndent())
            withContext(Dispatchers.EDT) {
                InjectLanguageAction.invokeImpl(fixture.project, fixture.editor, fixture.file, injectable)
            }
            fixture.checkResult(after.trimIndent())
        }
        finally {
            configuration.isSourceModificationAllowed = allowed
        }
    }

    /**
     * Configures [before] as is, injects Kotlin at the caret, and compares the host file with [after].
     * The action applies the first fix that it offers.
     */
    fun doInjectLanguageOrReferenceTest(@Language("kotlin") before: String, @Language("kotlin") after: String): Unit = timeoutRunBlocking {
        fixture.configureByText("$testName.kt", before)

        withContext(Dispatchers.EDT) {
            InjectLanguageAction.invokeImpl(
                fixture.project,
                fixture.editor,
                fixture.file,
                Injectable.fromLanguage(KotlinLanguage.INSTANCE),
                object : FixPresenter {
                    override fun showFix(
                        editor: Editor,
                        range: TextRange,
                        pointer: SmartPsiElementPointer<PsiLanguageInjectionHost?>,
                        text: @Nls String,
                        data: Processor<in PsiLanguageInjectionHost>
                    ) {
                        data.process(pointer.getElement())
                    }
                })
        }

        val topLevelText = readAction {
            injectionFixture.assertInjectedLangAtCaret("kotlin")
            injectionFixture.topLevelFile.text
        }
        assertEquals(after, topLevelText)
    }

    /**
     * Adds a custom injection of [injectedLanguage] at the places of [pattern] in [patternLanguage] for the check.
     * Then checks the injection at the caret of [kotlinCode], and runs [additionalAsserts].
     */
    fun doAnnotationInjectionTest(
        patternLanguage: String = "java",
        injectedLanguage: String,
        pattern: String,
        @Language("kotlin") kotlinCode: String,
        additionalAsserts: () -> Unit = {}
    ) {
        val customInjection = BaseInjection(patternLanguage)
        customInjection.injectedLanguageId = injectedLanguage
        val elementPattern = customInjection.compiler.createElementPattern(
            pattern,
            "temp rule"
        )
        customInjection.setInjectionPlaces(InjectionPlace(elementPattern, true))
        try {
            Configuration.getInstance().replaceInjections(listOf(customInjection), listOf(), true)

            doInjectionPresentTest(
                kotlinCode, null,
                injectedLanguage,
                unInjectShouldBePresent = false
            )
            additionalAsserts()
        }
        finally {
            Configuration.getInstance().replaceInjections(listOf(), listOf(customInjection), true)
        }
    }

    /**
     * Runs [block] on the EDT, with the analysis allowed there.
     * Use it for a sequence whose editor state continues on the EDT, for example a fragment editor.
     */
    @OptIn(KaAllowAnalysisOnEdt::class)
    fun <T> runOnEdtWithAnalysis(block: () -> T): T = timeoutRunBlocking {
        withContext(Dispatchers.EDT) {
            allowAnalysisOnEdt(block)
        }
    }

    companion object {
        /**
         * Returns the text range from [start] to [end].
         */
        fun range(start: Int, end: Int): TextRange = TextRange.create(start, end)
    }
}
