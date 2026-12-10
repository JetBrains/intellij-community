package com.intellij.grazie.markdown.specification.inspection

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class SpecificationContradictionInspectionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private val project get() = myFixture.project
  private var cacheResets = 0

  @BeforeEach
  fun setUp() {
    myFixture.testDataPath = "${PathManager.getHomePath()}/community/plugins/grazie/markdown/specification/test/testData"
  }

  @Test
  fun testSelectsExactlyTwoRegistrationFilesInBothDirections() {
    val frontend = myFixture.addFileToProject(
      "frontend/AGENTS.md",
      """
        # Frontend module registration

        No JPS module may be registered with `jps-module.mjs`.
        Register modules by editing `modules.xml` by hand.
        Do not use the helper to update the `.iml` file.
      """.trimIndent(),
    )
    val backend = myFixture.addFileToProject(
      "backend/AGENTS.md",
      """
        # Backend module registration

        All JPS modules must be registered with `jps-module.mjs`.
        The helper updates the `.iml` file and `modules.xml`.
        Never edit `modules.xml` by hand.
      """.trimIndent(),
    )
    val inspection = SpecificationContradictionInspection()

    assertEquals(
      setOf(relativePath(frontend), relativePath(backend)),
      dependencyPaths(runReadAction { inspection.getDependencies(frontend) }),
    )
    assertEquals(
      setOf(relativePath(frontend), relativePath(backend)),
      dependencyPaths(runReadAction { inspection.getDependencies(backend) }),
    )
  }

  @Test
  fun testSimilarFilesShareOneSet() {
    val fileA = myFixture.addFileToProject("a/AGENTS.md", "bridgeab alphaonly")
    val fileB = myFixture.addFileToProject("b/AGENTS.md", "bridgeab bridgebc")
    val fileC = myFixture.addFileToProject("c/AGENTS.md", "bridgebc gammaonly")
    val expected = setOf(relativePath(fileA), relativePath(fileB), relativePath(fileC))

    assertEquals(expected, computeDependencies(fileC))
    assertEquals(expected, computeDependencies(fileA))
    assertEquals(expected, computeDependencies(fileB))
  }

  @Test
  fun testSplitsWordsAsTheWordIndex() {
    val fileA = myFixture.addFileToProject("a/AGENTS.md", "bridgeword alphaonly")
    val fileB = myFixture.addFileToProject("b/AGENTS.md", "bridgeword_tail gammaonly")

    assertEquals(setOf(relativePath(fileA)), computeDependencies(fileA))
    assertEquals(setOf(relativePath(fileB)), computeDependencies(fileB))
  }

  @Test
  fun testUpdatesDependenciesAfterCandidateEditAndLinkAddition(): Unit = timeoutRunBlocking {
    myFixture.copyDirectoryToProject("specification-contradiction-test", "specification-contradiction-test")
    val noise = myFixture.addFileToProject("noise/SKILL.md", "Recipes for making soup and baking bread.")
    val editableCandidate = myFixture.addFileToProject("candidate/AGENTS.md", "Recipes for making soup and baking bread.")
    val inspection = SpecificationContradictionInspection()
    val backend = findPsiFile("specification-contradiction-test/backend/AGENTS.md")
    val frontend = findPsiFile("specification-contradiction-test/frontend/AGENTS.md")

    val linkedFile = myFixture.addFileToProject(
      "specification-contradiction-test/backend/database/SKILL.md",
      "Database schema migrations.",
    )
    val backendDependencies = dependencyPaths(runReadAction { inspection.getDependencies(backend) })
    assertTrue(backendDependencies.contains("specification-contradiction-test/frontend/AGENTS.md"))
    assertFalse(backendDependencies.contains(relativePath(noise)))
    assertFalse(backendDependencies.contains(relativePath(editableCandidate)))
    assertFalse(backendDependencies.contains(relativePath(linkedFile)))

    val frontendDependencies = dependencyPaths(runReadAction { inspection.getDependencies(frontend) })
    assertTrue(frontendDependencies.contains("specification-contradiction-test/frontend/SKILL.md"))
    assertTrue(frontendDependencies.contains("specification-contradiction-test/backend/AGENTS.md"))

    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(editableCandidate.virtualFile)
      myFixture.editor.caretModel.moveToOffset(editableCandidate.textLength)
      myFixture.type(" All JPS modules must be registered with jps-module.mjs. The helper updates the .iml file and modules.xml.")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    val dependenciesAfterCandidateEdit = dependencyPaths(
      runReadAction { inspection.getDependencies(findPsiFile("specification-contradiction-test/backend/AGENTS.md")) },
    )
    assertTrue(dependenciesAfterCandidateEdit.contains(relativePath(editableCandidate)))

    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(backend.virtualFile)
      myFixture.editor.caretModel.moveToOffset(backend.textLength)
      myFixture.type("\nSee [database details](database/SKILL.md).")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    val dependenciesAfterLink = dependencyPaths(
      runReadAction { inspection.getDependencies(findPsiFile("specification-contradiction-test/backend/AGENTS.md")) },
    )
    assertTrue(dependenciesAfterLink.contains(relativePath(linkedFile)))

    withContext(Dispatchers.EDT) {
      myFixture.editor.caretModel.moveToOffset(myFixture.editor.document.textLength)
      myFixture.type(" Additional backend wording.")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }

    assertEquals(
      dependenciesAfterLink,
      dependencyPaths(runReadAction { inspection.getDependencies(findPsiFile("specification-contradiction-test/backend/AGENTS.md")) }),
    )
  }

  @Test
  fun testSkipsCopiesOfOneSkill() {
    val skill = myFixture.addFileToProject("agents/skills/notebook-for-experiment/SKILL.md", "# Notebook for experiment")
    val copy = myFixture.addFileToProject("claude/skills/notebook-for-experiment/SKILL.md", "# Notebook for experiment")

    assertEquals(setOf(relativePath(skill)), computeDependencies(skill))
    assertFalse((copy as PsiFileImpl).isContentsLoaded)
  }

  @Test
  fun testDoesNotLoadFilesThatAreNotDependencies() {
    val skill = myFixture.addFileToProject("skills/notebook-for-experiment/SKILL.md", "# Notebook for experiment")
    val agents = myFixture.addFileToProject("AGENTS.md", "See [the notebook](skills/notebook-for-experiment/SKILL.md).")
    val readme = myFixture.addFileToProject("notes/README.md", "Every skill has a SKILL.md file.")

    assertEquals(setOf(relativePath(skill), relativePath(agents)), computeDependencies(skill))
    assertFalse((readme as PsiFileImpl).isContentsLoaded)
  }

  @Test
  fun testSkipsTooLargeDependencySet() {
    val agents = myFixture.addFileToProject("AGENTS.md", (1..100).joinToString("\n") { "[Part $it](part$it/SKILL.md)" })
    for (part in 1..100) {
      myFixture.addFileToProject("part$part/SKILL.md", "# Part $part")
    }

    assertNull(runReadAction { SpecificationContradictionInspection().getDependencies(agents) })
  }

  @Test
  fun testSkipsSetWithTooLargeSimilarFile() {
    val fileA = myFixture.addFileToProject("a/AGENTS.md", "bridgeab alphaonly")
    myFixture.addFileToProject("b/AGENTS.md", "bridgeab gammaonly")
    for (part in 1..100) {
      myFixture.addFileToProject("part$part/SKILL.md", "[B](../b/AGENTS.md)")
    }

    assertNull(runReadAction { SpecificationContradictionInspection().getDependencies(fileA) })
  }

  /** Computes the dependency set again. A new file changes the VFS structure, and this clears the cache. */
  private fun computeDependencies(file: PsiFile): Set<String> {
    myFixture.addFileToProject("cache-reset-${cacheResets++}.txt", "")
    return dependencyPaths(runReadAction { SpecificationContradictionInspection().getDependencies(file) })
  }

  private fun findPsiFile(path: String): PsiFile {
    val virtualFile = myFixture.findFileInTempDir(path) ?: error("File not found: $path")
    return runReadAction { PsiManager.getInstance(project).findFile(virtualFile) } ?: error("PSI file not found: $path")
  }

  private fun dependencyPaths(files: Set<PsiFile>?): Set<String> = checkNotNull(files).mapTo(HashSet(), ::relativePath)

  private fun relativePath(file: PsiFile): String = relativePath(file.virtualFile)

  private fun relativePath(file: VirtualFile): String =
    checkNotNull(VfsUtilCore.getRelativePath(file, checkNotNull(myFixture.tempDirFixture.getFile(""))))
}
