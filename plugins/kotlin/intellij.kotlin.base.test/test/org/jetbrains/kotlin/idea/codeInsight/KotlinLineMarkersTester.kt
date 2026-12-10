// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.codeInsight

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzerSettings
import com.intellij.codeInsight.daemon.GutterIconDescriptor
import com.intellij.codeInsight.daemon.LineMarkerInfo
import com.intellij.codeInsight.daemon.LineMarkerSettings
import com.intellij.codeInsight.daemon.impl.InheritorsLineMarkerNavigator
import com.intellij.codeInsight.daemon.impl.LineMarkersPass.getDisplayedLineMarkers
import com.intellij.codeInsight.navigation.GotoImplementationHandler
import com.intellij.execution.RunManager
import com.intellij.execution.impl.RunManagerImpl
import com.intellij.execution.impl.RunnerAndConfigurationSettingsImpl
import com.intellij.java.codeInsight.navigation.MockGradleRunConfiguration
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testIntegration.TestFramework
import com.intellij.util.io.createParentDirectories
import com.intellij.util.io.write
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.projectStructure.RootKindFilter
import org.jetbrains.kotlin.idea.base.projectStructure.matches
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.base.test.InTextDirectivesUtils
import org.jetbrains.kotlin.idea.base.test.InnerLineMarkerCodeMetaInfo
import org.jetbrains.kotlin.idea.base.test.InnerLineMarkerConfiguration
import org.jetbrains.kotlin.idea.base.test.KotlinExpectedHighlightingData
import org.jetbrains.kotlin.idea.codeInsight.lineMarkers.TestableLineMarkerNavigator
import org.jetbrains.kotlin.idea.highlighter.markers.KotlinLineMarkerOptions
import org.jetbrains.kotlin.idea.navigation.NavigationTestUtils
import org.jetbrains.kotlin.idea.test.ConfigLibraryUtil
import org.jetbrains.kotlin.idea.test.IDEA_TEST_DATA_DIR
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.MockLibraryFacility
import org.jetbrains.kotlin.idea.test.TagsTestDataUtil
import org.jetbrains.kotlin.idea.test.runAll
import org.jetbrains.kotlin.idea.testIntegration.framework.KotlinPsiBasedTestFramework
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.test.util.renderAsGotoImplementation
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.nio.file.Files
import kotlin.io.path.Path
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.minutes

/**
 * Runs a line marker test on [fixture].
 *
 * The test path is the absolute path of the main file. The main file must be in the test data directory of [fixture].
 * The tester highlights the main file, and compares the line markers with the `<lineMarker>` tags of the main file.
 * A block comment at the end of the main file that starts with `LINEMARKER:` gives the expected navigation targets of a marker.
 * [navigationCheck] compares the targets of the marker with the text after the `TARGETS` line of such a comment.
 * Without it, the tester uses [checkNavigation].
 *
 * The test configures the files and reads the test data on a background thread. It runs the highlighting check on the EDT.
 */
