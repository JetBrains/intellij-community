// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan

import com.intellij.openapi.application.EDT
import com.intellij.refactoring.modplan.impl.ModPlanSubjectConfirmation
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ModPlanSubjectConfirmationTest {
  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myFixture by modPlanFixture(projectFixture)

  private val switch = ModPlanOption.bool("switch", true) { "Switch" }
  private val keys = ModPlanOption.text("keys", "") { "Keys" }

  /** @param answer what the dialog answers: true for yes, false for no, null for the cancel */
  private fun question(key: String?, answer: Boolean? = true): ModPlanSubjectConfirmation =
    ModPlanSubjectConfirmation(switch, keys, key, { answer }, null)

  @Test
  fun `test the answer of one subject does not answer another subject`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val answers = question("a", answer = false).ask(myFixture.project, ModPlanOptionValues.EMPTY)!!

      assertTrue(question("a").isAnswered(answers))
      assertFalse(question("a").isConfirmed(answers))
      assertFalse(question("b").isAnswered(answers))
    }
  }

  @Test
  fun `test the answers of two subjects add up`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val firstAnswers = question("a", answer = true).ask(myFixture.project, ModPlanOptionValues.EMPTY)!!
      val answers = question("b", answer = false).ask(myFixture.project, firstAnswers)!!

      assertTrue(question("a").isConfirmed(answers))
      assertFalse(question("b").isConfirmed(answers))
    }
  }

  @Test
  fun `test the switch answers every subject`() {
    val keepValues = ModPlanOptionValues.EMPTY.with(switch, false)

    assertTrue(question("a").isAnswered(keepValues))
    assertFalse(question("a").isConfirmed(keepValues))
    assertFalse(question("b").isConfirmed(keepValues.with(keys, "b")))
  }

  @Test
  fun `test the chosen keys of a request answer their subjects, and a list of other keys only is no`() {
    val requestValues = ModPlanOptionValues.EMPTY.with(keys, "a")

    assertTrue(question("a").isAnswered(requestValues))
    assertTrue(question("a").isConfirmed(requestValues))
    assertFalse(question("b").isAnswered(requestValues))
    assertFalse(question("b").isConfirmed(requestValues))
  }

  @Test
  fun `test with no keys the switch decides by default`() {
    assertFalse(question("a").isAnswered(ModPlanOptionValues.EMPTY))
    assertTrue(question("a").isConfirmed(ModPlanOptionValues.EMPTY))
  }

  @Test
  fun `test a subject with no key answers with the switch`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val answers = question(null, answer = false).ask(myFixture.project, ModPlanOptionValues.EMPTY)!!

      assertEquals(false, answers.get(switch))
      assertTrue(question("b").isAnswered(answers))
    }
  }

  @Test
  fun `test the cancel of the dialog gives no answers`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      assertNull(question("a", answer = null).ask(myFixture.project, ModPlanOptionValues.EMPTY))
    }
  }
}
