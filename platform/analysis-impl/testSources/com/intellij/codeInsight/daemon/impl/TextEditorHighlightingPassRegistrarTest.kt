// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl

import com.intellij.codeHighlighting.DirtyScopeTrackingHighlightingPassFactory
import com.intellij.codeHighlighting.Pass
import com.intellij.codeHighlighting.TextEditorHighlightingPass
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactory
import com.intellij.codeHighlighting.TextEditorHighlightingPassFactoryRegistrar
import com.intellij.codeHighlighting.TextEditorHighlightingPassRegistrar
import com.intellij.openapi.Disposable
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.psi.PsiFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
internal class TextEditorHighlightingPassRegistrarTest {
  companion object {
    private val projectFixture: TestFixture<Project> = projectFixture()
  }

  private val registrar: TextEditorHighlightingPassRegistrarImpl
    get() = TextEditorHighlightingPassRegistrar.getInstance(projectFixture.get()) as TextEditorHighlightingPassRegistrarImpl

  private val emptyPassFactory: TextEditorHighlightingPassFactory = TextEditorHighlightingPassFactory { _, _ -> null }

  @Test
  fun `a dynamically registered pass starts with the whole file dirty`(@TestDisposable disposable: Disposable) {
    val project = projectFixture.get()
    val passId = registrar.nextAvailableId
    assertFalse(FileStatus(project).containsDirtyScope(passId))

    val extension = TextEditorHighlightingPassFactoryRegistrar { passRegistrar, passProject ->
      if (passProject === project) {
        val factory = object : DirtyScopeTrackingHighlightingPassFactory {
          override fun getPassId(): Int = passId

          override fun createHighlightingPass(file: PsiFile, editor: Editor): TextEditorHighlightingPass? = null
        }
        passRegistrar.registerTextEditorHighlightingPass(factory, null, null, false, passId)
      }
    }
    TextEditorHighlightingPassRegistrarImpl.EP_NAME.point.registerExtension(extension, disposable)

    assertSame(WholeFileDirtyMarker.INSTANCE, FileStatus(project).getDirtyScope(passId))
  }

  @Test
  fun `rejects conflicting pass dependencies`() {
    val registrar = registrar
    val predecessor = intArrayOf(Pass.EXTERNAL_TOOLS)
    val passId = registrar.nextAvailableId
    val self = intArrayOf(passId)

    assertThrows<IllegalArgumentException> {
      registrar.registerTextEditorHighlightingPass(emptyPassFactory, predecessor, predecessor, false, passId)
    }
    assertThrows<IllegalArgumentException> {
      registrar.registerTextEditorHighlightingPass(emptyPassFactory, self, null, false, passId)
    }
    assertThrows<IllegalArgumentException> {
      registrar.registerTextEditorHighlightingPass(emptyPassFactory, null, self, false, passId)
    }
  }

  @Test
  fun `rejects invalid and unknown predecessor IDs`() {
    val registrar = registrar
    val passId = registrar.nextAvailableId
    val unknownPassId = registrar.nextAvailableId
    val known = intArrayOf(Pass.EXTERNAL_TOOLS)

    for (id in intArrayOf(0, -1, unknownPassId)) {
      val invalid = intArrayOf(id)
      assertThrows<IllegalArgumentException> {
        registrar.registerTextEditorHighlightingPass(emptyPassFactory, invalid, known, false, passId)
      }
      assertThrows<IllegalArgumentException> {
        registrar.registerTextEditorHighlightingPass(emptyPassFactory, known, invalid, false, passId)
      }
    }
  }

  @Test
  fun `requires predecessors to be registered before the dependent pass`(@TestDisposable disposable: Disposable) {
    val registrar = registrar
    Disposer.register(disposable, registrar::reRegisterFactories)
    val firstId = registrar.nextAvailableId
    val secondId = registrar.nextAvailableId
    val thirdId = registrar.nextAvailableId

    assertThrows<IllegalArgumentException> {
      registrar.registerTextEditorHighlightingPass(emptyPassFactory, intArrayOf(secondId), null, false, firstId)
    }

    assertEquals(firstId, registrar.registerTextEditorHighlightingPass(emptyPassFactory, null, null, false, firstId))
    assertEquals(thirdId, registrar.registerTextEditorHighlightingPass(emptyPassFactory, intArrayOf(firstId), null, false, thirdId))
    assertEquals(secondId, registrar.registerTextEditorHighlightingPass(emptyPassFactory, intArrayOf(thirdId), null, false, secondId))
  }
}
