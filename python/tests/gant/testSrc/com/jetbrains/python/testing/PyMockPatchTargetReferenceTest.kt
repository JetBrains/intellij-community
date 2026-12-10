// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing

import com.intellij.idea.TestFor
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.PyQualifiedNameOwner
import com.jetbrains.python.testing.pyMock.PyMockPatchTargetReferenceSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The references in the target string of `patch()` and the attribute string of `patch.object()`.
 */
@TestFor(classes = [PyMockPatchTargetReferenceSet::class])
@Subsystems.CodeInsight
@Components.Unittest
@Layers.Functional
class PyMockPatchTargetReferenceTest : PyCodeInsightTestCase() {

  @Test
  @TestFor(issues = ["PY-91732"])
  fun `f-string target with a placeholder is not reported as unresolved`() = test("""
    from unittest.mock import patch

    _MODULE = "os"

    @patch(f"{_MODULE}.getcwd")
    @patch(target=f"{_MODULE}.does_not_exist")
    @patch(f"{_MODULE}" ".does_not_exist")
    def test_foo(first_mock, second_mock, third_mock):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91732"])
  fun `f-string target with a placeholder in a context manager is not reported as unresolved`() = test("""
    from unittest.mock import patch

    _MODULE = "os"

    def test_foo():
        with patch(f"{_MODULE}.getcwd"):
            pass
        with patch("os.does_not_exist"):
        #              ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
            pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91732"])
  fun `f-string attribute with a placeholder in patch object is not reported as unresolved`() = test("""
    import os
    from unittest.mock import patch

    _NAME = "getcwd"

    @patch.object(os, f"{_NAME}")
    @patch.object(os, f"does_not_exist")
    #                   ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91732"])
  fun `f-string target with no placeholder is still checked`() = test("""
    from unittest.mock import patch

    @patch(f"os.does_not_exist")
    #           ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock):
        pass
    """.trimIndent())

  @Test
  fun `plain string target that does not exist is reported as unresolved`() = test("""
    from unittest.mock import patch

    @patch("os.does_not_exist")
    #          ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `only the first missing segment of a patch target is reported`() = test("""
    from unittest.mock import patch

    @patch("os.missing.attr")
    #          ^^^^^^^ ERROR Unresolved reference 'missing'
    def test_foo(m): ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `attribute of a module-level instance in a patch target`() = test("""
    from unittest.mock import patch

    @patch("lib.log.error")
    @patch("lib.typed_log.error")
    @patch("lib.typed_log.does_not_exist")
    #                     ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock):
        pass
    """.trimIndent(), "lib.py" to LOGGER_MODULE)

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `attribute of a module-level instance in patch object`() = test("""
    from unittest.mock import patch

    import lib

    @patch.object(lib.log, "error")
    @patch.object(lib.typed_log, "error")
    @patch.object(lib.typed_log, "does_not_exist")
    #                             ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock):
        pass
    """.trimIndent(), "lib.py" to LOGGER_MODULE)

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `attribute of an instance whose type is inferred from another file is not checked`() = test("""
    from unittest.mock import patch

    import lib

    @patch("lib.log.does_not_exist")
    @patch.object(lib.log, "does_not_exist")
    def test_foo(first_mock, second_mock):
        pass
    """.trimIndent(), "lib.py" to LOGGER_MODULE)

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `name that a package re-exports with a star import`() = test("""
    import asyncio
    from unittest.mock import patch

    @patch.object(asyncio, "sleep")
    @patch("asyncio.sleep")
    @patch.object(asyncio, "does_not_exist")
    #                       ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `function of a submodule that a module imports under an alias`() = test("""
    import os
    from unittest.mock import patch

    @patch.object(os.path, "exists")
    @patch("os.path.exists")
    def test_foo(first_mock, second_mock):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `inherited method`() = test("""
    from unittest.mock import patch

    import lib

    @patch.object(lib.Child, "base_method")
    @patch("lib.Child.base_method")
    @patch("lib.Child.does_not_exist")
    #                 ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock):
        pass
    """.trimIndent(), "lib.py" to """
    class Base:
        def base_method(self): ...

    class Child(Base):
        pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `attribute of an object of an unknown type is not reported`() = test("""
    from unittest.mock import patch

    import lib

    @patch("lib.unknown.anything")
    def test_foo(first_mock):
        pass

    def test_bar(obj, dynamic: lib.Dynamic):
        with patch.object(obj, "anything"), patch.object(dynamic, "anything"):
            pass
    """.trimIndent(), "lib.py" to """
    from missing_module import make

    unknown = make()

    class Dynamic:
        def __getattr__(self, name): ...
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `checking an instance whose type is inferred from another file does not read that file`() {
    val fixture = myFixture as CodeInsightTestFixtureImpl
    fixture.setVirtualFileFilter { it.name == "lib.py" }
    try {
      test("""
        from unittest.mock import patch

        import lib

        @patch("lib.log.does_not_exist")
        @patch.object(lib.log, "does_not_exist")
        @patch("lib.typed_log.does_not_exist")
        #                     ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
        def test_foo(first_mock, second_mock, third_mock):
            pass
        """.trimIndent(), "lib.py" to LOGGER_MODULE)
    }
    finally {
      fixture.setVirtualFileFilter(null)
    }
  }

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `submodule that the file imports is an attribute of a package alias`() = test("""
    from unittest.mock import patch

    import pkg as p
    import pkg.child

    @patch.object(p, "child")
    @patch.object(p, "does_not_exist")
    #                 ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock):
        pass
    """.trimIndent(), "pkg/__init__.py" to "", "pkg/child.py" to "")

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `submodule of a package is an attribute of the package in patch object`() = test("""
    from unittest.mock import patch

    import pkg
    from pkg import child as c

    @patch.object(pkg, "child")
    @patch.object(pkg, "does_not_exist")
    #                   ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock):
        pass
    """.trimIndent(), "pkg/__init__.py" to "", "pkg/child.py" to "")

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `missing member of a namespace package is reported`() = test("""
    from unittest.mock import patch

    import ns
    import ns.sub

    @patch.object(ns, "sub")
    @patch("ns.sub")
    @patch.object(ns, "does_not_exist")
    #                  ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    @patch("ns.does_not_exist")
    #          ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock, fourth_mock):
        pass
    """.trimIndent(), "ns/sub.py" to "")

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `only the names that getattr accepts skip the check`() = test("""
    from typing import Literal
    from unittest.mock import patch

    class Hooked:
        def __getattr__(self, name: Literal["hook"]) -> int: ...

    def test_foo(hooked: Hooked):
        with patch.object(hooked, "hook"), patch.object(hooked, "does_not_exist"):
        #                                                        ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
            pass
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-94676"])
  fun `attribute of an optional import that falls back to None is not checked`() = test("""
    from unittest.mock import patch

    import lib

    @patch("lib.optional_lib.Connection")
    @patch.object(lib.optional_lib, "Connection")
    @patch("lib.optional_backend.Connection")
    @patch.object(lib.optional_backend, "Connection")
    @patch("lib.nothing.does_not_exist")
    #                   ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    @patch.object(lib.known, "does_not_exist")
    #                         ^^^^^^^^^^^^^^ ERROR Unresolved reference 'does_not_exist'
    def test_foo(first_mock, second_mock, third_mock, fourth_mock, fifth_mock, sixth_mock):
        pass
    """.trimIndent(), "lib.py" to """
    import sys

    try:
        import optional_lib
    except ImportError:
        optional_lib = None

    try:
        from missing_pkg import backend as optional_backend
    except ImportError:
        optional_backend = None

    class Known: ...

    if sys.platform == "win32":
        import missing_pkg as known
    known: Known = Known()

    nothing = None
    """.trimIndent())

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `patch target navigates to a method of a module-level instance from another file`() =
    assertCaretResolvesTo("logging.Logger.error", """
      from unittest.mock import patch

      @patch("lib.log.error")
      #               └ CARET
      def test_foo(log_error_mock):
          pass
      """, "lib.py" to LOGGER_MODULE)

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `patch object navigates to a name that a package re-exports with a star import`() =
    assertCaretResolvesTo("asyncio.tasks.sleep", """
      import asyncio
      from unittest.mock import patch

      @patch.object(asyncio, "sleep")
      #                       └ CARET
      def test_foo(sleep_mock):
          pass
      """)

  @Test
  @TestFor(issues = ["PY-91101"])
  fun `patch object navigates to an inherited method`() =
    assertCaretResolvesTo("lib.Base.base_method", """
      from unittest.mock import patch

      import lib

      @patch.object(lib.Child, "base_method")
      #                         └ CARET
      def test_foo(base_method_mock):
          pass
      """, "lib.py" to """
      class Base:
          def base_method(self): ...

      class Child(Base):
          pass
      """.trimIndent())

  private fun assertCaretResolvesTo(expectedQualifiedName: String, fileContent: String, vararg otherFiles: Pair<String, String>) {
    val qualifiedName = withCaret(fileContent, *otherFiles) { file ->
      val resolved = file.findReferenceAt(myFixture.caretOffset)?.resolve()
      (resolved as? PyQualifiedNameOwner)?.qualifiedName
    }
    assertEquals(expectedQualifiedName, qualifiedName)
  }

  private companion object {
    val LOGGER_MODULE = """
      import logging

      log = logging.getLogger(__name__)
      typed_log: logging.Logger = logging.getLogger(__name__)
      """.trimIndent()
  }
}
