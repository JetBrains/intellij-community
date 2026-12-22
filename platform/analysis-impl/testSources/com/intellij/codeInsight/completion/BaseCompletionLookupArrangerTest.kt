// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.completion

import com.intellij.codeInsight.completion.impl.CamelHumpMatcher
import com.intellij.codeInsight.lookup.Lookup
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInsight.lookup.LookupElementWeigher
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Caret
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.UserDataHolderBase
import com.intellij.patterns.ElementPattern
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.function.Supplier
import javax.swing.Icon

@TestApplication
internal class BaseCompletionLookupArrangerTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun `arrangeItems without a lookup puts a better item of a later chunk first`(): Unit = timeoutRunBlocking {
    val ranks = mapOf("AfterAll" to 0, "AfterEach" to 1, "SafeVarargs" to 2)
    val (firstOrder, secondOrder) = withArranger({ ranks.getValue(it) }) {
      addChunkAndArrange("SafeVarargs") to addChunkAndArrange("AfterAll", "AfterEach")
    }
    assertEquals(listOf("SafeVarargs"), firstOrder)
    assertEquals(listOf("AfterAll", "AfterEach", "SafeVarargs"), secondOrder)
  }

  @Test
  @RegistryKey(key = "ide.completion.variant.limit", value = "10")
  fun `the trim keeps a top item of an earlier arrangeItems without a lookup`(): Unit = timeoutRunBlocking {
    val (firstOrder, secondOrder) = withArranger({ it.removePrefix("better").toIntOrNull() ?: 100 }) {
      addChunkAndArrange("shown") to addChunkAndArrange(*Array(10) { "better$it" })
    }
    assertEquals(listOf("shown"), firstOrder)
    assertTrue("shown" in secondOrder, "the trim dropped an item that an earlier call put in the top: $secondOrder")
  }

  @Test
  @RegistryKey(key = "ide.completion.variant.limit", value = "20")
  fun `the trim keeps a top item of a later arrangeItems without a lookup`(): Unit = timeoutRunBlocking {
    val ranks = mapOf("A" to 100, "B" to 101, "C" to 102, "D" to 103, "E" to 104, "F" to 50)
    val (secondOrder, thirdOrder) = withArranger({ ranks[it] ?: it.removePrefix("better").toInt() }) {
      addChunkAndArrange("A", "B", "C", "D", "E")
      addChunkAndArrange("F") to addChunkAndArrange(*Array(14) { "better$it" })
    }
    assertEquals("F", secondOrder.first())
    assertTrue("F" in thirdOrder, "the trim dropped an item that the latest call put in the top: $thirdOrder")
  }

  @Test
  @RegistryKey(key = "ide.completion.variant.limit", value = "20")
  fun `the trim keeps at most a quarter of the limit of earlier top items of arrangeItems without a lookup`(): Unit = timeoutRunBlocking {
    val lastOrder = withArranger({ -it.removePrefix("item").toInt() }) {
      (0 until 4).map { chunk -> addChunkAndArrange(*Array(5) { "item${chunk * 5 + it + 1}" }) }.last()
    }
    assertEquals((20 downTo 11).map { "item$it" }, lastOrder)
  }

  private suspend fun <T> withArranger(rank: (String) -> Int, action: ArrangerScope.() -> T): T = withContext(Dispatchers.EDT) {
    val editor = EditorFactory.getInstance().createEditor(EditorFactory.getInstance().createDocument(""), project)
    try {
      val arranger = BaseCompletionLookupArranger(FakeCompletionProcess(project, editor))
      val sorter = CompletionSorter.emptySorter().weigh(object : LookupElementWeigher("rank") {
        override fun weigh(element: LookupElement): Comparable<*> = rank(element.lookupString)
      })
      ArrangerScope(arranger, sorter).action()
    }
    finally {
      EditorFactory.getInstance().releaseEditor(editor)
    }
  }

  private class ArrangerScope(private val arranger: BaseCompletionLookupArranger, private val sorter: CompletionSorter) {
    fun addChunkAndArrange(vararg names: String): List<String> {
      arranger.batchUpdate {
        for (name in names) {
          val element = LookupElementBuilder.create(name)
          arranger.addElement(element, sorter, CamelHumpMatcher(""), LookupElementPresentation.renderElement(element))
        }
      }
      return arranger.arrangeItems().first.map { it.lookupString }
    }
  }
}

private class FakeCompletionProcess(private val project: Project, private val editor: Editor) : CompletionProcessEx, UserDataHolderBase() {
  private val file = PsiFileFactory.getInstance(project).createFileFromText("a.txt", PlainTextFileType.INSTANCE, "")
  private var parameters = CompletionParameters(file, file, CompletionType.BASIC, 0, 1, editor, this)

  override fun getProject(): Project = project
  override fun getEditor(): Editor = editor
  override fun getCaret(): Caret = editor.caretModel.primaryCaret
  override fun getOffsetMap(): OffsetMap = throw UnsupportedOperationException()
  override fun getHostOffsets(): OffsetsInFile = throw UnsupportedOperationException()
  override fun getLookup(): Lookup? = null
  override fun registerChildDisposable(child: Supplier<out Disposable>) = Unit
  override fun itemSelected(item: LookupElement?, completionChar: Char) = Unit
  override fun addAdvertisement(message: String, icon: Icon?) = Unit
  override fun getParameters(): CompletionParameters = parameters
  override fun setParameters(parameters: CompletionParameters) {
    this.parameters = parameters
  }
  override fun scheduleRestart() = Unit
  override fun prefixUpdated() = Unit
  override fun addWatchedPrefix(startOffset: Int, restartCondition: ElementPattern<String>) = Unit
  override fun isAutopopupCompletion(): Boolean = false
}
