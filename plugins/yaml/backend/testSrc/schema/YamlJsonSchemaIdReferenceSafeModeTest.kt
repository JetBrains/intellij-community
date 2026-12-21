// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.schema

import com.intellij.codeInsight.completion.CompletionUtilCore
import com.intellij.ide.TrustedFiles
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
internal class YamlJsonSchemaIdReferenceSafeModeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
  }

  @AfterEach
  fun tearDown() {
    TrustedProjects.setProjectTrusted(project, true)
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `schema comment completion does not load remote catalog in safe mode`(): Unit = timeoutRunBlocking {
    TrustedProjects.setProjectTrusted(project, true)
    val service = JsonSchemaService.Impl.get(project)
    val catalogLoads = AtomicInteger()
    service.catalogManager.registerTestCatalogLoader({
      catalogLoads.incrementAndGet()
      null
    }, disposable)

    val text = "# yaml-language-server: ${'$'}schema=${CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED}\nfoo: 1\n"
    val outsideDir = Files.createTempDirectory("yaml-schema-id-completion-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val filePath = Files.writeString(outsideDir.resolve("external.yaml"), text)
      val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath)!!
      TrustedFiles.markExternallyOpened(virtualFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(virtualFile, project))

      readActionBlocking {
        val psiFile = PsiManager.getInstance(project).findFile(virtualFile)!!
        val comment = PsiTreeUtil.findChildOfType(psiFile, PsiComment::class.java)!!
        val refs = comment.references
        assertTrue(refs.isNotEmpty())
        refs.forEach { it.variants }
      }
      assertEquals(0, catalogLoads.get())

      val trustedPsi = myFixture.addFileToProject("trusted-schema-id.yaml", text)
      assertTrue(TrustedFiles.isTrusted(trustedPsi.virtualFile, project))
      readActionBlocking {
        val comment = PsiTreeUtil.findChildOfType(trustedPsi, PsiComment::class.java)!!
        val refs = comment.references
        assertTrue(refs.isNotEmpty())
        refs.forEach { it.variants }
      }
      assertTrue(catalogLoads.get() > 0)
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }
}
