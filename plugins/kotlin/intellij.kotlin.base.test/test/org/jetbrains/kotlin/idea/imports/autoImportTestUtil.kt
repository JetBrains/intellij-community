// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.imports

import com.intellij.codeInsight.daemon.ReferenceImporter
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codeInsight.AbstractKotlinReferenceImporter
import org.jetbrains.kotlin.idea.codeInsight.KotlinAutoImportsFilter
import org.jetbrains.kotlin.idea.codeInsight.KotlinCodeInsightSettings
import org.jetbrains.kotlin.idea.formatter.kotlinCustomSettings
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.KotlinWithJdkAndRuntimeLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.name.FqName
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Returns the main file `<name>/<name>.kt` of the auto-import test directory [testDir].
 */
@TestOnly
fun autoImportTestMainFile(testDir: File): File = File(testDir, "${testDir.name}.kt")

/**
 * Returns the descriptor of the auto-import test directory [testDir]: the directives of its main file select it.
 * Without a directive, it is [KotlinWithJdkAndRuntimeLightProjectDescriptor].
 */
@TestOnly
fun autoImportTestDescriptor(testDir: File): LightProjectDescriptor =
    kotlinProjectDescriptorFromFileDirective(autoImportTestMainFile(testDir), KotlinWithJdkAndRuntimeLightProjectDescriptor.getInstance())

/**
 * Enables the auto-import on the fly when [withAutoImport] is `true`. It is the setup of [doAutoImportTest] without a filter.
 */
@TestOnly
fun setupPlainAutoImportEnvironment(settings: KotlinCodeInsightSettings, withAutoImport: Boolean, disposable: Disposable) {
    settings.addUnambiguousImportsOnTheFly = withAutoImport
}

/**
 * Disables the auto-import on the fly, and registers a [KotlinAutoImportsFilter] and a [ReferenceImporter] for the test.
 * When [withAutoImport] is `true`, the filter forces the auto-import and prefers `a.b.AmbiguousClazzForFilter`.
 */
@TestOnly
fun setupFilteringAutoImportEnvironment(settings: KotlinCodeInsightSettings, withAutoImport: Boolean, disposable: Disposable) {
    // KotlinAutoImportsFilter.forceAutoImportForFile() should work even if addUnambiguousImportsOnTheFly is disabled:
    settings.addUnambiguousImportsOnTheFly = false

    KotlinAutoImportsFilter.EP_NAME.point.registerExtension(KotlinAutoImportsFilterImpl(isEnabled = withAutoImport), disposable)
    ReferenceImporter.EP_NAME.point.registerExtension(TestReferenceImporterImpl(isEnabled = withAutoImport), disposable)
}

/**
 * Runs the auto-import test of the directory [testPath] on [fixture], which has the module of [descriptor].
 *
 * The test adds the files of the directory to the project, and configures the main file `<name>.kt`.
 * Then it highlights the file with [setupAutoImportEnvironment], which may change the PSI, and compares the result with `<name>.kt.after`.
 * With the `// WITHOUT_AUTO_IMPORT` directive, the file must not change.
 * The directives set the compiler options, the libraries, `// WITH_STDLIB`, `// NAME_COUNT_TO_USE_STAR_IMPORT:` and `// RUN_COUNT:`.
 * A test file with `IGNORE_K2` must fail.
 */
