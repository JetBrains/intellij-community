// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.openapi.application.readAction
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.changes.committed.MockAbstractVcs
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.lang.psi.PatchTextLine
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.impl.FakePsiElement
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

private const val MAIL = "From fe53fbdd852af9df81ae97aa887e54022e33d180 Mon Sep 17 00:00:00 2001\n" +
                         "Subject: [PATCH] Revert the fix\n\nThis reverts commit 1a2b3c4d.\n---\n a.txt | 2 +-\n\n" +
                         "diff --git a/a.txt b/a.txt\nindex 0123456..789abcd 100644\n--- a/a.txt\n+++ b/a.txt\n" +
                         "@@ -1 +1 @@\n-1234abc\n+abc1234\n-- \n2.50.0\n"

@TestApplication
class PatchCommitHashReferenceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testHashesOutsideFileSectionsGetReferences(): Unit = timeoutRunBlocking {
    withMockVcs {
      assertEquals(listOf("fe53fbdd852af9df81ae97aa887e54022e33d180", "1a2b3c4d"), referencedHashes(MAIL))
    }
  }

  @Test
  fun testRevisionOfFileHeaderGetsReference(): Unit = timeoutRunBlocking {
    withMockVcs {
      val patch = "Index: a.txt\n===================================================================\n" +
                  "diff --git a/a.txt b/a.txt\n--- a/a.txt\t(revision 85e72c21609c5fbcae46986c1b06413427878f77)\n" +
                  "+++ b/a.txt\t(date 1764000000000)\n@@ -1 +1 @@\n-x\n+y\n"
      myFixture.configureByText("a.patch", patch)
      val hashes = readAction {
        SyntaxTraverser.psiTraverser(myFixture.file).filter(PatchPathLine::class.java).flatMap { line ->
          line.references.filter { it.resolve() is FakePsiElement }.map { it.rangeInElement.substring(line.text) }
        }.toList()
      }
      assertEquals(listOf("85e72c21609c5fbcae46986c1b06413427878f77"), hashes)
    }
  }

  @Test
  fun testRevisionHashShape() {
    for (text in listOf("--- a/a.txt\t(revision abc1234)", "+++ b/a.txt\t(revision abc1234)", "*** a.txt\t(revision abc1234)")) {
      assertEquals("abc1234", revisionHashRange(text)?.substring(text), text)
    }
    for (text in listOf("--- a/a.txt\t(revision Local Version)", "--- a/a.txt\t(revision 12345)", "--- a/a.txt\t(date 1764000000000)",
                        "--- a/abc1234.txt", "(revision abc1234)", "+++ b/a.txt\t(revision abc1234) x")) {
      assertNull(revisionHashRange(text), text)
    }
  }

  @Test
  fun testReferenceResolvesToTheHash(): Unit = timeoutRunBlocking {
    withMockVcs {
      myFixture.configureByText("a.patch", MAIL)
      readAction {
        val reference = textLines().flatMap { it.references.asList() }.first()
        assertEquals("fe53fbdd852af9df81ae97aa887e54022e33d180", reference.resolve()!!.text)
      }
    }
  }

  @Test
  fun testReferencesDoNotResolveWithoutVcsRoot(): Unit = timeoutRunBlocking {
    assertEquals(listOf("fe53fbdd852af9df81ae97aa887e54022e33d180", "1a2b3c4d"), referencedHashes(MAIL))
    readAction {
      assertTrue(textLines().flatMap { it.references.asList() }.all { it.resolve() == null })
    }
  }

  @Test
  fun testReferenceResolvesAfterVcsStarts(): Unit = timeoutRunBlocking {
    myFixture.configureByText("a.patch", MAIL)
    val tracker = PsiModificationTracker.getInstance(myFixture.project)
    val count = readAction {
      textLines().first().references
      tracker.modificationCount
    }
    withMockVcs {
      assertEquals(count, tracker.modificationCount)
      readAction {
        val reference = textLines().first().references.first()
        assertEquals("fe53fbdd852af9df81ae97aa887e54022e33d180", reference.resolve()!!.text)
      }
    }
  }

  @Test
  fun testCommitHashShape() {
    for (text in listOf("abc1234", "fix abc1234.", "(abc1234)", "commit ABC1234DEF", "a".repeat(39) + "1", "1".repeat(63) + "f")) {
      assertEquals(1, commitHashRanges(text).size, text)
    }
    for (text in listOf("deadbeef", "1234567", "abc123", "abc1234/x", "x/abc1234", "abc1234.txt", "user@abc1234", "abc1234@host",
                        "Change-Id: I0123abcd", "abc1234-x", "a".repeat(16) + "1", "#abc1234", "v1.abc1234")) {
      assertEquals(emptyList<TextRange>(), commitHashRanges(text), text)
    }
  }

  private suspend fun referencedHashes(text: String): List<String> {
    myFixture.configureByText("a.patch", text)
    return readAction { textLines().flatMap { line -> line.references.map { it.rangeInElement.substring(line.text) } } }
  }

  private fun textLines(): List<PatchTextLine> = SyntaxTraverser.psiTraverser(myFixture.file).filter(PatchTextLine::class.java).toList()

  /** Maps the project to a [MockAbstractVcs] for the [action], so the project has a VCS root. */
  private suspend fun withMockVcs(action: suspend () -> Unit) {
    val vcsManager = ProjectLevelVcsManager.getInstance(myFixture.project) as ProjectLevelVcsManagerImpl
    val vcs = MockAbstractVcs(myFixture.project)
    vcsManager.registerVcs(vcs)
    try {
      vcsManager.directoryMappings = listOf(VcsDirectoryMapping(VcsDirectoryMapping.PROJECT_CONSTANT.get(), vcs.name))
      vcsManager.awaitInitialization()
      assertTrue(vcsManager.hasActiveVcss())
      action()
    }
    finally {
      vcsManager.directoryMappings = emptyList()
      vcsManager.unregisterVcs(vcs)
    }
  }
}