@TestOnly
class KotlinLineMarkersTester(
    /**
     * The code-insight fixture of the test. Its test data path is the test data directory of the test class.
     */
    val fixture: JavaCodeInsightTestFixture,
    private val navigationCheck: KotlinLineMarkersTester.(lineMarker: LineMarkerInfo<*>, expectedNavigationText: String) -> Unit = { lineMarker, expectedNavigationText ->
        checkNavigation(lineMarker, expectedNavigationText)
    },
) {
    /**
     * Runs the test of the main file [path]. An `// IGNORE_K2` directive in the main file makes the test expect a failure.
     */
    fun doTest(path: String) {
        IgnoreTests.runTestIfNotDisabledByFileDirective(Path(path), IgnoreTests.DIRECTIVES.IGNORE_K2) {
            doTest(path) {}
        }
    }

    /**
     * Runs the test of the main file [path], and then runs [additionalCheck] on the EDT.
     *
     * The `CONFIGURE_LIBRARY` directives of the main file add libraries to the module for the test.
     * The `METHOD_SEPARATORS` directive shows the method separators. An `// OPTION: -<name>` line disables the line marker
     * option `<name>` of [KotlinLineMarkerOptions].
     * The tester opens each `<main file>.dependency.kt` file and the other dependency files that exist before the main file.
     */
    fun doTest(path: String, additionalCheck: () -> Unit): Unit = timeoutRunBlocking(1.minutes) {
        val dataFile = File(path)
        val testDataDirectory = File(fixture.testDataPath)
        val fileName = dataFile.relativeTo(testDataDirectory).path
        val fileText = FileUtil.loadFile(dataFile)
        val module = fixture.module
        withContext(Dispatchers.EDT) {
            ConfigLibraryUtil.configureLibrariesByDirective(module, testDataDirectory, fileText)
        }
        if (InTextDirectivesUtils.findStringWithPrefixes(fileText, "METHOD_SEPARATORS") != null) {
            DaemonCodeAnalyzerSettings.getInstance().SHOW_METHOD_SEPARATORS = true
        }
        val disabledOptions = InTextDirectivesUtils.findLinesWithPrefixesRemoved(fileText, "// OPTION: ")
            .mapNotNull {
                if (it.startsWith("-")) {
                    val optionName = it.substring(1)
                    val field = KotlinLineMarkerOptions::class.java.getDeclaredField(optionName)
                    field.isAccessible = true
                    field.get(KotlinLineMarkerOptions) as GutterIconDescriptor
                } else {
                    null
                }
            }
        disabledOptions.forEach {
            LineMarkerSettings.getSettings().setEnabled(it, false)
        }
        try {
            val dependencySuffixes = listOf(".dependency.kt", ".dependency.java", ".dependency1.kt", ".dependency2.kt")
            for (suffix in dependencySuffixes) {
                val dependencyPath = fileName.replace(".kt", suffix)
                if (File(testDataDirectory, dependencyPath).exists()) {
                    fixture.configureByFile(dependencyPath)
                }
            }

            fixture.configureByFile(fileName)
            withContext(Dispatchers.EDT) {
                val document = fixture.editor.document
                val ktFile = fixture.file as KtFile

                val data = KotlinExpectedHighlightingData(document)
                data.init()

                PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()

                val markers = doAndCheckHighlighting(ktFile, document, data, dataFile)

                assertNavigationElements(markers)
                additionalCheck()
            }
        } catch (exc: Exception) {
            throw RuntimeException(exc)
        } finally {
            withContext(Dispatchers.EDT) {
                ConfigLibraryUtil.unconfigureLibrariesByDirective(module, fileText)
            }
            DaemonCodeAnalyzerSettings.getInstance().SHOW_METHOD_SEPARATORS = false
            disabledOptions.forEach {
                LineMarkerSettings.getSettings().setEnabled(it, true)
            }
        }
    }

    /**
     * Runs the test of the main file [path] with a compiled library from the `codeInsightInLibrary/_library` test data.
     * The library sources are a copy of that test data without the `<lineMarker>` tags.
     * After the main file, the tester highlights each library source file, and compares the line markers
     * with the tags of the original file.
     */
    fun doTestWithLibrarySources(path: String) {
        val libraryOriginal = IDEA_TEST_DATA_DIR.resolve("codeInsightInLibrary/_library")
        val libraryClean = Files.createTempDirectory("lineMarkers_library")
        for (file in libraryOriginal.walkTopDown().filter { !it.isDirectory }) {
            val text = file.readText().replace("</?lineMarker.*?>".toRegex(), "")
            val cleanFile = libraryClean.resolve(file.relativeTo(libraryOriginal).path)
            cleanFile.createParentDirectories().createFile()
            cleanFile.write(text)
        }
        val libraryCleanDirectory = libraryClean.toFile()
        val mockLibraryFacility = MockLibraryFacility(source = libraryCleanDirectory)
        try {
            timeoutRunBlocking(1.minutes) {
                withContext(Dispatchers.EDT) {
                    mockLibraryFacility.setUp(fixture.module)
                }
            }
            doTest(path) {
                val fileSystem = VirtualFileManager.getInstance().getFileSystem("file")
                for (file in libraryOriginal.walkTopDown().filter { !it.isDirectory }) {
                    fixture.openFileInEditor(fileSystem.findFileByPath(file.absolutePath)!!)
                    val data = KotlinExpectedHighlightingData(fixture.editor.document)
                    data.init()

                    val librarySourceFile = libraryCleanDirectory.resolve(file.relativeTo(libraryOriginal).path)
                    fixture.openFileInEditor(fileSystem.findFileByPath(librarySourceFile.absolutePath)!!)
                    val document = fixture.editor.document
                    PsiDocumentManager.getInstance(fixture.project).commitAllDocuments()

                    if (!RootKindFilter.librarySources.matches(fixture.file)) {
                        throw AssertionError("File ${fixture.file.virtualFile.path} should be in library sources!")
                    }

                    doAndCheckHighlighting(fixture.file, document, data, file)
                }
            }
        } finally {
            runAll(
                {
                    timeoutRunBlocking(1.minutes) {
                        withContext(Dispatchers.EDT) {
                            mockLibraryFacility.tearDown(fixture.module)
                        }
                    }
                },
                { libraryCleanDirectory.deleteRecursively() },
            )
        }
    }

    /**
     * Runs the test of the main file [path] with only the PSI-based test frameworks of [KotlinPsiBasedTestFramework].
     * A missing line marker on a line with `LIGHT_CLASS_FALLBACK` is not a failure,
     * because the light classes can detect a test framework that the PSI-based detection does not detect.
     */
    fun doPsiBasedTest(path: String) {
        doRunTest(lightClass = false) {
            try {
                doTest(path) {}
            } catch (e: FileComparisonFailedError) {
                checkSuppressions(path, "LIGHT_CLASS_FALLBACK", e)
            }
        }
    }

    /**
     * Runs the test of the main file [path] with only the test frameworks that are not PSI-based.
     * They use the light classes.
     */
    fun doPureTest(path: String) {
        doRunTest(lightClass = true) {
            doTest(path) {}
        }
    }

    /**
     * Runs the test of the main file [path] with a selected mock Gradle run configuration.
     * A missing line marker on a line with `DISABLED_WITH_GRADLE_CONFIGURATION` is not a failure.
     */
    fun doTestWithGradleConfiguration(path: String) {
        val project = fixture.project
        val runManager = RunManager.getInstance(project)
        val mockConfiguration = MockGradleRunConfiguration(project, "runTest")
        val runnerAndConfigurationSettings = RunnerAndConfigurationSettingsImpl(runManager as RunManagerImpl, mockConfiguration)
        runManager.addConfiguration(runnerAndConfigurationSettings)
        runManager.selectedConfiguration = runnerAndConfigurationSettings
        try {
            doTest(path) {}
        } catch (e: FileComparisonFailedError) {
            checkSuppressions(path, "DISABLED_WITH_GRADLE_CONFIGURATION", e)
        } finally {
            runManager.removeConfiguration(runnerAndConfigurationSettings)
        }
    }

    private fun checkSuppressions(path: String, suppressionName: String, e: FileComparisonFailedError) {
        val lines = e.actualStringPresentation.split("\n")
        e.message?.let { msg ->
            val regex = "^${Regex.escapeReplacement(File(path).name)}: missing \\((\\d+):".toRegex()
            regex.findAll(msg).toList().takeIf { it.isNotEmpty() }?.forEach {
                val lineNo = it.groupValues[1].toInt()
                val line = lines[lineNo - 1]
                // known fallback to LightClass-based TestFramework detection
                if (!line.contains(suppressionName)) throw e
            } ?: throw e
        } ?: throw e
    }

    private fun doRunTest(lightClass: Boolean, task: () -> Unit) {
        val applicableTestFrameworks = TestFramework.EXTENSION_NAME.extensionList.filter {
            val filter = it is KotlinPsiBasedTestFramework
            if (lightClass) !filter else filter
        }

        ExtensionTestUtil.maskExtensions(TestFramework.EXTENSION_NAME, applicableTestFrameworks, fixture.testRootDisposable)
        task()
    }

    /**
     * Highlights the file of the editor, and compares the line markers of [documentToAnalyze] with [expectedHighlighting].
     * On a mismatch, it compares the actual line markers with [expectedFile]. Call it on the EDT.
     */
    fun doAndCheckHighlighting(
        psiFile: PsiFile,
        documentToAnalyze: Document,
        expectedHighlighting: KotlinExpectedHighlightingData,
        expectedFile: File,
    ): List<LineMarkerInfo<*>> {
        fixture.doHighlighting()

        return checkHighlighting(fixture.project, psiFile, documentToAnalyze, expectedHighlighting, expectedFile)
    }

    private fun assertNavigationElements(markers: List<LineMarkerInfo<*>>) {
        val navigationDataComments = KotlinTestUtils.getLastCommentsInFile(
            fixture.file as KtFile, KotlinTestUtils.CommentType.BLOCK_COMMENT, false
        )
        if (navigationDataComments.isEmpty()) return
        val project = fixture.project
        val markerCodeMetaInfos = markers.map { InnerLineMarkerCodeMetaInfo(InnerLineMarkerConfiguration.configuration, it) }

        for ((navigationCommentIndex, navigationComment) in navigationDataComments.reversed().withIndex()) {
            val description = getLineMarkerDescription(navigationComment)
            val navigateMarkers = ActionUtil.underModalProgress(project, "") {
                markerCodeMetaInfos.filter { it.asString() == description }
            }
            val navigateMarker = navigateMarkers.singleOrNull() ?: navigateMarkers.getOrNull(navigationCommentIndex)

            assertNotNull(
                navigateMarker,
                String.format("Can't find marker for navigation check with description \"%s\"\n\navailable: \n\n%s",
                              description,
                              ActionUtil.underModalProgress(project, "") {
                                  markerCodeMetaInfos.joinToString("\n\n") { it.asString() }
                              }),
            )

            val lineMarker = navigateMarker!!.lineMarker

            navigationCheck(lineMarker, getExpectedNavigationText(navigationComment))
        }
    }

    /**
     * Compares the navigation targets of [lineMarker] with [expectedNavigationText].
     * It supports [InheritorsLineMarkerNavigator] and [TestableLineMarkerNavigator]. Call it on the EDT.
     */
    fun checkNavigation(lineMarker: LineMarkerInfo<*>, expectedNavigationText: String) {
        val project = fixture.project
        when (val handler = lineMarker.navigationHandler) {
            is InheritorsLineMarkerNavigator -> {
                val gotoData =
                    GotoImplementationHandler().createDataForSourceForTests(fixture.editor, lineMarker.element!!.parent!!)
                val targets = gotoData.targets.toMutableList().sortedBy {
                    it.renderAsGotoImplementation()
                }
                val actualNavigationData = NavigationTestUtils.getNavigateElementsText(project, targets)

                KotlinTestUtils.assertSameLines(expectedNavigationText, actualNavigationData)
            }

            is TestableLineMarkerNavigator -> {
                val navigateElements = handler.getTargetsPopupDescriptor(lineMarker.element)?.targets?.sortedBy {
                    it.renderAsGotoImplementation()
                }
                val actualNavigationData = NavigationTestUtils.getNavigateElementsText(project, navigateElements)

                KotlinTestUtils.assertSameLines(expectedNavigationText, actualNavigationData)
            }

            else -> {
                fail("Only TestableLineMarkerNavigator are supported in navigate check")
            }
        }
    }

    private fun getLineMarkerDescription(navigationComment: String): String {
        val firstLineEnd = navigationComment.indexOf("\n")
        assertTrue(
            firstLineEnd != -1, "The first line in block comment must contain description of marker for navigation check"
        )

        var navigationMarkerText = navigationComment.substring(0, firstLineEnd)

        assertTrue(
            navigationMarkerText.startsWith(LINE_MARKER_PREFIX),
            String.format("Add %s directive in first line of comment", LINE_MARKER_PREFIX),
        )

        navigationMarkerText = navigationMarkerText.substring(LINE_MARKER_PREFIX.length)

        return navigationMarkerText.trim { it <= ' ' }
    }

    private fun getExpectedNavigationText(navigationComment: String): String {
        val firstLineEnd = navigationComment.indexOf("\n")

        var expectedNavigationText = navigationComment.substring(firstLineEnd + 1)

        assertTrue(
            expectedNavigationText.startsWith(TARGETS_PREFIX),
            String.format("Marker %s is expected before navigation data", TARGETS_PREFIX),
        )

        expectedNavigationText = expectedNavigationText.substring(expectedNavigationText.indexOf("\n") + 1)

        return expectedNavigationText
    }

    companion object {
        @Suppress("SpellCheckingInspection")
        private const val LINE_MARKER_PREFIX = "LINEMARKER:"
        private const val TARGETS_PREFIX = "TARGETS"

        /**
         * Compares the displayed line markers of [documentToAnalyze] with [expectedHighlighting].
         * On a mismatch, it compares the actual line markers with [expectedFile]. Call it on the EDT.
         */
        @JvmStatic
        fun checkHighlighting(
            project: Project,
            psiFile: PsiFile,
            documentToAnalyze: Document,
            expectedHighlighting: ExpectedHighlightingData,
            expectedFile: File,
        ): List<LineMarkerInfo<*>> {
            val markers = getDisplayedLineMarkers(documentToAnalyze, psiFile.project)

            try {
                ActionUtil.underModalProgress(project, "") {
                    expectedHighlighting.checkLineMarkers(psiFile, markers, documentToAnalyze.text)
                }

                // This is a workaround for sad bug in ExpectedHighlightingData:
                // the latter doesn't throw assertion error when some line markers are expected, but none are present.
                if (FileUtil.loadFile(expectedFile).contains("<lineMarker") && markers.isEmpty()) {
                    throw AssertionError("Some line markers are expected, but nothing is present at all")
                }
            } catch (error: AssertionError) {
                if (error is FileComparisonFailedError) {
                    throw error
                }
                try {
                    val actualTextWithTestData = TagsTestDataUtil.insertInfoTags(markers, true, documentToAnalyze.text)
                    KotlinTestUtils.assertEqualsToFile(expectedFile, actualTextWithTestData)
                } catch (failure: FileComparisonFailedError) {
                    throw FileComparisonFailedError(
                        error.message + "\n" + failure.message,
                        failure.expectedStringPresentation,
                        failure.actualStringPresentation,
                        failure.filePath
                    )
                }
            }
            return markers
        }
    }
}
