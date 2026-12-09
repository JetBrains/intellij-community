// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.idea.projectView

import com.intellij.ide.projectView.impl.ProjectViewFileNestingService
import com.intellij.ide.projectView.impl.ProjectViewFileNestingService.NestingRule
import com.intellij.ide.projectView.impl.nodes.AbstractPsiBasedNode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.core.FileComparisonFailedError
import com.intellij.projectView.TestProjectTreeStructure
import com.intellij.psi.PsiElement
import com.intellij.psi.search.FilenameIndex
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.assertEqualsToFile
import com.intellij.util.CommonProcessors
import com.intellij.util.ui.tree.TreeUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.TestOnly
import org.jetbrains.kotlin.idea.core.util.toPsiFile
import org.jetbrains.kotlin.idea.test.KotlinMultiFileHeavyProjectFixture
import java.io.File
import java.nio.file.Path
import javax.swing.tree.DefaultMutableTreeNode
import kotlin.io.path.Path
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.relativeTo

/**
 * Runs the Project View test of the multi-file test file [testDataPath] on [fixture].
 *
 * The `PATH` directive names the file to select in the Project View. The `SHOW_MEMBERS` directive shows the members,
 * each `NESTING_RULE: <parent suffix>-><child suffix>` directive adds a file nesting rule,
 * and each `EXPAND_ROW` directive expands a row of the tree.
 * The test compares the selected node, its navigation items and the tree with the `.txt` file of the test.
 * In the expected file, a line `...` matches zero or more lines.
 *
 * The Project View work runs in one EDT block. The fixture gets the file nesting rules back after the test.
 */
@TestOnly
suspend fun doKotlinProjectViewTest(fixture: KotlinMultiFileHeavyProjectFixture, testDataPath: String) {
    val globalDirectives = fixture.setUpMultiFileTest(testDataPath)
    val project = fixture.project

    val initialNestingRules = ProjectViewFileNestingService.getInstance().getRules()
    Disposer.register(fixture.testRootDisposable) { ProjectViewFileNestingService.getInstance().setRules(initialNestingRules) }

    val path = Path(globalDirectives.getValue("PATH"))
    val actual = withContext(Dispatchers.EDT) {
        val treeStructure = TestProjectTreeStructure(project, fixture.testRootDisposable)
        val processor = object : CommonProcessors.FindFirstProcessor<VirtualFile>() {
            override fun accept(t: VirtualFile): Boolean = Path(t.path).endsWith(path)
        }
        treeStructure.isShowMembers = globalDirectives.getBooleanValue("SHOW_MEMBERS")

        globalDirectives.listValues("NESTING_RULE")?.forEach { rule ->
            rule.split("->").let {
                val parentSuffix = it[0]
                val childSuffix = it[1]
                val nestingService = ProjectViewFileNestingService.getInstance()
                nestingService.setRules(nestingService.getRules() + NestingRule(parentSuffix, childSuffix))
            }
        }

        FilenameIndex.processFilesByName(path.name, true, GlobalSearchScope.allScope(project), processor)
        val resultFile = processor.foundValue ?: error("$path file is not found")

        val pane = treeStructure.createPane()
        val psiFile = resultFile.toPsiFile(project)
        pane.select(psiFile, resultFile, true)

        val tree = pane.tree
        PlatformTestUtil.waitWhileBusy(tree)

        globalDirectives.listValues("EXPAND_ROW")?.forEach {
            PlatformTestUtil.expand(tree, it.toInt())
        }

        val node = TreeUtil.findNode(tree.model.root as DefaultMutableTreeNode) {
            val userObject = it.userObject
            userObject is PsiElement && userObject.containingFile?.virtualFile == resultFile ||
                    userObject is AbstractPsiBasedNode<*> && (userObject.value as? PsiElement)?.containingFile?.virtualFile == resultFile
        } ?: error("node is not found")

        PlatformTestUtil.waitForCallback(TreeUtil.selectInTree(node, true, tree))

        val psiBasedNode = node.userObject as? AbstractPsiBasedNode<*>
        val navigationItem = psiBasedNode?.navigationItem
        val actualTree = PlatformTestUtil.print(/* tree = */ tree, /* withSelection = */ true)

        sanitizeTree(
            "Node: $node\n" +
                    "User object class: ${psiBasedNode?.let { it::class.simpleName }}\n\n" +
                    "Value: ${psiBasedNode?.value}\n" +
                    "Value file: ${filePath(psiBasedNode?.value, fixture.rootPath)}\n\n" +
                    deepNavigation(navigationItem, fixture.rootPath) + "\n\n" +
                    actualTree
        )
    }

    assertEqualsToFileWithSkippedLines(expected = File(testDataPath.substringBeforeLast('.') + ".txt"), actual = actual)
}

