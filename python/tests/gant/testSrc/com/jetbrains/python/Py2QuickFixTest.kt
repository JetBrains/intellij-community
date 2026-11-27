// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.idea.TestFor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl
import com.intellij.openapi.util.text.StringUtil
import com.intellij.python.community.testFramework.fixme
import com.intellij.testFramework.TestDataFile
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.codeInsight.PyCodeInsightBundle
import com.jetbrains.python.codeInsight.PyCodeInsightSettings
import com.jetbrains.python.documentation.docstrings.DocStringFormat
import com.jetbrains.python.fixtures.awaitPythonInterpreters
import com.jetbrains.python.fixtures.pyTestFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.inspections.PyAbstractClassInspection
import com.jetbrains.python.inspections.PyArgumentEqualDefaultInspection
import com.jetbrains.python.inspections.PyArgumentListInspection
import com.jetbrains.python.inspections.PyChainedComparisonsInspection
import com.jetbrains.python.inspections.PyClassicStyleClassInspection
import com.jetbrains.python.inspections.PyComparisonWithNoneInspection
import com.jetbrains.python.inspections.PyCompatibilityInspection
import com.jetbrains.python.inspections.PyDecoratorInspection
import com.jetbrains.python.inspections.PyDefaultArgumentInspection
import com.jetbrains.python.inspections.PyDictCreationInspection
import com.jetbrains.python.inspections.PyFromFutureImportInspection
import com.jetbrains.python.inspections.PyIncorrectDocstringInspection
import com.jetbrains.python.inspections.PyInitNewSignatureInspection
import com.jetbrains.python.inspections.PyListCreationInspection
import com.jetbrains.python.inspections.PyMandatoryEncodingInspection
import com.jetbrains.python.inspections.PyMethodOverridingInspection
import com.jetbrains.python.inspections.PyMethodParametersInspection
import com.jetbrains.python.inspections.PyMissingConstructorInspection
import com.jetbrains.python.inspections.PyRedundantParenthesesInspection
import com.jetbrains.python.inspections.PySetFunctionToLiteralInspection
import com.jetbrains.python.inspections.PyShadowingBuiltinsInspection
import com.jetbrains.python.inspections.PySimplifyBooleanCheckInspection
import com.jetbrains.python.inspections.PySingleQuotedDocstringInspection
import com.jetbrains.python.inspections.PyStatementEffectInspection
import com.jetbrains.python.inspections.PyTrailingSemicolonInspection
import com.jetbrains.python.inspections.PyUnboundLocalVariableInspection
import com.jetbrains.python.inspections.PyUnnecessaryBackslashInspection
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection
import com.jetbrains.python.psi.LanguageLevel
import com.jetbrains.python.quickFixes.PyRenameElementQuickFixTest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.regexp.inspection.RegExpRedundantEscapeInspection
import org.jetbrains.annotations.NonNls
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections")
@Subsystems.QuickFixes
@Layers.Functional
class Py2QuickFixTest {
  private val py by pyTestFixture(moduleFixture, PythonTestUtil.getTestDataPath() + "/inspections/")

  @Throws(Exception::class)
  @BeforeEach
  fun setUp() {
    InspectionProfileImpl.INIT_INSPECTIONS = true
    py.fixture.setCaresAboutInjection(false)
    awaitPythonInterpreters(py.fixture.project)
    PyRenameElementQuickFixTest.registerTestNameSuggestionProvider(py.testRootDisposable)
  }

  @Throws(Exception::class)
  @AfterEach
  fun tearDown() {
    InspectionProfileImpl.INIT_INSPECTIONS = false
  }

  @Test
  fun testAddImport() {
    doInspectionTest(
      arrayOf("AddImport.py", "ImportTarget.py"),
      PyUnresolvedReferencesInspection::class.java,
      "Import 'ImportTarget'",
      true,
      true
    )
  }

  @Test
  fun testAddImportDoc() {
    doInspectionTest(
      arrayOf("AddImportDoc.py", "ImportTarget.py"),
      PyUnresolvedReferencesInspection::class.java,
      "Import 'ImportTarget'",
      true,
      true
    )
  }

  // PY-728
  @Test
  fun testAddImportDocComment() {
    doInspectionTest(
      arrayOf("AddImportDocComment.py", "ImportTarget.py"),
      PyUnresolvedReferencesInspection::class.java,
      "Import 'ImportTarget'",
      true,
      true
    )
  }

  @Test
  fun testImportFromModule() {
    doInspectionTest(
      arrayOf("importFromModule/foo/bar.py", "importFromModule/foo/baz.py", "importFromModule/foo/__init__.py"),
      PyUnresolvedReferencesInspection::class.java,
      "Import 'importFromModule.foo.baz'",
      true,
      true
    )
  }

