// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.copyright

import com.intellij.openapi.application.readAction
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.maddyhome.idea.copyright.CopyrightProfile
import com.maddyhome.idea.copyright.psi.UpdateCopyrightFactory
import org.junit.jupiter.api.Test
import java.util.Calendar

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData")
class PyCopyrightTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val py by pyTestFixture(moduleFixture)

  @Test
  fun testCopyright() {
    doTest("""def foo():
  pass
""", """#  Copyright ${year()}
#  All rights reserved

def foo():
  pass
""")
  }

  @Test
  fun testCopyrightClassInExcept() {
    doTest("""try:
  from functools import cached_property
except ImportError:
  class cached_property:
    pass
""", """#  Copyright ${year()}
#  All rights reserved

try:
  from functools import cached_property
except ImportError:
  class cached_property:
    pass
""")
  }

  @Test
  fun testCopyrightShebang() {
    doTest("""#!/usr/bin/env python

def foo():
  pass
""", """#!/usr/bin/env python

#  Copyright ${year()}
#  All rights reserved

def foo():
  pass
""")
  }

  @Test
  fun testCopyrightEncoding() {
    doTest("""# coding=utf-8

def foo():
  pass
""", """# coding=utf-8

#  Copyright ${year()}
#  All rights reserved

def foo():
  pass
""")
  }

  @Test
  fun testCopyrightShebangAndEncoding() {
    doTest("""#!/usr/bin/env python
# -*- coding: utf-8 -*-

def foo():
  pass
""", """#!/usr/bin/env python
# -*- coding: utf-8 -*-

#  Copyright ${year()}
#  All rights reserved

def foo():
  pass
""")
  }

  @Test
  fun testExistingCopyrightUpdate() {
    doTest("""#  Copyright 2013
#  All rights reserved

def foo():
  pass
""", """#  Copyright ${year()}
#  All rights reserved

def foo():
  pass
""")
  }

  private fun doTest(before: String, after: String) {
    py.fixture.configureByText(py.getTestName(false) + ".py", before)
    updateCopyright()
    py.fixture.checkResult(after)
  }

  private fun year(): Int = Calendar.getInstance().get(Calendar.YEAR)

  @Throws(Exception::class)
  private fun updateCopyright() {
    val options = CopyrightProfile()
    options.notice = "Copyright \$today.year\nAll rights reserved"
    options.keyword = "Copyright"
    options.allowReplaceRegexp = "Copyright"
    val updateCopyright = timeoutRunBlocking {
      readAction {
        val updateCopyright = UpdateCopyrightFactory.createUpdateCopyright(py.fixture.project, py.fixture.module,
                                                                           py.fixture.file, options)
        updateCopyright!!.prepare()
        updateCopyright
      }
    }
    updateCopyright.complete()
  }

}