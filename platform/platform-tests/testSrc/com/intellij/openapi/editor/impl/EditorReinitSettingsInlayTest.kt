// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.EditorCustomElementRenderer
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.InlayModel
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.UsePMarkerImplementation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@Suppress("SuspiciousPackagePrivateAccess")
@TestApplication
@UsePMarkerImplementation
internal class EditorReinitSettingsInlayTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `settings refresh updates the inlays without a repaint of each one`(): Unit = timeoutRunBlocking {
    checkSettingsRefresh()
  }

  @Test
  @UsePMarkerImplementation(false)
  fun `settings refresh updates the legacy inlays without a repaint of each one`(): Unit = timeoutRunBlocking {
    checkSettingsRefresh()
  }

  @Test
  fun `settings refresh updates the inline inlays before the block inlays`(): Unit = timeoutRunBlocking {
    checkUpdateOrder()
  }

  @Test
  @UsePMarkerImplementation(false)
  fun `settings refresh updates the legacy inline inlays before the block inlays`(): Unit = timeoutRunBlocking {
    checkUpdateOrder()
  }

  private suspend fun checkUpdateOrder() {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl("  a\nb", true)) as EditorImpl
      try {
        val model = editor.inlayModel
        var inlineWidth = 10
        val inline = model.addInlineElement(1, object : EditorCustomElementRenderer {
          override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            return inlineWidth
          }
        })!!
        val inlineWidthsSeenByBlock = ArrayList<Int>()
        model.addBlockElement(0, false, true, 0, object : EditorCustomElementRenderer {
          override fun calcWidthInPixels(inlay: Inlay<*>): Int {
            inlineWidthsSeenByBlock.add(inline.widthInPixels)
            return 10
          }
        })
        inlineWidthsSeenByBlock.clear()
        inlineWidth = 50

        editor.reinitSettings()

        assertThat(inlineWidthsSeenByBlock).containsExactly(50)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }

  private suspend fun checkSettingsRefresh() {
    withContext(Dispatchers.EDT) {
      val factory = EditorFactory.getInstance()
      val editor = factory.createEditor(DocumentImpl("a\nb\nc", true)) as EditorImpl
      try {
        var width = 20
        val repaintSkippedDuringUpdate = ArrayList<Boolean>()
        val renderer = EditorCustomElementRenderer { inlay ->
          repaintSkippedDuringUpdate.add((inlay.editor as EditorImpl).inlayModel.isUpdatingAllInlays)
          width
        }
        val model = editor.inlayModel
        val inline = model.addInlineElement(1, renderer)!!
        val block = model.addBlockElement(2, false, false, 0, renderer)
        val updatedOutsideBatch = ArrayList<Inlay<*>>()
        model.addListener(object : InlayModel.Listener {
          override fun onUpdated(inlay: Inlay<*>, changeFlags: Int) {
            assertThat(model.isInBatchMode).isFalse()
            updatedOutsideBatch.add(inlay)
          }
        }, disposable)
        repaintSkippedDuringUpdate.clear()
        width += 1_000

        editor.reinitSettings()

        assertThat(repaintSkippedDuringUpdate).hasSize(2).containsOnly(true)
        assertThat(updatedOutsideBatch).containsExactlyInAnyOrder(inline, block)
        assertThat(model.isUpdatingAllInlays).isFalse()
        assertThat(inline.widthInPixels).isEqualTo(width)
        assertThat(block.widthInPixels).isEqualTo(width)

        repaintSkippedDuringUpdate.clear()
        inline.update()

        assertThat(repaintSkippedDuringUpdate).containsExactly(false)
      } finally {
        factory.releaseEditor(editor)
      }
    }
  }
}
