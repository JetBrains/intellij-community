// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import org.junit.jupiter.api.Test

@TestFor(classes = [PyProtocolInspection::class])
@Subsystems.Inspections
@Layers.Functional
class PyProtocolBasesTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyProtocolInspection::class.java)

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic before Protocol is a valid base of a protocol`() = test("""
    from typing import Generic, Protocol, TypeVar

    T = TypeVar("T")

    class Proto(Generic[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic after Protocol is a valid base of a protocol`() = test("""
    from typing import Generic, Protocol, TypeVar

    T = TypeVar("T")

    class Proto(Protocol, Generic[T]):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic is a valid base of a typing_extensions protocol`() = test("""
    from typing import Generic, TypeVar
    from typing_extensions import Protocol

    T = TypeVar("T")

    class Proto(Generic[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `typing_extensions Generic is a valid base of a protocol`() = test("""
    from typing import TypeVar
    from typing_extensions import Generic, Protocol

    T = TypeVar("T")

    class Proto(Generic[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `qualified Generic is a valid base of a qualified protocol`() = test("""
    import typing

    T = typing.TypeVar("T")

    class Proto(typing.Generic[T], typing.Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `aliased Generic is a valid base of a protocol`() = test("""
    from typing import Generic as G, Protocol, TypeVar

    T = TypeVar("T")

    class Proto(G[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic is a valid base of a protocol that extends another protocol`() = test("""
    from typing import Generic, Protocol, TypeVar

    T = TypeVar("T")

    class Base(Protocol):
        def base(self) -> None: ...

    class Proto(Base, Generic[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `object is a valid base of a protocol`() = test("""
    from typing import Protocol

    class Proto(Protocol, object):
        def meth(self) -> None: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `a class base of a generic protocol is reported`() = test("""
    from typing import Generic, Protocol, TypeVar

    T = TypeVar("T")

    class A:
        pass

    class Proto(A, Generic[T], Protocol):
    #     ^^^^^ WARNING All bases of a protocol must be protocols
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic next to the Protocol shorthand is reported`() = test("""
    from typing import Generic, Protocol, TypeVar
    from typing_extensions import Protocol as ProtocolExt

    T = TypeVar("T")

    class Proto(Protocol[T], Generic[T]):
    #                        ^^^^^^^^^^ WARNING Cannot combine 'Protocol[...]' with 'Generic[...]'
        def meth(self, item: T) -> T: ...

    class ProtoExt(Generic[T], ProtocolExt[T]):
    #              ^^^^^^^^^^ WARNING Cannot combine 'Protocol[...]' with 'Generic[...]'
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `aliased and typing_extensions Generic next to the Protocol shorthand are reported`() = test("""
    from typing import Generic as G, Protocol, TypeVar
    from typing_extensions import Generic as GenericExt

    T = TypeVar("T")

    class Proto(Protocol[T], G[T]):
    #                        ^^^^ WARNING Cannot combine 'Protocol[...]' with 'Generic[...]'
        def meth(self, item: T) -> T: ...

    class ProtoExt(Protocol[T], GenericExt[T]):
    #                           ^^^^^^^^^^^^^ WARNING Cannot combine 'Protocol[...]' with 'Generic[...]'
        def meth(self, item: T) -> T: ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-75477"])
  fun `Generic next to a generic base protocol is a valid base of a protocol`() = test("""
    from typing import Generic, Protocol, TypeVar

    T = TypeVar("T")

    class Base(Protocol[T]):
        def base(self) -> T: ...

    class Proto(Base[T], Generic[T], Protocol):
        def meth(self, item: T) -> T: ...
    """.trimIndent())
}
