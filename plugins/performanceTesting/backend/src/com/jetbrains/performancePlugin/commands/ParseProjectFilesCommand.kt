// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.performancePlugin.commands

import com.intellij.lang.ASTNode
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.LighterAST
import com.intellij.lang.LighterASTNode
import com.intellij.lang.TreeBackedLighterAST
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.getOrHandleException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.fileEditor.impl.LoadTextUtil
import com.intellij.openapi.fileTypes.LanguageFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.ui.playback.PlaybackContext
import com.intellij.openapi.ui.playback.commands.PlaybackCommandCoroutineAdapter
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.impl.source.tree.FileElement
import com.jetbrains.performancePlugin.PerformanceTestSpan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.NonNls
import java.util.concurrent.TimeUnit
import kotlin.time.measureTime
import kotlin.time.measureTimedValue

/**
 * Parses each project content file that has a parser. The command uses no index: it creates a non-physical copy of each file from its text.
 *
 * Each iteration parses each file twice:
 * - into the full AST, lazy elements included, and reports the span [SPAN_NAME];
 * - into the light tree, lazy nodes included, and reports the span [LIGHT_TREE_SPAN_NAME].
 *   Only a language with a light stub definition has a light tree parse.
 *   The stub index uses the same light tree, but `LightStubBuilder` skips some subtrees, for example a Java code block without a class.
 *   The duplicates index of IntelliJ IDEA Ultimate visits each node of the light tree, so it parses each lazy node, as this span does.
 *
 * The argument is the number of iterations, 3 by default.
 * The first iteration is a warm-up: its spans have the `warmup` attribute, and the metrics collector ignores them.
 * The duration of a span is the sum of the parse times of the files. It does not include the load of the file text.
 * The collector adds up the spans of the same name. Thus the metric [SPAN_NAME] depends on the number of iterations.
 * Compare runs with the same number of iterations, or compare the `#mean_value` metric.
 *
 * Example: `%parseProjectFiles 3`
 */
class ParseProjectFilesCommand(text: String, line: Int) : PlaybackCommandCoroutineAdapter(text, line) {
  companion object {
    const val PREFIX: @NonNls String = CMD_PREFIX + "parseProjectFiles"
    const val SPAN_NAME: @NonNls String = "parseProjectFiles"
    const val LIGHT_TREE_SPAN_NAME: @NonNls String = "parseProjectFiles_lightTree"
    private val LOG = logger<ParseProjectFilesCommand>()
    private const val MAX_LOGGED_FAILURES = 20
  }

  override suspend fun doExecute(context: PlaybackContext) {
    val project = context.project
    val iterations = extractCommandArgument(PREFIX).trim().ifEmpty { "3" }.toInt()
    require(iterations > 0) { "The number of iterations must be positive: $iterations" }

    withContext(Dispatchers.Default) {
      val files = readAction { collectParseableFiles(project) }
      LOG.info("Parse ${files.size} files, $iterations iterations")
      repeat(iterations) { iteration ->
        val (ast, lightTree) = parseAll(project, files)
        val warmup = iteration == 0
        reportSpan(SPAN_NAME, ast, warmup)
        reportSpan(LIGHT_TREE_SPAN_NAME, lightTree, warmup)
      }
    }
  }

  private fun collectParseableFiles(project: Project): List<VirtualFile> {
    val files = ArrayList<VirtualFile>()
    ProjectFileIndex.getInstance(project).iterateContent { file ->
      if (!file.isDirectory && isParseable(file)) {
        files.add(file)
      }
      true
    }
    return files
  }

  private fun isParseable(file: VirtualFile): Boolean {
    val fileType = file.fileType as? LanguageFileType ?: return false
    if (SingleRootFileViewProvider.isTooLargeForIntelligence(file)) return false
    return LanguageParserDefinitions.INSTANCE.forLanguage(fileType.language) != null
  }

  private class ParseResult {
    var parseNanos = 0L
    var files = 0
    var chars = 0L
    var failures = 0
  }

  private suspend fun parseAll(project: Project, files: List<VirtualFile>): Pair<ParseResult, ParseResult> {
    val ast = ParseResult()
    val lightTree = ParseResult()
    val factory = PsiFileFactory.getInstance(project)
    for (file in files) {
      val text = runCatching { LoadTextUtil.loadText(file) }.getOrHandleException {} ?: continue
      val language = (file.fileType as LanguageFileType).language
      fun newFile() = factory.createFileFromText(file.name, language, text, false, false)
      parse(file, text, ast) {
        val psiFile = newFile()
        measureTime { walkTree(psiFile.node) }.inWholeNanoseconds
      }
      parse(file, text, lightTree) {
        val fileElement = newFile().node as FileElement
        val (lighterAST, buildTime) = measureTimedValue { fileElement.lighterAST }
        if (lighterAST is TreeBackedLighterAST) return@parse null
        (buildTime + measureTime { walkLightTree(lighterAST) }).inWholeNanoseconds
      }
    }
    ast.log(SPAN_NAME)
    lightTree.log(LIGHT_TREE_SPAN_NAME)
    return ast to lightTree
  }

  private fun ParseResult.log(name: String) {
    LOG.info("$name: ${TimeUnit.NANOSECONDS.toMillis(parseNanos)} ms, $files files, $chars chars, $failures failures")
  }

  /**
   * Runs [parse] in a read action and adds its time to [result]. [parse] returns the time in nanoseconds, or `null` for no parse.
   * The read action restarts on a write action, so only the last attempt counts.
   */
  private suspend fun parse(file: VirtualFile, text: CharSequence, result: ParseResult, parse: () -> Long?) {
    val nanos = runCatching { readAction(parse) }.getOrHandleException { e ->
      if (result.failures++ < MAX_LOGGED_FAILURES) {
        LOG.warn("Cannot parse ${file.path}", e)
      }
    } ?: return
    result.parseNanos += nanos
    result.files++
    result.chars += text.length
  }

  /** Visits each node of the light tree with [LighterAST.getChildren]. The visit parses each lazy node. */
  private fun walkLightTree(tree: LighterAST) {
    val stack = ArrayList<LighterASTNode>()
    stack.add(tree.root)
    while (stack.isNotEmpty()) {
      stack.addAll(tree.getChildren(stack.removeLast()))
    }
  }

  /** Visits each node of the tree. The visit parses each lazy element. */
  private fun walkTree(root: ASTNode?) {
    var node = root ?: return
    while (true) {
      val child = node.firstChildNode
      if (child != null) {
        node = child
        continue
      }
      while (node !== root && node.treeNext == null) {
        node = node.treeParent ?: return
      }
      if (node === root) return
      node = node.treeNext
    }
  }

  /** The collector reads an attribute as an `Int`, so the span reports the number of characters in thousands. */
  private fun reportSpan(spanName: String, result: ParseResult, warmup: Boolean) {
    val startNanos = TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis())
    PerformanceTestSpan.getTracer(warmup).spanBuilder(spanName)
      .setParent(PerformanceTestSpan.getContext())
      .setStartTimestamp(startNanos, TimeUnit.NANOSECONDS)
      .setAttribute("files", result.files.toLong())
      .setAttribute("kiloChars", result.chars / 1000)
      .setAttribute("failures", result.failures.toLong())
      .startSpan()
      .end(startNanos + result.parseNanos, TimeUnit.NANOSECONDS)
  }
}
