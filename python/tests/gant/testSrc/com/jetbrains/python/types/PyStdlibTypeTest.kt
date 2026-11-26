// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.types

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Nested
import org.junit.jupiter.api.Test

/**
 * Types of standard library names that come from the typeshed stubs alone, with no special case in the type providers.
 */
@Subsystems.Typing
@Components.TypeInference
@Layers.Functional
class PyStdlibTypeTest : PyCodeInsightTestCase() {

  @Nested
  inner class Socket {

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `socket method`() = test("""
      import socket

      s = socket.socket()
      expr = s.recv(1024)
      #└ TYPE bytes
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
    fun `socket method in Python 2`() = test("""
      import socket

      s = socket.socket()
      expr = s.recv(1024)
      #└ TYPE str
      """.trimIndent())
  }

  @Nested
  inner class Hashlib {

    @Test
    @TestFor(issues = ["PY-94433"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
    fun `md5 in Python 2`() = test("""
      import hashlib

      expr = hashlib.md5()
      #└ TYPE _hash
      """.trimIndent())
  }
}
