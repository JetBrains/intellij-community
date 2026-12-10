// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.highlighter

import com.intellij.openapi.application.runReadAction
import com.intellij.psi.PsiFile
import com.intellij.psi.impl.PsiFileEx
import com.intellij.testFramework.InspectionTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndWait
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.ensureFilesResolved
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinBaseTest.TestFile
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.TestFiles
import org.jetbrains.kotlin.idea.test.configureRegistryAndRun
import org.jetbrains.kotlin.idea.test.kmp.KMPProjectDescriptorTestUtilities
import org.jetbrains.kotlin.idea.test.kmp.KMPTest
import org.jetbrains.kotlin.idea.test.kmp.KMPTestPlatform
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.idea.test.withImplicitPackagePrefix
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions.assertTrue
import java.io.File
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.createFile
import kotlin.io.path.createTempDirectory
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.io.path.readText
import kotlin.io.path.writeText

/**
 * Runs a highlighting meta-info test on [fixture], as [AbstractHighlightingMetaInfoTest] does.
 *
 * The main file holds the files of the test after `// FILE:` lines. The tester creates them in the temp directory of [fixture].
 * A `<main file>.lib` file holds the files of a library in the same form. The tester compiles them to a jar and adds the jar
 * to the module for the test. The `LIBRARY_NAME`, `WITH_SOURCES` and `COMPILER_ARGUMENTS` directives of the library configure it.
 *
 * The tester highlights the first file and compares the result with the `<main file>.<suffix>` file.
 * [highlightingFileNameSuffix] gives the suffix for the main file.
 * For a specified [testPlatform], the tester checks the platform of each file.
 * Then an expected file with the suffix of the platform replaces the expected file without it.
 *
 * The tester runs on a background thread. It runs the highlighting check on the EDT.
 * [beforeHighlighting] gets the files of the test after the tester creates them, before the highlighting check.
 */
@TestOnly
class KotlinHighlightingMetaInfoTester(
    private val fixture: CodeInsightTestFixture,
    private val testPlatform: KMPTestPlatform = KMPTestPlatform.Unspecified,
    private val highlightingFileNameSuffix: (mainFile: File) -> String = { HIGHLIGHTING_EXTENSION },
    private val beforeHighlighting: (files: List<PsiFile>) -> Unit = {},
) {
    /**
     * Runs the test of the main file [mainFilePath].
     */
    @OptIn(ExperimentalPathApi::class)
    fun doTest(mainFilePath: String) {
        val mainFile = Path(mainFilePath)
        var libraryFacility: MockLibraryFacility? = null
        var libraryDirectory: Path? = null
        try {
            val testFiles = createTestFiles(mainFile)

            val libraryFile = Path("$mainFilePath.lib")
            if (libraryFile.exists()) {
                val libraryFiles = createTestFiles(libraryFile)
                assertTrue(libraryFiles.isNotEmpty(), "No files in $libraryFile")
                val directory = createTempDirectory(prefix = mainFile.name).also { libraryDirectory = it }
                libraryFacility = createLibraryFacility(libraryFiles, directory).also { it.setUp(fixture.module) }
            }

            val virtualFiles = testFiles.map { fixture.tempDirFixture.createFile(it.name, it.content) }
            val psiFiles = runReadAction { virtualFiles.mapNotNull { it.toPsiFile(fixture.project) } }
            beforeHighlighting(psiFiles)
            checkHighlighting(mainFile.toFile(), psiFiles, testFiles.firstOrNull()?.directives ?: Directives())
        } finally {
            runAll(
                { libraryFacility?.tearDown(fixture.module) },
                { libraryDirectory?.deleteRecursively() },
            )
        }
    }

    private fun createLibraryFacility(libraryFiles: List<TestFile>, directory: Path): MockLibraryFacility {
        val directives = libraryFiles.first().directives
        val compilerArguments = directives["COMPILER_ARGUMENTS"].orEmpty()

        val sources = mutableListOf<File>()
        for (testFile in libraryFiles) {
            val path = directory.resolve(testFile.name)
            path.parent.createDirectories()

            val newFile = path.createFile()
            newFile.writeText(testFile.content)
            sources += newFile.toFile()
        }

        val libraryName = directives["LIBRARY_NAME"] ?: MockLibraryFacility.MOCK_LIBRARY_NAME
        val jarFile = directory.resolve("$libraryName.jar").createFile().toFile()

        return MockLibraryFacility(
            sources = sources,
            attachSources = "WITH_SOURCES" in directives,
            libraryName = libraryName,
            target = jarFile,
            options = compilerArguments.split(' ').map(String::trim).filter(String::isNotBlank),
        )
    }

    private fun checkHighlighting(mainFile: File, files: List<PsiFile>, globalDirectives: Directives) {
        val project = fixture.project
        val expectedHighlighting = expectedHighlightingFile(mainFile)
        val psiFile = files.first()

        runReadAction { KMPProjectDescriptorTestUtilities.validateTest(files, testPlatform) }

        val mainFileText = runReadAction { psiFile.text }
        val tools = InTextDirectivesUtils.findLinesWithPrefixesRemoved(mainFileText, AbstractHighlightingTest.TOOL_PREFIX)
        fixture.enableInspections(*InspectionTestUtil.instantiateTools(tools.toSet()).toTypedArray())

        val implicitPackagePrefix = InTextDirectivesUtils.findLineWithPrefixRemoved(mainFileText, "IMPLICIT_PACKAGE_PREFIX:")

        files.forEach {
            val fileText = runReadAction { it.text }
            if (InTextDirectivesUtils.isDirectiveDefined(fileText, "BATCH_MODE")) {
                it.putUserData(PsiFileEx.BATCH_REFERENCE_PROCESSING, true)
            }
        }

        runInEdtAndWait {
            withCustomCompilerOptions(psiFile.text, project, fixture.module) {
                configureRegistryAndRun(project, psiFile.text) {
                    val directory = psiFile.parent!!
                    directory.withImplicitPackagePrefix(implicitPackagePrefix) {
                        if (psiFile is KtFile) {
                            ensureFilesResolved(psiFile)
                        }
                        checkHighlighting(psiFile, expectedHighlighting, globalDirectives, project)
                    }
                }
            }
        }
    }

    private fun expectedHighlightingFile(mainFile: File): File {
        val expectedFile = mainFile.resolveSibling("${mainFile.name}.${highlightingFileNameSuffix(mainFile)}")
        return KMPTest.withPlatformExtension(expectedFile.toPath(), testPlatform).toFile()
    }

    private fun createTestFiles(mainFile: Path): List<TestFile> = TestFiles.createTestFiles(
        /* testFileName = */ mainFile.name.takeIf { it.endsWith("kt") || it.endsWith("kts") } ?: "single.kt",
        /* expectedText = */ mainFile.readText(),
        object : TestFiles.TestFileFactoryNoModules<TestFile>() {
            override fun create(fileName: String, text: String, directives: Directives): TestFile {
                return TestFile(fileName, text, directives)
            }
        },
    )

    companion object {
        /**
         * The default suffix of the expected file.
         */
        const val HIGHLIGHTING_EXTENSION: String = "highlighting"
    }
}
