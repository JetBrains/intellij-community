// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.j2k

import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.components.service
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.invalidateCaches
import java.io.File
import kotlin.time.Duration.Companion.minutes

/**
 * Creates a [JavaToKotlinMultiFileConverterTester] on [codeInsightFixture] for one test.
 *
 * The fixture adds a `java.lang.Record` class to the module. After the test, it invalidates the K2 caches of the project.
 */
@TestOnly
fun javaToKotlinMultiFileConverterFixture(
    codeInsightFixture: TestFixture<JavaCodeInsightTestFixture>,
): TestFixture<JavaToKotlinMultiFileConverterTester> = testFixture("javaToKotlinMultiFileConverterFixture") {
    val fixture = codeInsightFixture.init()
    fixture.addJavaLangRecordClass()
    initialized(JavaToKotlinMultiFileConverterTester(fixture)) {
        fixture.project.invalidateCaches()
    }
}

/**
 * Runs a J2K test of all the Java files of one directory on [fixture].
 *
 * The tester converts the Java files of the directory together, and compares each result with its `.kt` file.
 * The files of the `external` subdirectory are not converted. The tester compares each of them with its `.expected` file.
 *
 * The tester runs on a background thread. The conversion runs in a coroutine with a timeout of 2 minutes.
 */
@TestOnly
class JavaToKotlinMultiFileConverterTester internal constructor(private val fixture: JavaCodeInsightTestFixture) {
    private val project get() = fixture.project

    /**
     * Runs the test of the directory [dirPath].
     */
    fun doTest(dirPath: String) {
        val directory = File(dirPath)
        val filesToConvert = directory.listFiles { _, name -> name.endsWith(".java") }!!.sortedBy { it.name }
        val firstFile = filesToConvert.first()

        IgnoreTests.runTestIfNotDisabledByFileDirective(firstFile.toPath(), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            withCustomCompilerOptions(firstFile.readText(), project, fixture.module) {
                doTest(directory, filesToConvert)
            }
        }
    }

    private fun doTest(directory: File, filesToConvert: List<File>) {
        val psiManager = PsiManager.getInstance(project)

        val psiFilesToConvert = filesToConvert.map { javaFile ->
            val virtualFile = fixture.addTestFile(javaFile, dirName = "test")
            runReadAction { psiManager.findFile(virtualFile) as PsiJavaFile }
        }

        val externalFiles = File(directory.absolutePath + File.separator + "external")
            .takeIf { it.exists() }
            ?.listFiles { _, name ->
                name.endsWith(".java") || name.endsWith(".kt")
            }.orEmpty()

        val externalPsiFiles = externalFiles.map { file ->
            val virtualFile = fixture.addTestFile(file, dirName = "test")
            val psiFile = runReadAction { psiManager.findFile(virtualFile)!! }
            assert(psiFile is PsiJavaFile || psiFile is KtFile)
            psiFile
        }

        timeoutRunBlocking(2.minutes) {
            project.service<JavaToKotlinService>().convert(psiFilesToConvert, fixture.module)
        }

        val resultFiles = runReadAction {
            psiFilesToConvert.map { f ->
                f.containingDirectory.findFile(f.name.replace(".java", ".kt")) as KtFile
            }
        }

        fun expectedResultFile(i: Int) = File(filesToConvert[i].path.replace(".java", ".kt"))

        for ((i, kotlinFile) in resultFiles.withIndex()) {
            val expectedFile = expectedResultFile(i)
            val actualText = runReadAction { getK2FileTextWithErrors(kotlinFile) }
            KotlinTestUtils.assertEqualsToFile(expectedFile, actualText)
        }

        for ((externalFile, externalPsiFile) in externalFiles.zip(externalPsiFiles)) {
            val expectedFile = File(externalFile.path + ".expected")
            val resultText = runReadAction {
                when (externalPsiFile) {
                    is KtFile -> getK2FileTextWithErrors(externalPsiFile)
                    else -> externalPsiFile.text
                }
            }
            KotlinTestUtils.assertEqualsToFile(expectedFile, resultText)
        }
    }
}
