package com.jetbrains.python.quickFixes

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.PyPsiBundle
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyTypeHintsInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.pyQuickFixFixture
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/quickFixes/PyUnpackTypeVarTupleQuickFixTest")
@Subsystems.QuickFixes
@Layers.Functional
class PyUnpackTypeVarTupleQuickFixTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture()
  }

  private val quickFix by pyQuickFixFixture(moduleFixture)

  // PY-53105
  @Test
  fun testUnpackWithTypingExtensionUnpackOlderVersions() {
    doTest(LanguageLevel.PYTHON310)
  }

  // PY-53105
  @Test
  fun testUnpackWithStarExpression() {
    doTest()
  }

  fun doTest(languageLevel: LanguageLevel = LanguageLevel.getLatest()) {
    quickFix.runWithLanguageLevel(languageLevel) {
      val testFileName = quickFix.getTestName(true)
      quickFix.fixture.enableInspections(PyTypeHintsInspection::class.java)
      quickFix.fixture.configureByFile("$testFileName.py")
      quickFix.fixture.checkHighlighting(false, false, false)
      val intentionAction = quickFix.fixture.getAvailableIntention(PyPsiBundle.message("QFIX.NAME.unpack.type.var.tuple"))
      assertNotNull(intentionAction)
      quickFix.fixture.launchAction(intentionAction!!)
      quickFix.fixture.checkResultByFile(testFileName + "_after.py", true)
    }
  }
}