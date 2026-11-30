// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.codeInsight

import com.intellij.idea.TestFor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.typing.PyTypeShed
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.inspections.PyUnusedImportsInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.psi.impl.PyFileImpl
import org.junit.jupiter.api.Test

/**
 * A module or a name is available only on the language levels that its source gives it.
 * Typeshed `stdlib/VERSIONS` gives the range of a standard library module.
 * The `sys.version_info` checks around a definition give the range of a name.
 * This applies also when a stub adds the name to `__all__` under such a check.
 */
@TestFor(classes = [PyTypeShed::class, PyFileImpl::class])
@Subsystems.CodeInsight
@Layers.Functional
class PyVersionGateTest : PyCodeInsightTestCase() {

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `annotationlib is not available on 3_12`() = test("""
    import annotationlib # ERROR No module named 'annotationlib'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `compression zstd is not available on 3_12`() = test("""
    import compression.zstd # ERROR No module named 'compression'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `string templatelib is not available on 3_12`() = test("""
    import string.templatelib # ERROR No module named 'templatelib'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
  fun `submodule of 3_11 asyncio taskgroups is not available on 3_10`() = test("""
    import asyncio.taskgroups # ERROR No module named 'taskgroups'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON311)
  fun `submodule of 3_11 asyncio taskgroups is available on 3_11`() = test("""
    import asyncio.taskgroups
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `tomllib is available on 3_12`() = test("""
    import tomllib
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `removed module asyncore is not available on 3_12`() = test("""
    import asyncore # ERROR No module named 'asyncore'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `copy replace is not available on 3_12 in a from import`() = test("""
    from copy import replace # ERROR Cannot find reference 'replace' in 'copy'
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `copy replace is not available on 3_12 as an attribute`() = test("""
    import copy

    copy.replace # WARNING Cannot find reference 'replace' in 'copy'
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `typing ReadOnly is not available on 3_12`() = test("""
    from typing import ReadOnly # ERROR Cannot find reference 'ReadOnly' in 'typing'
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `warnings deprecated is not available on 3_12`() = test("""
    from warnings import deprecated # ERROR Cannot find reference 'deprecated' in 'warnings'
    """)

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `sys name of 3_12 is available on 3_12`() = test("""
    import sys

    sys.last_exc
    """)

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `sys name of 3_14 is not available on 3_12`() = test("""
    import sys

    sys.remote_exec # WARNING Cannot find reference 'remote_exec' in 'sys'
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `version gated name of a user stub with __all__ is not available on 3_12`() = test("""
    from gated import new_func # ERROR Cannot find reference 'new_func' in 'gated'
    """,
    "gated.pyi" to """
    import sys

    __all__ = ["old_func"]

    def old_func() -> None: ...

    if sys.version_info >= (3, 13):
        __all__ += ["new_func"]

        def new_func() -> None: ...
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON313)
  fun `version gated name of a user stub with __all__ is available on 3_13`() = test("""
    from gated import new_func
    """,
    "gated.pyi" to """
    import sys

    __all__ = ["old_func"]

    def old_func() -> None: ...

    if sys.version_info >= (3, 13):
        __all__ += ["new_func"]

        def new_func() -> None: ...
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `name that __all__ append adds under a version check is not available on 3_12`() = test("""
    from gated import new_func # ERROR Cannot find reference 'new_func' in 'gated'
    """,
    "gated.pyi" to """
    import sys

    __all__ = ["old_func"]

    def old_func() -> None: ...

    if sys.version_info >= (3, 13):
        __all__.append("new_func")

        def new_func() -> None: ...
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `star import takes the names of the if branch of a version check`() = test("""
    from gated import *

    a()
    b()
    """,
    "gated.pyi" to GATED_HELPER_LIST)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON310)
  fun `star import takes the names of the else branch of a version check`() = test("""
    from gated import *

    a()
    b() # ISSUES *
    """,
    "gated.pyi" to GATED_HELPER_LIST)

  @TestFor(issues = ["PY-91446"], classes = [PyUnusedImportsInspection::class])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  @TestInspections(enableInspections = [PyUnusedImportsInspection::class])
  fun `import that __all__ exports only on another level is used`() = test("""
    import sys
    from os import path

    __all__ = []

    if sys.version_info >= (3, 13):
        __all__ += ["path"]
    """)

  @TestFor(issues = ["PY-91446"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `version gated name of a user stub without __all__ is not available on 3_12`() = test("""
    from gated import new_func # ERROR Cannot find reference 'new_func' in 'gated'
    """,
    "gated.pyi" to """
    import sys

    def old_func() -> None: ...

    if sys.version_info >= (3, 13):
        def new_func() -> None: ...
    """)

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON312)
  fun `name under a version check in the same file is not available on 3_12`() = test("""
    import sys

    if sys.version_info >= (3, 13):
        def new_func() -> int: ...

    new_func() # ISSUES *
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
  fun `removed module aifc is available on 2_7`() = test("""
    import aifc
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
  fun `module of python 3 only asyncio is not available on 2_7`() = test("""
    import asyncio # ERROR No module named 'asyncio'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
  fun `module of 3_7 contextvars is not available on 2_7`() = test("""
    import contextvars # ERROR No module named 'contextvars'
    """)

  @TestFor(issues = ["PY-62799"])
  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON27)
  fun `stub of the python 2 stdlib typing is available on 2_7`() = test("""
    import typing
    """)

  private companion object {
    val GATED_HELPER_LIST = """
      import sys

      if sys.version_info >= (3, 11):
          _names = ["a", "b"]
      else:
          _names = ["a"]

      __all__ = _names

      def a() -> None: ...
      def b() -> None: ...
      """
  }
}
