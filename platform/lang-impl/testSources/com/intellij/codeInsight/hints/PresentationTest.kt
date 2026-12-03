// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.hints.presentation.BiStatePresentation
import com.intellij.codeInsight.hints.presentation.ChangeOnClickPresentation
import com.intellij.codeInsight.hints.presentation.ContainerInlayPresentation
import com.intellij.codeInsight.hints.presentation.DynamicDelegatePresentation
import com.intellij.codeInsight.hints.presentation.InlayPresentation
import com.intellij.codeInsight.hints.presentation.InsetPresentation
import com.intellij.codeInsight.hints.presentation.PresentationFactory
import com.intellij.codeInsight.hints.presentation.RecursivelyUpdatingRootPresentation
import com.intellij.codeInsight.hints.presentation.SequencePresentation
import com.intellij.codeInsight.hints.presentation.SpacePresentation
import com.intellij.codeInsight.hints.presentation.StatefulPresentation
import com.intellij.codeInsight.hints.presentation.StaticDelegatePresentation
import com.intellij.codeInsight.hints.presentation.VerticalListInlayPresentation
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.impl.EditorImpl
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.Point
import java.awt.event.MouseEvent
import javax.swing.JPanel


class PresentationTest {

  @Test
  fun testSequenceDimension() {
    val presentation = SequencePresentation(listOf(SpacePresentation(10, 8), SpacePresentation(30, 5)))
    assertEquals(40, presentation.width)
    assertEquals(8, presentation.height)
  }

  @Test
  fun testSequenceMouseClick() {
    val left = ClickCheckingPresentation(SpacePresentation(50, 10), 40 to 5)
    val presentation = SequencePresentation(listOf(left, SpacePresentation(30, 10)))
    click(presentation, 40, 5)
  }

  @Test
  fun testSequenceMouseClick2() {
    val left = SpacePresentation(50, 10)
    val right = ClickCheckingPresentation(SpacePresentation(30, 10), 10 to 5)
    val presentation = SequencePresentation(listOf(left, right))
    click(presentation, 60, 5)
  }

  @Test
  fun testSequenceMouseClickOutside() {
    val left = ClickCheckingPresentation(SpacePresentation(50, 10), null)
    val right = ClickCheckingPresentation(SpacePresentation(30, 10), null)
    val presentation = SequencePresentation(listOf(left, right))
    click(presentation, 100, 5)
  }

  @Test
  fun testDynamicSize() {
    val first = ClickCheckingPresentation(SpacePresentation(1, 2), null)
    val second = ClickCheckingPresentation(SpacePresentation(3, 4), null)
    val presentation = DynamicDelegatePresentation(first)
    assertEquals(presentation.width, 1)
    assertEquals(presentation.height, 2)
    presentation.delegate = second
    assertEquals(presentation.width, 3)
    assertEquals(presentation.height, 4)
  }

  @Test
  fun testDynamicClicks() {
    val first = ClickCheckingPresentation(SpacePresentation(5, 8), 1 to 1)
    val second = ClickCheckingPresentation(SpacePresentation(10, 15), null)
    val presentation = DynamicDelegatePresentation(first)
    click(presentation, 1, 1)
    presentation.delegate = second
    second.expectedClick = 2 to 2
    first.expectedClick = null
    click(presentation, 2, 2)
  }

  @Test
  fun testSeqInInset() {
    val presentation = InsetPresentation(
      SequencePresentation(listOf(
        ClickCheckingPresentation(SpacePresentation(20, 10), 19 to 5),
        SpacePresentation(30, 10)
      )),
      left = 5
    )
    click(presentation, 24, 5)
  }

  @Test
  fun testSeqInInset2() {
    val presentation = InsetPresentation(
      SequencePresentation(listOf(
        ClickCheckingPresentation(SpacePresentation(20, 10), 1 to 5),
        SpacePresentation(30, 10)
      )),
      left = 5
    )
    click(presentation, 1, 5)
  }

  @Test
  fun testFoldedStateIsNotUpdatedAndStatelessComponentIsUpdated() {
    data class State(val data: String)
    class Presentation(val inner: InlayPresentation, data: String) : StatefulPresentation<State>(State(data), StateMark("TestMark")) {
      override fun getPresentation(): InlayPresentation = inner
      override fun toString(): String = ""
    }

    val old = Presentation(Presentation(SpacePresentation(10, 20), "inner"), "outer")
    val new = Presentation(Presentation(SpacePresentation(0, 1), "innerNew"), "outerNew")
    new.updateState(old)
    assertEquals("outer", new.state.data)
    val newInner = new.inner as Presentation
    assertEquals("inner", newInner.state.data)
    val (width, height) = newInner.inner as SpacePresentation
    assertEquals(0, width)
    assertEquals(1, height)
  }

  @Test
  fun testContainerPresentationMouseOutside() {
    val inner = ClickCheckingPresentation(SpacePresentation(50, 20), expectedClick = null)
    val presentation = ContainerInlayPresentation(inner, InlayPresentationFactory.Padding(3, 5, 6, 8), null, Color.RED)
    click(presentation, 1, 2)
  }

  @Test
  fun testContainerPresentationMouseInside() {
    val inner = ClickCheckingPresentation(SpacePresentation(50, 20), expectedClick = 7 to 4)
    val presentation = ContainerInlayPresentation(inner, InlayPresentationFactory.Padding(3, 5, 6, 8), null, Color.RED)
    click(presentation, 10, 10)
  }

