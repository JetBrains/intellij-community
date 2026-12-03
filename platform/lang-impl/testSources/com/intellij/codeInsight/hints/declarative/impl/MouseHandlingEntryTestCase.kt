// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints.declarative.impl

import com.intellij.codeInsight.hints.declarative.CollapseState
import com.intellij.codeInsight.hints.declarative.CollapsiblePresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.HintFormat
import com.intellij.codeInsight.hints.declarative.InlayProviderPassInfo
import com.intellij.codeInsight.hints.declarative.InlineInlayPosition
import com.intellij.codeInsight.hints.declarative.PresentationTreeBuilder
import com.intellij.codeInsight.hints.declarative.impl.util.TinyTree
import com.intellij.codeInsight.hints.declarative.impl.views.InlayPresentationEntry
import com.intellij.codeInsight.hints.declarative.impl.views.TextInlayPresentationEntry
import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Test

@TestApplication
class MouseHandlingEntryTestCase {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @Test
  fun testCollapseExpand1(): Unit = timeoutRunBlocking {
    testClick("collapse", "expand", "collapse") {
      collapsibleList(CollapseState.Expanded, expandedState = {
        toggleButton {
          text("collapse")
        }
      }, collapsedState = {
        toggleButton {
          text("expand")
        }
      })
    }
  }

  @Test
  fun testCollapseExpand2(): Unit = timeoutRunBlocking {
    testClick("List|<|String|>", "List|<...>", "<") {
      genericList(CollapseState.Expanded) { text("String") }
    }
  }

  @Test
  fun testCollapseExpand3(): Unit = timeoutRunBlocking {
    testClick("List|<...>", "List|<|String|>", "<...>") {
      genericList(CollapseState.Collapsed) { text("String") }
    }
  }

  @Test
  fun testUpdateAfterCollapse1(): Unit = timeoutRunBlocking {
    testCollapseAndUpdate(
      initialStateBuilder = {
        genericList(CollapseState.Expanded) { text("String") }
      },
      updatedStateBuilder = {
        genericList(CollapseState.Expanded) { text("Integer") }
      },
      beforeClickText = "List|<|String|>",
      clickPlace = "<",
      afterClickText = "List|<...>",
      afterUpdateText = "List|<...>"
    )
  }

  @Test
  fun testUpdateAfterCollapse2(): Unit = timeoutRunBlocking {
    testCollapseAndUpdate(
      initialStateBuilder = {
        genericList(CollapseState.Expanded) { text("String") }
      },
      updatedStateBuilder = {
        genericList(CollapseState.Expanded) { genericList(CollapseState.Expanded) { text("Integer") } }
      },
      beforeClickText = "List|<|String|>",
      clickPlace = "<",
      afterClickText = "List|<...>",
      afterUpdateText = "List|<...>"
    )
  }

  @Test
  fun testUpdateAfterCollapse3(): Unit = timeoutRunBlocking {
    testCollapseAndUpdate(
      initialStateBuilder = {
        genericList(CollapseState.Expanded) { genericList(CollapseState.Expanded) { text("Integer") } }
      },
      updatedStateBuilder = {
        genericList(CollapseState.Expanded) { text("String") }
      },
      beforeClickText = "List|<|List|<|Integer|>|>",
      clickPlace = "<",
      afterClickText = "List|<...>",
      afterUpdateText = "List|<...>"
    )
  }

  @Test
  fun testUpdateAfterCollapse4(): Unit = timeoutRunBlocking {
    testCollapseAndUpdate(
      initialStateBuilder = {
        genericMap(
          CollapseState.Expanded,
          keyBuilder = {
            genericList(CollapseState.Expanded) { text("Integer") }
          },
          valueBuilder = {
            text("String")
          }
        )
      },
      updatedStateBuilder = {
        genericMap(
          CollapseState.Expanded,
          keyBuilder = {
            text("String")
          },
          valueBuilder = {
            genericList(CollapseState.Expanded) { text("Integer") }

          }
        )
      },
      beforeClickText = "Map|<|List|<|Integer|>|, |String|>",
      clickPlace = "<",
      occurenceIndex = 1,
      afterClickText = "Map|<|List|<...>|, |String|>",
      afterUpdateText = "Map|<|String|, |List|<|Integer|>|>"
    )
  }

  @Test
  fun testUpdateAfterCollapse5(): Unit = timeoutRunBlocking {
    testCollapseAndUpdate(
      initialStateBuilder = {
        genericMap(
          CollapseState.Expanded,
          keyBuilder = {
            genericList(CollapseState.Expanded) { text("Integer") }
          },
          valueBuilder = {
            text("String")
          }
        )
      },
      updatedStateBuilder = {
        genericMap(
          CollapseState.Expanded,
          keyBuilder = {
            genericMap(
              CollapseState.Expanded,
              keyBuilder = {
                text("A")
              },
              valueBuilder = {
                text("B")
              }
            )
          },
          valueBuilder = {
            genericList(CollapseState.Expanded) { text("Integer") }

          }
        )
      },
      beforeClickText = "Map|<|List|<|Integer|>|, |String|>",
      clickPlace = "<",
      occurenceIndex = 1,
      afterClickText = "Map|<|List|<...>|, |String|>",
      afterUpdateText = "Map|<|Map|<...>|, |List|<|Integer|>|>"
    )
  }

