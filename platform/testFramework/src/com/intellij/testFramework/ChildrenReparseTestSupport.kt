// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.text.StringUtil
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.ChangedPsiRangeUtil
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.NodeReparse
import com.intellij.psi.impl.RangeReparseVerifier
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.tree.IReparseableChildrenElementType
import com.intellij.util.LocalTimeCounter
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jetCheck.Generator
import org.jetbrains.jetCheck.ImperativeCommand
import org.jetbrains.jetCheck.IntDistribution
import org.jetbrains.jetCheck.PropertyChecker

/**
 * The checks of the incremental reparse for the tests of a language.
 *
 * A test opens a file in an editor with [configure], and changes its document with [checkTyping] or [checkStep].
 * Before the commit of a change, the support asks the platform which reparse it takes, see [reparseKind].
 * After the commit, it compares the tree with a new parse of the text, checks the file structure,
 * and checks that the tree change event of the commit gives the old text, see [TreeChangeEventChecker].
 * Then it checks the safe points of each container of the new parse against the parser, see [RangeReparseVerifier.checkSafePoints].
 * [dumpStep] gives the events of a step as text for a gold file.
 * [bruteForce] makes each one-char insertion and deletion of a char set in a few samples, and collects the wrong trees.
 * [randomReplacements] makes random scenarios of replacements of many chars and commits, and shrinks the first failing one.
 * [checkReplacements] replays one such scenario in a regression test.
 *
 * In unit tests, the platform also compares each accepted range reparse of [IReparseableChildrenElementType] with a full parse,
 * and logs an error on a difference.
 *
 * Call the checks on the EDT.
 */
