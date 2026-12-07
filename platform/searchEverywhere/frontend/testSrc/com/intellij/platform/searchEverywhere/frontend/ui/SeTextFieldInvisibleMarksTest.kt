// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.frontend.ui

import com.intellij.openapi.application.UI
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.awt.datatransfer.StringSelection
import javax.swing.TransferHandler

/**
 * [SeTextField] drops the invisible marks from each text that enters it, so that a pasted path matches the file names.
 * See IJPL-261959.
 *
 * A paste test pastes through the transfer handler of the field. A keyboard paste, a menu paste and a drop use this handler too.
 */
@TestApplication
internal class SeTextFieldInvisibleMarksTest {
  @Test
  fun aPasteOverTheSelectedQueryDropsTheDirectionMark(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      val field = SeTextField("typealiasToUnionWithAnnotationAliases.kt")
      field.selectAll()
      paste(field, "compiler/fir/cones/src/org/jetbrains/kotlin/fir/types/ConeTypes.kt\u200E ")
    }

    assertEquals(PasteResult(true, "compiler/fir/cones/src/org/jetbrains/kotlin/fir/types/ConeTypes.kt "), result)
  }

  @Test
  fun aPasteOfTheCopiedPathDropsTheMarkAndTheLineBreak(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      paste(SeTextField(null), COPIED_PATH)
    }

    assertEquals(PasteResult(true, PATH), result)
  }

  @Test
  fun aPasteDropsTheOuterLineBreaksAndTurnsAnInnerOneIntoASpace(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      paste(SeTextField(null), "\n\nPetController.java\nOwnerController.java\n\n")
    }

    assertEquals(PasteResult(true, "PetController.java OwnerController.java"), result)
  }

  @Test
  fun aPasteDropsEveryBidirectionalControlAndTheByteOrderMark(): Unit = timeoutRunBlocking {
    val result = withContext(Dispatchers.UI) {
      paste(SeTextField(null), "\uFEFF\u202AFir\u2066Type\u2069\u202C\u200FResolver\u061C\u202B\u202D\u202E\u2067\u2068.kt")
    }

    assertEquals(PasteResult(true, "FirTypeResolver.kt"), result)
  }

  @Test
  fun aPasteKeepsTheJoiners(): Unit = timeoutRunBlocking {
    // U+200C and U+200D change how a script joins the letters, so a text query needs them.
    val text = "\u0645\u06CC\u200C\u062E\u0648\u0627\u0647\u0645 \uD83D\uDC69\u200D\uD83D\uDCBB"
    val result = withContext(Dispatchers.UI) {
      paste(SeTextField(null), text)
    }

    assertEquals(PasteResult(true, text), result)
  }

  @Test
  fun theInitialTextDropsTheDirectionMark(): Unit = timeoutRunBlocking {
    val text = withContext(Dispatchers.UI) {
      SeTextField(COPIED_PATH).text
    }

    assertEquals(PATH, text)
  }

  @Test
  fun aSetTextDropsTheDirectionMark(): Unit = timeoutRunBlocking {
    val text = withContext(Dispatchers.UI) {
      val field = SeTextField(null)
      field.setText(COPIED_PATH, selectAll = true, reason = "test")
      field.text
    }

    assertEquals(PATH, text)
  }

  @Test
  fun aSetTextWithoutSelectionPutsTheCaretAtTheEndOfTheCleanText(): Unit = timeoutRunBlocking {
    val textAndCaret = withContext(Dispatchers.UI) {
      val field = SeTextField(null)
      field.setText(COPIED_PATH, selectAll = false, reason = "test")
      field.text to field.caretPosition
    }

    assertEquals(PATH to PATH.length, textAndCaret)
  }

  @Test
  fun aCleanSeedGivesNoTextToTheVm(): Unit = timeoutRunBlocking {
    val vmTexts = withContext(Dispatchers.UI) {
      val vmTexts = mutableListOf<String>()
      SeTextField(null).configure(PATH) { vmTexts += it }
      vmTexts
    }

    assertEquals(emptyList<String>(), vmTexts)
  }

  @Test
  fun anInsertIntoTheDocumentDropsTheDirectionMark(): Unit = timeoutRunBlocking {
    // A caller of SearchEverywherePopupInstance.getSearchFieldDocument can insert a text into the document of the field.
    val text = withContext(Dispatchers.UI) {
      val field = SeTextField(null)
      field.document.insertString(0, "$PATH\u200E", null)
      field.text
    }

    assertEquals(PATH, text)
  }

  @Test
  fun theSearchFieldTextIsTheTextOfTheField(): Unit = timeoutRunBlocking {
    val text = withContext(Dispatchers.UI) {
      SeTextField(COPIED_PATH).text
    }

    assertEquals(text, toSearchFieldText(COPIED_PATH))
  }

  private fun paste(field: SeTextField, text: String): PasteResult {
    val isImported = field.transferHandler.importData(TransferHandler.TransferSupport(field, StringSelection(text)))
    return PasteResult(isImported, field.text)
  }

  private data class PasteResult(val isImported: Boolean, val text: String)

  private companion object {
    const val PATH: String = "src/main/java/org/springframework/samples/petclinic/owner/PetController.java"

    /** The text that a browser copies from the file header of a GitHub review thread: the path, U+200E, and a line break. */
    const val COPIED_PATH: String = "$PATH\u200E\n"
  }
}
