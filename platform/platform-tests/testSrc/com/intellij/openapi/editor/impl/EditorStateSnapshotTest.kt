// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.markup.TextAttributes
import com.intellij.openapi.editor.state.ObservableStateListener
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.awt.Color

/**
 * The getters of [EditorImpl] for the paint and the view read the [EditorStateSnapshot] of its state, so each change of
 * the state must publish a new snapshot.
 */
@TestApplication
class EditorStateSnapshotTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by editorModelFixture(codeInsightModuleFixture(projectFixture))

  /**
   * The editor keeps no copy of the values. Its snapshot is the snapshot of the state, also after a change.
   */
  @Test
  fun testTheEditorSnapshotIsTheSnapshotOfTheState(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    assertSame(editorImpl.state.getSnapshot(), editorImpl.stateSnapshot)

    editorImpl.isInsertMode = !editorImpl.isInsertMode

    assertSame(editorImpl.state.getSnapshot(), editorImpl.stateSnapshot)
  }

  /**
   * A wrong position in [EditorStateSnapshot] gives an accessor the value of another property. So each setter must reach
   * its accessor and its getter, with a changed value and with the original value.
   */
  @Suppress("SuspiciousPackagePrivateAccess")
  @Test
  fun testEachSetterReachesItsAccessor(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val booleans: List<Accessors<Boolean>> = listOf(
      Accessors(editorImpl::setInsertMode, EditorStateSnapshot::isInsertMode, editorImpl::isInsertMode),
      Accessors(editorImpl::setOneLineMode, EditorStateSnapshot::isOneLineMode, editorImpl::isOneLineMode),
      Accessors(editorImpl::setRendererMode, EditorStateSnapshot::isRendererMode, editorImpl::isRendererMode),
      Accessors(
        editorImpl::setUseEditorAntialiasing,
        EditorStateSnapshot::useEditorAntialiasing,
        editorImpl::useEditorAntialiasing,
      ),
      Accessors(
        editorImpl::setShowPlaceholderWhenFocused,
        EditorStateSnapshot::getShowPlaceholderWhenFocused,
        editorImpl::getShowPlaceholderWhenFocused,
      ),
      Accessors(
        { editorImpl.state.disableDefaultSoftWrapsCalculation = it },
        EditorStateSnapshot::isDefaultSoftWrapsCalculationDisabled,
        { editorImpl.state.disableDefaultSoftWrapsCalculation },
      ),
    )
    for (accessors in booleans) {
      val original = accessors.getter()
      assertEachValueReachesTheAccessors(editorImpl, accessors, listOf(!original, original))
    }

    val orientation = Accessors(
      editorImpl::setVerticalScrollbarOrientation,
      EditorStateSnapshot::getVerticalScrollbarOrientation,
      editorImpl::getVerticalScrollbarOrientation,
    )
    assertEachValueReachesTheAccessors(
      editorImpl,
      orientation,
      listOf(EditorEx.VERTICAL_SCROLLBAR_LEFT, EditorEx.VERTICAL_SCROLLBAR_RIGHT),
    )

    val placeholder = Accessors(editorImpl::setPlaceholder, EditorStateSnapshot::getPlaceholder, editorImpl::getPlaceholder)
    assertEachValueReachesTheAccessors(editorImpl, placeholder, listOf("hint", null))

    val placeholderAttributes = Accessors(
      editorImpl::setPlaceholderAttributes,
      EditorStateSnapshot::getPlaceholderAttributes,
      editorImpl::getPlaceholderAttributes,
    )
    assertEachValueReachesTheAccessors(editorImpl, placeholderAttributes, listOf(TextAttributes(), null))
  }

  /**
   * A forced background replaces the background of the colors scheme, and the reset gives the scheme background back.
   */
  @Test
  fun testAForcedBackgroundReachesItsAccessor(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val schemeBackground = editorImpl.backgroundColor
    val forced = Color(1, 2, 3)

    editorImpl.backgroundColor = forced
    assertEquals(forced, editorImpl.stateSnapshot.getForcedBackground())
    assertEquals(forced, editorImpl.backgroundColor)

    editorImpl.setBackgroundColor(null)
    assertNull(editorImpl.stateSnapshot.getForcedBackground())
    assertEquals(schemeBackground, editorImpl.backgroundColor)
  }

  /**
   * A paint gives its own snapshot, so a later forced background must not reach the background of that snapshot.
   */
  @Test
  fun testTheBackgroundOfASnapshotIgnoresALaterForcedBackground(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val schemeBackground = editorImpl.backgroundColor
    val before = editorImpl.stateSnapshot

    editorImpl.backgroundColor = Color(1, 2, 3)
    assertEquals(schemeBackground, editorImpl.getBackgroundColor(before))
  }

  /**
   * A paint gives its own snapshot, so a later one-line mode must not reach the selection rule of that snapshot. The
   * test editor has no focus.
   */
  @Test
  fun testThePaintSelectionOfASnapshotIgnoresALaterOneLineMode(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val before = editorImpl.stateSnapshot

    editorImpl.isOneLineMode = true
    assertFalse(editorImpl.isPaintSelection)
    assertTrue(editorImpl.isPaintSelection(before))
  }

  /**
   * The text alignment and the scroll bar side give a derived value each.
   */
  @Test
  fun testTheDerivedAccessorsFollowTheirProperties(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl

    editorImpl.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_RIGHT)
    assertTrue(editorImpl.stateSnapshot.isRightAligned())
    assertTrue(editorImpl.isRightAligned)
    editorImpl.setHorizontalTextAlignment(EditorImpl.TEXT_ALIGNMENT_LEFT)
    assertFalse(editorImpl.stateSnapshot.isRightAligned())
    assertFalse(editorImpl.isRightAligned)

    editorImpl.verticalScrollbarOrientation = EditorEx.VERTICAL_SCROLLBAR_LEFT
    assertTrue(editorImpl.stateSnapshot.isMirrored())
    assertTrue(editorImpl.isMirrored)
    editorImpl.verticalScrollbarOrientation = EditorEx.VERTICAL_SCROLLBAR_RIGHT
    assertFalse(editorImpl.stateSnapshot.isMirrored())
    assertFalse(editorImpl.isMirrored)
  }

  /**
   * Only a one-line editor without a forced selection paints its selection only with the input focus. The test editor
   * has no focus, so [EditorImpl.isPaintSelection] gives the opposite of the snapshot value.
   */
  @Test
  fun testOnlyAOneLineEditorPaintsItsSelectionOnlyWithTheFocus(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl

    assertSelectionPaintedOnlyWithFocus(editorImpl, oneLineMode = false, selectionPainted = false, expected = false)
    assertSelectionPaintedOnlyWithFocus(editorImpl, oneLineMode = false, selectionPainted = true, expected = false)
    assertSelectionPaintedOnlyWithFocus(editorImpl, oneLineMode = true, selectionPainted = false, expected = true)
    assertSelectionPaintedOnlyWithFocus(editorImpl, oneLineMode = true, selectionPainted = true, expected = false)
  }

  /**
   * Each change publishes a new snapshot, and an older snapshot keeps its values.
   */
  @Test
  fun testAChangePublishesANewSnapshot(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val before = editorImpl.stateSnapshot
    val original = before.isInsertMode()

    editorImpl.isInsertMode = !original
    val after = editorImpl.stateSnapshot
    assertNotSame(before, after)
    assertEquals(original, before.isInsertMode())
    assertEquals(!original, after.isInsertMode())
  }

  /**
   * A later change of the text of a caller must not reach a snapshot. A new call with the changed text reaches the
   * editor.
   */
  @Test
  fun testASnapshotKeepsItsPlaceholder(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val text = StringBuilder("hint")

    editorImpl.setPlaceholder(text)
    val before = editorImpl.stateSnapshot
    text.append(" changed")
    assertEquals("hint", before.getPlaceholder().toString())
    assertEquals("hint", editorImpl.placeholder.toString())

    editorImpl.setPlaceholder(text)
    assertEquals("hint changed", editorImpl.stateSnapshot.getPlaceholder().toString())
  }

  /**
   * A later change of the attributes of a caller must not reach a snapshot. A new call with the changed attributes
   * reaches the editor.
   */
  @Test
  fun testASnapshotKeepsItsPlaceholderAttributes(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val attributes = TextAttributes()
    attributes.foregroundColor = Color.RED

    editorImpl.setPlaceholderAttributes(attributes)
    val before = editorImpl.stateSnapshot
    attributes.foregroundColor = Color.BLUE
    val kept = requireNotNull(before.getPlaceholderAttributes())
    assertEquals(Color.RED, kept.foregroundColor)

    editorImpl.setPlaceholderAttributes(attributes)
    val changed = requireNotNull(editorImpl.stateSnapshot.getPlaceholderAttributes())
    assertEquals(Color.BLUE, changed.foregroundColor)
  }

  /**
   * The getter gives a copy, so a change of its result must not reach the editor.
   */
  @Test
  fun testAChangeOfTheGottenAttributesDoesNotReachTheEditor(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val attributes = TextAttributes()
    attributes.foregroundColor = Color.RED
    editorImpl.setPlaceholderAttributes(attributes)

    val gotten = requireNotNull(editorImpl.placeholderAttributes)
    gotten.foregroundColor = Color.BLUE
    val stored = requireNotNull(editorImpl.stateSnapshot.getPlaceholderAttributes())
    assertEquals(Color.RED, stored.foregroundColor)
  }

  /**
   * The reactions of [EditorImpl] to a change read its getters, so a listener of the state must see the new value.
   */
  @Test
  fun testAListenerSeesTheNewValue(): Unit = fixture.runTest {
    initText("abc")
    val editorImpl = editor as EditorImpl
    val seen = ArrayList<Boolean>()
    editorImpl.state.addPropertyChangeListener(object : ObservableStateListener {
      override fun propertyChanged(event: ObservableStateListener.PropertyChangeEvent) {
        if (event.propertyName == EditorState.isOneLineModePropertyName) {
          seen.add(editorImpl.isOneLineMode)
        }
      }
    }, testRootDisposable)

    editorImpl.isOneLineMode = true
    assertEquals(listOf(true), seen)
  }

  /**
   * Sets each of [values] in turn, and checks that the accessor and the getter of [accessors] give it.
   */
  private fun <T> assertEachValueReachesTheAccessors(editor: EditorImpl, accessors: Accessors<T>, values: List<T>) {
    for (value in values) {
      accessors.setter(value)
      assertEquals(value, accessors.snapshotAccessor(editor.stateSnapshot))
      assertEquals(value, accessors.getter())
    }
  }

  private fun assertSelectionPaintedOnlyWithFocus(
    editor: EditorImpl,
    oneLineMode: Boolean,
    selectionPainted: Boolean,
    expected: Boolean,
  ) {
    editor.isOneLineMode = oneLineMode
    editor.setPaintSelection(selectionPainted)
    assertEquals(expected, editor.stateSnapshot.isSelectionPaintedOnlyWithFocus())
    assertEquals(!expected, editor.isPaintSelection)
  }

  /**
   * The setter of one value, its accessor in [EditorStateSnapshot], and its getter.
   */
  private class Accessors<T>(
    val setter: (T) -> Unit,
    val snapshotAccessor: (EditorStateSnapshot) -> T,
    val getter: () -> T,
  )
}