@TestOnly
class ChildrenReparseTestSupport(
  private val project: Project,
  /** Opens [text] in an editor as the file named [fileName], and returns the file. A `<caret>` marker in the text sets the caret. */
  private val open: (text: String, fileName: String) -> PsiFile,
  /** The editor of the file that [open] opened. */
  private val editor: () -> Editor,
  /** The file name that [configure], [bruteForce] and [randomReplacements] use when a case gives none. */
  private val defaultFileName: String,
  /** A new parse of the text of a file with the settings of the file. The default is a light file of the same language and extension. */
  private val freshParse: (PsiFile) -> PsiFile = { freshFile(project, it) },
  /**
   * The kind of the reparse that replaces the old node. The default is [LEAF] for a leaf and [NODE] for a composite.
   * A language can give another char for a node type.
   */
  private val nodeKind: (ASTNode) -> Char = { if (it is LeafElement) LEAF else NODE },
  /** The kind of a range reparse of [IReparseableChildrenElementType], [RANGE] by default. A language can give another char for a node type. */
  private val rangeKind: (ASTNode) -> Char = { RANGE },
) {
  /**
   * The tree after a change differs from a new parse of the text, or the tree change event of the commit does not give the old text.
   * [kind] is the reparse that the platform took.
   */
  class WrongTreeException(val kind: Char, message: String) : AssertionError(message)

  /** A container of a new parse fails the safe-point check, see [RangeReparseVerifier.checkSafePoints]. */
  class SafePointException(message: String) : AssertionError(message)

  /**
   * The result of [bruteForce] and [randomReplacements]. [kinds] has the reparse kind of each step.
   * [wrongRangeTrees] lists the steps whose tree differs from a new parse after a range reparse.
   * [wrongOtherTrees] lists the steps whose tree differs from a new parse after another reparse.
   * [safePointProblems] lists the steps whose new parse fails the safe-point check.
   */
  class BruteForce(val kinds: String, val wrongRangeTrees: List<String>, val wrongOtherTrees: List<String>, val safePointProblems: List<String>) {
    val total: Int get() = kinds.length

    /** All steps with a wrong tree. */
    val wrongTrees: List<String> get() = wrongRangeTrees + wrongOtherTrees

    /** The number of steps whose reparse kind is [kind]. */
    fun count(kind: Char): Int = kinds.count { it == kind }

    /** The number of steps with a range reparse: each kind except [LEAF], [NODE] and [OTHER]. */
    val ranges: Int get() = kinds.count { !isOtherKind(it) }

    /** Fails with the first problems of each list. */
    fun assertNoProblem() {
      if (wrongRangeTrees.isEmpty() && wrongOtherTrees.isEmpty() && safePointProblems.isEmpty()) return
      throw AssertionError(
        "${wrongRangeTrees.size} wrong trees after a range reparse, ${wrongOtherTrees.size} after another reparse, " +
        "${safePointProblems.size} safe-point problems of $total steps:\n" +
        (wrongRangeTrees.take(10) + wrongOtherTrees.take(5) + safePointProblems.take(5)).joinToString("\n\n")
      )
    }
  }

  /**
   * Opens [text] as [fileName] and returns the file.
   * The fixture can give the file of the last case the new text by a reparse, so the tree must equal a new parse.
   */
  fun configure(text: String, fileName: String = defaultFileName): PsiFile {
    val file = open(text, fileName)
    val (freshTree, tree) = ReadAction.compute<Pair<String, String>, Throwable> { treeText(freshParse(file)) to treeText(file) }
    if (freshTree != tree) {
      throw AssertionError("the tree after the open of\n${file.text}\n--- a new parse\n$freshTree\n--- after the open\n$tree")
    }
    return file
  }

  /**
   * Inserts [typedText] at the caret, one char at a time, without the typed handlers.
   * [expected] has one char for each typed char: the reparse kind that [checkStep] returns, or [ANY] for no check.
   */
  fun checkTyping(file: PsiFile, typedText: String, expected: String) {
    check(typedText.length == expected.length) { "one expected char for each typed char of `$typedText`: `$expected`" }
    val actual = StringBuilder()
    for ((index, char) in typedText.withIndex()) {
      val kind = checkStep(file, "'$char' at $index of `$typedText`") {
        val offset = editor().caretModel.offset
        it.insertString(offset, char.toString())
        editor().caretModel.moveToOffset(offset + 1)
      }
      actual.append(if (expected[index] == ANY) ANY else kind)
    }
    if (actual.toString() != expected) {
      throw AssertionError("the reparse of each char of `$typedText`: expected $expected, actual $actual")
    }
  }

  /**
   * Applies [change] to the document of [file] and commits it.
   * After the commit, it compares the tree with a new parse, checks the file structure, checks the tree change event of the commit,
   * and checks the safe points of the new parse.
   *
   * @return the kind of the reparse that the platform took, see [reparseKind]
   * @throws WrongTreeException when the tree differs from a new parse, or the event does not give the old text
   * @throws SafePointException when a container of the new parse fails the safe-point check
   */
  fun checkStep(file: PsiFile, name: String = "the change", change: (Document) -> Unit): Char {
    val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
    WriteCommandAction.runWriteCommandAction(project) { change(document) }
    return commitAndCheck(file, name)
  }

  /**
   * Commits the document of [file] and makes the checks of [checkStep].
   *
   * @return the kind of the reparse that the platform took, see [reparseKind]
   */
  fun commitAndCheck(file: PsiFile, name: String): Char {
    val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
    val (kind, eventChecker) = ReadAction.compute<Pair<Char, TreeChangeEventChecker>, Throwable> {
      reparseKind(file, document.immutableCharSequence) to TreeChangeEventChecker(file)
    }
    val disposable = Disposer.newDisposable("ChildrenReparseTestSupport.commitAndCheck")
    try {
      eventChecker.listen(disposable)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
    finally {
      Disposer.dispose(disposable)
    }
    ReadAction.run<Throwable> {
      val fresh = freshParse(file)
      val freshTree = treeText(fresh)
      val committedTree = treeText(file)
      if (freshTree != committedTree) {
        throw WrongTreeException(kind, "the tree after $name, reparse: $kind\n--- a new parse\n$freshTree--- after the commit\n$committedTree")
      }
      PsiTestUtil.checkFileStructure(file)
      val eventProblems = eventChecker.check()
      if (eventProblems != null) {
        throw WrongTreeException(kind, "the tree change event after $name, reparse: $kind\n$eventProblems")
      }
      try {
        checkSafePoints(fresh)
      }
      catch (e: SafePointException) {
        throw SafePointException("the safe points after $name: ${e.message}")
      }
    }
    return kind
  }

  /**
   * Applies [change] to the document of [file] and commits it with the checks of [checkStep].
   * Returns the dump of the step for a gold file: [name], the new text, the reparse kind, and the events of the commit, see [ReparseEventDump].
   */
  fun dumpStep(file: PsiFile, name: String, change: (Document) -> Unit): String {
    val dump = ReparseEventDump(file)
    val disposable = Disposer.newDisposable("ChildrenReparseTestSupport.dumpStep")
    val kind = try {
      dump.listen(disposable)
      checkStep(file, name, change)
    }
    finally {
      Disposer.dispose(disposable)
    }
    return "--- $name\n${file.text}\nreparse: $kind\n${dump.text()}"
  }

  /**
   * Returns the kind of the reparse that the platform takes for the uncommitted [newText] of [file], as [checkStep] returns it:
   * [rangeKind] of the node of a range reparse, [nodeKind] of the replaced node, or [OTHER] for a full reparse.
   */
  fun reparseKind(file: PsiFile, newText: CharSequence): Char {
    val fileImpl = file as PsiFileImpl
    val changedRange = ChangedPsiRangeUtil.getChangedPsiRange(file, fileImpl.treeElement!!, newText) ?: return OTHER
    return when (val reparsed = BlockSupportImpl.reparseIncrementally(fileImpl, file.node, changedRange, newText)) {
      is NodeReparse.RangeReplaced -> rangeKind(reparsed.oldNode)
      null -> OTHER
      else -> nodeKind(reparsed.oldNode)
    }
  }

  /** The texts of the children of [node] that its type calls safe points, as the platform asks them: no whitespace, no comment, no empty child. */
  fun oldSafePoints(node: ASTNode): List<String> {
    val type = node.elementType as IReparseableChildrenElementType
    return node.getChildren(null)
      .filter { it.textLength > 0 && !TreeUtil.isWhitespaceOrComment(it) && type.isSafePoint(node, it) }
      .map { it.text }
  }

  /** Checks the safe points of each container of [file] against the parser, see [RangeReparseVerifier.checkSafePoints]. */
  fun checkSafePoints(file: PsiFile) {
    ParsingTestUtil.findSafePointProblem(file)?.let { throw SafePointException(it) }
  }

  /**
   * Makes each one-char insertion and deletion of [chars] at each offset of [samples], each in a new file, with a commit after each.
   * A sample is a text and a file name, or a text with [defaultFileName].
   * A wrong tree or a safe-point problem does not stop the loop. The result lists them and the reparse kind of each step.
   */
  fun bruteForce(samples: List<Pair<String, String>>, chars: String): BruteForce {
    val kinds = StringBuilder()
    val wrongRangeTrees = mutableListOf<String>()
    val wrongOtherTrees = mutableListOf<String>()
    val safePointProblems = mutableListOf<String>()
    fun step(sample: String, fileName: String, name: String, change: (Document) -> Unit) {
      val file = configure(sample, fileName)
      try {
        kinds.append(checkStep(file, "$name of $fileName `$sample`", change))
      }
      catch (e: WrongTreeException) {
        kinds.append(e.kind)
        (if (isOtherKind(e.kind)) wrongOtherTrees else wrongRangeTrees).add(e.message!!)
      }
      catch (e: SafePointException) {
        kinds.append(OTHER)
        safePointProblems.add(e.message!!)
      }
    }
    for ((sample, fileName) in samples) {
      for (offset in 0..sample.length) {
        for (char in chars) {
          step(sample, fileName, "insert '$char' at $offset") { it.insertString(offset, char.toString()) }
        }
        if (offset < sample.length) {
          step(sample, fileName, "delete at $offset") { it.deleteString(offset, offset + 1) }
        }
      }
    }
    return BruteForce(kinds.toString(), wrongRangeTrees, wrongOtherTrees, safePointProblems)
  }

  /** [bruteForce] of [samples] with [defaultFileName]. */
  fun bruteForce(samples: Collection<String>, chars: String): BruteForce = bruteForce(samples.map { it to defaultFileName }, chars)

  /**
   * Makes random scenarios of replacements and commits in [samples], with the property-based checker jetCheck.
   * A sample is a text and a file name, or a text with [defaultFileName].
   * Each scenario opens a random sample in a new file and runs a random sequence of replacements and commits.
   * A replacement removes up to [maxLength] chars at a random offset and inserts up to [maxLength] chars, without a commit.
   * The inserted text is random chars of [chars], or a copy of a part of the current text, as a paste does.
   * A commit makes the checks of [checkStep], so one commit sees the replacements since the last commit as one changed range.
   * The scenario ends with a commit.
   *
   * The default [seed] is [FIXED_SEED], so a test in the safe push makes the same scenarios on each run.
   * An exploratory test gives a random seed and more [iterations].
   * On the first wrong tree or safe-point problem, jetCheck shrinks the scenario and fails with its log.
   * The log has the sample and each commit as a list of [Replacement]s, so a regression test can give them to [checkReplacements].
   *
   * @return the reparse kind of each commit, with no problem
   */
  fun randomReplacements(
    samples: List<Pair<String, String>>,
    chars: String,
    iterations: Int = 100,
    maxLength: Int = 8,
    seed: Long = FIXED_SEED,
  ): BruteForce {
    val kinds = StringBuilder()
    @Suppress("DEPRECATION")
    val parameters = PropertyChecker.customized().withSeed(seed).withIterationCount(iterations)
    parameters.checkScenarios {
      ImperativeCommand { env ->
        val (sample, fileName) = env.generateValue(Generator.sampledFrom(samples).noShrink(), null)
        env.logMessage("sample ${kotlinLiteral(sample)}, ${kotlinLiteral(fileName)}")
        val file = configure(sample, fileName)
        val commit = ImperativeCommand {
          it.logMessage("commit")
          kinds.append(commitAndCheck(file, "the commit"))
        }
        env.executeCommands(Generator.frequency<ImperativeCommand>(3, Generator.constant(ReplaceCommand(file, chars, maxLength)), 1, Generator.constant(commit)))
        commit.performCommand(env)
      }
    }
    return BruteForce(kinds.toString(), emptyList(), emptyList(), emptyList())
  }

  /** [randomReplacements] of [samples] with [defaultFileName]. */
  fun randomReplacements(samples: Collection<String>, chars: String, iterations: Int = 100, seed: Long = FIXED_SEED): BruteForce =
    randomReplacements(samples.map { it to defaultFileName }, chars, iterations, seed = seed)

  /** A replacement of the chars from [start] to [end] of a document with [text]. */
  data class Replacement(val start: Int, val end: Int, val text: String) {
    override fun toString(): String = "Replacement($start, $end, ${kotlinLiteral(text)})"
  }

  /**
   * Opens [sample] as [fileName] and makes each of [commits]: its replacements in the order of the list, then a commit with the checks of [checkStep].
   * It replays a scenario from the log of [randomReplacements], so a regression test keeps a found problem fixed.
   * It returns no value, so a test with an expression body that calls it runs: JUnit skips a test method that returns a value.
   *
   * @throws WrongTreeException when a tree differs from a new parse
   */
  fun checkReplacements(sample: String, fileName: String, vararg commits: List<Replacement>) {
    val file = configure(sample, fileName)
    val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
    for ((index, replacements) in commits.withIndex()) {
      WriteCommandAction.runWriteCommandAction(project) {
        for (replacement in replacements) {
          document.replaceString(replacement.start, replacement.end, replacement.text)
        }
      }
      commitAndCheck(file, "commit $index of $replacements")
    }
  }

  /** Replaces up to [maxLength] chars at a random offset of the document of [file] with random chars of [chars] or a copy of a part of the text. */
  private inner class ReplaceCommand(private val file: PsiFile, private val chars: String, private val maxLength: Int) : ImperativeCommand {
    override fun performCommand(env: ImperativeCommand.Environment) {
      val document = PsiDocumentManager.getInstance(project).getDocument(file)!!
      val text = document.immutableCharSequence
      val start = env.generateValue(Generator.integers(0, text.length).noShrink(), null)
      val end = start + env.generateValue(Generator.integers(0, minOf(maxLength, text.length - start)).noShrink(), null)
      val randomChars = Generator.stringsOf(IntDistribution.uniform(0, maxLength), Generator.charsFrom(chars))
      val copy = if (text.isEmpty()) randomChars
      else Generator.zipWith(Generator.integers(0, text.length - 1), Generator.integers(0, maxLength)) { from, length ->
        text.subSequence(from, minOf(text.length, from + length)).toString()
      }
      val inserted = env.generateValue(Generator.anyOf(randomChars, copy).noShrink(), null)
      env.logMessage("${Replacement(start, end, inserted)} // was ${kotlinLiteral(text.subSequence(start, end).toString())}")
      WriteCommandAction.runWriteCommandAction(project) { document.replaceString(start, end, inserted) }
    }
  }

  companion object {
    /** A range reparse of [IReparseableChildrenElementType]. */
    const val RANGE: Char = 'R'

    /** A leaf reparse of `IReparseableLeafElementType`, for example of a new char in a string. */
    const val LEAF: Char = 'L'

    /** A reparse of one composite node, for example of a lazy-parseable block. */
    const val NODE: Char = 'N'

    /** The full reparse. */
    const val OTHER: Char = '.'

    /** No check of the kind in [checkTyping]. */
    const val ANY: Char = '?'

    /** The seed of [randomReplacements] in the tests of the safe push. */
    const val FIXED_SEED: Long = 262649L

    private fun isOtherKind(kind: Char): Boolean = kind == LEAF || kind == NODE || kind == OTHER

    /** A new light file of the language and the extension of [file] with the text of [file]. */
    fun freshFile(project: Project, file: PsiFile): PsiFile {
      val extension = file.viewProvider.virtualFile.extension ?: file.fileType.defaultExtension
      return PsiFileFactory.getInstance(project).createFileFromText("fresh.$extension", file.language, file.text)
    }

    /**
     * A new non-physical file named [fileName] with [text], of the file type of the name.
     * The file has a document with the incremental reparse of a commit, and no editor.
     * It is faster than a file of an editor, so [bruteForce] can use it in [open].
     */
    fun createFileWithDocument(project: Project, fileName: String, text: String): PsiFile {
      val fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName)
      return PsiFileFactory.getInstance(project).createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false)
    }

    /** The tree of [file] with the whitespace, without its first line, which holds the file name. */
    fun treeText(file: PsiFile): String = DebugUtil.psiToString(file, true).substringAfter('\n')

    /** [text] as a Kotlin string literal, for the log of [randomReplacements]. */
    private fun kotlinLiteral(text: String): String = "\"" + StringUtil.escapeStringCharacters(text).replace("$", "\\$") + "\""
  }
}
