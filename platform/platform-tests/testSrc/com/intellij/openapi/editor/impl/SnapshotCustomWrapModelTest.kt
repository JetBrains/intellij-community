// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.CustomFoldRegionRenderer
import com.intellij.openapi.editor.CustomWrap
import com.intellij.openapi.editor.CustomWrapModel
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.ex.DocumentPatch
import com.intellij.openapi.editor.impl.marker.PMarkerResolution
import com.intellij.openapi.editor.impl.marker.SnapshotRangeMarkerImpl
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.UsePMarkerImplementation
import com.intellij.util.ref.GCUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.awt.Graphics2D
import java.awt.geom.Rectangle2D
import java.lang.ref.WeakReference
import kotlin.time.Duration.Companion.minutes

@TestApplication
@UsePMarkerImplementation
@RegistryKey(key = "editor.custom.soft.wraps.support.enabled", value = "true")
class SnapshotCustomWrapModelTest {
  @Test
  fun `full traversal preserves wrap order after an edit`(@TestDisposable disposable: Disposable): Unit = timeoutRunBlocking {
    val state = withEditor("abcdefgh") { editor ->
      val model = editor.customWrapModel
      val removedOffsets = ArrayList<Int>()
      model.addListener(object : CustomWrapModel.Listener {
        override fun customWrapRemoved(wrap: CustomWrap) {
          removedOffsets.add(wrap.offset)
        }
      }, disposable)
      val hasWrapsBefore = model.hasWraps()
      val wraps = model.runBatchMutation {
        listOf(addWrap(6)!!, addWrap(2)!!, addWrap(4)!!)
      }

      editor.document.insertString(0, "xy")

      val allOffsets = model.getWraps().map { it.offset }
      val rangeOffsets = model.getWrapsInRange(5, 6).map { it.offset }
      val hasWrapsAfterInsertion = model.hasWraps()
      model.runBatchMutation { wraps.forEach { removeWrap(it) } }
      TraversalState(
        hasWrapsBefore = hasWrapsBefore,
        allOffsets = allOffsets,
        rangeOffsets = rangeOffsets,
        hasWrapsAfterInsertion = hasWrapsAfterInsertion,
        hasWrapsAfterRemoval = model.hasWraps(),
        removedOffsets = removedOffsets.toList(),
        remainingSoftWrapOffsets = editor.softWrapModel.registeredSoftWraps.map { it.start },
      )
    }

    assertThat(state.hasWrapsBefore).isFalse()
    assertThat(state.allOffsets).containsExactly(4, 6, 8)
    assertThat(state.rangeOffsets).containsExactly(6)
    assertThat(state.hasWrapsAfterInsertion).isTrue()
    assertThat(state.hasWrapsAfterRemoval).isFalse()
    assertThat(state.removedOffsets).containsExactly(8, 4, 6)
    assertThat(state.remainingSoftWrapOffsets).isEmpty()
  }

  @Test
  fun `custom wrap resolves in snapshot branches`(): Unit = timeoutRunBlocking {
    val state = withEditor("abc\ndef") { editor ->
      val document = editor.elfDocument as DocumentImpl
      val initialSnapshot = document.core.snapshot()
      val wrap = editor.customWrapModel.runBatchMutation { addWrap(5) }!!
      val snapshotWrap = wrap as SnapshotRangeMarkerImpl
      val rootStore = (editor.customWrapModel as CustomWrapModelImpl).rootStore()
      val markerStores = document.snapshotMarkerStores
      val shiftedBranch = markerStores.applyPatch(initialSnapshot, textPatch(0, 0, "x"))
      val invalidBranch = markerStores.applyPatch(initialSnapshot, textPatch(4, 5, ""))
      val shiftedResolution = snapshotWrap.resolve(rootStore.rootReference(shiftedBranch).get())
      val invalidResolution = snapshotWrap.resolve(rootStore.rootReference(invalidBranch).get())
      BranchState(
        wrap = wrap,
        initialRange = wrap.offset to wrap.offset,
        shiftedRange = PMarkerResolution.startOffset(shiftedResolution) to PMarkerResolution.endOffset(shiftedResolution),
        invalidRange = PMarkerResolution.startOffset(invalidResolution) to PMarkerResolution.endOffset(invalidResolution),
        invalidBranchIsValid = PMarkerResolution.isValid(invalidResolution),
        initialBranchIsValid = snapshotWrap.isValid,
      )
    }

    assertThat(state.wrap).isInstanceOf(SnapshotRangeMarkerImpl::class.java)
    assertThat(state.initialRange).isEqualTo(5 to 5)
    assertThat(state.shiftedRange).isEqualTo(6 to 6)
    assertThat(state.invalidRange).isEqualTo(state.initialRange)
    assertThat(state.invalidBranchIsValid).isFalse()
    assertThat(state.initialBranchIsValid).isTrue()
  }

