package com.intellij.lang.properties.rename

import com.intellij.grazie.spellcheck.GrazieSpellCheckingInspection
import com.intellij.lang.properties.psi.impl.PropertyKeyImpl
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.ProcessingContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class PropertyRenameToTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun `test suggestions does not contain space symbol`(): Unit = timeoutRunBlocking {
    val validator = PropertyKeyRenameInputValidator()
    val context = ProcessingContext()
    myFixture.configureByText("a.properties", "hellow<caret>orld=value")
    readAction {
      val element = myFixture.file.findElementAt(myFixture.editor.caretModel.offset)!! as PropertyKeyImpl

      assertTrue(validator.isInputValid("hello-world", element, context))
      assertTrue(validator.isInputValid("hello.world", element, context))
      assertTrue(validator.isInputValid("hello_world", element, context))
      assertFalse(validator.isInputValid("hello world", element, context))
    }
  }

  @Test
  fun `test rename action is enabled and visible`() {
    myFixture.configureByText("a.properties", "<TYPO descr=\"Typo: In word 'helloworld'\">hellow<caret>orld</TYPO>=value")
    myFixture.enableInspections(GrazieSpellCheckingInspection())
    myFixture.checkHighlighting()
    myFixture.availableIntentions.find { it.familyName.startsWith("Typo: Rename to") } ?: error("RenameTo intention is not available")
  }
}
