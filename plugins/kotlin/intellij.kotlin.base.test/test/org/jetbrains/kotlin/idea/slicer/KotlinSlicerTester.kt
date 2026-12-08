// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.slicer

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.util.io.FileUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.slicer.SliceLanguageSupportProvider
import com.intellij.slicer.SliceLeafAnalyzer
import com.intellij.slicer.SliceRootNode
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.runInEdtAndGet
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.base.test.IgnoreTests
import org.jetbrains.kotlin.idea.codeInsight.slicer.HackedSliceNullnessAnalyzerBase
import org.jetbrains.kotlin.idea.multiplatform.setupMppProjectFromDirStructure
import org.jetbrains.kotlin.idea.test.KotlinMultiModuleTestFixture
import org.jetbrains.kotlin.idea.test.KotlinTestUtils
import org.jetbrains.kotlin.idea.test.extractMarkerOffset
import org.jetbrains.kotlin.idea.test.findFileWithCaret
import org.jetbrains.kotlin.psi.KtFile
import java.io.File

/**
 * Runs a Data Flow to/from Here (slicer) test on [fixture].
 *
 * The main file of a test holds `<caret>` and the `// FLOW: IN` or `// FLOW: OUT` directive.
 * The `// WITH_DEREFERENCES` directive shows the dereferences of the instance.
 * The tester also opens the files of the test data directory whose names start with the name of the main file
 * without its extension and end with `.kt` or `.java`. Each file must have no errors.
 *
 * The expected result of a test is in a file next to the main file. The `.k2.` file replaces the default file when it exists.
 * The tester checks the highlighting on the EDT, because it opens each file in the editor. It renders the slice tree in a read action.
 *
 * Call a member from a background thread.
 */
@TestOnly
class KotlinSlicerTester(private val fixture: CodeInsightTestFixture) {
    /**
     * Checks the slice tree of the main file [path] with the `.k2.results.txt` or `.results.txt` file.
     * The `// IGNORE_K2` directive on the last line of the main file expects a failure.
     */
    fun doTreeTest(path: String) {
        doTest(path, supportIgnoring = true) { _, rootNode ->
            val actual = ReadAction.computeBlocking<String, RuntimeException> { buildTreeRepresentation(rootNode) }
            KotlinTestUtils.assertEqualsToFile(resultFile(path, "results.txt"), actual)
        }
    }

    /**
     * Groups the leaves of the slice tree of the main file [path] by value with the analyzer of [createAnalyzer],
     * and checks the groups with the `.k2.leafGroups.txt` or `.leafGroups.txt` file.
     * The `// IGNORE_K2` directive on the last line of the main file expects a failure.
     */
    fun doLeafGroupingTest(path: String, createAnalyzer: (SliceLanguageSupportProvider) -> SliceLeafAnalyzer) {
        doTest(path, supportIgnoring = true) { sliceProvider, rootNode ->
            val renderedForest = ReadAction.computeBlocking<String, RuntimeException> {
                val treeStructure = TestSliceTreeStructure(rootNode)
                val analyzer = createAnalyzer(sliceProvider)
                val possibleElementsByNode = analyzer.createMap()
                val leafExpressions = analyzer.calcLeafExpressions(rootNode, treeStructure, possibleElementsByNode)
                val newRootNode = analyzer.createTreeGroupedByValues(leafExpressions, rootNode, possibleElementsByNode)
                buildString {
                    newRootNode.children.map { groupRootNode -> buildTreeRepresentation(groupRootNode) }.sorted().forEach {
                        this.append(it)
                        this.append("\n")
                    }
                }
            }
            KotlinTestUtils.assertEqualsToFile(resultFile(path, "leafGroups.txt"), renderedForest)
        }
    }

