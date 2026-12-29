// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.TokenType
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.ChangedPsiRangeUtil
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.impl.NodeReparse
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.impl.source.tree.TreeElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

internal const val UNIFIED_PATCH = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1,3 +1,3 @@\n a\n\n-b\n+B\ntext\n"

/** [UNIFIED_PATCH] with a bare `@@` header, so its hunk has no counts. */
internal val UNCOUNTED_PATCH: String = UNIFIED_PATCH.replace("@@ -1,3 +1,3 @@", "@@")

internal const val DIFFSTAT_PATCH = "Subject: [PATCH] Fix\n---\n a.txt | 2 +-\n 1 file changed\n\n" + UNIFIED_PATCH

internal const val CONTEXT_PATCH = "*** a.txt\n--- a.txt\n***************\n*** 1,2 ****\n  a\n! b\n--- 1,2 ----\n  a\n! B\n"

internal const val TWO_SECTION_PATCH = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1,2 +1,2 @@\n a\n-b\n+B\n" +
                                      "@@ -5,1 +5,1 @@\n-c\n+C\n" +
                                      "diff --git a/b.txt b/b.txt\n--- a/b.txt\n+++ b/b.txt\n@@ -1 +1 @@\n-d\n+D\n"

/** Edits a patch file of [fixture] and checks the kind of reparse with [ChildrenReparseTestSupport]. */
internal class PatchReparseChecker(private val fixture: CodeInsightTestFixture) {
  private val support = ChildrenReparseTestSupport(
    project = fixture.project,
    open = { text, fileName -> fixture.configureByText(fileName, text) },
    editor = { fixture.editor },
    defaultFileName = "a.patch",
    freshParse = { PsiFileFactory.getInstance(fixture.project).createFileFromText("a.patch", PatchFileType.INSTANCE, it.text) },
    nodeKind = { node -> Reparse.entries.first { it.matches(node) }.kind },
  )

  suspend fun checkEdit(text: String, anchor: String, shift: Int, insert: String, expected: Reparse, deleted: Int = 0) {
    val anchorOffset = text.indexOf(anchor)
    assertTrue(anchorOffset >= 0, "No anchor '$anchor'")
    edit(configure(text), anchorOffset + shift, deleted, insert, expected)
  }

  suspend fun configure(text: String): PsiFileImpl = withContext(Dispatchers.EDT) { support.configure(text) as PsiFileImpl }

  /**
   * Replaces [deleted] characters at [offset] with [insert], checks the kind of reparse,
   * and compares the reparsed tree with a fresh parse of the new text.
   */
  suspend fun edit(file: PsiFileImpl, offset: Int, deleted: Int, insert: String, expected: Reparse) {
    val kind = withContext(Dispatchers.EDT) {
      support.checkStep(file) { it.replaceString(offset, offset + deleted, insert) }
    }
    assertEquals(expected.kind, kind, "The reparse kind")
  }

  /** Runs [ChildrenReparseTestSupport.bruteForce] on [samples]. */
  suspend fun bruteForce(samples: List<String>, chars: String): ChildrenReparseTestSupport.BruteForce =
    withContext(Dispatchers.EDT) { support.bruteForce(samples, chars) }

  /**
   * Makes each one-char insertion and deletion of [chars] at each offset of [samples], as [ChildrenReparseTestSupport.bruteForce]
   * does, but in a file without a document. A document holds no `\r`, so only this check can edit `\r\n` line breaks.
   * Each step makes a new file of the sample. When [BlockSupportImpl.reparseIncrementally] gives a new node, the step puts
   * it in place of the old node, and compares the tree with a fresh parse of the new text. A full reparse needs no check.
   */
  suspend fun bruteForceWithoutDocument(samples: List<String>, chars: String): ChildrenReparseTestSupport.BruteForce =
    withContext(Dispatchers.EDT) {
      val kinds = StringBuilder()
      val wrongTrees = ArrayList<String>()
      for (sample in samples) {
        for (offset in 0..sample.length) {
          for (char in chars) {
            stepWithoutDocument(sample, StringBuilder(sample).insert(offset, char).toString(), "insert '$char' at $offset", kinds, wrongTrees)
          }
          if (offset < sample.length) {
            stepWithoutDocument(sample, StringBuilder(sample).deleteCharAt(offset).toString(), "delete at $offset", kinds, wrongTrees)
          }
        }
      }
      ChildrenReparseTestSupport.BruteForce(kinds.toString(), wrongTrees, emptyList(), emptyList())
    }

  private fun stepWithoutDocument(sample: String, newText: String, name: String, kinds: StringBuilder, wrongTrees: MutableList<String>) {
    val project = fixture.project
    val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, sample, 0, false, false) as PsiFileImpl
    val reparsed = ReadAction.compute<NodeReparse.Replaced?, Throwable> {
      val range = ChangedPsiRangeUtil.getChangedPsiRange(file, file.treeElement!!, newText)!!
      BlockSupportImpl.reparseIncrementally(file, file.node, range, newText)
    }
    if (reparsed == null) {
      kinds.append(Reparse.FULL.kind)
      return
    }
    val kind = Reparse.entries.first { it.matches(reparsed.oldNode) }.kind
    kinds.append(kind)
    WriteAction.run<Throwable> {
      DebugUtil.performPsiModification<Throwable>("apply the reparse") { (reparsed.oldNode as TreeElement).applyReplaceOnReparse(reparsed.newNode) }
    }
    ReadAction.run<Throwable> {
      val freshTree = ChildrenReparseTestSupport.treeText(PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, newText))
      val tree = ChildrenReparseTestSupport.treeText(file)
      if (freshTree != tree) {
        wrongTrees.add("the tree after $name of `${StringUtil.escapeStringCharacters(sample)}`, reparse: $kind\n--- a new parse\n$freshTree--- after the reparse\n$tree")
      }
    }
  }
}

internal fun hunksOf(file: PsiFileImpl): List<PatchHunk> = PsiTreeUtil.findChildrenOfType(file, PatchHunk::class.java).toList()

internal fun sectionsOf(file: PsiFileImpl): List<PatchFileSection> =
  PsiTreeUtil.findChildrenOfType(file, PatchFileSection::class.java).toList()

/** The kind of reparse that [BlockSupportImpl.reparseIncrementally] gives for an edit, with its [ChildrenReparseTestSupport] char. */
internal enum class Reparse(val kind: Char) {
  /** One line leaf is replaced. */
  LINE(ChildrenReparseTestSupport.LEAF),

  /** One run of line breaks is replaced. */
  LINE_BREAK('W'),

  /** One [PatchHunk] is reparsed. */
  HUNK('H'),

  /** One [PatchFileSection] is reparsed. */
  SECTION('S'),

  /** No node accepts the edit, so the file reparses. */
  FULL(ChildrenReparseTestSupport.OTHER);

  /** Returns true when the reparse of [node] has this kind. */
  fun matches(node: ASTNode): Boolean = when (this) {
    LINE -> node is LeafElement && node.elementType != TokenType.WHITE_SPACE
    LINE_BREAK -> node.elementType == TokenType.WHITE_SPACE
    HUNK -> node.elementType == PatchTokenTypes.HUNK
    SECTION -> node.elementType == PatchTokenTypes.FILE_SECTION
    FULL -> false
  }
}
