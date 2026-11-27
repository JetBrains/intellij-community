// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.intentions

import com.intellij.psi.codeStyle.CommonCodeStyleSettings
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.PythonTestUtil
import com.jetbrains.python.allure.Components
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyIntentionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.formatter.PyCodeStyleSettings
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/intentions/convertImport")
@Subsystems.CodeInsight
@Components.Intentions
@Layers.Functional
class PyConvertImportIntentionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val intention by pyIntentionFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/intentions/convertImport")

  private val pythonCodeStyleSettings: PyCodeStyleSettings
    get() = intention.getCodeStyleSettings().getCustomSettings(PyCodeStyleSettings::class.java)

  // PY-37858
  @Test
  fun testAbsoluteToRelative(): Unit = doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.absolute.to.relative"))

  // PY-37858
  @Test
  fun testRelativeToAbsolute(): Unit = doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.relative.to.absolute"))

  // PY-37858
  @Test
  fun testAbsoluteToRelativeInInitFile(): Unit = doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.absolute.to.relative"), "pkg/__init__")

  // PY-37858
  @Test
  fun testRelativeToAbsoluteInInitFile(): Unit = doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.relative.to.absolute"), "pkg/__init__")

  // PY-37858
  @Test
  fun testPreservingCodestyle() {
    pythonCodeStyleSettings.FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS
    pythonCodeStyleSettings.FROM_IMPORT_NEW_LINE_BEFORE_RIGHT_PARENTHESIS = true
    pythonCodeStyleSettings.FROM_IMPORT_NEW_LINE_AFTER_LEFT_PARENTHESIS = true
    pythonCodeStyleSettings.FROM_IMPORT_PARENTHESES_FORCE_IF_MULTILINE = true
    pythonCodeStyleSettings.FROM_IMPORT_TRAILING_COMMA_IF_MULTILINE = true

    doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.absolute.to.relative"))
  }

  // PY-37858
  @Test
  fun testForcingCodestyleIfCurrentIsDifferent() {
    pythonCodeStyleSettings.FROM_IMPORT_WRAPPING = CommonCodeStyleSettings.WRAP_ALWAYS

    doTestWithMultipleFiles(PyPsiBundle.message("INTN.convert.absolute.to.relative"))
  }

  // PY-37858
  @Test
  fun testAbsoluteToRelativeForNonOverlappingLocations() {
    val root = intention.getTestName(true)
    intention.fixture.copyDirectoryToProject(root, "")
    val file = intention.fixture.configureByFile("pkg/test.py")

    val intentionActions = intention.fixture.filterAvailableIntentions(PyPsiBundle.message("INTN.convert.absolute.to.relative"))
    assertThat(intentionActions).isEmpty()
    intention.assertSdkRootsNotParsed(file)
  }

  // PY-37858
  @Test
  fun testNoConvertingStdLibToRelative(): Unit = intention.doNegativeTest(PyPsiBundle.message("INTN.convert.absolute.to.relative"))

  private fun doTestWithMultipleFiles(hint: String, file: String = "one/two/test") {
    val root = intention.getTestName(true)
    intention.fixture.copyDirectoryToProject(root, "")
    intention.fixture.configureByFile("${file}.py")

    val intentionAction = intention.fixture.findSingleIntention(hint)
    assertNotNull(intentionAction)
    intention.fixture.launchAction(intentionAction)
    intention.fixture.checkResultByFile("$root/${file}.after.py", true)
  }
}
