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

  @Nested
  inner class ContextManagers {

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `closing gives the closed object`() = test("""
      from contextlib import closing

      class Resource:
          def close(self) -> None: ...

      with closing(Resource()) as expr:
          #                       └ TYPE Resource
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `open file`() = test("""
      with open("f") as expr:
          #             └ TYPE TextIOWrapper[_WrappedBuffer]
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `FileIO`() = test("""
      import io

      with io.FileIO("f") as expr:
          #                  └ TYPE FileIO
          pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `TextIOWrapper`() = test("""
      import io

      def f(buffer: io.BufferedReader):
          with io.TextIOWrapper(buffer) as expr:
              #                            └ TYPE TextIOWrapper[BufferedReader[_BufferedReaderStream]]
              pass
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `IOBase`() = test("""
      import io

      def f(stream: io.IOBase):
          with stream as expr:
              #          └ TYPE IOBase
              pass
      """.trimIndent())
  }

  @Nested
  inner class EnumAuto {

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `auto call`() = test("""
      from enum import auto

      expr = auto()
      #└ TYPE auto
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `auto member value`() = test("""
      from enum import Enum, auto

      class Color(Enum):
          RED = auto()

      expr = Color.RED.value
      #└ TYPE int
      """.trimIndent())
  }

  @Nested
  inner class KnownDecorators {

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `runtime checkable protocol`() = test("""
      from typing import Protocol, runtime_checkable
      
      @runtime_checkable
      class Closable(Protocol):
          def close(self) -> None: ...
      
      def f(x: object):
          if isinstance(x, Closable):
              expr = x
              #└ TYPE Closable
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `runtime protocol of typing_extensions`() = test("""
      from typing import Protocol
      from typing_extensions import runtime
      
      @runtime
      class Closable(Protocol):
          def close(self) -> None: ...
      
      def f(x: object):
          return isinstance(x, Closable)
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    fun `protocol that is not runtime checkable`() = test("""
      from typing import Protocol
      
      class Closable(Protocol):
          def close(self) -> None: ...
      
      def f(x: object):
          return isinstance(x, Closable)
          #                    ^^^^^^^^ ERROR Only @runtime_checkable protocols can be used with instance and class checks
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
    fun `generator-based coroutine of asyncio`() = test("""
      import asyncio
      
      @asyncio.coroutine
      def legacy():
          yield
      
      async def main():
          await legacy()
      """.trimIndent())

    @Test
    @TestFor(issues = ["PY-94433"])
    @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
    fun `plain generator is not awaitable`() = test("""
      def plain():
          yield
      
      async def main():
          await plain()
          #^^^^ WARNING Class 'Generator' does not define '__await__', so the 'await' operator cannot be used on its instances
      """.trimIndent())
  }
}
