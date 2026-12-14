// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.k2.highlighting

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerImpl
import com.intellij.codeInsight.daemon.impl.analysis.FileHighlightingSetting
import com.intellij.codeInsight.daemon.impl.analysis.HighlightingSettingsPerFile
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.PsiManager
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.io.URLUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.kotlin.idea.artifacts.TestKotlinArtifacts
import org.jetbrains.kotlin.idea.base.test.TestRoot
import org.jetbrains.kotlin.idea.jvmDecompiler.KotlinBytecodeDecompiler
import org.jetbrains.kotlin.idea.jvmDecompiler.KotlinBytecodeDecompilerTask
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.TagsTestDataUtil
import org.jetbrains.kotlin.idea.test.addRoot
import org.jetbrains.kotlin.idea.test.kotlinLightCodeInsightFixture
import org.jetbrains.kotlin.idea.test.kotlinProjectFixture
import org.jetbrains.kotlin.idea.test.withCustomCompilerOptions
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.TestMetadata
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import java.io.File
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import kotlin.io.path.absolutePathString
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.time.Duration.Companion.minutes

@TestApplication
@TestRoot("idea/tests")
@TestDataPath($$"$PROJECT_ROOT/community/plugins/kotlin/idea/tests")
@TestMetadata("testData/highlighter/compiled")
class CompiledFilesHighlightingTest {
    private val myFixture by kotlinLightCodeInsightFixture(projectFixture)

    private lateinit var fileName: String

    @BeforeEach
    fun findFileName(testInfo: TestInfo) {
        fileName = testInfo.testMethod.get().getAnnotation(TestMetadata::class.java).value
    }

    // KTIJ-38501
    @Test
    @TestMetadata("default/linkdata/package_kotlin.collections/26_collections.knm")
    fun testKotlinCollectionsGroupingKtKotlinMetadata(): Unit = timeoutRunBlocking(1.minutes) {
        doTestWithLibraryFile(
            TestKotlinArtifacts.kotlinStdlibCommon,
            FileHighlightingSetting.SKIP_INSPECTION
        )
    }

    // KTIJ-38501
    @Test
    @TestMetadata("kotlin/time/TimeSource.class")
    fun testKotlinTimeTimeSourceClass(): Unit = timeoutRunBlocking(1.minutes) {
        doTestWithLibraryFile(
            TestKotlinArtifacts.kotlinStdlib,
            FileHighlightingSetting.SKIP_INSPECTION
        )
    }

    // KTIJ-38501
    @Test
    @TestMetadata("default/linkdata/package_kotlin.io/0_io.knm")
    fun testKotlinNativeLinkdataPackageKotlinIO0ioKnm(): Unit = timeoutRunBlocking(1.minutes) {
        doTestWithLibraryFile(
            TestKotlinArtifacts.kotlinStdlibNative,
            FileHighlightingSetting.SKIP_INSPECTION
        )
    }

    // KTIJ-38502
    @TestMetadata("commonMain/kotlin/annotations/OptIn.kt")
    fun _testDecompiledCodeKotlinAnnotationsOptInKt(): Unit = timeoutRunBlocking(1.minutes) {
        withLibrary(TestKotlinArtifacts.kotlinStdlib) {
            doTestWithLibraryFile(TestKotlinArtifacts.kotlinStdlibCommonSources, FileHighlightingSetting.SKIP_HIGHLIGHTING) {
                val file = PsiManager.getInstance(myFixture.project).findFile(it) ?: error("unable to locate PSI for $it")
                val ktFile = file as? KtFile ?: error("file expected to be KtFile")

                val decompiledText =
                    ReadAction.nonBlocking(Callable<String?> { KotlinBytecodeDecompiler.decompile(ktFile) })
                        .submit(AppExecutorUtil.getAppExecutorService())
                        .blockingGet(10, TimeUnit.SECONDS)
                        ?: error("Cannot decompile file $ktFile")

                KotlinBytecodeDecompilerTask(ktFile).generateDecompiledVirtualFile(decompiledText)
            }
        }
    }

    private suspend fun doTestWithLibraryFile(
        libraryFile: Path,
        expectedHighlightingSetting: FileHighlightingSetting,
        expectedDuplicatedHighlighting: Boolean = false,
        openFileAction: (VirtualFile) -> VirtualFile = { it }
    ) {
        val project = myFixture.project
        val libraryExtension = libraryFile.extension
        val libraryVirtualFile =
            if (libraryExtension == "jar" || libraryExtension == "klib") {
                StandardFileSystems.jar().findFileByPath(libraryFile.absolutePathString() + URLUtil.JAR_SEPARATOR)
            } else {
                VirtualFileManager.getInstance().findFileByNioPath(libraryFile)
            } ?: error("unable to locate ${libraryFile.name}")
        var virtualFile: VirtualFile = libraryVirtualFile
        for (childName in fileName.split("/")) {
            virtualFile = virtualFile.findChild(childName) ?: error("unable to locate $childName in $virtualFile")
        }
        withLibrary(libraryFile) {
            val fileToOpen = openFileAction(virtualFile)
            val openedPsiFile = readAction { PsiManager.getInstance(project).findFile(fileToOpen) } ?: error("unable to locate PSI for $virtualFile")
            if (!readAction { DaemonCodeAnalyzer.getInstance(project).isHighlightingAvailable(openedPsiFile) }) {
                assertEquals(expectedHighlightingSetting, FileHighlightingSetting.SKIP_HIGHLIGHTING)
            } else {
                val highlightingSetting =
                    readAction { HighlightingSettingsPerFile.getInstance(project).getHighlightingSettingForRoot(openedPsiFile) }
                assertEquals(expectedHighlightingSetting, highlightingSetting)
                withContext(Dispatchers.EDT) { myFixture.openFileInEditor(fileToOpen) }
                doTest(expectedDuplicatedHighlighting)
            }
        }
    }

    private suspend fun withLibrary(libraryFile: Path, block: suspend () -> Unit) {
        val module = myFixture.module
        val libraryName = "library ${libraryFile.name}"
        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.addLibrary(module, libraryName) {
                addRoot(libraryFile, OrderRootType.CLASSES)
            }
        }
        try {
            block()
        } finally {
            withContext(Dispatchers.EDT) { ConfigLibraryUtil.removeLibrary(module, libraryName) }
        }
    }

    private suspend fun doTest(expectedDuplicatedHighlighting: Boolean) {
        val fileText = FileUtil.loadFile(File(myFixture.testDataPath, fileName.replace('/', '.') + ".txt"), true)
        try {
            withCustomCompilerOptions(fileText, myFixture.project, myFixture.module) {
                val fixture = myFixture as CodeInsightTestFixtureImpl
                fixture.canChangeDocumentDuringHighlighting(false)
                val data = runInEdtAndGet {
                    ExpectedHighlightingData(DocumentImpl(fileText), true, true, true).apply {
                        checkSymbolNames()
                        init()
                    }
                }
                val check: () -> Unit = { fixture.collectAndCheckHighlighting(data) }
                if (expectedDuplicatedHighlighting) {
                    ExpectedHighlightingData.expectedDuplicatedHighlighting(check)
                } else {
                    check()
                }
            }
        } catch (e: FileComparisonFailedError) {
            withContext(Dispatchers.EDT) {
                val file = myFixture.file
                val highlights = DaemonCodeAnalyzerImpl.getHighlights(myFixture.getDocument(file), null, myFixture.project)
                println(TagsTestDataUtil.insertInfoTags(highlights, file.text))
            }
            throw e
        }
    }

    companion object {
        private val projectFixture = kotlinProjectFixture()
    }
}
