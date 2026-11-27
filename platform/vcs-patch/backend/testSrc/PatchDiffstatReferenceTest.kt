// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.platform.vcs.patch.shared.navigation.PatchDiffstatReference
import com.intellij.platform.vcs.patch.lang.psi.PatchFileSection
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class PatchDiffstatReferenceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testCountResolvesToSectionOfPath(): Unit = timeoutRunBlocking {
    val text = mail(listOf("b.txt | <caret>1 +", "a.txt | 1 +"), "a.txt", "b.txt")
    assertEquals("diff --git a/b.txt b/b.txt", sectionStartAt(text))
  }

  @Test
  fun testShortenedPathResolvesToSectionThatEndsWithIt(): Unit = timeoutRunBlocking {
    val text = mail(listOf(".../lib/a.txt | <caret>1 +"), "src/main/lib/a.txt")
    assertEquals("diff --git a/src/main/lib/a.txt b/src/main/lib/a.txt", sectionStartAt(text))
  }

  @Test
  fun testSeveralMatchesTakeSectionAtPosition(): Unit = timeoutRunBlocking {
    val text = mail(listOf(".../a.txt | 1 +", ".../a.txt | <caret>1 +"), "x/a.txt", "y/a.txt")
    assertEquals("diff --git a/y/a.txt b/y/a.txt", sectionStartAt(text))
  }

  @Test
  fun testRenameInBracesResolvesToSectionAtPosition(): Unit = timeoutRunBlocking {
    val text = mail(listOf("a.txt | 1 +", "src/{b.txt => c.txt} | <caret>0"), "a.txt", "src/c.txt")
    assertEquals("diff --git a/src/c.txt b/src/c.txt", sectionStartAt(text))
  }

  @Test
  fun testBinaryCountResolves(): Unit = timeoutRunBlocking {
    val text = mail(listOf("a.png | <caret>Bin 0 -> 12 bytes"), "a.png")
    assertEquals("diff --git a/a.png b/a.png", sectionStartAt(text))
  }

  @Test
  fun testPathWithoutSectionResolvesToNothing(): Unit = timeoutRunBlocking {
    val text = mail(listOf("a.txt | 1 +", "missing.txt | <caret>1 +"), "a.txt", "b.txt")
    myFixture.configureByText("a.patch", text)
    readAction { assertNull(countReference().resolve()) }
  }

  @Test
  fun testDiffstatOfSecondMailResolvesInSecondMail(): Unit = timeoutRunBlocking {
    val text = mail(listOf("a.txt | 1 +"), "a.txt").replace("<caret>", "") + mail(listOf("a.txt | <caret>2 +-"), "a.txt")
    myFixture.configureByText("a.patch", text)
    readAction {
      val section = countReference().resolve()!!
      assertTrue(section.textRange.startOffset > text.lastIndexOf("Subject:"))
    }
  }

  @Test
  fun testPathKeepsItsFileReference(): Unit = timeoutRunBlocking {
    myFixture.configureByText("a.patch", mail(listOf("a.<caret>txt | 1 +"), "a.txt"))
    readAction { assertFalse(myFixture.file.findReferenceAt(myFixture.caretOffset) is PatchDiffstatReference) }
  }

  private suspend fun sectionStartAt(text: String): String {
    myFixture.configureByText("a.patch", text)
    return readAction {
      val section = countReference().resolve()
      assertInstanceOf(PatchFileSection::class.java, section)
      section!!.firstChild.text
    }
  }

  private fun countReference(): PatchDiffstatReference {
    val reference = myFixture.file.findReferenceAt(myFixture.caretOffset)
    return assertInstanceOf(PatchDiffstatReference::class.java, reference)
  }

  /** Returns a mail with the diffstat [lines] and a one-hunk file section for each of [sectionPaths]. */
  private fun mail(lines: List<String>, vararg sectionPaths: String): String =
    "From 1234 Mon Sep 17 00:00:00 2001\nSubject: [PATCH] x\n---\n" + lines.joinToString("") { " $it\n" } +
    " ${sectionPaths.size} files changed\n\n" +
    sectionPaths.joinToString("") { "diff --git a/$it b/$it\n--- a/$it\n+++ b/$it\n@@ -1 +1 @@\n-a\n+b\n" } + "-- \n2.40.0\n\n"
}
