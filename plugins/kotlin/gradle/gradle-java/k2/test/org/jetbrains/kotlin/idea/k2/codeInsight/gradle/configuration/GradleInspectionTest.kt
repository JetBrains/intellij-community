// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.configuration

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ProblemDescriptorBase
import com.intellij.gradle.testFramework.annotations.TargetVersions
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingVersionsSource
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.compiler.configuration.KotlinPluginLayout
import org.jetbrains.kotlin.idea.groovy.inspections.DifferentKotlinGradleVersionInspection
import org.jetbrains.kotlin.idea.inspections.runInspection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.io.File

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@KotlinGradleImportingVersionsSource
class GradleInspectionTest4(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { it.testDataDirName = "inspections" }
    private val importing get() = kotlinGradle.importing

    @Test
    @TargetVersions("6.8.3") // Configuration method 'compile' is deprecated. The test with `implementation` is below
    fun testDifferentStdlibGradleVersion() {
        val problems = getInspectionResultFromTestDataProject()

        assertEquals(1, problems.size)
        assertEquals("Plugin version (2.0.0) is not the same as library version (2.0.20)", problems.single())
    }

    @Test
    fun testDifferentStdlibGradleVersionWithImplementation() {
        val problems = getInspectionResultFromTestDataProject()

        assertEquals(1, problems.size)
        assertEquals("Plugin version (2.0.0) is not the same as library version (2.0.20)", problems.single())
    }

    /*
    Test data for this test is not updated because kotlin-stdlib-jre7 is deprecated since 1.2.0 and should be replaced with kotlin-stdlib-jdk7.
    It looks like there is no sense to test this case against any Kotlin 2.0+.
     */
    @Test
    fun testDifferentStdlibJre7GradleVersion() {
        val problems = getInspectionResultFromTestDataProject()

        assertEquals(1, problems.size)
        assertEquals("Plugin version (1.3.20) is not the same as library version (1.3.30)", problems.single())
    }

    @Test
    fun testDifferentStdlibJdk7GradleVersion() {
        val problems = getInspectionResultFromTestDataProject()

        assertEquals(1, problems.size)
        assertEquals("Plugin version (2.0.20) is not the same as library version (2.0.0)", problems.single())
    }

    @Test
    fun testDifferentStdlibGradleVersionWithVariables() {
        val problems = getInspectionResultFromTestDataProject()

        assertEquals(1, problems.size)
        assertEquals(
            "Plugin version (${KotlinGradleImportingTestFixture.LATEST_STABLE_GRADLE_PLUGIN_VERSION}) is not the same as library version (2.0.20)",
            problems.single()
        )
    }

    @Test
    fun testDifferentKotlinGradleVersion() {
        val tool = DifferentKotlinGradleVersionInspection()
        val problems = getInspectionResultFromTestDataProject(tool)

        assertEquals(
            "Kotlin version that is used for building with Gradle (1.9.0) is not properly supported in the IDE plugin (${KotlinPluginLayout.ideCompilerVersion.languageVersion})",
            problems.single(),
            problems.joinToString(separator = "\n")
        )
    }

    @Test
    fun testNoDifferentStdlibCommonGradleVersion() {
        val problems = getInspectionResultFromTestDataProject()

        assertTrue(problems.isEmpty(), "The inspection result should be empty but contains the following elements: [$problems].")
    }

    @Test
    fun testNoDifferentStdlibJdk7GradleVersion() {
        val problems = getInspectionResultFromTestDataProject()

        assertTrue(problems.isEmpty(), "The inspection result should be empty but contains the following elements: [$problems].")
    }

    private fun getInspectionResultFromTestDataProject(explicitTool: LocalInspectionTool? = null): List<String> {
        val buildGradle = kotlinGradle.importProjectFromTestData().find { it.name == "build.gradle" }!!
        val tool = explicitTool ?: run {
            val toolName = File(buildGradle.path).readLines().find { it.startsWith(TOOL) }!!.substring(TOOL.length)
            val inspectionClass = Class.forName(toolName)
            inspectionClass.getDeclaredConstructor().newInstance() as LocalInspectionTool
        }

        return getInspectionResult(tool, buildGradle)
    }

    private fun getInspectionResult(tool: LocalInspectionTool, file: VirtualFile): List<String> {
        val resultRef = Ref<List<String>>()
        runInEdtAndWait {
            run {
                val presentation = runInspection(tool, importing.project, listOf(file))

                val foundProblems = presentation.problemElements
                    .values
                    .filterIsInstance<ProblemDescriptorBase>()
                    .map { it.descriptionTemplate }

                resultRef.set(foundProblems)
            }
        }

        return resultRef.get()
    }


    companion object {
        private const val TOOL = "// TOOL: "
    }
}
