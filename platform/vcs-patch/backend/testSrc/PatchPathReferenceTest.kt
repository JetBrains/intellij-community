// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.backend

import com.intellij.codeInsight.navigation.actions.GotoDeclarationAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.platform.vcs.patch.lang.psi.PatchFile
import com.intellij.platform.vcs.patch.lang.psi.PatchPathLine
import com.intellij.platform.vcs.patch.shared.navigation.PatchPathReferenceSet
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiPolyVariantReference
import com.intellij.psi.PsiReference
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class PatchPathReferenceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.addFileToProject("src/Foo.txt", "foo")
    myFixture.addFileToProject("other/lib/Foo.txt", "lib foo")
  }

  @Test
  fun testResolvesUnderProjectDir() {
    for (line in listOf("--- a/src/<caret>Foo.txt\t(revision 1)", "+++ b/src/<caret>Foo.txt", "Index: src/<caret>Foo.txt",
                        "*** src/<caret>Foo.txt")) {
      assertEquals("src/Foo.txt", relativePaths(referenceAt(line)).first(), line)
    }
  }

  @Test
  fun testReferencePerSegmentWithoutPrefixAndQuotes() {
    for (line in listOf("--- a/src/Foo.txt\t(revision 1)", "--- \"a/src/Foo.txt\"", "Index: src\\Foo.txt")) {
      myFixture.configureByText("a.patch", line)
      val references = ReadAction.computeBlocking<List<String>, RuntimeException> {
        PsiTreeUtil.findChildOfType(myFixture.file, PatchPathLine::class.java)!!.references.map { it.rangeInElement.substring(it.element.text) }
      }
      assertEquals(listOf("src", "Foo.txt"), references, line)
    }
  }

  @Test
  fun testDiffstatPathResolves() {
    assertEquals("src/Foo.txt", relativePaths(referenceAt("Subject: x\n---\n src/<caret>Foo.txt | 2 +-\n")).first())
    assertEquals(listOf("src/Foo.txt", "other/lib/Foo.txt").sorted(),
                 relativePaths(referenceAt("Subject: x\n---\n .../<caret>Foo.txt | 2 +-\n")).sortedBy { it })
    assertEquals(listOf("other/lib/Foo.txt", "src/Foo.txt"), relativePaths(referenceAt("Subject: x\n---\n .../lib/<caret>Foo.txt | 2 +-\n")))
  }

  @Test
  fun testDiffstatPathResolvesInDumbMode() {
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertEquals(listOf("src/Foo.txt"), relativePaths(referenceAt("Subject: x\n---\n src/<caret>Foo.txt | 2 +-\n")))
      assertEquals(listOf("src/Foo.txt"), relativePaths(referenceAt("Subject: x\n---\n .../src/<caret>Foo.txt | 2 +-\n")))
    }
  }

  @Test
  fun testShortenedDiffstatPathTakesDirectoryOfFileSectionInDumbMode() {
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertEquals(listOf("other/lib/Foo.txt"), relativePaths(referenceAt(mail(".../lib/<caret>Foo.txt", "other/lib/Foo.txt"))))
      assertEquals(listOf("other/lib"), relativePaths(referenceAt(mail(".../l<caret>ib/Foo.txt", "other/lib/Foo.txt"))))
      assertEquals(emptyList<ResolveResult>(), resolveResults(referenceAt(mail(".../lib/<caret>Foo.txt"))))
    }
  }

  @Test
  fun testShortenedDiffstatPathPutsFileOfFileSectionFirst() {
    assertEquals("src/Foo.txt", relativePaths(referenceAt(mail(".../<caret>Foo.txt", "src/Foo.txt"))).first())
  }

  @Test
  fun testShortenedDiffstatPathKeepsBaseDirectoriesWithoutPrefixDirectory() {
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertEquals(listOf("src/Foo.txt"), relativePaths(referenceAt(mail(".../src/<caret>Foo.txt", "missing/src/Foo.txt"))))
    }
  }

  @Test
  fun testShortenedDiffstatPathHasNoReferenceOnDots() {
    myFixture.configureByText("a.patch", "Subject: x\n---\n .../src/Foo.txt | 2 +-\n")
    val references = ReadAction.computeBlocking<List<String>, RuntimeException> {
      PsiTreeUtil.findChildOfType(myFixture.file, PatchPathLine::class.java)!!.references.map { it.rangeInElement.substring(it.element.text) }
    }
    assertEquals(listOf("src", "Foo.txt", "2 +-"), references)
  }

  @Test
  fun testDirectorySegmentResolvesToDirectory() {
    assertEquals(listOf("src"), relativePaths(referenceAt("--- a/s<caret>rc/Foo.txt")))
    assertEquals(listOf("other/lib"), relativePaths(referenceAt("--- a/x/l<caret>ib/Foo.txt")))
  }

  @Test
  fun testEmptySegmentIsSkipped() {
    assertEquals("src/Foo.txt", relativePaths(referenceAt("--- a/src//<caret>Foo.txt")).first())
  }

  @Test
  fun testGitCommandHasTwoReferences() {
    myFixture.configureByText("a.patch", "diff --git a/src/Foo.txt b/src/Foo.txt")
    val references = ReadAction.computeBlocking<Array<PsiReference>, RuntimeException> {
      PsiTreeUtil.findChildOfType(myFixture.file, PatchPathLine::class.java)!!.references
    }
    assertEquals(listOf("src", "Foo.txt", "src", "Foo.txt"), ReadAction.computeBlocking<List<String>, RuntimeException> {
      references.map { it.rangeInElement.substring(it.element.text) }
    })
    for (reference in ReadAction.computeBlocking<List<PsiReference>, RuntimeException> { references.filter { it.canonicalText == "Foo.txt" } }) {
      assertEquals("src/Foo.txt", relativePaths(reference as PsiPolyVariantReference).first())
    }
  }

  @Test
  fun testDevNullHasNoReference() {
    myFixture.configureByText("a.patch", "--- /dev/<caret>null")
    assertNull(ReadAction.computeBlocking<PsiReference?, RuntimeException> { myFixture.file.findReferenceAt(myFixture.caretOffset) })
  }

  @Test
  fun testOtherBaseResolvesBySuffixOrder() {
    assertEquals(listOf("src/Foo.txt", "other/lib/Foo.txt"), relativePaths(referenceAt("--- a/x/src/<caret>Foo.txt")))
  }

  @Test
  fun testCandidatesAreDeduplicated() {
    assertEquals(listOf("src/Foo.txt", "other/lib/Foo.txt"), relativePaths(referenceAt("--- a/src/<caret>Foo.txt")))
  }

  @Test
  fun testMissingFileResolvesToNothing() {
    val reference = referenceAt("--- a/src/<caret>Missing.txt")
    assertTrue(reference.isSoft)
    assertEquals(emptyList<ResolveResult>(), resolveResults(reference))
    myFixture.checkHighlighting()
  }

  @Test
  fun testDumbModeResolvesWithoutIndex() {
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertEquals(listOf("src/Foo.txt"), relativePaths(referenceAt("--- a/src/<caret>Foo.txt")))
      assertEquals(listOf("src/Foo.txt"), relativePaths(referenceAt("--- a/x/src/<caret>Foo.txt")))
      assertEquals(listOf("other/lib/Foo.txt"), relativePaths(referenceAt("--- a/y/other/lib/<caret>Foo.txt")))
      assertEquals(emptyList<ResolveResult>(), resolveResults(referenceAt("--- a/x/<caret>Missing.txt")))
    }
  }

  @Test
  fun testSmartModeAfterDumbModeUsesIndex() {
    val reference = referenceAt("--- a/x/src/<caret>Foo.txt")
    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.project) {
      assertEquals(listOf("src/Foo.txt"), relativePaths(reference))
    }
    assertEquals(listOf("src/Foo.txt", "other/lib/Foo.txt"), relativePaths(reference))
  }

  @Test
  fun testRenameKeepsPatchText(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("src/Bar.txt", "bar")
    val text = "--- a/src/Bar.txt"
    myFixture.configureByText("a.patch", text)
    assertTrue(ReadAction.computeBlocking<Boolean, RuntimeException> {
      PsiTreeUtil.findChildOfType(myFixture.file, PatchPathLine::class.java)!!.references.last().isReferenceTo(file)
    })
    withContext(Dispatchers.EDT) {
      myFixture.renameElement(file, "Baz.txt")
    }
    assertEquals(text, ReadAction.computeBlocking<String, RuntimeException> { myFixture.file.text })
  }

  @Test
  fun testPathLineKeepsReference() {
    val file = myFixture.addFileToProject("src/Single.txt", "single")
    myFixture.configureByText("a.patch", "--- a/src/Single.txt\n+++ b/src/<caret>Single.txt\n@@ -1,1 +1,1 @@\n-a\n+b")
    assertEquals(file, ReadAction.computeBlocking<Any, RuntimeException> {
      GotoDeclarationAction.findAllTargetElements(myFixture.project, myFixture.editor, myFixture.caretOffset).single()
    })
  }

  @Test
  fun testReferenceHasNoVariants() {
    val reference = referenceAt("--- a/src/<caret>Foo.txt")
    assertEquals(emptyList<Any>(), ReadAction.computeBlocking<List<Any>, RuntimeException> { reference.variants.toList() })
  }

  @Test
  fun testCompletesSegmentInChainCandidates(): Unit = timeoutRunBlocking {
    myFixture.addFileToProject("src/Fob.txt", "fob")
    myFixture.configureByText("a.patch", "diff --git a/src/Fo<caret> b/src/Foo.txt")
    withContext(Dispatchers.EDT) {
      myFixture.completeBasic()
      assertEquals(listOf("Foo.txt", "Fob.txt").sorted(), myFixture.lookupElementStrings!!.sorted())
    }
  }

  @Test
  fun testCompletesFirstSegmentInBaseDirectories(): Unit = timeoutRunBlocking {
    myFixture.configureByText("a.patch", "--- a/oth<caret>")
    withContext(Dispatchers.EDT) {
      myFixture.completeBasic()
      myFixture.checkResult("--- a/other")
    }
  }

  @Test
  fun testPatchAboveDefaultIntellisenseLimitResolves() {
    val preamble = ("x".repeat(99) + "\n").repeat(FileSizeLimit.getDefaultIntellisenseLimit() / 100 + 1)
    val reference = referenceAt(preamble + "--- a/src/<caret>Foo.txt\n+++ b/src/Foo.txt\n@@ -1 +1 @@\n-foo\n+bar\n")
    assertTrue(ReadAction.computeBlocking<Int, RuntimeException> { myFixture.file.textLength } > FileSizeLimit.getDefaultIntellisenseLimit())
    assertInstanceOf(PatchFile::class.java, myFixture.file)
    assertEquals(listOf("src/Foo.txt", "other/lib/Foo.txt"), relativePaths(reference))
  }

  /** Returns a mail with one diffstat line of [diffstatPath] and a file section for each of [sectionPaths]. */
  private fun mail(diffstatPath: String, vararg sectionPaths: String): String =
    "Subject: x\n---\n $diffstatPath | 2 +-\n 1 file changed\n\n" +
    sectionPaths.joinToString("") { "diff --git a/$it b/$it\n--- a/$it\n+++ b/$it\n@@ -1 +1 @@\n-a\n+b\n" }

  private fun referenceAt(line: String): PsiPolyVariantReference {
    myFixture.configureByText("a.patch", line)
    val reference = ReadAction.computeBlocking<PsiReference?, RuntimeException> { myFixture.file.findReferenceAt(myFixture.caretOffset) }
    assertNotNull(reference, line)
    return reference as PsiPolyVariantReference
  }

  private fun relativePaths(reference: PsiPolyVariantReference): List<String?> {
    val projectDir = myFixture.project.guessProjectDir()!!
    return ReadAction.computeBlocking<List<String?>, RuntimeException> {
      reference.multiResolve(false).map {
        VfsUtilCore.getRelativePath((it.element as PsiFileSystemItem).virtualFile, projectDir)
      }
    }
  }

  private fun resolveResults(reference: PsiPolyVariantReference): List<ResolveResult> =
    ReadAction.computeBlocking<List<ResolveResult>, RuntimeException> { reference.multiResolve(false).toList() }

  @Test
  fun testReferencesOfQuotedPathCoverWrittenSegments(): Unit = timeoutRunBlocking {
    val file = myFixture.configureByText("a.patch", "+++ \"b/src/\\321\\204.txt\"")
    readAction {
      val element = PsiTreeUtil.findChildOfType(file, PatchPathLine::class.java)!!
      val path = element.paths().single()
      assertEquals("src/\\321\\204.txt", path.pathRange(element.text).substring(element.text))
      val references = PatchPathReferenceSet(element, path).allReferences
      assertEquals(listOf("src" to "src", "\\321\\204.txt" to "\u0444.txt"),
                   references.map { it.rangeInElement.substring(element.text) to it.text })
    }
  }
}
