// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.intentions

import com.intellij.modcommand.ModCommand
import com.intellij.openapi.application.readAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyCopyStringLiteralToClipboardIntentionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun `test simple literal`() {
    doTest("""x = "hello, <caret>world" """, "hello, world")
  }

  @Test
  fun `test escape sequences`() {
    doTest("""x = "line1\nline<caret>2" """, "line1\nline2")
  }

  @Test
  fun `test implicit concatenation`() {
    doTest("""x = "foo<caret>" "bar" """, "foobar")
  }

  @Test
  fun `test raw string`() {
    doTest("""x = r"<caret>\n" """, "\\n")
  }

  @Test
  fun `test f-string no fragments`() {
    doTest("""x = f"hell<caret>o" """, "hello")
  }

  @Test
  fun `test f-string with expression`() {
    doTest("""x = f"Hello, <caret>{name}!" """, "Hello, ?!")
  }

  @Test
  fun `test f-string multiple expressions`() {
    doTest("""x = f"<caret>{a} + {b} = {a + b}" """, "? + ? = ?")
  }

  @Test
  fun `test f-string mixed with plain`() {
    doTest("""x = f"Hello <caret>{name}!" " World" """, "Hello ?! World")
  }

  @Test
  fun `test f-string escaped brace`() {
    doTest("""x = f"{{<caret>literal}}" """, "{literal}")
  }

  @Test
  fun `test multiline string`() {
    doTest("""
        x = f'''li<caret>ne1{interp1}
        line2{interp2}
        '''
        """.trimIndent(), "line1?\nline2?\n")
  }

  @Test
  fun `test format part is stripped`() {
    doTest("""f"Hello, {name!r:0>+#015,.2f}! Welcome."""", "Hello, ?! Welcome.")
  }

  private fun doTest(code: String, expected: String) {
    val hint = PyPsiBundle.message("INTN.NAME.copy.string.to.clipboard")
    py.fixture.configureByText("test.py", code)
    val action = checkNotNull(py.fixture.findSingleIntention(hint).asModCommandAction())
    timeoutRunBlocking {
      readAction {
        assertEquals(ModCommand.copyToClipboard(expected), action.perform(py.fixture.actionContext))
      }
    }
  }
}
