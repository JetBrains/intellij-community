// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight

import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.editorconfig.common.EditorConfigBundle
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.util.ThrowableRunnable
import org.editorconfig.language.codeinsight.inspections.EditorConfigCharClassLetterRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigCharClassPatternRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigDeprecatedDescriptorInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigEmptyHeaderInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigEmptySectionInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigHeaderUniquenessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigKeyCorrectnessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigListAcceptabilityInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigMissingRequiredDeclarationInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigNoMatchingFilesInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigNumerousWildcardsInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigOptionRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPairAcceptabilityInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPartialOverrideInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPatternEnumerationRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPatternRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigReferenceCorrectnessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigRootDeclarationCorrectnessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigRootDeclarationUniquenessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigShadowedOptionInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigShadowingOptionInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigSpaceInHeaderInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigUnexpectedCommaInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigUnusedDeclarationInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigValueCorrectnessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigValueUniquenessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigVerifyByCoreInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigWildcardRedundancyInspection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.reflect.KClass

@TestApplication
class EditorConfigInspectionsTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/inspections"
  }

  // Inspections

  @Test
  fun testCharClassLetterRedundancy(): Unit = doTest(EditorConfigCharClassLetterRedundancyInspection::class)
  @Test
  fun testCharClassRedundancy(): Unit = doTest(EditorConfigCharClassPatternRedundancyInspection::class)
  @Test
  fun testDeprecatedDescriptor(): Unit = doTest(EditorConfigDeprecatedDescriptorInspection::class)
  @Test
  fun testEmptyHeader(): Unit = doTest(EditorConfigEmptyHeaderInspection::class)
  @Test
  fun testEmptySection(): Unit = doTest(EditorConfigEmptySectionInspection::class)
  @Test
  fun testPatternEnumerationRedundancy(): Unit = doTest(EditorConfigPatternEnumerationRedundancyInspection::class)
  @Test
  fun testHeaderUniqueness(): Unit = doTest(EditorConfigHeaderUniquenessInspection::class)
  @Test
  fun testKeyCorrectness(): Unit = doTest(EditorConfigKeyCorrectnessInspection::class)
  @Test
  fun testListAcceptability(): Unit = doTest(EditorConfigListAcceptabilityInspection::class)
  @Test
  fun testMissingRequiredDeclaration(): Unit = doTest(EditorConfigMissingRequiredDeclarationInspection::class)
  @Test
  fun testNoMatchingFiles_negative() {
    myFixture.configureByFiles(
      "${testName}/this/subpackage/is/deep/abcd.cs",
      "${testName}/this/subpackage/is/deep/enough/to/make/anyone/tired/of/opening/it/Main.java")
    doTest(EditorConfigNoMatchingFilesInspection::class)
  }

  @Test
  fun testNoMatchingFiles_positive(): Unit = doTest(EditorConfigNoMatchingFilesInspection::class)
  @Test
  fun testNumerousWildcards(): Unit = doTest(EditorConfigNumerousWildcardsInspection::class, checkWeakWarnings = true)
  @Test
  fun testOptionRedundancy(): Unit = doTest(EditorConfigOptionRedundancyInspection::class)
  @Test
  fun testPairAcceptability(): Unit = doTest(EditorConfigPairAcceptabilityInspection::class)
  @Test
  fun testPartialOverride(): Unit = doTest(EditorConfigPartialOverrideInspection::class, checkWeakWarnings = false)
  // IJPL-162949
  @Test
  fun testPartialOverrideDoesNotLookPastChildrenWithRootDeclarations() {
    myFixture.configureByFiles(
      "${testName}/withRoot/.editorconfig",
      "${testName}/withoutRoot/.editorconfig",
    )
    doTest(EditorConfigPartialOverrideInspection::class, checkWeakWarnings = true)
  }

  @Test
  fun testPatternRedundancy_complex(): Unit = doTest(EditorConfigPatternRedundancyInspection::class)
  @Test
  fun testPatternRedundancy_simple(): Unit = doTest(EditorConfigPatternRedundancyInspection::class)
  @Test
  fun testReferenceCorrectness_complex(): Unit = doTest(EditorConfigReferenceCorrectnessInspection::class)
  @Test
  fun testReferenceCorrectness_simple(): Unit = doTest(EditorConfigReferenceCorrectnessInspection::class)
  @Test
  fun testRootDeclarationCorrectness(): Unit = doTest(EditorConfigRootDeclarationCorrectnessInspection::class)
  @Test
  fun testRootDeclarationUniqueness() {
    myFixture.enableInspections(EditorConfigRootDeclarationUniquenessInspection::class.java)
    myFixture.configureByFile("${testName}/.editorconfig")
    val infos = myFixture.doHighlighting(HighlightSeverity.ERROR)
    assertEquals(1, infos.size, infos.toString())
    val info = infos.single()
    assertEquals(EditorConfigBundle.get("inspection.root-declaration.uniqueness.message"), info.description)
  }

  @Test
  fun testShadowedOption(): Unit = doTest(EditorConfigShadowedOptionInspection::class)
  @Test
  fun testShadowingOption(): Unit = doTest(EditorConfigShadowingOptionInspection::class)
  @Test
  fun testSpaceInHeader(): Unit = doTest(EditorConfigSpaceInHeaderInspection::class, checkWeakWarnings = true)

  /**
   * See [EDITORCONFIG-T-3](https://jetbrains.team/p/editorconfig/issues/3)
   */
  @Test
  fun testSpaceInHeader2(): Unit = doTest(EditorConfigSpaceInHeaderInspection::class, checkWeakWarnings = true)
  @Test
  fun testSpaceInKey(): Unit = doTest(EditorConfigVerifyByCoreInspection::class)
  @Test
  fun testUnclosedGlob(): Unit = doTest(EditorConfigVerifyByCoreInspection::class)
  @Test
  fun testUnexpectedChar(): Unit = doTest(EditorConfigVerifyByCoreInspection::class)
  @Test
  fun testUnexpectedComma(): Unit = doTest(EditorConfigUnexpectedCommaInspection::class)
  @Test
  fun testUnusedDeclaration(): Unit = doTest(EditorConfigUnusedDeclarationInspection::class)
  @Test
  fun testValueCorrectness(): Unit = doTest(EditorConfigValueCorrectnessInspection::class)
  @Test
  fun testValueUniqueness(): Unit = doTest(EditorConfigValueUniquenessInspection::class)
  @Test
  fun testWildcardRedundancy(): Unit = doTest(EditorConfigWildcardRedundancyInspection::class)

  // Features

  @Test
  fun testUnset(): Unit = doTest(EditorConfigValueCorrectnessInspection::class)
  @Test
  fun testMaxLineLength(): Unit = doTest(EditorConfigKeyCorrectnessInspection::class, EditorConfigValueCorrectnessInspection::class)
  @Test
  fun testIgnoreCaseKey(): Unit = doTest(EditorConfigKeyCorrectnessInspection::class)
  @Test
  fun testIgnoreCaseValue(): Unit = doTest(EditorConfigValueCorrectnessInspection::class)
  @Test
  fun testIgnoreCaseReference(): Unit = doTest(EditorConfigReferenceCorrectnessInspection::class)

  // Bugfixes

  @Test
  fun testIncompleteHeader(): Unit = doTest(EditorConfigNoMatchingFilesInspection::class)
  @Test
  fun testReSharperKeys(): Unit = doTest(EditorConfigKeyCorrectnessInspection::class)
  @Test
  fun testMsFormattingKeys(): Unit = doTest(EditorConfigKeyCorrectnessInspection::class)
  @Test
  fun testMsFormattingValues(): Unit = doTest(EditorConfigValueCorrectnessInspection::class)
  @Test
  fun testSampleFromMicrosoftWebPage(): Unit = doTest(
    EditorConfigKeyCorrectnessInspection::class,
    EditorConfigMissingRequiredDeclarationInspection::class,
    EditorConfigListAcceptabilityInspection::class,
    EditorConfigMissingRequiredDeclarationInspection::class,
    EditorConfigOptionRedundancyInspection::class,
    EditorConfigPairAcceptabilityInspection::class,
    EditorConfigReferenceCorrectnessInspection::class,
    EditorConfigRootDeclarationCorrectnessInspection::class,
    EditorConfigShadowedOptionInspection::class,
    EditorConfigShadowingOptionInspection::class,
    EditorConfigUnexpectedCommaInspection::class,
    EditorConfigUnusedDeclarationInspection::class,
    EditorConfigValueCorrectnessInspection::class,
    EditorConfigValueUniquenessInspection::class
  )

  @Test
  fun testFantomasOptions(): Unit = doTest(
    EditorConfigKeyCorrectnessInspection::class,
    EditorConfigValueCorrectnessInspection::class
  )

  @Test
  @PerformanceUnitTest
  fun testHeaderProcessingPerformance() {
    doTestPerf(EditorConfigNoMatchingFilesInspection::class)
  }

  @Test
  @PerformanceUnitTest
  fun testHeaderProcessingPerformance2() {
    doTestPerf(EditorConfigPatternRedundancyInspection::class)
  }

  @Test
  @PerformanceUnitTest
  fun testHeaderProcessingPerformance3() {
    doTestPerf(EditorConfigHeaderUniquenessInspection::class)
  }

  private fun doTestPerf(inspection: KClass<out LocalInspectionTool>) {
    myFixture.enableInspections(inspection.java)
    myFixture.configureByFile("${testName}/.editorconfig")
    Benchmark.newBenchmark("${inspection.simpleName} performance", ThrowableRunnable<Throwable> {
      myFixture.doHighlighting()
    }).attempts(1).runAsStressTest().start()
  }

  // Utils

  private fun doTest(
    vararg inspections: KClass<out LocalInspectionTool>,
    checkWarnings: Boolean = true,
    checkWeakWarnings: Boolean = false,
    checkInfos: Boolean = false,
  ) {
    myFixture.enableInspections(inspections.map(KClass<out LocalInspectionTool>::java))
    myFixture.testHighlighting(checkWarnings, checkInfos, checkWeakWarnings, "${testName}/.editorconfig")
  }
}