  private suspend fun testCollapseAndUpdate(initialStateBuilder: PresentationTreeBuilder.() -> Unit,
                                            updatedStateBuilder: PresentationTreeBuilder.() -> Unit,
                                            beforeClickText: String,
                                            clickPlace: String,
                                            occurenceIndex: Int = 0,
                                            afterClickText: String,
                                            afterUpdateText: String
  ) {
    myFixture.configureByText("test.txt", "my text")
    val provider = StoredHintsProvider()
    val pos = InlineInlayPosition(0, false)
    provider.hintAdder = {
      addPresentation(pos,
                      hintFormat = HintFormat.default) {
        initialStateBuilder()
      }
    }

    val providerPassInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerPassInfo).collectAndApply()
      val inlay = myFixture.editor.inlineDeclarativeHintInlays.single()
      val presentationList = inlay.renderer.presentationList
      val metricsBefore = presentationList.getSubViewMetrics(inlay.renderer.textMetricsStorage)
      val beforeClickEntries = inlay.renderer.presentationList.getEntries().toList()
      assertEquals(beforeClickText, beforeClickEntries.toText())
      var occurence = 0
      for (beforeClickEntry in beforeClickEntries) {
        if ((beforeClickEntry as TextInlayPresentationEntry).text == clickPlace) {
          if (occurence == occurenceIndex) {
            beforeClickEntry.simulateClick(inlay, presentationList)
            break
          }
          occurence++
        }
      }
      val afterClickEntries = presentationList.getEntries().toList()
      assertEquals(afterClickText, afterClickEntries.toText())
      val metricsAfterClick = presentationList.getSubViewMetrics(inlay.renderer.textMetricsStorage)
      assertNotSame(metricsBefore, metricsAfterClick, "Inlay presentation was invalidated after collapse click")

      provider.hintAdder = {
        addPresentation(pos,
                        hintFormat = HintFormat.default) {
          updatedStateBuilder()
        }
      }
      myFixture.createDeclarativeInlayHintsPass(providerPassInfo).collectAndApply()
      val updatedStateEntries = presentationList.getEntries().toList()
      assertEquals(afterUpdateText, updatedStateEntries.toText())
      val metricsAfterUpdate = presentationList.getSubViewMetrics(inlay.renderer.textMetricsStorage)
      assertNotSame(metricsAfterClick, metricsAfterUpdate, "Inlay presentation was invalidated after content update")
    }
  }

  private fun PresentationTreeBuilder.genericList(state: CollapseState,
                                                  insideGeneric: CollapsiblePresentationTreeBuilder.() -> Unit) {
    text("List")
    collapsibleList(state, expandedState = {
      toggleButton {
        text("<")
      }
      insideGeneric()
      toggleButton {
        text(">")
      }
    }, collapsedState = {
      toggleButton {
        text("<...>")
      }
    })
  }

  private fun PresentationTreeBuilder.genericMap(state: CollapseState,
                                                 keyBuilder: CollapsiblePresentationTreeBuilder.() -> Unit,
                                                 valueBuilder: CollapsiblePresentationTreeBuilder.() -> Unit,
                                                 ) {
    text("Map")
    collapsibleList(state, expandedState = {
      toggleButton {
        text("<")
      }
      keyBuilder()
      text(", ")
      valueBuilder()
      toggleButton {
        text(">")
      }
    }, collapsedState = {
      toggleButton {
        text("<...>")
      }
    })
  }


  private fun buildState(b: PresentationTreeBuilder.() -> Unit): TinyTree<Any?> {
    val root = PresentationTreeBuilderImpl.createRoot()
    with(root) {
      b()
    }
    return root.complete()
  }

  private suspend fun testClick(beforeClick: String, afterClick: String, click: String, b: PresentationTreeBuilder.() -> Unit) {
    myFixture.configureByText("test.txt", "my text")
    val provider = StoredHintsProvider()
    val pos = InlineInlayPosition(0, false)
    provider.hintAdder = {
      addPresentation(pos,
                      hintFormat = HintFormat.default) {
        b()
      }
    }
    val providerPassInfo = InlayProviderPassInfo(provider, "test.inlay.provider", emptyMap())
    withContext(Dispatchers.EDT) {
      myFixture.createDeclarativeInlayHintsPass(providerPassInfo).collectAndApply()
      val inlay = myFixture.editor.inlineDeclarativeHintInlays.single()
      val presentationList = inlay.renderer.presentationList
      val metricsBefore = presentationList.getSubViewMetrics(inlay.renderer.textMetricsStorage)
      val beforeClickEntries = presentationList.getEntries().toList()
      assertEquals(beforeClick, beforeClickEntries.toText())
      val entry = beforeClickEntries.find { (it as TextInlayPresentationEntry).text == click }!!
      entry.simulateClick(inlay, presentationList)
      val afterClickEntries = presentationList.getEntries().toList()
      assertEquals(afterClick, afterClickEntries.toText())
      val metricsAfter = presentationList.getSubViewMetrics(inlay.renderer.textMetricsStorage)
      assertNotSame(metricsBefore, metricsAfter, "Inlay presentation was invalidated after collapse click")
    }
  }
}

private fun List<InlayPresentationEntry>.toText(): String {
  return joinToString(separator = "|") { (it as TextInlayPresentationEntry).text }
}