    /**
     * Groups the leaves of the slice tree of the main file [path] by nullness with the analyzer of [createAnalyzer],
     * and checks the groups with the `.k2.nullnessGroups.txt` or `.nullnessGroups.txt` file.
     * The test ignores the `// IGNORE_K2` directive.
     */
    fun doNullnessGroupingTest(path: String, createAnalyzer: (SliceLanguageSupportProvider) -> HackedSliceNullnessAnalyzerBase) {
        doTest(path, supportIgnoring = false) { sliceProvider, rootNode ->
            val renderedForest = ReadAction.computeBlocking<String, RuntimeException> {
                val treeStructure = TestSliceTreeStructure(rootNode)
                val analyzer = createAnalyzer(sliceProvider)
                val nullnessByNode = HackedSliceNullnessAnalyzerBase.createMap()
                val nullness = analyzer.calcNullableLeaves(rootNode, treeStructure, nullnessByNode)
                val newRootNode = analyzer.createNewTree(nullness, rootNode, nullnessByNode)
                buildString {
                    for (groupRootNode in newRootNode.children) {
                        append(buildTreeRepresentation(groupRootNode))
                        append("\n")
                    }
                }
            }
            KotlinTestUtils.assertEqualsToFile(resultFile(path, "nullnessGroups.txt"), renderedForest)
        }
    }

    private fun doTest(path: String, supportIgnoring: Boolean, check: (SliceLanguageSupportProvider, SliceRootNode) -> Unit) {
        val mainFile = File(path)
        val doTest: (Boolean) -> Unit = {
            val rootDir = mainFile.parentFile

            val namePrefix = FileUtil.getNameWithoutExtension(mainFile)
            val extraFiles = rootDir.listFiles { _, name ->
                name.startsWith("$namePrefix.") && PathUtil.getFileExtension(name).let { it == "kt" || it == "java" }
            }!!

            fixture.testDataPath = rootDir.path

            val extraPsiFiles = extraFiles.map { fixture.configureByFile(it.name) }
            val file = fixture.configureByFile(mainFile.name) as KtFile

            // check correctness of test data
            val offset = runInEdtAndGet {
                extraPsiFiles.forEach {
                    fixture.testHighlighting(false, false, false, it.virtualFile)
                }
                fixture.testHighlighting(false, false, false, file.virtualFile)
                fixture.editor.caretModel.offset
            }
            testSlice(file, offset, check)
        }
        if (supportIgnoring) {
            IgnoreTests.runTestIfNotDisabledByFileDirective(
                mainFile.toPath(),
                IgnoreTests.DIRECTIVES.IGNORE_K2,
                directivePosition = IgnoreTests.DirectivePosition.LAST_LINE_IN_FILE,
                test = doTest,
            )
        } else {
            doTest(true)
        }
    }

    companion object {
        /**
         * Sets up the multiplatform project of the test data directory [testRoot] on [fixture].
         * Then it checks the slice tree of the file with `<caret>` with the `k2.results.txt` or `results.txt` file of [testRoot].
         * The directory holds a directory for each module.
         */
        @JvmStatic
        fun doMultiplatformTest(fixture: KotlinMultiModuleTestFixture, testRoot: File) {
            val project = fixture.project
            runInEdtAndWait { fixture.setupMppProjectFromDirStructure(testRoot) }

            val file = ReadAction.computeBlocking<KtFile, RuntimeException> { project.findFileWithCaret() as KtFile }
            val offset = runInEdtAndGet {
                val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
                document.extractMarkerOffset(project, "<caret>")
            }

            testSlice(file, offset) { _, rootNode ->
                val actual = ReadAction.computeBlocking<String, RuntimeException> { buildTreeRepresentation(rootNode) }
                val resultsFile = testRoot.resolve("k2.results.txt").takeIf { it.exists() } ?: testRoot.resolve("results.txt")
                KotlinTestUtils.assertEqualsToFile(resultsFile, actual)
            }
        }

        private fun testSlice(file: KtFile, offset: Int, check: (SliceLanguageSupportProvider, SliceRootNode) -> Unit) {
            var sliceProvider: SliceLanguageSupportProvider? = null
            var rootNode: SliceRootNode? = null
            ReadAction.computeBlocking<Unit, RuntimeException> {
                testSliceFromOffset(file, offset) { provider, root ->
                    sliceProvider = provider
                    rootNode = root
                }
            }
            check(sliceProvider!!, rootNode!!)
        }

        private fun resultFile(path: String, suffix: String): File {
            val k2File = File(path.replace(".kt", ".k2.$suffix"))
            return if (k2File.exists()) k2File else File(path.replace(".kt", ".$suffix"))
        }
    }
}
