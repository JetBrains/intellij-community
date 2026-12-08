// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.inspections

import com.intellij.codeInspection.ex.EntryPointsManagerBase
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiFile
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import org.jdom.Document
import org.jdom.input.SAXBuilder
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.configureCodeStyleAndRun
import org.jetbrains.kotlin.idea.base.test.formatter.FormatSettingsUtil
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestFixtureExtension
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.util.application.executeWriteCommand
import org.jetbrains.plugins.groovy.GroovyFileType
import java.io.File

/**
 * Runs a global inspection test on [fixture].
 *
 * The options file of a test names the inspection class with [inspectionClassDirective]. Its directory holds `expected.xml`,
 * and the parent directory holds the source files. The `.after` files of the `inspectionData` directory hold the results of the fixes.
 *
 * The parameters configure the test:
 * - With [forceUsePackageFolder], a Kotlin file goes to the directory of its package (a workaround for IDEA-176033).
 * - [configExtra] gets the source files and the options text before the inspection runs. It runs on the EDT.
 * - [processKotlinScriptIfNeeded] gets each source file after the configuration.
 *
 * Call [addEntryPointAnnotation] before each test and [removeEntryPointAnnotation] after it.
 */
class KotlinInspectionTester(
    private val fixture: JavaCodeInsightTestFixture,
    private val forceUsePackageFolder: Boolean = false,
    private val inspectionClassDirective: String = "// INSPECTION_CLASS: ",
    private val configExtra: (psiFiles: List<PsiFile>, options: String) -> Unit = { _, _ -> },
    private val processKotlinScriptIfNeeded: (psiFile: PsiFile) -> Unit = {},
) {
    /**
     * Runs the test of the options file [path].
     */
    fun doTest(path: String) {
        val project = fixture.project
        val optionsFile = File(path)
        val options = FileUtil.loadFile(optionsFile, true)

        val inspectionClass = Class.forName(
            InTextDirectivesUtils.findStringWithPrefixes(options, inspectionClassDirective)
                ?: error("Not found line with directive $inspectionClassDirective")
        )

        val fixtureClasses = InTextDirectivesUtils.findListWithPrefixes(options, "// FIXTURE_CLASS: ")

        withCustomCompilerOptions(options, project, fixture.module) {
            val inspectionsTestDir = optionsFile.parentFile!!
            val srcDir = inspectionsTestDir.parentFile!!

            val settingsFile = File(inspectionsTestDir, "settings.xml")
            val settingsElement = if (settingsFile.exists()) {
                (SAXBuilder().build(settingsFile) as Document).rootElement
            } else {
                null
            }

            with(fixture) {
                testDataPath = srcDir.path

                val afterFiles = srcDir.listFiles { it -> it.name == "inspectionData" }
                    ?.single()
                    ?.listFiles { it -> it.extension == "after" }
                    ?: emptyArray()

                val psiFiles = srcDir.walkTopDown().onEnter { it.name != "inspectionData" }.mapNotNull { file ->
                    when {
                        file.isDirectory -> null
                        file.extension == "kt" -> {
                            val text = FileUtil.loadFile(file, true)

                            val shouldBeIgnored =
                                InTextDirectivesUtils.isDirectiveDefined(text, IgnoreTests.DIRECTIVES.IGNORE_K2)
                            if (shouldBeIgnored) return@mapNotNull null

                            val fileText =
                                if (text.lines().any { it.startsWith("package") })
                                    text
                                else
                                    "package ${file.nameWithoutExtension};$text"
                            if (forceUsePackageFolder) {
                                val packageName = fileText.substring(
                                    "package".length,
                                    fileText.indexOfAny(charArrayOf(';', '\n')),
                                ).trim()
                                val projectFileName = packageName.replace('.', '/') + "/" + file.name
                                addFileToProject(projectFileName, fileText)
                            } else {
                                configureByText(file.name, fileText)!!
                            }
                        }

                        file.extension == "gradle" -> {
                            val text = FileUtil.loadFile(file, true)
                            val kgpArtifactVersion = KotlinPluginLayout.standaloneCompilerVersion.artifactVersion
                            val fileText = text.replace("\$PLUGIN_VERSION", kgpArtifactVersion)
                            configureByText(file.name, fileText)!!
                        }

                        else -> {
                            val filePath = file.relativeTo(srcDir).invariantSeparatorsPath
                            configureByFile(filePath)
                        }
                    }
                }.toList()

                psiFiles.forEach { processKotlinScriptIfNeeded(it) }

                configureCodeStyleAndRun(
                    project,
                    configurator = { FormatSettingsUtil.createConfigurator(options, it).configureSettings() }
                ) {
                    configureRegistryAndRun(project, options) {
                        try {
                            runInEdtAndWait {
                                fixtureClasses.forEach { TestFixtureExtension.loadFixture(it, fixture.module) }
                            }

                            val presentation = runInEdtAndGet {
                                configExtra(psiFiles, options)

                                runInspection(
                                    inspectionClass, project,
                                    settings = settingsElement,
                                    files = psiFiles.map { it.virtualFile!! }, withTestDir = inspectionsTestDir.path,
                                )
                            }

                            if (afterFiles.isNotEmpty()) {
                                runInEdtAndWait {
                                    presentation.problemDescriptors.forEach { problem ->
                                        problem.fixes?.forEach { quickFix ->
                                            project.executeWriteCommand(quickFix.name, quickFix.familyName) {
                                                quickFix.applyFix(project, problem)
                                            }
                                        }
                                    }
                                }

                                for (filePath in afterFiles) {
                                    val kotlinFile = psiFiles.first { filePath.name == it.name + ".after" }
                                    KotlinTestUtils.assertEqualsToFile(filePath, runReadAction { kotlinFile.text })
                                }
                            }
                        } finally {
                            runInEdtAndWait {
                                fixtureClasses.forEach { TestFixtureExtension.unloadFixture(it) }
                            }
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val ENTRY_POINT_ANNOTATION: String = "test.anno.EntryPoint"

        /** Adds [ENTRY_POINT_ANNOTATION] to the entry point annotations of [project]. */
        fun addEntryPointAnnotation(project: Project) {
            EntryPointsManagerBase.getInstance(project).ADDITIONAL_ANNOTATIONS.add(ENTRY_POINT_ANNOTATION)
        }

        /** Removes [ENTRY_POINT_ANNOTATION] from the entry point annotations of [project]. */
        fun removeEntryPointAnnotation(project: Project) {
            EntryPointsManagerBase.getInstance(project).ADDITIONAL_ANNOTATIONS.remove(ENTRY_POINT_ANNOTATION)
        }

        /** Associates the `gradle` extension with the Groovy file type. The association stays after the test. */
        fun registerGradlePlugin() {
            runInEdtAndWait {
                runWriteAction { FileTypeManager.getInstance().associateExtension(GroovyFileType.GROOVY_FILE_TYPE, "gradle") }
            }
        }
    }
}
