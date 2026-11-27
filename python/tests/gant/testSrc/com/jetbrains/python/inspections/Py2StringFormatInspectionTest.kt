// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.inspections

import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.fixtures.pyInspectionFixture
import com.jetbrains.python.fixtures.pyTestModuleFixture
import com.jetbrains.python.fixtures.pyTestProjectFixture
import com.jetbrains.python.psi.LanguageLevel
import org.junit.jupiter.api.Test

@TestApplication
@TestDataPath($$"$PROJECT_ROOT/community/python/testData/inspections/PyStringFormatInspection")
@Subsystems.Inspections
@Layers.Functional
class Py2StringFormatInspectionTest {
  companion object {
    private val projectFixture = pyTestProjectFixture()
    private val moduleFixture = projectFixture.pyTestModuleFixture(LanguageLevel.PYTHON27)
  }

  private val inspection by pyInspectionFixture(moduleFixture, PyStringFormatInspection::class.java, lowerCaseTestFile = false)

  @Test
  fun testBasic(): Unit = inspection.doTest()

  // PY-2836
  @Test
  fun testDictionaryArgument(): Unit = inspection.doTest()

  // PY-4647
  @Test
  fun testTupleMultiplication(): Unit = inspection.doTest()

  // PY-6756
  @Test
  fun testSlice(): Unit = inspection.doTest()

  // PY-18954
  @Test
  fun testOneElementDict(): Unit = inspection.doTest()

  // PY-18725
  @Test
  fun testDictWithReferenceKeys(): Unit = inspection.doTest()

  @Test
  fun testTooFewArgumentsNewStyleFormat(): Unit = inspection.doTest()

  @Test
  fun testTooManyArgumentsNewStyleFormat(): Unit = inspection.doTest()

  @Test
  fun testUnusedMappingNewStyleFormat(): Unit = inspection.doTest()

  @Test
  fun testIncompatibleTypesNewStyleFormat(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionListArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionRefArgs(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionDictArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionRefDictArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionParenArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleMappingKeyWithSubscriptionDictCall(): Unit = inspection.doTest()

  @Test
  fun testNewStyleStringWithPercentSymbol(): Unit = inspection.doTest()

  @Test
  fun testNewStylePackedAndNonPackedArgs(): Unit = inspection.doTest()

  @Test
  fun testNewStyleEmptyDictArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleDictLiteralExprInsideDictCall(): Unit = inspection.doTest()

  @Test
  fun testNewStylePositionalSubstitutionWithDictArg(): Unit = inspection.doTest()

  @Test
  fun testNewStylePackedReference(): Unit = inspection.doTest()

  @Test
  fun testNewStylePackedFunctionCall(): Unit = inspection.doTest()

  @Test
  fun testNewStyleStringRegularExpression(): Unit = inspection.doTest()

  @Test
  fun testNewStyleStringMapArg(): Unit = inspection.doTest()

  @Test
  fun testNewStyleDictLiteralWithReferenceKeys(): Unit = inspection.doTest()

  @Test
  fun testNewStyleDictLiteralWithNumericKeys(): Unit = inspection.doTest()

  @Test
  fun testNewStyleCallExpressionArgument(): Unit = inspection.doTest()

  // PY-27601
  @Test
  fun testNewStylePositionalSubstitutionAfterKeywordSubstitution(): Unit = inspection.doTest()

  @Test
  fun testNewStyleAutomaticAfterManualNumbering(): Unit = inspection.doTest()

  @Test
  fun testNewStyleManualAfterAutomaticNumbering(): Unit = inspection.doTest()

  @Test
  fun testPercentStringWithFormatStringReplacementSymbols(): Unit = inspection.doTest()

  @Test
  fun testPercentStringPositionalWithEmptyDictArg(): Unit = inspection.doTest()

  @Test
  fun testPercentStringWithDictElement(): Unit = inspection.doTest()

  @Test
  fun testPercentStringWithDictCall(): Unit = inspection.doTest()

  @Test
  fun testPercentStringWithDictArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringPositionalListArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringPositionalDictArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringKeywordSetArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringKeywordListArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringCallUnionArgument(): Unit = inspection.doTest()

  @Test
  fun testPercentStringCallArgument(): Unit = inspection.doTest()

  @Test
  fun testMultilineString(): Unit = inspection.doTest()

  // PY-8325
  @Test
  fun testTooFewMappingKeys(): Unit = inspection.doTest()

  @Test
  fun testEscapedString(): Unit = inspection.doTest()

  //PY-21166
  @Test
  fun testUnsupportedFormatSpecifierNewStyleFormatting(): Unit = inspection.doTest()

  // PY-21156
  @Test
  fun testPackedStringTooFewArguments(): Unit = inspection.doTest()

  // PY-21156
  @Test
  fun testPackedDictCallUnusedMappingKey(): Unit = inspection.doTest()

  @Test
  fun testUnionCallType(): Unit = inspection.doTest()

  // PY-26028
  @Test
  fun testSOEOnReassignedFormatArgument(): Unit = inspection.doTest()

  // PY-33218
  @Test
  fun testNoTypeMismatchOnElementsOfTupleDeclaration(): Unit = inspection.doTest()
}
