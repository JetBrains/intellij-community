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

@TestFor(issues = ["PY-91606"], classes = [PyRedundantLazyImportInspection::class])
@Subsystems.Inspections
@Layers.Functional
class PyRedundantLazyImportInspectionTest : PyCodeInsightTestCase() {
  override val defaultInspections: Set<Class<out LocalInspectionTool>> = setOf(PyRedundantLazyImportInspection::class.java)

  @Test
  fun `name read while the module is imported`() = test("""
    lazy import json  # WEAK_WARNING 'lazy' is redundant: 'json' is used while the module is being imported
    lazy import csv  # WEAK_WARNING 'lazy' is redundant: 'csv' is used while the module is being imported
    lazy import decimal  # WEAK_WARNING 'lazy' is redundant: 'decimal' is used while the module is being imported
    lazy import fractions  # WEAK_WARNING 'lazy' is redundant: 'fractions' is used while the module is being imported
    lazy import string  # WEAK_WARNING 'lazy' is redundant: 'string' is used while the module is being imported
    lazy import textwrap  # WEAK_WARNING FIXME 'lazy' is redundant: 'textwrap' is used while the module is being imported
    lazy import heapq  # WEAK_WARNING 'lazy' is redundant: 'heapq' is used while the module is being imported
    lazy import xml.dom as dom  # WEAK_WARNING 'lazy' is redundant: 'dom' is used while the module is being imported
    lazy from bisect import bisect_left, insort  # WEAK_WARNING 'lazy' is redundant: 'insort' is used while the module is being imported

    DEFAULT = json.dumps({})

    class Reader:
        dialect = csv.excel

    @decimal.localcontext
    def f(x=fractions.Fraction(1)):
        pass

    if string.digits:
        pass

    try:
        textwrap.dedent("")
    except ValueError:
        pass

    with open(heapq.__file__) as file:
        pass

    print(dom, insort)
    """.trimIndent())

  @Test
  fun `no redundancy without a read on every path`() = test("""
    lazy import json
    lazy import csv
    lazy import decimal
    lazy import fractions
    lazy import string
    lazy import textwrap
    lazy import heapq
    lazy import glob
    lazy import shlex
    lazy import uuid
    lazy import base64
    lazy import hashlib
    lazy import hmac
    lazy import secrets
    lazy import statistics
    lazy import pprint
    lazy import difflib

    def f():
        return json.dumps({})

    g = lambda: csv.excel

    x: decimal.Decimal = 1

    def h(a: fractions.Fraction) -> string.Template: ...

    if __name__ == "__main__":
        textwrap.dedent("")
    elif heapq.nlargest:
        pass
    else:
        glob.glob("")

    y = shlex.split if bool() else uuid.uuid4()
    z = True or base64.b64encode(b"")
    items = [hashlib.md5() for _ in range(3)]

    type Digest = hmac.HMAC

    class C:
        def m(self):
            return secrets.token_hex()

    del statistics

    try:
        pprint.pformat({})
    except ImportError:
        pprint = None

    difflib = None
    difflib.ndiff
    """.trimIndent())

  @Test
  fun `name read on every path`() = test("""
    import sys

    lazy import json  # WEAK_WARNING 'lazy' is redundant: 'json' is used while the module is being imported
    lazy import csv  # WEAK_WARNING 'lazy' is redundant: 'csv' is used while the module is being imported
    lazy import decimal  # WEAK_WARNING 'lazy' is redundant: 'decimal' is used while the module is being imported

    if sys.argv:
        json.dumps({})
    else:
        json.loads("{}")

    if not sys.argv:
        raise SystemExit(1)
    csv.excel

    if len(sys.argv) > 2:
        sys.exit(2)
    decimal.Decimal(1)

    match len(sys.argv):
        case 0:
            lazy import shutil  # WEAK_WARNING 'lazy' is redundant: 'shutil' is used while the module is being imported
            shutil.which("python")
    """.trimIndent())