private fun assertEqualsToFileWithSkippedLines(expected: File, actual: String) {
    if (!expected.exists()) {
        assertEqualsToFile(TREE_IS_DIFFERENT, expected, actual)
        return
    }

    val expectedText = expected.readText().normalizeForComparison()
    val expectedLines = expectedText.linesForComparison()
    if (expectedLines.none { it.isSkippedLinesMarker() }) {
        assertEqualsToFile(TREE_IS_DIFFERENT, expected, actual)
        return
    }

    val actualText = actual.normalizeForComparison()
    if (!matchesWithSkippedLines(expectedLines, actualText.linesForComparison())) {
        throw FileComparisonFailedError(
            "$TREE_IS_DIFFERENT\nExpected data line `$SKIPPED_LINES_MARKER` matches zero or more actual lines.",
            expectedText,
            actualText,
            expected.absolutePath
        )
    }
}

private fun String.normalizeForComparison(): String {
    return Strings.convertLineSeparators(trim())
        .splitToSequence('\n')
        .joinToString(separator = "\n", transform = String::trimEnd)
        .let { result -> if (result.endsWith('\n')) result else "$result\n" }
}

private fun String.linesForComparison(): List<String> = removeSuffix("\n").split('\n')

private fun String.isSkippedLinesMarker(): Boolean = trim() == SKIPPED_LINES_MARKER

private fun matchesWithSkippedLines(expectedLines: List<String>, actualLines: List<String>): Boolean {
    val matches = mutableMapOf<Pair<Int, Int>, Boolean>()

    fun match(expectedIndex: Int, actualIndex: Int): Boolean = matches.getOrPut(expectedIndex to actualIndex) {
        when {
            expectedIndex == expectedLines.size -> actualIndex == actualLines.size
            expectedLines[expectedIndex].isSkippedLinesMarker() ->
                (actualIndex..actualLines.size).any { match(expectedIndex + 1, it) }
            actualIndex == actualLines.size -> false
            else -> expectedLines[expectedIndex] == actualLines[actualIndex] && match(expectedIndex + 1, actualIndex + 1)
        }
    }

    return match(0, 0)
}

/**
 * Returns the path of the file of [element]: relative to the directory of its jar for a library file,
 * or relative to [rootPath] for a file of the test project.
 */
private fun filePath(element: Any?, rootPath: Path): String? {
    if (element !is PsiElement) return null

    val virtualFile = element.containingFile.virtualFile
    val fileSystem = virtualFile.fileSystem
    val prefixFile = if (fileSystem is JarFileSystem) {
        fileSystem.getVirtualFileForJar(virtualFile)?.path?.let(::Path)?.parent!!
    } else {
        rootPath
    }

    val path = Path(virtualFile.path)
    return path.relativeTo(prefixFile).pathString
}

private fun deepNavigation(element: Any?, rootPath: Path): String {
    if (element == null) return "Navigation item not found"
    return buildString {
        deepNavigation(element, 0, rootPath)
    }
}

private fun StringBuilder.deepNavigation(element: Any, count: Int, rootPath: Path) {
    appendLine("Navigation item #${count}: $element")
    appendLine("Navigation item file #${count}: ${filePath(element, rootPath)}")

    if (element !is PsiElement) return
    val navigateElement = element.navigationElement
    if (navigateElement == element) return
    deepNavigation(navigateElement, count + 1, rootPath)
}

private fun sanitizeTree(tree: String): String {
    val resultSequence = STDLIB_REGEX.findAll(tree)
    var resultString = tree
    for (matchResult in resultSequence) {
        resultString = resultString.replace(matchResult.value, matchResult.groupValues[1] + matchResult.groupValues[3])
    }

    return resultString
}

private const val TREE_IS_DIFFERENT: String = "The tree is different"
private const val SKIPPED_LINES_MARKER: String = "..."
private val STDLIB_REGEX: Regex = Regex("(kotlin-stdlib.*?)(-\\d.*)([.]jar)")
