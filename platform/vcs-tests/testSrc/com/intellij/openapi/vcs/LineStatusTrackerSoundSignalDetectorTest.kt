// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.ide.soundSignals.SoundSignal
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.EditorKind
import com.intellij.openapi.vcs.ex.LineStatusTrackerSoundSignalDetector
import com.intellij.openapi.vcs.ex.LocalLineStatusTracker
import com.intellij.openapi.vcs.ex.VcsSoundSignalProvider
import com.intellij.openapi.vcs.ex.VcsSoundSignals
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class LineStatusTrackerSoundSignalDetectorTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by lineStatusTrackerFixture(projectFixture)

  private val detector = LineStatusTrackerSoundSignalDetector()

  @Test
  fun `test the VCS provider publishes valid signals`(): Unit = fixture.runTest {
    val signals = VcsSoundSignalProvider().soundSignals

    assertEquals(listOf("vcs.gutter.inserted", "vcs.gutter.deleted", "vcs.gutter.modified"), signals.map { it.id })
    for (signal in signals) {
      assertTrue(signal.title.isNotBlank())
      val sound = checkNotNull(signal.ownerClass.classLoader.getResourceAsStream(signal.sounds.single())) { "No sound for '${signal.id}'" }
      assertTrue(sound.use { it.read() } != -1)
    }
  }

  @Test
  fun `test an inserted line yields the inserted signal`(): Unit = fixture.runTest {
    test("A_B_C_", "A_C_") {
      // "B" is present locally but not in the base revision
      withEditor { editor ->
        assertEquals(setOf(VcsSoundSignals.GUTTER_INSERTED), detect(editor, line = 1))
      }
    }
  }

  @Test
  fun `test a deleted line yields the deleted signal`(): Unit = fixture.runTest {
    test("A_C_", "A_B_C_") {
      // "B" was removed locally; the range is empty, and getRangesForLines matches it on its line1
      withEditor { editor ->
        assertEquals(setOf(VcsSoundSignals.GUTTER_DELETED), detect(editor, line = 1))
      }
    }
  }

  @Test
  fun `test a modified line yields the modified signal`(): Unit = fixture.runTest {
    test("A_X_C_", "A_B_C_") {
      withEditor { editor ->
        assertEquals(setOf(VcsSoundSignals.GUTTER_MODIFIED), detect(editor, line = 1))
      }
    }
  }

  @Test
  fun `test an unchanged line is silent`(): Unit = fixture.runTest {
    test("A_B_C_", "A_C_") {
      withEditor { editor ->
        assertEquals(emptySet<SoundSignal>(), detect(editor, line = 0))
      }
    }
  }

  @Test
  fun `test a hidden gutter is silent`(): Unit = fixture.runTest {
    test("A_B_C_", "A_C_") {
      withEditor { editor ->
        editor.settings.isLineMarkerAreaShown = false

        assertEquals(emptySet<SoundSignal>(), detect(editor, line = 1))
      }
    }
  }

  @Test
  fun `test a non-main editor is silent`(): Unit = fixture.runTest {
    test("A_B_C_", "A_C_") {
      withEditor(EditorKind.CONSOLE) { editor ->
        assertEquals(emptySet<SoundSignal>(), detect(editor, line = 1))
      }
    }
  }

  @Test
  fun `test an invisible tracker is silent`(): Unit = fixture.runTest {
    test("A_B_C_", "A_C_") {
      withTrackerHidden {
        withEditor { editor ->
          assertEquals(emptySet<SoundSignal>(), detect(editor, line = 1))
        }
      }
    }
  }

  private fun detect(editor: Editor, line: Int): Set<SoundSignal> =
    detector.detect(editor, line, editor.document.getLineStartOffset(line)).mapTo(HashSet()) { it.signal }

  private fun TrackerModificationsTest.withTrackerHidden(body: () -> Unit) {
    val previousMode = tracker.mode
    tracker.mode = LocalLineStatusTracker.Mode(false, previousMode.showErrorStripeMarkers, previousMode.detectWhitespaceChangedLines)
    try {
      body()
    }
    finally {
      tracker.mode = previousMode
    }
  }

  /** `withOpenedEditor` in the base class creates no [Editor], only a tracker, so one is built here over the same document. */
  private fun TrackerModificationsTest.withEditor(kind: EditorKind = EditorKind.MAIN_EDITOR, body: (Editor) -> Unit) {
    val factory = EditorFactory.getInstance()
    val editor = factory.createEditor(document, fixture.project, kind)
    try {
      body(editor)
    }
    finally {
      factory.releaseEditor(editor)
    }
  }
}
