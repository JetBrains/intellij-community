// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.coverage

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.psi.KtFile
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.Comparator
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

abstract class AbstractKotlinCoverageOutputFilesTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    private fun doTest(path: String) {
        val testFile = File(path)
        val kotlinFile = myFixture.configureByFile(testFile.name) as KtFile
        val outDirPath = Files.createTempDirectory("coverageTestOut")
        val jarPath = Files.createTempFile("coverageTestOut", ".jar")

        try {
            val classesFile = File(testFile.parent, testFile.nameWithoutExtension + ".classes.txt")
            val expectedFile = File(testFile.parent, testFile.nameWithoutExtension + ".expected.txt")

            for (line in Files.readAllLines(classesFile.toPath())) {
                createEmptyFile(outDirPath, line)
            }

            val outDir = VirtualFileManager.getInstance().refreshAndFindFileByUrl(VfsUtilCore.pathToUrl(outDirPath.toString()))!!
            assertGeneratedClassNames(outDir, kotlinFile, expectedFile)

            createJarFromDirectory(outDirPath, jarPath)
            val jarRootUrl = "jar://" + jarPath.toString().replace('\\', '/') + "!/"
            val jarRoot = VirtualFileManager.getInstance().refreshAndFindFileByUrl(jarRootUrl)!!
            assertGeneratedClassNames(jarRoot, kotlinFile, expectedFile)
        } finally {
            deleteRecursively(outDirPath)
            Files.deleteIfExists(jarPath)
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}

private fun assertGeneratedClassNames(outputRoot: VirtualFile, kotlinFile: KtFile, expectedFile: File) {
    val actualClasses = runReadActionBlocking { KotlinCoverageExtension.collectGeneratedClassQualifiedNames(outputRoot, kotlinFile) }
    KotlinTestUtils.assertEqualsToFile(expectedFile, actualClasses.sortedBy { it.replace('$', '.') }.joinToString("\n"))
}

private fun createJarFromDirectory(sourceDir: Path, targetJar: Path) {
    JarOutputStream(Files.newOutputStream(targetJar)).use { output ->
        Files.walk(sourceDir).use { paths ->
            paths
                .filter { Files.isRegularFile(it) }
                .forEach { file ->
                    val relativePath = sourceDir.relativize(file).toString().replace('\\', '/')
                    output.putNextEntry(JarEntry(relativePath))
                    Files.copy(file, output)
                    output.closeEntry()
                }
        }
    }
}

private fun createEmptyFile(dir: Path, relativePath: String) {
    val file = dir.resolve(relativePath)
    Files.createDirectories(file.parent)
    Files.createFile(file)
}

private fun deleteRecursively(path: Path) {
    if (!Files.exists(path)) return
    Files.walk(path).use { children ->
        children.sorted(Comparator.reverseOrder()).forEach { Files.deleteIfExists(it) }
    }
}
