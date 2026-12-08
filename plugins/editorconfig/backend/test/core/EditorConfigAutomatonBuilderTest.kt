// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.editorconfig.core

import com.intellij.editorconfig.common.syntax.psi.EditorConfigSection
import com.intellij.openapi.application.ReadAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.junit5.TestApplication
import dk.brics.automaton.Automaton
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class EditorConfigAutomatonBuilderTest {
  private val myFixture by sharedCodeInsightFixture(projectFixture)

  private fun automatonFor(glob: String): Automaton {
    val file = myFixture.addFileToProject(".editorconfig", "[$glob]")
    myFixture.configureFromExistingVirtualFile(file.virtualFile)
    return ReadAction.computeBlocking<Automaton, Throwable> {
      val section = PsiTreeUtil.findChildOfType(file, EditorConfigSection::class.java)!!
      EditorConfigAutomatonBuilder.globToAutomaton(section.header.pattern, "/")
    }
  }

  @Test
  fun `test simple`() {
    automatonFor("hello?*[abc]").run {
      assertAccepts("Star can match empty string", "/helloxa")
      assertRejects("Automaton is expecting absolute paths", "helloxa")
      assertAccepts("/some/sort/of/a/folder/hello0123456789c")
      assertRejects("Question mark requires a single character", "/helloa")
    }
  }

  @Test
  fun `test char class negation`() {
    automatonFor("abc[!abc]").run {
      assertAccepts("/abcd")
      assertRejects("/abc")
      assertRejects("/")
      assertRejects("/abcc")
    }
  }

  @Test
  fun `test enumeration pattern`() {
    automatonFor("{*.cs,*.vb}").run {
      assertAccepts("/a.cs")
      assertAccepts("/b.cs")
      assertRejects("/")
      assertRejects("/abc")
      assertAccepts("/will/match/in/any/folder/c.vb")
    }
  }

  @Test
  fun `test prefixed enumeration pattern`() {
    val automaton = automatonFor("*.{cs,vb}")
    assertEquals(automaton, automatonFor("{*.cs,*.vb}"))
  }

  @Test
  fun `test nested enumeration pattern`() {
    automatonFor("*.{{c,h},{cpp,hpp}}").run {
      assertAccepts("/a.c")
      assertAccepts("/a.h")
      assertAccepts("/a.cpp")
      assertAccepts("/a.hpp")
      assertRejects("/a.{c,h}")
    }
  }

  @Test
  fun `test leading spaces inside enumeration patterns are not ignored`() {
    automatonFor("{a, b}").run {
      assertAccepts("/a")
      assertAccepts("/ b")
      assertRejects("/b")
    }
  }

  @Test
  fun `test spaces in the middle of an enumerated pattern are not ignored`() {
    automatonFor("{a,b c}").run {
      assertAccepts("/b c")
      assertRejects("/bc")
    }
  }

  @Test
  fun `test any-path pattern together with enumeration pattern`() {
    automatonFor("/a/**/{*.c,*.h}").run {
      assertAccepts("/a/b.c")
      assertAccepts("/a/b/c/d/e.c")
      assertRejects("/ab.c")
      assertRejects("/b/c.c")
    }
  }

  fun `_test interval pattern`() {
    automatonFor("{*.c,{1..20}}").run {
      assertAccepts("/foo.c")
      assertAccepts("/5")
      assertRejects("/25")
    }
  }

  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()

    fun Automaton.assertAccepts(string: String) = assertTrue(this.run(string))
    fun Automaton.assertAccepts(msg: String, string: String) = assertTrue(this.run(string), msg)
    fun Automaton.assertRejects(string: String) = assertFalse(this.run(string))
    fun Automaton.assertRejects(msg: String, string: String) = assertFalse(this.run(string), msg)
  }
}