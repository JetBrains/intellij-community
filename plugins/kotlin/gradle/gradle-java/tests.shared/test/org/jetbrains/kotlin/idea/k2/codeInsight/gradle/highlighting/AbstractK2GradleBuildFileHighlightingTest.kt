// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.k2.codeInsight.gradle.highlighting

import com.intellij.gradle.testFramework.jvm.JavaVersionRestriction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture.Companion.GRADLE_TO_KGP_VERSION
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.KotlinGradleImportingTestFixture.Companion.LATEST_STABLE_GRADLE_PLUGIN_VERSION
import org.jetbrains.kotlin.idea.codeInsight.gradle.fixtures.kotlinGradleImportingFixture
import org.jetbrains.kotlin.idea.highlighter.checkHighlighting
import org.jetbrains.kotlin.idea.highlighting.KotlinProblemHighlightFilter
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.KotlinTestUtils.parseDirectives
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Path
import java.util.function.Consumer
import java.util.function.Function
import kotlin.io.path.pathString
import kotlin.io.path.relativeTo

/**
 * The base of the generated highlighting tests of Gradle build scripts.
 * Each generated class gives the Gradle version of its test data group.
 */
abstract class AbstractK2GradleBuildFileHighlightingTest(gradleVersion: String) {

    private val kotlinGradle by kotlinGradleImportingFixture(gradleVersion) { options ->
        options.testDataDirName = "highlighting"
        options.importing = Consumer { importing ->
            // Not to depend on JDK11_HOME variable
            importing.requireJdkHome = Function { it.requireDefaultJdkHome(JavaVersionRestriction.NO) }
        }
    }
    private val importing get() = kotlinGradle.importing

    private val outputFileExt = ".highlighting.k2"

    /**
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(filePath: String) {
        // TODO: the value of these tests to be revisited
        if (true) return

        val gradleVersion = importing.gradleVersion
        print("Looking for compatible KGP version for $gradleVersion ... ")

        var kgpVersion = GRADLE_TO_KGP_VERSION[gradleVersion]
        println("it's $kgpVersion")

        if (kgpVersion == null) {
            kgpVersion = LATEST_STABLE_GRADLE_PLUGIN_VERSION
            println("Using LATEST_STABLE_GRADLE_PLUGIN_VERSION = $LATEST_STABLE_GRADLE_PLUGIN_VERSION")
        }

        val gradleKtsFiles = kotlinGradle.configureByFiles(mapOf("kotlin_plugin_version" to kgpVersion))
            .filter { "kts" == it.extension }
            .also { check(it.isNotEmpty()) { "No .kts files detected for $filePath" } }

        println("Detected .kts files: ${gradleKtsFiles.relativeToProjectRoot()}")
        withHighLightingFilterChecked(gradleKtsFiles.first()) {
            importing.importProject()
        }

        gradleKtsFiles.forEach {
            checkHighlighting(it)
        }
    }

    private fun withHighLightingFilterChecked(file: VirtualFile, block: () -> Unit) = runBlocking {
        val psiFile = readAction {
            PsiManager.getInstance(importing.project).findFile(file) as? KtFile
                ?: error("Couldn't get PSI for $file")
        }

        val highlightFilter = KotlinProblemHighlightFilter()

        val highlightBefore = readAction { highlightFilter.shouldHighlight(psiFile) }
        assertFalse(highlightBefore, "Script shouldn't be highlighted before the import is over")

        block.invoke()

        val highlightAfter = readAction { highlightFilter.shouldHighlight(psiFile) }
        assertTrue(highlightAfter, "Script should be highlighted after the import is over")
    }

    private fun Path.relativeToProjectRoot(): String =
        relativeTo(importing.projectRoot.toNioPath()).pathString

    private fun VirtualFile.relativeToProjectRoot(): String =
        toNioPath().relativeToProjectRoot()

    private fun List<VirtualFile>.relativeToProjectRoot(): List<String> =
        map { it.relativeToProjectRoot() }

    private fun checkHighlighting(file: VirtualFile) {
        runInEdtAndWait {
            runReadAction {
                val psiFile = PsiManager.getInstance(importing.project).findFile(file) as? KtFile
                    ?: error("Couldn't find psiFile for virtual file: ${file.canonicalPath}")

                val ktsFileUnderTest = File(kotlinGradle.testDataDirectory(), file.relativeToProjectRoot())
                val ktsFileHighlighting = ktsFileUnderTest.resolveSibling("${ktsFileUnderTest.path}$outputFileExt")
                val directives = parseDirectives(ktsFileUnderTest.readText())

                checkHighlighting(psiFile, ktsFileHighlighting, directives, importing.project, highlightWarnings = true)
            }
        }
    }
}