  @Test
  fun `invalid custom wrap keeps its input offset and reports removal once`(): Unit = timeoutRunBlocking {
    val state = withEditor("abc\ndef") { editor ->
      val model = editor.customWrapModel
      val removedOffsets = ArrayList<Int>()
      val disposable = Disposer.newDisposable()
      try {
        model.addListener(object : CustomWrapModel.Listener {
          override fun customWrapRemoved(wrap: CustomWrap) {
            removedOffsets.add(wrap.offset)
          }
        }, disposable)
        val wrap = model.runBatchMutation { addWrap(5) }!!

        editor.document.deleteString(4, 5)

        EditState(
          wrapOffset = wrap.offset,
          remainingWraps = model.getWraps(),
          removedOffsets = removedOffsets.toList(),
          secondRemoval = model.runBatchMutation { removeWrap(wrap) },
        )
      }
      finally {
        Disposer.dispose(disposable)
      }
    }

    assertThat(state.wrapOffset).isEqualTo(5)
    assertThat(state.remainingWraps).isEmpty()
    assertThat(state.removedOffsets).containsExactly(5)
    assertThat(state.secondRemoval).isFalse()
  }

  @Test
  fun `a custom wrap gets its soft wrap when an edit invalidates the custom fold region that hid it`(): Unit = timeoutRunBlocking {
    val state = invalidateCustomFoldRegionOverCustomWrap(useSoftWraps = false)

    assertThat(state.softWrapsBefore).isEmpty()
    assertThat(state.regionIsValid).isFalse()
    assertThat(state.softWrapsAfter).containsExactly(13)
  }

  @Test
  fun `with soft wrapping, a custom wrap gets its soft wrap when an edit invalidates the custom fold region that hid it`(): Unit =
    timeoutRunBlocking {
      val state = invalidateCustomFoldRegionOverCustomWrap(useSoftWraps = true)

      assertThat(state.softWrapsBefore).isEmpty()
      assertThat(state.regionIsValid).isFalse()
      assertThat(state.softWrapsAfter).containsExactly(13)
    }

  @Test
  fun `move removes a custom wrap that reaches a line start`(): Unit = timeoutRunBlocking {
    val state = withEditor("abc\ndefghi") { editor ->
      val model = editor.customWrapModel
      val events = ArrayList<String>()
      val disposable = Disposer.newDisposable()
      try {
        model.addListener(object : CustomWrapModel.Listener {
          override fun customWrapAdded(wrap: CustomWrap) {
            events.add("add:${wrap.offset}")
          }

          override fun customWrapRemoved(wrap: CustomWrap) {
            events.add("remove:${wrap.offset}")
          }
        }, disposable)
        model.runBatchMutation { addWrap(6) }

        editor.document.moveText(6, 8, 4)

        MoveState(editor.document.text, model.getWraps(), events.toList())
      }
      finally {
        Disposer.dispose(disposable)
      }
    }

    assertThat(state.text).isEqualTo("abc\nfgdehi")
    assertThat(state.remainingWraps).isEmpty()
    assertThat(state.events).containsExactly("add:6", "remove:4")
  }

  @Test
  fun `editors keep separate custom wraps`(): Unit = timeoutRunBlocking {
    val document = DocumentImpl("abcdef", true)
    val state = withEditor(document) { firstEditor ->
      withEditor(document) { secondEditor ->
        val firstWrap = firstEditor.customWrapModel.runBatchMutation { addWrap(2) }!!
        val firstBefore = firstEditor.customWrapModel.getWraps()
        val secondBefore = secondEditor.customWrapModel.getWraps()
        val secondWrap = secondEditor.customWrapModel.runBatchMutation { addWrap(4) }!!
        EditorState(
          firstWrap = firstWrap,
          secondWrap = secondWrap,
          firstBefore = firstBefore,
          secondBefore = secondBefore,
          firstAfter = firstEditor.customWrapModel.getWraps(),
          secondAfter = secondEditor.customWrapModel.getWraps(),
        )
      }
    }

    assertThat(state.firstBefore).containsExactly(state.firstWrap)
    assertThat(state.secondBefore).isEmpty()
    assertThat(state.firstAfter).containsExactly(state.firstWrap)
    assertThat(state.secondAfter).containsExactly(state.secondWrap)
  }

