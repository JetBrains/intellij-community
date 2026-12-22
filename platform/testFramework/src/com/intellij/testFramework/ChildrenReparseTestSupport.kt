// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.ChangedPsiRangeUtil
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.util.LocalTimeCounter
import org.jetbrains.annotations.TestOnly

/**
 * The checks of the incremental reparse for the tests of a language.
 *
 * A test opens a file in an editor with [configure], and changes its document with [checkTyping] or [checkStep].
 * Before the commit of a change, the support asks the platform which reparse it takes, see [reparseKind].
 * After the commit, it compares the tree with a new parse of the text and checks the file structure.
 * [bruteForce] makes each one-char insertion and deletion of a char set in a few samples, and collects the wrong trees.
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
  /** The file name that [configure] and [bruteForce] use when a case gives none. */
  private val defaultFileName: String,
  /** A new parse of the text of a file with the settings of the file. The default is a light file of the same language and extension. */
  private val freshParse: (PsiFile) -> PsiFile = { freshFile(project, it) },
  /**
   * The kind of the reparse that replaces the old node. The default is [LEAF] for a leaf and [NODE] for a composite.
   * A language can give another char for a node type.
   */
  private val nodeKind: (ASTNode) -> Char = { if (it is LeafElement) LEAF else NODE },
) {
  /** The tree after a change differs from a new parse of the text. [kind] is the reparse that the platform took. */
  class WrongTreeException(val kind: Char, message: String) : AssertionError(message)

  /** The result of [bruteForce]. [kinds] has the reparse kind of each step, and [wrongTrees] lists the steps with a wrong tree. */
  class BruteForce(val kinds: String, val wrongTrees: List<String>) {
    val total: Int get() = kinds.length

    /** The number of steps whose reparse kind is [kind]. */
    fun count(kind: Char): Int = kinds.count { it == kind }

    /** Fails with the first wrong trees. */
    fun assertNoProblem() {
      if (wrongTrees.isEmpty()) return
      throw AssertionError("${wrongTrees.size} wrong trees of $total steps:\n" + wrongTrees.take(10).joinToString("\n\n"))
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
   * After the commit, it compares the tree with a new parse and checks the file structure.
   *
   * @return the kind of the reparse that the platform took, see [reparseKind]
   * @throws WrongTreeException when the tree differs from a new parse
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
    val kind = ReadAction.compute<Char, Throwable> { reparseKind(file, document.immutableCharSequence) }
    PsiDocumentManager.getInstance(project).commitDocument(document)
    ReadAction.run<Throwable> {
      val freshTree = treeText(freshParse(file))
      val committedTree = treeText(file)
      if (freshTree != committedTree) {
        throw WrongTreeException(kind, "the tree after $name, reparse: $kind\n--- a new parse\n$freshTree--- after the commit\n$committedTree")
      }
      PsiTestUtil.checkFileStructure(file)
    }
    return kind
  }

  /**
   * Returns the kind of the reparse that the platform takes for the uncommitted [newText] of [file], as [checkStep] returns it:
   * [nodeKind] of the replaced node, or [OTHER] for a full reparse.
   */
  fun reparseKind(file: PsiFile, newText: CharSequence): Char {
    val fileImpl = file as PsiFileImpl
    val changedRange = ChangedPsiRangeUtil.getChangedPsiRange(file, fileImpl.treeElement!!, newText) ?: return OTHER
    val reparsed = BlockSupportImpl.reparseIncrementally(fileImpl, file.node, changedRange, newText) ?: return OTHER
    return nodeKind(reparsed.oldNode)
  }

  /**
   * Makes each one-char insertion and deletion of [chars] at each offset of [samples], each in a new file, with a commit after each.
   * A sample is a text and a file name, or a text with [defaultFileName].
   * A wrong tree does not stop the loop. The result lists them and the reparse kind of each step.
   */
  fun bruteForce(samples: List<Pair<String, String>>, chars: String): BruteForce {
    val kinds = StringBuilder()
    val wrongTrees = mutableListOf<String>()
    fun step(sample: String, fileName: String, name: String, change: (Document) -> Unit) {
      val file = configure(sample, fileName)
      try {
        kinds.append(checkStep(file, "$name of $fileName `$sample`", change))
      }
      catch (e: WrongTreeException) {
        kinds.append(e.kind)
        wrongTrees.add(e.message!!)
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
    return BruteForce(kinds.toString(), wrongTrees)
  }

  /** [bruteForce] of [samples] with [defaultFileName]. */
  fun bruteForce(samples: Collection<String>, chars: String): BruteForce = bruteForce(samples.map { it to defaultFileName }, chars)

  companion object {
    /** A leaf reparse of `IReparseableLeafElementType`, for example of a new char in a string. */
    const val LEAF: Char = 'L'

    /** A reparse of one composite node, for example of a lazy-parseable block. */
    const val NODE: Char = 'N'

    /** The full reparse. */
    const val OTHER: Char = '.'

    /** No check of the kind in [checkTyping]. */
    const val ANY: Char = '?'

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
  }
}
