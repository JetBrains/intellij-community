// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package org.jetbrains.kotlin.idea.debugger.test

import com.intellij.execution.filters.FileHyperlinkInfo
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.psi.search.GlobalSearchScope
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.codegen.forTestCompile.ForTestCompileRuntime
import org.jetbrains.kotlin.idea.core.util.toVirtualFile
import org.jetbrains.kotlin.idea.debugger.core.InlineFunctionHyperLinkInfo
import org.jetbrains.kotlin.idea.debugger.core.KotlinExceptionFilterFactory
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinLightProjectDescriptor
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectDescriptorFromFileDirective
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader

abstract class AbstractKotlinExceptionFilterTest {
    private companion object {
        val MOCK_LIBRARY_SOURCES = IDEA_TEST_DATA_DIR.resolve("debugger/mockLibraryForExceptionFilter")

        val projectFixture = kotlinProjectFixture()
    }

    // The test data of a test is a directory. The main file of the test is the file with the directory name in it.
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture, descriptorForMainFile = { testDir ->
        kotlinProjectDescriptorFromFileDirective(File(testDir, "${testDir.name}.kt"), KotlinLightProjectDescriptor.INSTANCE)
    })

    private val project
        get() = myFixture.project

    private val module
        get() = myFixture.module

    private lateinit var mockLibraryFacility: MockLibraryFacility

    private fun dataFile(): File {
        val testName = myFixture.getTestName(true)
        return File(myFixture.testDataPath, "$testName/$testName.kt")
    }

    /**
     * Runs [doTest] for [testDataFilePath] relative to the `@TestRoot` of the generated class.
     * The generated `@Test` methods call it.
     */
    protected fun runTest(testDataFilePath: String) {
        KotlinTestUtils.runTest({ doTest(it) }, javaClass, testDataFilePath)
    }

    @BeforeEach
    fun setUpMockLibrary() {
        val mainFile = dataFile()
        val testDir = mainFile.parentFile ?: error("Invalid test directory")

        val fileText = FileUtil.loadFile(mainFile, true)
        val extraOptions = InTextDirectivesUtils.findListWithPrefixes(fileText, "// !LANGUAGE: ").map { "-XXLanguage:$it" }

        mockLibraryFacility = MockLibraryFacility(
            sources = listOf(MOCK_LIBRARY_SOURCES, testDir),
            options = extraOptions
        )

        mockLibraryFacility.setUp(module)
    }

    @AfterEach
    fun tearDownMockLibrary() {
        if (::mockLibraryFacility.isInitialized) {
            mockLibraryFacility.tearDown(module)
        }
    }

    protected fun doTest(unused: String) {
        val mainFile = dataFile()
        val testDir = mainFile.parentFile ?: error("Invalid test directory")

        val fileText = FileUtil.loadFile(mainFile, true)

        val mainClass = InTextDirectivesUtils.stringWithDirective(fileText, "MAIN_CLASS")
        val prefix = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// PREFIX: ") ?: "at"

        val stackTraceElement = getStackTraceElement(mainClass)
        val stackTraceString = stackTraceElement.toString()
        val text = "$prefix $stackTraceString"

        val filter = KotlinExceptionFilterFactory().create(GlobalSearchScope.allScope(project))
        var result = runReadActionBlocking { filter.applyFilter(text, text.length) } ?: throw AssertionError("Couldn't apply filter to $stackTraceElement")

        if (InTextDirectivesUtils.isDirectiveDefined(fileText, "SMAP_APPLIED")) {
            val info = result.firstHyperlinkInfo as FileHyperlinkInfo
            val descriptor = runReadActionBlocking { info.descriptor!! }

            val file = descriptor.file
            val line = descriptor.line + 1

            val newStackString = stackTraceString
                .replace(mainFile.name, file.name)
                .replace(Regex(":\\d+\\)"), ":$line)")

            val newText = "$prefix $newStackString"
            result = runReadActionBlocking { filter.applyFilter(newText, newText.length) } ?: throw AssertionError("Couldn't apply filter to $stackTraceElement")
        }

        val info = result.firstHyperlinkInfo as FileHyperlinkInfo

        val descriptor = runReadActionBlocking {
            if (InTextDirectivesUtils.isDirectiveDefined(fileText, "NAVIGATE_TO_CALL_SITE")) {
                (info as? InlineFunctionHyperLinkInfo)?.callSiteDescriptor
            } else {
                info.descriptor
            }
        }

        if (descriptor == null) {
            throw AssertionError("`$stackTraceString` did not resolve to an inline function call")
        }

        val expectedFileName = InTextDirectivesUtils.findStringWithPrefixes(fileText, "// FILE: ")!!
        val expectedVirtualFile = File(testDir, expectedFileName).toVirtualFile()
            ?: File(MOCK_LIBRARY_SOURCES, expectedFileName).toVirtualFile()
            ?: throw AssertionError("Couldn't find file: name = $expectedFileName")
        val expectedLineNumber = InTextDirectivesUtils.getPrefixedInt(fileText, "// LINE: ") ?: error("Line directive not found")

        val expectedOffset = runReadActionBlocking {
            val document = FileDocumentManager.getInstance().getDocument(expectedVirtualFile)!!
            document.getLineStartOffset(expectedLineNumber - 1)
        }

        val expectedLocation = "$expectedFileName:$expectedOffset"
        val actualLocation = descriptor.file.name + ":" + descriptor.offset
        assertEquals(expectedLocation, actualLocation, "Wrong result for line $stackTraceElement")
    }

    private fun getStackTraceElement(mainClass: String): StackTraceElement {
        val libraryRoots = ModuleRootManager.getInstance(module).orderEntries().runtimeOnly().withoutSdk()
            .classesRoots.map { VfsUtilCore.virtualToIoFile(it).toURI().toURL() }

        val classLoader = URLClassLoader(libraryRoots.toTypedArray(), ForTestCompileRuntime.runtimeJarClassLoader())

        return try {
            val clazz = classLoader.loadClass(mainClass)
            clazz.getMethod("box").invoke(null)
            throw AssertionError("class $mainClass should have box() method and throw exception")
        } catch (e: InvocationTargetException) {
            e.targetException.stackTrace[0]
        }
    }
}
