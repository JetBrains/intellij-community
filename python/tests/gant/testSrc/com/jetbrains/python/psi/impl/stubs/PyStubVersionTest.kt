// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.impl.stubs

import com.intellij.idea.TestFor
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.stubs.FileLocalStringEnumerator
import com.intellij.psi.stubs.ObjectStubSerializer
import com.intellij.psi.stubs.Stub
import com.intellij.psi.stubs.StubElementRegistryService
import com.intellij.psi.stubs.StubOutputStream
import com.jetbrains.python.PythonLanguage
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.HexFormat

/**
 * The stored Python stubs are accepted by the stub version alone, from a local index and from Shared Indexes. A build that
 * reads stubs differently with the same version fails on the stubs of an older build. This test pins the serialized stubs
 * of a sample to the stub version, so a change of the format fails here until the version goes up.
 */
@TestFor(classes = [PyLanguageStubDefinition::class, PyCustomizableStubElementType::class], issues = ["PY-94497", "PY-93913"])
@Subsystems.CodeInsight
@Layers.Functional
class PyStubVersionTest : PyCodeInsightTestCase() {
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON316) // pin the version to help pin the hash
  fun `the serialized stubs of the sample match the stub version`() {
    val version = StubElementRegistryService.getInstance().getStubDescriptor(PythonLanguage.INSTANCE)!!.stubDefinition.stubVersion
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(serialize("sample.py", PY_SAMPLE))
    digest.update(serialize("sample.pyi", PYI_SAMPLE))
    val actual = "$version:${HexFormat.of().formatHex(digest.digest())}"

    assertEquals(PINNED, actual) {
      "The Python stubs of the sample serialize differently from the pinned stubs of this stub version. " +
      "If the format of a stub changed, raise PyLanguageStubDefinition.STUB_VERSION, and put the new version and hash into PINNED."
    }
  }

  /**
   * Writes each stub of the file with its own serializer, after its external id, and then the names of the file. The
   * platform serialization writes the local ids of the serializers instead, which depend on the test run.
   */
  private fun serialize(fileName: String, code: String): ByteArray {
    val file = myFixture.configureByText(fileName, code)
    return runReadActionBlocking {
      val names = FileLocalStringEnumerator(true)
      val bytes = ByteArrayOutputStream()
      val stream = StubOutputStream(bytes, names)

      fun write(stub: Stub, serializer: ObjectStubSerializer<*, out Stub>) {
        @Suppress("UNCHECKED_CAST")
        serializer as ObjectStubSerializer<Stub, out Stub>
        stream.writeUTFFast(serializer.externalId)
        serializer.serialize(stub, stream)
        stream.writeVarInt(stub.childrenStubs.size)
        stub.childrenStubs.forEach { write(it, it.stubSerializer) }
      }

      val root = (file as PsiFileImpl).calcStubTree().root
      write(root, StubElementRegistryService.getInstance().getStubSerializer(root.fileElementType)!!)
      names.write(stream)
      bytes.toByteArray()
    }
  }

  private companion object {
    const val PINNED = "127:fd87c7bdf1ec0b2abac10c3632020d15e340fb1a5e5485dc9628041b7b6cb7e1"

    @Suppress("NonAsciiCharacters")
    val PY_SAMPLE = """
      '''A module.'''
      from __future__ import annotations

      import dataclasses
      import enum
      import functools
      import os.path as osp
      import sys
      import typing

      import pytest
      from collections import namedtuple
      from typing import TYPE_CHECKING, Generic, NamedTuple, NewType, TypedDict, TypeVar, overload
      from warnings import deprecated

      from .sibling import *

      if TYPE_CHECKING:
          from collections.abc import Iterator

      __all__ = ["Point", "Pair", "UserId", "Color", "f"]
      __all__ += ["Movie"]

      T = TypeVar("T", bound=int)
      UserId = NewType("UserId", int)
      Pair = namedtuple("Pair", ["first", "second"])
      Alias: typing.TypeAlias = "list[int]"
      type Tree[K: str, *Ts, **P] = dict[K, Tree] | None
      x: int = 1  # type: int
      y = z = "\N{BULLET} é"


      class Point(NamedTuple):
          x: int
          y: int = 0


      class Movie(TypedDict, total=False):
          title: str


      Book = TypedDict("Book", {"title": str, "pages": int}, total=False)


      @typing.dataclass_transform(kw_only_default=True, field_specifiers=(dataclasses.field,))
      def model[C](cls: type[C]) -> type[C]:
          return cls


      class Color(enum.Enum):
          RED = 1
          GREEN = enum.auto()
          BLUE = enum.member(3)
          ALIAS = enum.nonmember("red")


      @dataclasses.dataclass(frozen=True, slots=True)
      class Data(Generic[T]):
          '''Data.'''
          value: T
          items: list[T] = dataclasses.field(default_factory=list)

          def __init__(self, value: T, /, *args: int, key: str = "k", **kwargs: object) -> None:
              self.value = value
              self._private: str = key

          @property
          def prop(self) -> T:
              return self.value

          @prop.setter
          def prop(self, v: T) -> None:
              self.value = v

          @classmethod
          async def create[S](cls, value: S, *, flag: bool = False) -> Data[S]:
              return cls(value)

          @staticmethod
          @deprecated("Use create")
          def old(a, b): ...


      class Child(Data[int], metaclass=type):
          __slots__ = ("a",)

          def _get(self) -> int:
              return 1

          size = property(_get, doc="The size.")


      @pytest.fixture(scope="module", name="db")
      def database() -> str:
          return "db"


      def logged(func):
          @functools.wraps(func)
          def wrapper(*args, **kwargs):
              return func(*args, **kwargs)
          return wrapper


      def f(a, b=None, *, c: "int" = 3) -> typing.Iterator[int]:
          '''Generates.'''
          yield a


      try:
          import json
      except ImportError as e:
          json = None

      if sys.version_info >= (3, 12):
          def g() -> int: ...
      else:
          def g() -> str: ...

      if sys.platform == "win32":
          W = 1
    """.trimIndent()

    const val PYI_SAMPLE = """
      import sys
      from typing import Any, Final, Literal, overload
      from typing_extensions import deprecated

      VERSION: Final = "1.0"
      MODE: Literal["r", "w"]

      @overload
      def h(x: int) -> int: ...
      @overload
      def h(x: str) -> str: ...

      class C:
          attr: int
          def __getattr__(self, name: str) -> Any: ...
          if sys.version_info >= (3, 11):
              @deprecated("old")
              def m(self) -> None: ...

      def __getattr__(name: str) -> Any: ...
    """.trimIndent()
  }
}