@TestOnly
fun doAutoImportTest(
    fixture: CodeInsightTestFixture,
    testPath: String,
    descriptor: LightProjectDescriptor,
    setupAutoImportEnvironment: (KotlinCodeInsightSettings, Boolean, Disposable) -> Unit,
) {
    val mainFile = autoImportTestMainFile(File(testPath)).also { check(it.exists()) { "$it should exist" } }
    val disableTestDirective = IgnoreTests.DIRECTIVES.IGNORE_K2

    IgnoreTests.runTestIfNotDisabledByFileDirective(mainFile.toPath(), disableTestDirective) {
        val base = mainFile.parentFile
        val afterFile = File(base, mainFile.name + ".after").also { check(it.exists()) { "$it should exist" } }

        base.walkTopDown()
            .filter { it.isFile && (it != mainFile && it != afterFile) }
            .forEach {
                val name = FileUtil.toSystemIndependentName(FileUtil.getRelativePath(base, it)!!)
                val loadFile = FileUtil.loadFile(it, true)
                fixture.addFileToProject(name, loadFile)
            }

        val originalText = FileUtil.loadFile(mainFile, true)
        val project = fixture.project
        val file = fixture.configureByText(mainFile.name, originalText)
        // The auto-import changes only a file with an undoable change in its editor, see CanISilentlyChange.
        // The JUnit 3 light fixture created the file in a command. Here the test touches the document in a command.
        touchDocument(fixture)
        val module = fixture.module

        val withAutoImport = InTextDirectivesUtils.findStringWithPrefixes(originalText, "// WITHOUT_AUTO_IMPORT") == null

        withCustomCompilerOptions(originalText, project, module) {
            val settings = KotlinCodeInsightSettings.getInstance()
            val oldValue = settings.addUnambiguousImportsOnTheFly
            val addKotlinRuntime = InTextDirectivesUtils.findStringWithPrefixes(originalText, "// WITH_STDLIB") != null
            timeoutRunBlocking(timeout = 1.minutes) {
                withContext(Dispatchers.EDT) {
                    ConfigLibraryUtil.configureLibrariesByDirective(module, originalText)
                    if (addKotlinRuntime) {
                        ConfigLibraryUtil.configureKotlinRuntimeAndSdk(module, descriptor.sdk!!)
                    }
                }

                try {
                    setupAutoImportEnvironment(settings, withAutoImport, fixture.testRootDisposable)

                    val nameCountToUseStarImport = InTextDirectivesUtils.getPrefixedInt(originalText, "// NAME_COUNT_TO_USE_STAR_IMPORT:")
                    val runCount = InTextDirectivesUtils.getPrefixedInt(originalText, "// RUN_COUNT:") ?: 1

                    nameCountToUseStarImport?.let { readAction { (file as KtFile).kotlinCustomSettings }.NAME_COUNT_TO_USE_STAR_IMPORT = it }
                    withContext(Dispatchers.EDT) {
                        repeat(runCount) {
                            // same as myFixture.doHighlighting() but allow to change PSI during highlighting (due to addUnambiguousImportsOnTheFly)
                            CodeInsightTestFixtureImpl.instantiateAndRun(
                                fixture.file,
                                fixture.editor, intArrayOf(),
                                /* canChange */ true
                            )
                        }
                    }
                    DaemonCodeAnalyzerImpl.waitForLazyQuickFixesUnderCaret(project, fixture.editor)
                } finally {
                    withContext(Dispatchers.EDT) {
                        ConfigLibraryUtil.unconfigureLibrariesByDirective(module, originalText)

                        if (addKotlinRuntime) {
                            ConfigLibraryUtil.unConfigureKotlinRuntimeAndSdk(module, descriptor.sdk!!)
                        }
                    }
                    settings.addUnambiguousImportsOnTheFly = oldValue
                }
            }
        }

        val expectedResult = if (withAutoImport) {
            FileUtil.loadFile(afterFile, true)
        } else {
            originalText
        }

        fixture.checkResult(expectedResult)
    }
}

/**
 * Inserts a space at the start of the document of [fixture] and deletes it, in a command. The document text stays the same.
 */
private fun touchDocument(fixture: CodeInsightTestFixture) {
    WriteCommandAction.runWriteCommandAction(fixture.project) {
        val document = fixture.editor.document
        document.insertString(0, " ")
        document.deleteString(0, 1)
    }
}

private class KotlinAutoImportsFilterImpl(val isEnabled: Boolean) : KotlinAutoImportsFilter {
    override fun forceAutoImportForElement(file: KtFile, suggestions: Collection<FqName>): Boolean = isEnabled

    override fun filterSuggestions(suggestions: Collection<FqName>): Collection<FqName> =
        suggestions.filter { it.asString() == "a.b.AmbiguousClazzForFilter" }.ifEmpty { suggestions }
}

private class TestReferenceImporterImpl(val isEnabled: Boolean) : AbstractKotlinReferenceImporter() {
    override fun isEnabledFor(file: KtFile): Boolean = isEnabled
    override val enableAutoImportFilter: Boolean = true
}