  // PY-14365
  @Test
  fun testObjectBaseIsNotShownInAutoImportQuickfix() {
    py.fixture.copyDirectoryToProject("objectBaseIsNotShownInAutoImportQuickfix", "")
    py.fixture.configureByFile("main.py")
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    val intention = py.fixture.findSingleIntention("Import")
    assertNotNull(intention)
    assertEquals("Import 'module.MyOldStyleClass'", intention.text)
  }

  // PY-6302
  @Test
  fun testImportFromModuleStar() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.copyDirectoryToProject("importFromModuleStar", "")
    py.fixture.configureFromTempProjectFile("source.py")
    py.fixture.checkHighlighting(true, false, false)
    val intentionAction = py.fixture.findSingleIntention("Import 'target.xyzzy'")
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile("importFromModuleStar/source_after.py")
  }

  @Test
  fun testQualifyByImport() {
    val settings = PyCodeInsightSettings.getInstance()
    val oldPreferFrom = settings.PREFER_FROM_IMPORT
    settings.PREFER_FROM_IMPORT = false
    try {
      doInspectionTest(
        arrayOf("QualifyByImport.py", "QualifyByImportFoo.py"),
        PyUnresolvedReferencesInspection::class.java,
        PyPsiBundle.message("ACT.qualify.with.module"),
        true,
        true
      )
    }
    finally {
      settings.PREFER_FROM_IMPORT = oldPreferFrom
    }
  }

  @Test
  fun testAddToImportFromList() {
    doInspectionTest(
      arrayOf("AddToImportFromList.py", "AddToImportFromFoo.py"),
      PyUnresolvedReferencesInspection::class.java,
      "Import 'add_to_import_test_unique_name from AddToImportFromFoo'",
      true,
      true
    )
  }

  @Test
  fun testAddSelf() {
    doInspectionTest(
      PyMethodParametersInspection::class.java,
      PyPsiBundle.message("QFIX.add.parameter.self", "self"),
      true,
      true
    )
  }

  @Test
  fun testReplacePrint() {
    doInspectionTest(
      PyCompatibilityInspection::class.java,
      PyPsiBundle.message("QFIX.statement.effect"),
      true,
      true
    )
  }

  // PY-22045
  @Test
  fun testBatchReplacePrintInsertsFutureImportOnlyOnce() {
    doInspectionTest(
      PyCompatibilityInspection::class.java,
      "Fix all 'Code is incompatible with specific Python versions' problems in file",
      true,
      true
    )
  }

  // PY-4556
  @Test
  fun testAddSelfFunction() {
    doInspectionTest(
      "AddSelfFunction.py",
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.unresolved.reference", "get_a", "self"),
      true,
      true
    )
  }

  // PY-9721
  @Test
  fun testAddSelfToClassmethod() {
    doInspectionTest(
      "AddSelfToClassmethod.py",
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.unresolved.reference", "foo", "cls"),
      true,
      true
    )
  }

  @Test
  fun testAddCls() {
    doInspectionTest(
      PyMethodParametersInspection::class.java,
      PyPsiBundle.message("QFIX.add.parameter.self", "cls"),
      true,
      true
    )
  }

  @Test
  fun testRenameToSelf() {
    doInspectionTest(
      PyMethodParametersInspection::class.java,
      PyPsiBundle.message("QFIX.rename.parameter", "self"),
      true,
      true
    )
  }

  @Test
  fun testRemoveTrailingSemicolon() {
    doInspectionTest(
      PyTrailingSemicolonInspection::class.java,
      PyPsiBundle.message("QFIX.remove.trailing.semicolon"),
      true,
      true
    )
  }

  @Test
  fun testDictCreation() {
    doInspectionTest(
      PyDictCreationInspection::class.java,
      PyPsiBundle.message("QFIX.dict.creation"),
      true,
      true
    )
  }

  // PY-6283
  @Test
  fun testDictCreationTuple() {
    doInspectionTest(
      PyDictCreationInspection::class.java,
      PyPsiBundle.message("QFIX.dict.creation"),
      true,
      true
    )
  }

  // PY-7318
  @Test
  fun testDictCreationDuplicate() {
    doInspectionTest(
      PyDictCreationInspection::class.java,
      PyPsiBundle.message("QFIX.dict.creation"),
      true,
      true
    )
  }

  // PY-40177
  @Test
  fun testDictCreationWithDoubleStars() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest(
        PyDictCreationInspection::class.java,
        PyPsiBundle.message("QFIX.dict.creation"),
        true,
        true
      )
    }
  }

  @Test
  fun testTransformClassicClass() {
    doInspectionTest(
      PyClassicStyleClassInspection::class.java,
      PyPsiBundle.message("QFIX.classic.class.transform"),
      true,
      true
    )
  }

  @Test
  fun testAddGlobalStatement() {
    doInspectionTest(
      PyUnboundLocalVariableInspection::class.java,
      PyPsiBundle.message("QFIX.add.global"),
      true,
      true
    )
  }

  @Test
  fun testAddGlobalExistingStatement() {
    doInspectionTest(
      PyUnboundLocalVariableInspection::class.java,
      PyPsiBundle.message("QFIX.add.global"),
      true,
      true
    )
  }

  @Test
  fun testSimplifyBooleanCheck() {
    doInspectionTest(
      PySimplifyBooleanCheckInspection::class.java,
      PyPsiBundle.message("QFIX.simplify.boolean.expression", "b"),
      true,
      true
    )
  }

  @TestFor(issues = ["PY-89366"])
  @Test
  fun testSimplifyBooleanCheckNegative() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest<PySimplifyBooleanCheckInspection>(
        PyPsiBundle.message("QFIX.simplify.boolean.expression", "not b"),
        true,
        true,
      )
    }
  }

  @Test
  fun testMoveFromFutureImport() {
    doInspectionTest(
      PyFromFutureImportInspection::class.java,
      PyPsiBundle.message("QFIX.move.from.future.import"),
      true,
      true
    )
  }

  // PY-10080
  @Test
  fun testMoveFromFutureImportDocString() {
    doInspectionTest(
      PyFromFutureImportInspection::class.java,
      PyPsiBundle.message("QFIX.move.from.future.import"),
      true,
      true
    )
  }

  // PY-23475
  @Test
  fun testMoveFromFutureImportAboveModuleLevelDunder() {
    doInspectionTest(
      PyFromFutureImportInspection::class.java,
      PyPsiBundle.message("QFIX.move.from.future.import"),
      true,
      true
    )
  }

  @Test
  fun testComparisonWithNone() {
    doInspectionTest(
      PyComparisonWithNoneInspection::class.java,
      PyPsiBundle.message("QFIX.replace.equality"),
      true,
      true
    )
  }

  @Test
  fun testAddClassFix() {
    doInspectionTest(
      "AddClass.py",
      PyUnresolvedReferencesInspection::class.java,
      "Create class 'Xyzzy'",
      true,
      true
    )
  }

  // PY-42389
  @Test
  fun testAddClassFixPython3() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest(
        PyUnresolvedReferencesInspection::class.java,
        "Create class 'Xyzzy'",
        true,
        true
      )
    }
  }

  // PY-21204
  @Test
  fun testAddClassFromTypeComment() {
    doInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      "Create class 'MyClass'",
      true,
      true
    )
  }

  // PY-21204
  @Test
  fun testAddClassFromFString() {
    py.runWithLanguageLevel(LanguageLevel.PYTHON36) {
      doInspectionTest(
        PyUnresolvedReferencesInspection::class.java,
        "Create class 'MyClass'",
        true,
        true
      )
    }
  }

  // PY-33802
  @Test
  fun testAddClassToImportedModule() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.class.in.module", "Clzz", "mod.py"),
      "mod.py"
    )
  }

  // PY-33802
  @Test
  fun testAddClassToImportedPackage() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.class.in.module", "Clzz", "__init__.py"),
      "pkg/__init__.py"
    )
  }

  // PY-33802
  @Test
  fun testAddClassToModuleInFromImport() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.class.in.module", "Clzz", "mod.py"),
      "mod.py"
    )
  }

  // PY-33802
  @Test
  fun testAddClassToPackageInFromImport() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.class.in.module", "Clzz", "__init__.py"),
      "mypack/__init__.py"
    )
  }

  // PY-21204
  @Test
  fun testAddFunctionFromFString() {
    py.runWithLanguageLevel(LanguageLevel.PYTHON36) {
      doInspectionTest(
        PyUnresolvedReferencesInspection::class.java,
        PyPsiBundle.message("QFIX.NAME.unresolved.reference.create.function", "my_function"),
        true,
        true
      )
    }
  }

  // PY-1465
  @Test
  fun testAddFunctionToModuleInImport() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.function.in.module", "func", "mod.py"),
      "mod.py"
    )
  }

  // PY-34710
  @Test
  fun testAddFunctionToModuleInFromImport() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.function.in.module", "foo", "mod.py"),
      "mod.py"
    )
  }

  // PY-34710
  @Test
  fun testAddFunctionToPackageInFromImport() {
    doMultiFilesInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.function.in.module", "foo", "__init__.py"),
      "mypack/__init__.py"
    )
  }

  // PY-84710
  @Test
  fun testDoNotAddFunctionInsideImport() {
    doMultiFilesNegativeInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.function.in.module", "unresolved", "mod.py")
    )
  }

  // PY-84710
  @Test
  fun testDoNotAddFunctionInsideFromImportSource() {
    doMultiFilesNegativeInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.create.function.in.module", "unresolved", "mod.py")
    )
  }

  // PY-1470
  @Test
  fun testRedundantParentheses() {
    val testFiles = arrayOf("RedundantParentheses.py")
    py.fixture.enableInspections(PyRedundantParenthesesInspection::class.java)
    py.fixture.configureByFiles(*testFiles)
    py.fixture.checkHighlighting(true, false, true)
    val intentionAction = py.fixture.findSingleIntention(PyPsiBundle.message("QFIX.redundant.parentheses"))
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile(graftBeforeExt(testFiles[0], "_after"))
  }

  // PY-3095
  @Test
  fun testRedundantParenthesesBoolean() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  // PY-3239
  @Test
  fun testRedundantParenthesesMore() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  // PY-12679
  @Test
  fun testRedundantParenthesesParenthesizedExpression() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  @Test
  fun testRedundantParenthesesMultipleParentheses() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  // PY-15506
  @Test
  fun testEmptyListOfBaseClasses() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  // PY-18203
  @Test
  fun testRedundantParenthesesInTuples() {
    doInspectionTest(
      PyRedundantParenthesesInspection::class.java,
      PyPsiBundle.message("QFIX.redundant.parentheses"),
      true,
      true
    )
  }

  // PY-1020
  @Test
  fun testChainedComparisons() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-3126
  @Test
  fun testChainedComparison1() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-3126
  @Test
  fun testChainedComparison2() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-3126
  @Test
  fun testChainedComparison3() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-5623
  @Test
  fun testChainedComparison4() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-6467
  @Test
  fun testChainedComparison5() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-20004
  @Test
  fun testChainedComparison7() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-14002
  @Test
  fun testChainedComparisonWithCommonBinaryExpression() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      PyPsiBundle.message("QFIX.chained.comparison"),
      true,
      true
    )
  }

  // PY-19583
  @Test
  fun testChainedComparison6() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      "Simplify chained comparison",
      true,
      true
    )
  }

  // PY-24942
  @Test
  fun testChainedComparison8() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      "Simplify chained comparison",
      true,
      true
    )
  }

  // PY-29121
  @Test
  fun testChainedComparison9() {
    doInspectionTest(
      PyChainedComparisonsInspection::class.java,
      "Simplify chained comparison",
      true,
      true
    )
  }

  // PY-1362, PY-2585
  @Test
  fun testStatementEffect() {
    doInspectionTest(
      PyStatementEffectInspection::class.java,
      PyPsiBundle.message("QFIX.statement.effect"),
      true,
      true
    )
  }

  // PY-1265
  @Test
  fun testStatementEffectIntroduceVariable() {
    doInspectionTest(
      PyStatementEffectInspection::class.java,
      PyPsiBundle.message("QFIX.introduce.variable"),
      true,
      true
    )
  }

  // PY-2092
  @Test
  fun testUnresolvedRefCreateFunction() {
    doInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.NAME.unresolved.reference.create.function", "ref"),
      true,
      true
    )
  }

  @Test
  fun testUnresolvedRefCreateAsyncFunction() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest(
        PyUnresolvedReferencesInspection::class.java,
        PyPsiBundle.message("QFIX.NAME.unresolved.reference.create.function", "ref"),
        true,
        true
      )
    }
  }

  @Test
  fun testUnresolvedRefNoCreateFunction() {
    py.fixture.enableInspections(PyUnresolvedReferencesInspection::class.java)
    py.fixture.configureByFile("UnresolvedRefNoCreateFunction.py")
    py.fixture.checkHighlighting(true, false, false)
    val intentionAction = py.fixture.getAvailableIntention(
      PyPsiBundle.message("QFIX.NAME.unresolved.reference.create.function", "ref")
    )
    assertNull(intentionAction)
  }

  @Test
  fun testReplaceNotEqOperator() {
    doInspectionTest(
      PyCompatibilityInspection::class.java,
      PyPsiBundle.message("INTN.replace.noteq.operator"),
      true,
      true
    )
  }

  @Test
  fun testListCreation() {
    doInspectionTest(
      PyListCreationInspection::class.java,
      PyPsiBundle.message("QFIX.list.creation"),
      true,
      true
    )
  }

  // PY-16194
  @Test
  fun testListCreationOnlyConsecutiveAppends() {
    doInspectionTest(
      PyListCreationInspection::class.java,
      PyPsiBundle.message("QFIX.list.creation"),
      true,
      true
    )
  }

  // PY-1445
  @Test
  fun testConvertSingleQuotedDocstring() {
    py.getIndentOptions().INDENT_SIZE = 2
    doInspectionTest(
      PySingleQuotedDocstringInspection::class.java,
      PyPsiBundle.message("QFIX.convert.single.quoted.docstring"),
      true,
      true
    )
  }

  // PY-8926
  @Test
  fun testConvertSingleQuotedDocstringEscape() {
    py.getIndentOptions().INDENT_SIZE = 2
    doInspectionTest(
      PySingleQuotedDocstringInspection::class.java,
      PyPsiBundle.message("QFIX.convert.single.quoted.docstring"),
      true,
      true
    )
  }

  // PY-3127
  @Test
  fun testDefaultArgument() {
    doInspectionTest(
      PyDefaultArgumentInspection::class.java,
      PyPsiBundle.message("QFIX.default.argument"),
      true,
      true
    )
  }

  @Test
  fun testDefaultArgumentEmptyList() {
    doInspectionTest(
      PyDefaultArgumentInspection::class.java,
      PyPsiBundle.message("QFIX.default.argument"),
      true,
      true
    )
  }

  // PY-17392
  @Test
  fun testDefaultArgumentCommentsInsideParameters() {
    doInspectionTest(
      PyDefaultArgumentInspection::class.java,
      PyPsiBundle.message("QFIX.default.argument"),
      true,
      true
    )
  }

  // PY-3125
  @Test
  fun testArgumentEqualDefault() {
    doInspectionTest(
      PyArgumentEqualDefaultInspection::class.java,
      PyPsiBundle.message("QFIX.remove.argument.equal.default"),
      true,
      true
    )
  }

  // PY-3315
  @Test
  fun testAddCallSuper() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-4017
  @Test
  fun testAddCallSuper1() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-8654
  @Test
  fun testAddCallSuperPass() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-15867
  @Test
  fun testAddCallSuperOptionalAndRequiredParamsNameCollision() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-15927
  @Test
  fun testAddCallSuperConflictingTupleParam() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-16036
  @Test
  fun testAddCallSuperSelfNamePreserved() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-16420
  @Test
  fun testAddCallSuperRepeatedOptionalParamsPassedToSuperConstructor() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-16420
  @Test
  fun testAddCallSuperRepeatedOptionalTupleParamsPassedToSuperConstructor() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-16289
  @Test
  fun testAddCallSuperCommentAfterColonPreserved() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-16348
  @Test
  fun testAddCallSuperCommentsInFunctionBodyPreserved() {
    doInspectionTest(
      PyMissingConstructorInspection::class.java,
      PyPsiBundle.message("QFIX.add.super"),
      true,
      true
    )
  }

  // PY-491, PY-13297
  @Test
  fun testAddEncoding() {
    doInspectionTest(
      PyMandatoryEncodingInspection::class.java,
      PyPsiBundle.message("QFIX.add.encoding"),
      true,
      true
    )
  }

  // PY-13297
  @Test
  fun testAddEncodingAtLastLine() {
    doInspectionTest(
      PyMandatoryEncodingInspection::class.java,
      PyPsiBundle.message("QFIX.add.encoding"),
      true,
      true
    )
  }

  // PY-3348
  @Test
  fun testRemoveDecorator() {
    doInspectionTest(
      PyDecoratorInspection::class.java,
      PyPsiBundle.message("QFIX.remove.decorator"),
      true,
      true
    )
  }

  @Test
  fun testAddParameter() {
    doInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.unresolved.reference.add.param", "test"),
      true,
      true
    )
  }

  // PY-6595
  @Test
  fun testRenameUnresolvedReference() {
    doInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.rename.unresolved.reference"),
      true,
      true
    )
  }

  // PY-3120
  @Test
  fun testSetFunctionToLiteral() {
    py.runWithLanguageLevel(LanguageLevel.PYTHON27) {
      doInspectionTest(
        PySetFunctionToLiteralInspection::class.java,
        PyPsiBundle.message("QFIX.replace.function.set.with.literal"),
        true,
        true
      )
    }
  }

  // PY-3394
  @Test
  fun testDocstringParams() {
    py.getIndentOptions().INDENT_SIZE = 2
    py.runWithDocStringFormat(DocStringFormat.REST) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.add.parameter", "b"),
        true,
        true
      )
    }
  }

  @Test
  fun testDocstringParams1() {
    py.getIndentOptions().INDENT_SIZE = 2
    py.runWithDocStringFormat(DocStringFormat.REST) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "c"),
        true,
        true
      )
    }
  }

  // PY-4964
  @Test
  fun testDocstringParams2() {
    py.runWithDocStringFormat(DocStringFormat.REST) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.add.parameter", "ham"),
        true,
        true
      )
    }
  }

  @TestFor(issues = ["PY-92775"])
  @Test
  fun testDocstringFixUpdatesWholeDocstring() {
    py.runWithDocStringFormat(DocStringFormat.REST) {
      py.fixture.enableInspections(PyIncorrectDocstringInspection::class.java)
      py.fixture.configureByText(PythonFileType.INSTANCE, """
        def foo(<caret>a, b):
            '''Summary.

            :param c: gone
            '''
            pass
      """.trimIndent())
      fixme<AssertionError>("PY-92775", "\"Update docstring\" not in") {
        py.fixture.launchAction(py.fixture.findSingleIntention("Update docstring"))
        NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
        py.fixture.checkResult("""
          def foo(a, b):
              '''Summary.

              :param a:
              :param b:
              '''
              pass
        """.trimIndent(), true)
      }
    }
  }

  // PY-9795
  @Test
  fun testGoogleDocStringAddParam() {
    py.runWithDocStringFormat(DocStringFormat.GOOGLE) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.add.parameter", "b"),
        true,
        true
      )
    }
  }

  // PY-9795
  @Test
  fun testGoogleDocStringRemoveParam() {
    py.runWithDocStringFormat(DocStringFormat.GOOGLE) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "c"),
        true,
        true
      )
    }
  }

  // PY-9795
  @Test
  fun testGoogleDocStringRemoveParamWithSection() {
    py.runWithDocStringFormat(DocStringFormat.GOOGLE) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "c"),
        true,
        true
      )
    }
  }

  // PY-16761
  @Test
  fun testGoogleDocStringRemovePositionalVararg() {
    py.runWithDocStringFormat(DocStringFormat.GOOGLE) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "args"),
        true,
        true
      )
    }
  }

  // PY-16761
  @Test
  fun testGoogleDocStringRemoveKeywordVararg() {
    py.runWithDocStringFormat(DocStringFormat.GOOGLE) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "kwargs"),
        true,
        true
      )
    }
  }

  // PY-16908
  @Test
  fun testNumpyDocStringRemoveFirstOfCombinedParams() {
    py.runWithDocStringFormat(DocStringFormat.NUMPY) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "x"),
        true,
        true
      )
    }
  }

  // PY-16908
  @Test
  fun testNumpyDocStringRemoveMidOfCombinedParams() {
    py.runWithDocStringFormat(DocStringFormat.NUMPY) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "y"),
        true,
        true
      )
    }
  }

  // PY-16908
  @Test
  fun testNumpyDocStringRemoveLastOfCombinedParams() {
    py.runWithDocStringFormat(DocStringFormat.NUMPY) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "z"),
        true,
        true
      )
    }
  }

  // PY-16908
  @Test
  fun testNumpyDocStringRemoveCombinedVarargParam() {
    py.runWithDocStringFormat(DocStringFormat.NUMPY) {
      doInspectionTest(
        PyIncorrectDocstringInspection::class.java,
        PyPsiBundle.message("QFIX.docstring.remove.parameter", "args"),
        true,
        true
      )
    }
  }

  @Test
  fun testUnnecessaryBackslash() {
    val testFiles = arrayOf("UnnecessaryBackslash.py")
    py.fixture.enableInspections(PyUnnecessaryBackslashInspection::class.java)
    py.fixture.configureByFiles(*testFiles)
    py.fixture.checkHighlighting(true, false, true)
    val intentionAction = py.fixture.getAvailableIntention(PyPsiBundle.message("QFIX.remove.unnecessary.backslash"))!!
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile(graftBeforeExt(testFiles[0], "_after"))
  }

  // PY-3051
  @Test
  fun testUnresolvedRefTrueFalse() {
    doInspectionTest(
      PyUnresolvedReferencesInspection::class.java,
      PyPsiBundle.message("QFIX.replace.with.true.or.false", "True"),
      true,
      true
    )
  }

  @Test
  fun testUnnecessaryBackslashInArgumentList() {
    val testFiles = arrayOf("UnnecessaryBackslashInArguments.py")
    py.fixture.enableInspections(PyUnnecessaryBackslashInspection::class.java)
    py.fixture.configureByFiles(*testFiles)
    py.fixture.checkHighlighting(true, false, true)
    val intentionAction = py.fixture.getAvailableIntention(PyPsiBundle.message("QFIX.remove.unnecessary.backslash"))!!
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile(graftBeforeExt(testFiles[0], "_after"))
  }

  // PY-8788
  @Test
  fun testRenameShadowingBuiltins() {
    val fileName = "RenameShadowingBuiltins.py"
    py.fixture.configureByFile(fileName)
    py.fixture.enableInspections(PyShadowingBuiltinsInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
    val intentionAction = py.fixture.getAvailableIntention(PyCodeInsightBundle.message("QFIX.NAME.rename.element"))!!
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile(graftBeforeExt(fileName, "_after"))
  }

  // PY-8788
  @Test
  fun testRenameFunctionShadowingBuiltins() {
    val fileName = "RenameFunctionShadowingBuiltins.py"
    py.fixture.configureByFile(fileName)
    py.fixture.enableInspections(PyShadowingBuiltinsInspection::class.java)
    py.fixture.checkHighlighting(true, false, true)
    val intentionAction = py.fixture.getAvailableIntention(PyCodeInsightBundle.message("QFIX.NAME.rename.element"))!!
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkResultByFile(graftBeforeExt(fileName, "_after"))
  }

  @Test
  fun testIgnoreShadowingBuiltins() {
    py.fixture.configureByFile("IgnoreShadowingBuiltins.py")
    py.fixture.enableInspections(PyShadowingBuiltinsInspection::class.java)
    val intentionAction = py.fixture.getAvailableIntention("Ignore shadowed built-in name \"open\"")!!
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    py.fixture.checkHighlighting(true, false, true)
  }

  @Test
  fun testImplementAbstractProperty() {
    doInspectionTest(
      "ImplementAbstractProperty.py",
      PyAbstractClassInspection::class.java,
      PyCodeInsightBundle.message("QFIX.NAME.implement.methods"),
      true,
      true
    )
  }

  @Test
  fun testImplementAbstractProperty1() {
    doInspectionTest(
      "ImplementAbstractProperty.py",
      PyAbstractClassInspection::class.java,
      PyCodeInsightBundle.message("QFIX.NAME.implement.methods"),
      true,
      true
    )
  }

  @Test
  fun testImplementAbstractOrder() {
    doInspectionTest(
      "ImplementAbstractOrder.py",
      PyAbstractClassInspection::class.java,
      PyCodeInsightBundle.message("QFIX.NAME.implement.methods"),
      true,
      true
    )
  }

  @TestFor(issues = ["PY-53074"])
  @Test
  fun testImplementAbstractAsyncMethodsInEmptyClass() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest(PyAbstractClassInspection::class.java, PyCodeInsightBundle.message("QFIX.NAME.implement.methods"), true, true)
    }
  }

  @TestFor(issues = ["PY-53074"])
  @Test
  fun testImplementAbstractAsyncMethodsInEmptyNestedClass() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doInspectionTest(PyAbstractClassInspection::class.java, PyCodeInsightBundle.message("QFIX.NAME.implement.methods"), true, true)
    }
  }

  @Test
  fun testRemovingUnderscoresInNumericLiterals() {
    py.fixture.configureByText(PythonFileType.INSTANCE, "1_0_0")

    val action = py.fixture.findSingleIntention(PyPsiBundle.message("QFIX.NAME.remove.underscores.in.numeric"))
    py.fixture.launchAction(action)

    py.fixture.checkResult("100")
  }

  // PY-20452
  @Test
  fun testRemoveRedundantEscapeInOnePartRegExp() {
    py.fixture.enableInspections(RegExpRedundantEscapeInspection())
    py.fixture.configureByText(PythonFileType.INSTANCE, "import re\nre.compile(\"(?P<foo>((<caret>\\/(?P<bar>.+))?))\")\")")

    val quickFixes = py.fixture.getAllQuickFixes()
    assertEquals(1, quickFixes.size)

    val removeRedundantEscapeFix = quickFixes[0]
    assertEquals("Remove redundant escape", removeRedundantEscapeFix.text)

    py.fixture.launchAction(removeRedundantEscapeFix)
    py.fixture.checkResult("import re\nre.compile(\"(?P<foo>((/(?P<bar>.+))?))\")\")")
  }

  // PY-20452
  @Test
  fun testRemoveRedundantEscapeInMultiPartRegExp() {
    py.fixture.enableInspections(RegExpRedundantEscapeInspection())
    py.fixture.configureByText(
      PythonFileType.INSTANCE, """
            import re
            re.compile("(?P<foo>"
                       "((<caret>\/(?P<bar>.+))?))")
        """.trimIndent()
    )

    val quickFixes = py.fixture.getAllQuickFixes()
    assertEquals(1, quickFixes.size)

    val removeRedundantEscapeFix = quickFixes[0]
    assertEquals("Remove redundant escape", removeRedundantEscapeFix.text)

    py.fixture.launchAction(removeRedundantEscapeFix)
    py.fixture.checkResult(
      """
            import re
            re.compile("(?P<foo>"
                       "((/(?P<bar>.+))?))")
        """.trimIndent()
    )
  }

  // PY-8174
  @Test
  fun testChangeSignatureKeywordAndPositionalParameters() {
    doInspectionTest(
      PyArgumentListInspection::class.java,
      "<html>Change the signature of f(x, foo)</html>",
      true,
      true
    )
  }

  // PY-8174
  @Test
  fun testChangeSignatureAddKeywordOnlyParameter() {
    py.runWithLanguageLevel(LanguageLevel.PYTHON34) {
      doInspectionTest(
        PyArgumentListInspection::class.java,
        "<html>Change the signature of func(x, *args, foo)</html>",
        true,
        true
      )
    }
  }

  // PY-8174
  @Test
  fun testChangeSignatureNewParametersNames() {
    doInspectionTest(
      PyArgumentListInspection::class.java,
      "<html>Change the signature of func(i1)</html>",
      true,
      true
    )
  }

  // PY-53671
  @Test
  fun testChangeSignatureOfExportedBoundMethod() {
    py.runWithLanguageLevel(LanguageLevel.getLatest()) {
      doMultiFilesInspectionTest(
        PyArgumentListInspection::class.java,
        "<html>Change the signature of method(self, a, b)</html>",
        "mod.py"
      )
    }
  }

  // PY-8174
  @Test
  fun testChangeSignatureParametersDefaultValues() {
    doInspectionTest(
      PyArgumentListInspection::class.java,
      "<html>Change the signature of func()</html>",
      true,
      true
    )
  }

  @Test
  fun testAddKwargsToNewMethodIncompatibleWithInit() {
    doInspectionTest(
      PyInitNewSignatureInspection::class.java,
      "<html>Change the signature of __new__(cls)</html>",
      true,
      true
    )
  }

  @Test
  fun testAddKwargsToIncompatibleOverridingMethod() {
    doInspectionTest(
      PyMethodOverridingInspection::class.java,
      "<html>Change the signature of m(self)</html>",
      true,
      true
    )
  }

  // PY-30789
  @Test
  fun testSetImportedABCMetaAsMetaclassPy2() {
    doInspectionTest(
      "PyAbstractClassInspection/quickFix/SetImportedABCMetaAsMetaclassPy2/main.py",
      PyAbstractClassInspection::class.java,
      "Set '${PyNames.ABC_META}' as metaclass",
      true,
      true
    )
  }

  @NonNls

  private inline fun <reified TLocalInspectionTool : LocalInspectionTool> doInspectionTest(
    quickFixName: String,
    applyFix: Boolean,
    available: Boolean,
  ) =
    doInspectionTest(py.getTestName(false) + ".py", TLocalInspectionTool::class.java, quickFixName, applyFix, available)

  private fun doInspectionTest(
    inspectionClass: Class<out LocalInspectionTool>,
    quickFixName: String,
    applyFix: Boolean,
    available: Boolean,
  ) {
    doInspectionTest(py.getTestName(false) + ".py", inspectionClass, quickFixName, applyFix, available)
  }

  protected fun doInspectionTest(
    @TestDataFile @NonNls testFileName: String,
    inspectionClass: Class<out LocalInspectionTool>,
    @NonNls quickFixName: String,
    applyFix: Boolean,
    available: Boolean,
  ) {
    doInspectionTest(arrayOf(testFileName), inspectionClass, quickFixName, applyFix, available)
  }

  /**
   * Runs daemon passes and looks for given fix within infos.
   *
   * @param testFiles       names of files to participate; first is used for inspection and then for check by "_after".
   * @param inspectionClass what inspection to run
   * @param quickFixName    how the resulting fix should be named (the human-readable name users see)
   * @param applyFix        true if the fix needs to be applied
   * @param available       true if the fix should be available, false if it should be explicitly not available.
   */
  protected fun doInspectionTest(
    @NonNls testFiles: Array<String>,
    inspectionClass: Class<out LocalInspectionTool>,
    @NonNls quickFixName: String,
    applyFix: Boolean,
    available: Boolean,
  ) {
    py.fixture.enableInspections(inspectionClass)
    py.fixture.configureByFiles(*testFiles)
    py.fixture.checkHighlighting(true, false, false)
    val intentionActions = py.fixture.filterAvailableIntentions(quickFixName)
    if (available) {
      if (intentionActions.isEmpty()) {
        val intentionNames = py.fixture.availableIntentions.map({ it.text })
        throw AssertionError(
          "Quickfix starting with \"$quickFixName\" is not available. " +
          "Available intentions:\n${StringUtil.join(intentionNames, "\n")}"
        )
      }
      if (intentionActions.size > 1) {
        throw AssertionError("There are more than one quickfix with the name \"$quickFixName\"")
      }
      if (applyFix) {
        py.fixture.launchAction(intentionActions[0])
        timeoutRunBlocking {
          withContext(Dispatchers.EDT) {
            NonBlockingReadActionImpl.waitForAsyncTaskCompletion()
          }
        }
        py.fixture.checkResultByFile(graftBeforeExt(testFiles[0], "_after"), true)
      }
    }
    else {
      assertThat(intentionActions).describedAs("Quick fix \"$quickFixName\" should not be available").isEmpty()
    }
  }

  private fun doMultiFilesInspectionTest(
    inspectionClass: Class<out LocalInspectionTool>,
    intentionStr: String,
    modifiedFile: String,
  ) {
    py.fixture.enableInspections(inspectionClass)
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureFromTempProjectFile(py.getTestName(true) + ".py")
    py.fixture.checkHighlighting(true, false, false)
    val intentionAction = py.fixture.findSingleIntention(intentionStr)
    assertNotNull(intentionAction)
    py.fixture.launchAction(intentionAction)
    val expectedFile = py.getTestName(true) + "/" + graftBeforeExt(modifiedFile, "_after")
    py.fixture.checkResultByFile(modifiedFile, expectedFile, true)
  }

  private fun doMultiFilesNegativeInspectionTest(
    inspectionClass: Class<out LocalInspectionTool>,
    intentionStr: String,
  ) {
    py.fixture.enableInspections(inspectionClass)
    py.fixture.copyDirectoryToProject(py.getTestName(true), "")
    py.fixture.configureFromTempProjectFile(py.getTestName(true) + ".py")
    py.fixture.checkHighlighting(true, false, false)
    val intentions = py.fixture.filterAvailableIntentions(intentionStr)
    assertThat(intentions).describedAs("Quick fix \"$intentionStr\" should not be available").isEmpty()
  }

  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture(LanguageLevel.PYTHON27)
    // Turns "name.ext" to "name_insertion.ext"
    @NonNls
    private fun graftBeforeExt(name: String, insertion: String): String {
      var dotpos = name.indexOf('.')
      if (dotpos < 0) dotpos = name.length
      return name.substring(0, dotpos) + insertion + name.substring(dotpos)
    }
  }
}
