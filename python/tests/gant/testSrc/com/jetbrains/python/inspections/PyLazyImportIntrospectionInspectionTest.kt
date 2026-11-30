// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.idea.TestFor
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.PyCodeInsightTestCase
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-91607"], classes = [PyLazyImportIntrospectionInspection::class])
@Subsystems.Inspections
@Layers.Functional
class PyLazyImportIntrospectionInspectionTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyLazyImportIntrospectionInspection::class.java)

  @Test
  fun `lookup of a lazily imported module in sys modules`() = test("""
    import sys
    from sys import modules
    lazy import json
    lazy import xml.dom
    lazy from decimal import Decimal

    def f():
        if "json" in sys.modules:
    #      ^^^^^^ WARNING Module 'json' may be missing from 'sys.modules': it is imported lazily
            pass
        if "xml.dom" not in modules:
    #      ^^^^^^^^^ WARNING Module 'xml.dom' may be missing from 'sys.modules': it is imported lazily
            pass
        sys.modules["decimal"]
    #               ^^^^^^^^^ WARNING Module 'decimal' may be missing from 'sys.modules': it is imported lazily
        sys.modules.get("json")
    #                   ^^^^^^ WARNING Module 'json' may be missing from 'sys.modules': it is imported lazily
    """.trimIndent())

  @Test
  fun `lookup in sys modules that does not depend on a lazy import`() = test("""
    import sys
    import csv
    lazy import json
    lazy import decimal

    other = {}
    DEFAULT = json.dumps({})

    def f():
        "csv" in sys.modules
        "fractions" in sys.modules
        "json" in sys.modules
        "decimal" in other
        sys.modules["xml"]
    """.trimIndent())

  @Test
  fun `read of a lazily imported name from globals`() = test("""
    lazy import json
    lazy import xml.dom as dom
    lazy from decimal import Decimal

    def f():
        cache = [globals()["json"]]
    #            ^^^^^^^^^^^^^^^^^ WARNING 'globals()' may return a lazy proxy for 'json': it is imported lazily
        first = globals().get("dom")
    #           ^^^^^^^^^^^^^^^^^^^^ WARNING 'globals()' may return a lazy proxy for 'dom': it is imported lazily
        second = globals()["Decimal"]
    #            ^^^^^^^^^^^^^^^^^^^^ WARNING 'globals()' may return a lazy proxy for 'Decimal': it is imported lazily
    """.trimIndent())

  @Test
  fun `read from globals that does not depend on a lazy import`() = test("""
    import csv
    lazy import json
    lazy import decimal

    DEFAULT = decimal.Decimal(1)

    def f(d):
        globals()["csv"]
        globals()["xml"]
        d["json"]
        locals()["json"]
        globals()["decimal"]
    """.trimIndent())

  @Test
  fun `quick fix replaces the read from globals with the name`() = testQuickFix(
    """
    lazy import json

    def f():
        return [globals()["json"]]
    """.trimIndent(),
    PyPsiBundle.message("QFIX.lazy.import.introspection.replace.with.name", "json"),
    """
    lazy import json

    def f():
        return [json]
    """.trimIndent(),
  )

  @Test
  fun `no quick fix where a local name shadows the import`() = assertNoQuickFix(
    """
    lazy import json

    def f(json):
        return [globals()["json"]]
    """.trimIndent(),
    PyPsiBundle.message("QFIX.lazy.import.introspection.replace.with.name", "json"),
  )

  @Test
  fun `module level lookup before and after the first use`() = test("""
    import sys
    lazy import json

    print("json" in sys.modules)
    #     ^^^^^^ WARNING Module 'json' may be missing from 'sys.modules': it is imported lazily
    print(type(globals()["json"]))
    #          ^^^^^^^^^^^^^^^^^ WARNING 'globals()' may return a lazy proxy for 'json': it is imported lazily
    json.dumps({})
    print("json" in sys.modules, globals()["json"])
    """.trimIndent())

  @Test
  fun `lookup of a lazily imported submodule`() = test("""
    import sys
    import xml
    lazy from xml import dom

    def f():
        return "xml.dom" in sys.modules, "xml" in sys.modules
    #          ^^^^^^^^^ WARNING Module 'xml.dom' may be missing from 'sys.modules': it is imported lazily
    """.trimIndent())

  @Test
  fun `write to globals is not a lookup`() = test("""
    lazy import json

    def f(value):
        globals()["json"] = value
        globals()["json"] += value
        del globals()["json"]
    """.trimIndent())

  @Test
  fun `binding rebound on the other branch`() = test("""
    import sys
    lazy import json

    if sys.argv:
        json.dumps({})
        print(globals()["json"])
    else:
        json = None
    """.trimIndent())

  @Test
  fun `no quick fix for a conditional lazy import`() = assertNoQuickFix(
    """
    import sys
    if sys.argv:
        lazy import json

    def f():
        return [globals()["json"]]
    """.trimIndent(),
    PyPsiBundle.message("QFIX.lazy.import.introspection.replace.with.name", "json"),
  )

  @Test
  fun `no quick fix for globals get`() = assertNoQuickFix(
    """
    lazy import json

    def f():
        return globals().get("json")
    """.trimIndent(),
    PyPsiBundle.message("QFIX.lazy.import.introspection.replace.with.name", "json"),
  )

  @Test
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
  fun `nothing is reported before Python 3 15`() = test("""
    import sys
    lazy import json
    #^^^ ERROR Python version 3.14 does not support lazy imports

    def f():
        return "json" in sys.modules, globals()["json"]
    """.trimIndent())

  @Test
  fun `stub put into sys modules is not a lookup`() = test("""
    import sys
    lazy import json

    def f(stub):
        sys.modules["json"] = stub
        del sys.modules["json"]
    #                   ^^^^^^ WARNING Module 'json' may be missing from 'sys.modules': it is imported lazily
    """.trimIndent())

  @Test
  fun `bare read of the top package does not load a dotted lazy import`() = test("""
    import sys
    lazy import xml.dom

    print(xml.__name__)

    def f():
        return "xml.dom" in sys.modules
    #          ^^^^^^^^^ WARNING Module 'xml.dom' may be missing from 'sys.modules': it is imported lazily
    """.trimIndent())

  @Test
  fun `lazy from import of a loaded module binds no proxy`() = test("""
    import json
    lazy from json import loads

    def f():
        return globals()["loads"]
    """.trimIndent())
}
