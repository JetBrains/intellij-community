// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2

import com.intellij.codeInsight.daemon.impl.EditorTracker
import com.intellij.openapi.actionSystem.IdeActions
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.ex.FileEditorManagerEx
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import kotlinx.coroutines.runBlocking
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.KotlinRoot
import org.jetbrains.kotlin.idea.core.script.configurations.KotlinScriptService
import org.jetbrains.kotlin.idea.test.Directives
import org.jetbrains.kotlin.idea.test.KotlinBaseTest.TestFile
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.TestFiles
import org.jetbrains.kotlin.idea.test.TestMetadataUtil
import org.jetbrains.kotlin.idea.test.invalidateLibraryCache
import org.jetbrains.kotlin.psi.KtFile
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import java.io.File
import java.nio.file.Path
import kotlin.io.path.Path
import kotlin.io.path.readText

const val EXPECTED_TEXT: String = "EXPECTED_TEXT"

/**
 * Runs the tests of a Kotlin script with its imported scripts and checks "Go to Declaration" from the caret of the first script.
 *
 * The `.test` file holds the scripts. The `EXPECTED_TEXT` directive gives a text that the target editor must show.
 * The tests of a class share one project. Its module has no content root, so the test files are outside of the modules.
 */
abstract class AbstractScriptGotoDeclarationMultifileTest {
    protected val myFixture: CodeInsightTestFixture by codeInsightFixture(projectFixture, tempPathFixture())

    protected val project: Project
        get() = myFixture.project

    /**
     * The test data directory of the `@TestMetadata` annotation of the class, or the Kotlin plugin directory without it.
     */
    protected val testDataDirectory: File
        get() = File(TestMetadataUtil.getTestDataPath(javaClass))

    protected val document: Document
        get() {
            val fileEditorManager = FileEditorManager.getInstance(project) as FileEditorManagerEx
            return fileEditorManager.selectedTextEditor?.document ?: error("no document found")
        }

    @BeforeEach
    fun setUpScriptTest() {
        myFixture.testDataPath = testDataDirectory.path
        VfsRootAccess.allowRootAccess(myFixture.testRootDisposable, KotlinRoot.DIR.path)
        EditorTracker.getInstance(project)
        invalidateLibraryCache(project)
    }

    /**
     * Runs the test of [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    /**
     * Checks the scripts of the configured [files]. [globalDirectives] are the directives of the first file.
     */
    protected open fun doMultiFileTest(files: List<PsiFile>, globalDirectives: Directives) {
        val expectedText = globalDirectives[EXPECTED_TEXT]
        Assertions.assertNotNull(expectedText, "$EXPECTED_TEXT directive not found")
        expectedText ?: return

        val mainFile = files.first() as KtFile

        runInEdtAndWait {
            myFixture.configureFromExistingVirtualFile(mainFile.virtualFile)
        }

        runBlocking {
            KotlinScriptService.getInstance(project).load(mainFile.virtualFile)
        }

        runInEdtAndWait {
            myFixture.checkHighlighting()
        }

        runInEdtAndWait {
            myFixture.performEditorAction(IdeActions.ACTION_GOTO_DECLARATION)
        }

        val text = document.text
        Assertions.assertTrue(text.contains(expectedText), "Actual text:\n\n$text")
    }

    /**
     * Creates the files of the `.test` file [testDataPath] and runs [doMultiFileTest] on them.
     * A test with the `IGNORE_K2` directive must fail.
     */
    protected fun doTest(testDataPath: String) {
        val testFile = Path(testDataPath)

        IgnoreTests.runTestIfNotDisabledByFileDirective(
            testFile,
            disableTestDirective = IgnoreTests.DIRECTIVES.IGNORE_K2,
        ) {
            val subFiles: List<TestFile> = createTestFiles(testFile)

            val virtualFiles = subFiles.map { createTestFile(it) }
            val psiFiles = ReadAction.computeBlocking<List<PsiFile>, RuntimeException> {
                virtualFiles.mapNotNull { PsiManager.getInstance(project).findFile(it) }
            }
            doMultiFileTest(psiFiles, subFiles.firstOrNull()?.directives ?: Directives())
        }
    }

    private fun createTestFiles(mainFile: Path): List<TestFile> = TestFiles.createTestFiles(
        null,
        mainFile.readText(),
        object : TestFiles.TestFileFactoryNoModules<TestFile>() {
            override fun create(fileName: String, text: String, directives: Directives): TestFile {
                val linesWithoutDirectives = text.lines().filter { !it.startsWith("//") }
                return TestFile(fileName, linesWithoutDirectives.joinToString(separator = "\n"), directives)
            }
        },
    )

    private fun createTestFile(testFile: TestFile): VirtualFile {
        return myFixture.tempDirFixture.createFile(testFile.name, testFile.content)
    }

    companion object {
        private val projectFixture = projectFixture(openAfterCreation = true)

        @Suppress("unused")
        private val moduleFixture = projectFixture.moduleFixture()
    }
}