  @Test
  fun `snapshot root retains a custom wrap`(): Unit = timeoutRunBlocking(timeout = 1.minutes) {
    val state = withEditor("abcdef") { editor ->
      val wrapReference = createWeakWrap(editor)

      GCUtil.tryGcSoftlyReachableObjects()

      RetentionState(wrapReference.get(), editor.customWrapModel.getWraps())
    }

    assertThat(state.wrap).isNotNull()
    assertThat(state.currentWraps).containsExactly(state.wrap)
  }

  private suspend fun <T> withEditor(text: String, action: suspend (EditorImpl) -> T): T {
    return withEditor(DocumentImpl(text, true), action)
  }

  private suspend fun <T> withEditor(document: DocumentImpl, action: suspend (EditorImpl) -> T): T {
    return withContext(Dispatchers.EDT) {
      val editorFactory = EditorFactory.getInstance()
      val editor = editorFactory.createEditor(document) as EditorImpl
      try {
        action(editor)
      }
      finally {
        editorFactory.releaseEditor(editor)
      }
    }
  }

  private data class BranchState(
    val wrap: CustomWrap,
    val initialRange: Pair<Int, Int>,
    val shiftedRange: Pair<Int, Int>,
    val invalidRange: Pair<Int, Int>,
    val invalidBranchIsValid: Boolean,
    val initialBranchIsValid: Boolean,
  )

  private data class TraversalState(
    val hasWrapsBefore: Boolean,
    val allOffsets: List<Int>,
    val rangeOffsets: List<Int>,
    val hasWrapsAfterInsertion: Boolean,
    val hasWrapsAfterRemoval: Boolean,
    val removedOffsets: List<Int>,
    val remainingSoftWrapOffsets: List<Int>,
  )

  private data class EditState(
    val wrapOffset: Int,
    val remainingWraps: List<CustomWrap>,
    val removedOffsets: List<Int>,
    val secondRemoval: Boolean,
  )

  private data class EditorState(
    val firstWrap: CustomWrap,
    val secondWrap: CustomWrap,
    val firstBefore: List<CustomWrap>,
    val secondBefore: List<CustomWrap>,
    val firstAfter: List<CustomWrap>,
    val secondAfter: List<CustomWrap>,
  )

  private data class MoveState(
    val text: String,
    val remainingWraps: List<CustomWrap>,
    val events: List<String>,
  )

  private data class RetentionState(
    val wrap: CustomWrap?,
    val currentWraps: List<CustomWrap>,
  )

  private data class CustomFoldInvalidationState(
    val softWrapsBefore: List<Int>,
    val regionIsValid: Boolean,
    val softWrapsAfter: List<Int>,
  )

  private val customRenderer: CustomFoldRegionRenderer = object : CustomFoldRegionRenderer {
    override fun calcWidthInPixels(region: CustomFoldRegion): Int = 10

    override fun calcHeightInPixels(region: CustomFoldRegion): Int = 10

    override fun paint(region: CustomFoldRegion, graphics: Graphics2D, targetRegion: Rectangle2D, textAttributes: TextAttributes) {
    }
  }

  /**
   * Hides the custom wrap at 8 under a collapsed custom fold region of lines 1 and 2.
   * An insertion of line breaks at the start of line 1 then moves the region off the line boundaries, so the edit invalidates the region.
   * The custom wrap moves to 13, on a line after the inserted text.
   */
  private suspend fun invalidateCustomFoldRegionOverCustomWrap(useSoftWraps: Boolean): CustomFoldInvalidationState {
    return withEditor("a\nbcd\nefg\nh") { editor ->
      if (useSoftWraps) {
        EditorTestUtil.configureSoftWraps(editor, 100)
      }
      editor.customWrapModel.runBatchMutation { addWrap(8) }
      lateinit var region: CustomFoldRegion
      editor.foldingModel.runBatchFoldingOperation {
        region = editor.foldingModel.addCustomLinesFolding(1, 2, customRenderer)!!
      }
      editor.softWrapModel.prepareToMapping()
      val softWrapsBefore = editor.softWrapModel.registeredSoftWraps.map { it.start }

      editor.document.insertString(2, "x\ny\nz")

      CustomFoldInvalidationState(
        softWrapsBefore = softWrapsBefore,
        regionIsValid = region.isValid,
        softWrapsAfter = editor.softWrapModel.registeredSoftWraps.map { it.start },
      )
    }
  }

  private fun createWeakWrap(editor: EditorImpl): WeakReference<CustomWrap> {
    return WeakReference(editor.customWrapModel.runBatchMutation { addWrap(2) }!!)
  }

  private fun textPatch(startOffset: Int, endOffset: Int, newFragment: String): DocumentPatch {
    return DocumentPatch.simple(
      startOffset = startOffset,
      endOffset = endOffset,
      newFragment = newFragment,
      newModStamp = 1,
      clearLineFlags = false,
    )
  }
}