  @Test
  fun `import that never completes`() = test("""
    lazy import json

    raise SystemExit(1)
    """.trimIndent())

  @Test
  fun `submodules of a lazy from import are deferred one by one`() = test("""
    import xml
    lazy from xml import dom, sax
    lazy from xml.etree import ElementTree, ElementPath  # WEAK_WARNING 'lazy' is redundant: 'ElementTree' is used while the module is being imported
    lazy from email import message, utils  # WEAK_WARNING 'lazy' is redundant: module 'email.message' is also imported eagerly

    import email.message, email.utils
    print(dom, ElementTree, ElementPath)
    """.trimIndent())

  @Test
  fun `lazy import of several modules is redundant only when each is read`() = test("""
    lazy import json, csv  # WEAK_WARNING 'lazy' is redundant: 'json' is used while the module is being imported
    lazy import decimal, fractions

    print(json, csv, decimal)
    """.trimIndent())

  @Test
  fun `module imported eagerly as well`() = test("""
    lazy import json  # WEAK_WARNING 'lazy' is redundant: module 'json' is also imported eagerly
    lazy import csv  # WEAK_WARNING 'lazy' is redundant: module 'csv' is also imported eagerly
    lazy import xml.dom  # WEAK_WARNING 'lazy' is redundant: module 'xml.dom' is also imported eagerly
    lazy from decimal import Decimal  # WEAK_WARNING 'lazy' is redundant: module 'decimal' is also imported eagerly
    lazy from fractions import Fraction  # WEAK_WARNING 'lazy' is redundant: module 'fractions' is also imported eagerly

    import json
    from csv import reader
    import xml.dom.minidom
    import decimal as d
    from fractions import Fraction as F
    """.trimIndent())

  @Test
  fun `no redundancy without an eager import of each deferred module on every path`() = test("""
    from typing import TYPE_CHECKING

    lazy import json
    lazy import csv
    lazy import xml.dom.minidom
    lazy import decimal, fractions

    def f():
        import json

    if TYPE_CHECKING:
        from csv import reader

    import xml.dom
    import decimal

    lazy from math import no_such_name
    import math
    """.trimIndent())

  @Test
  fun `quick fix removes lazy`() = testQuickFix(
    """
    lazy import json

    DEFAULT = json.dumps({})
    """.trimIndent(),
    PyPsiBundle.message("QFIX.remove.lazy.keyword"),
    """
    import json

    DEFAULT = json.dumps({})
    """.trimIndent(),
  )

  @Test
  fun `quick fix removes lazy before a line continuation`() = testQuickFix(
    """
    lazy \
        import json

    DEFAULT = json.dumps({})
    """.trimIndent(),
    PyPsiBundle.message("QFIX.remove.lazy.keyword"),
    """
    import json

    DEFAULT = json.dumps({})
    """.trimIndent(),
  )

  @Test
  @TestFor(issues = ["PY-94600"])
  @TestCaseOptions(languageLevel = LanguageLevel.PYTHON314)
  fun `before Python 3 15 only the compatibility error is reported`() = test("""
    lazy import json
    #^^^ ERROR Python version 3.14 does not support lazy imports
    if json: lazy import csv
    #        ^^^^ ERROR Python version 3.14 does not support lazy imports

    DEFAULT = json.dumps(csv.excel)
    """.trimIndent())

  @Test
  fun `quick fix navigates to the eager import`() = testQuickFix(
    """
    lazy import json

    import json
    """.trimIndent(),
    PyPsiBundle.message("QFIX.navigate.to.eager.import"),
    """
    lazy import json

    <selection>import json</selection>
    """.trimIndent(),
  )

  @Test
  fun `dotted lazy import is redundant only when the dotted name is read`() = test("""
    lazy import email.mime
    lazy import xml.etree  # WEAK_WARNING 'lazy' is redundant: 'xml' is used while the module is being imported

    print(email.__name__)
    print(xml.etree.ElementTree)
    """.trimIndent())
}