  @Test
  fun testContainerPresentationSize() {
    val inner = SpacePresentation(50, 20)
    val presentation = ContainerInlayPresentation(inner, InlayPresentationFactory.Padding(3, 5, 6, 8), null, Color.RED)
    assertEquals(58, presentation.width)
    assertEquals(34, presentation.height)
  }

  @Test
  fun testVerticalPresentationClick() {
    val inner = ClickCheckingPresentation(SpacePresentation(10, 10), 5 to 5)
    val presentation = VerticalListInlayPresentation(listOf(
      SpacePresentation(20, 10),
      inner
    ))
    click(presentation, 5, 15)
    inner.assertWasClicked()
  }

  @Test
  fun testVerticalPresentationClickInSpareSpace() {
    val inner = ClickCheckingPresentation(SpacePresentation(10, 10), null)
    val presentation = VerticalListInlayPresentation(listOf(
      SpacePresentation(20, 10),
      inner
    ))
    click(presentation, 15, 15)
  }

  @Test
  fun testVerticalPresentationEvents() {
    val inner = SpacePresentation(10, 10)
    val presentation = VerticalListInlayPresentation(listOf(
      SpacePresentation(20, 10),
      inner
    ))
    val listener = ChangeCountingListener()
    presentation.addListener(listener)
    inner.fireContentChanged()
    assertTrue(listener.contentChanged)
  }

  @Test
  fun testHoverSeqPresentation() {
    var wasHover = false
    var hoverFinished = false
    val presentation = object: StaticDelegatePresentation(SpacePresentation(10, 10)) {
      override fun mouseMoved(event: MouseEvent, translated: Point) {
        wasHover = true
      }

      override fun mouseExited() {
        hoverFinished = true
      }
    }
    val seqPresentation = SequencePresentation(listOf(presentation))
    moveMouse(seqPresentation, 5, 5)
    seqPresentation.mouseExited()
    assertTrue(wasHover)
    assertTrue(hoverFinished)
  }
}

@TestApplication
class HeavyPresentationTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.configureByText("__Dummy__.java", "class A {}")
  }

  @Test
  fun testFoldedStateIsNotUpdatedAndStatelessComponentIsUpdated(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val factory = getFactory()

      val old = unwrapFolding(factory.folding(factory.smallText("outerPlaceholder")) {
        unwrapFolding(factory.folding(factory.smallText("innerPlaceholder")) {factory.smallText("text")})
      })

      val new = factory.folding(factory.smallText("outerPlaceholderNew")) {
        factory.folding(factory.smallText("innerPlaceholderNew")) {
          factory.smallText("newText")
        }
      }
      new.updateState(old)
      assertEquals("<clicked><clicked>newText", new.toString())
    }
  }

  @Test
  fun testFoldedBiState(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      with(getFactory()) {
        val inner = collapsible(
          prefix = smallText("("),
          collapsed = smallText("???"),
          expanded = {smallText("123456")},
          suffix = smallText(")"),
          startWithPlaceholder = false
        )
        val outer = collapsible(
          prefix = smallText("<"),
          collapsed = smallText("..."),
          expanded = {inner},
          suffix = smallText(">"),
          startWithPlaceholder = false
        )
        click((inner as SequencePresentation).presentations[0], 0, 0)
        val innerAfter = collapsible(
          prefix = smallText("("),
          collapsed = smallText("???"),
          expanded = {smallText("123456")},
          suffix = smallText(")"),
          startWithPlaceholder = false
        )
        val outerAfter = collapsible(
          prefix = smallText("<"),
          collapsed = smallText("..."),
          expanded = {innerAfter},
          suffix = smallText(">"),
          startWithPlaceholder = false
        )
        outerAfter.updateState(outer)
        val presentation = (innerAfter as SequencePresentation).presentations[1] as BiStatePresentation
        assertTrue(presentation.state.currentFirst)
      }
    }
  }

  @Test
  fun testSeqSmallTextChangesWidth(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      with(getFactory()) {
        val initial = roundWithBackground(seq(smallText(": "), smallText("number")))
        val final = roundWithBackground(seq(smallText(": "), smallText("void")))
        val requiresUpdate = final.updateState(initial)
        assertTrue(requiresUpdate)
        assertTrue(initial.width != final.width)
      }
    }
  }

  @Test
  fun testRecursiveRootPresentationListener(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val inner = SpacePresentation(10, 10)
      val r1 = RecursivelyUpdatingRootPresentation(inner)
      val listener = ChangeCountingListener()
      r1.addListener(listener)

      val afterUpdateInner = SpacePresentation(20, 20)
      r1.update(RecursivelyUpdatingRootPresentation(afterUpdateInner), myFixture.editor, getFactory())

      afterUpdateInner.fireContentChanged()

      assertEquals(2, listener.contentChangesCount) // one for update and one for fireContentChanged
    }
  }

  private fun getFactory() = PresentationFactory(myFixture.editor as EditorImpl)

  private fun unwrapFolding(presentation: InlayPresentation): InlayPresentation {
    presentation as ChangeOnClickPresentation
    presentation.state = ChangeOnClickPresentation.State(true)
    return presentation
  }
}

private fun click(presentation: InlayPresentation, x: Int, y: Int) {
  val event = MouseEvent(JPanel(), 0, 0, 0, x, y, 0, true, 0)
  presentation.mouseClicked(event, Point(x, y))
}

private fun moveMouse(presentation: InlayPresentation, x: Int, y: Int) {
  val event = MouseEvent(JPanel(), 0, 0, 0, x, y, 0, true, 0)
  presentation.mouseMoved(event, Point(x, y))
}