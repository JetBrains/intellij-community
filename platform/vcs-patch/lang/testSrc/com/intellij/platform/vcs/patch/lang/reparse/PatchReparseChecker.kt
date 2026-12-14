// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.reparse

import com.intellij.lang.ASTNode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.platform.vcs.patch.lang.psi.PatchHunk
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.TokenType
import com.intellij.psi.impl.BlockSupportImpl
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.LeafElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.ChildrenReparseTestSupport
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

internal const val UNIFIED_PATCH = "diff --git a/a.txt b/a.txt\n--- a/a.txt\n+++ b/a.txt\n@@ -1,3 +1,3 @@\n a\n\n-b\n+B\ntext\n"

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
