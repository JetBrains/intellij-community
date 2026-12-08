// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.editorconfig.language.codeinsight

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInspection.LocalInspectionTool
import com.intellij.editorconfig.common.EditorConfigBundle
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import org.editorconfig.language.codeinsight.inspections.EditorConfigCharClassLetterRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigCharClassPatternRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigDeprecatedDescriptorInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigEmptyHeaderInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigEmptySectionInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigHeaderUniquenessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigListAcceptabilityInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigMissingRequiredDeclarationInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPatternEnumerationRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigPatternRedundancyInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigRootDeclarationCorrectnessInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigShadowingOptionInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigSpaceInHeaderInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigUnexpectedCommaInspection
import org.editorconfig.language.codeinsight.inspections.EditorConfigValueUniquenessInspection
import org.jetbrains.annotations.PropertyKey
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInfo
import kotlin.reflect.KClass

@TestApplication
class EditorConfigQuickfixesTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)
  private lateinit var testName: String

  @BeforeEach
  fun setUp(testInfo: TestInfo) {
    testName = PlatformTestUtil.getTestName(testInfo.testMethod.get().name, true)
    myFixture.testDataPath = "${PathManagerEx.getCommunityHomePath()}/plugins/editorconfig/testData/org/editorconfig/language/codeinsight/quickfixes/"
  }

  @Test
  fun testCleanupValueList(): Unit =
    doTest(EditorConfigUnexpectedCommaInspection::class,
           "quickfix.values.list.cleanup.description")

  @Test
  fun testConvertToPlainPattern(): Unit =
    doTest(EditorConfigCharClassPatternRedundancyInspection::class,
           "quickfix.charclass.convert.to.plain.pattern.description")

  @Test
  fun testInsertStar(): Unit =
    doTest(EditorConfigEmptyHeaderInspection::class,
           "quickfix.header.insert.star.description")

  @Test
  fun testMergeSections(): Unit =
    doTest(EditorConfigHeaderUniquenessInspection::class,
           "quickfix.section.merge-duplicate.description")

  @Test
  fun testRemoveBraces(): Unit =
    doTest(EditorConfigPatternEnumerationRedundancyInspection::class,
           "quickfix.pattern-enumeration.redundant.remove-braces.description")

  @Test
  fun testRemoveDeprecatedDescriptor(): Unit =
    doTest(EditorConfigDeprecatedDescriptorInspection::class,
           "quickfix.deprecated.element.remove")

  @Test
  fun testRemoveHeaderElement(): Unit =
    doTest(EditorConfigPatternRedundancyInspection::class,
           "quickfix.header-element.remove.description")

  @Test
  fun testRemoveListValue(): Unit =
    doTest(EditorConfigValueUniquenessInspection::class,
           "quickfix.value.remove.description")

  @Test
  fun testRemoveOption(): Unit =
    doTest(EditorConfigShadowingOptionInspection::class,
           "quickfix.option.remove.description")

  @Test
  fun testRemoveRootDeclaration(): Unit =
    doTest(EditorConfigRootDeclarationCorrectnessInspection::class,
           "quickfix.root-declaration.remove.description")

  @Test
  fun testRemoveSection(): Unit =
    doTest(EditorConfigEmptySectionInspection::class,
           "quickfix.section.remove.description")

  @Test
  fun testRemoveSpaces(): Unit =
    doTest(EditorConfigSpaceInHeaderInspection::class,
           "quickfix.header.remove.spaces.description")

  @Test
  fun testRemoveUnexpectedValues(): Unit =
    doTest(EditorConfigListAcceptabilityInspection::class,
           "quickfix.value.list.remove.others")

  @Test
  fun testAddRequiredDeclaration(): Unit =
    doTest(EditorConfigMissingRequiredDeclarationInspection::class,
           "quickfix.declaration.add-required.description")

  @Test
  fun testReplaceWithValidRootDeclaration(): Unit =
    doTest(EditorConfigRootDeclarationCorrectnessInspection::class,
           "quickfix.root-declaration.replace-with-valid.description")

  @Test
  fun testSanitizeCharClass(): Unit =
    doTest(EditorConfigCharClassLetterRedundancyInspection::class,
           "quickfix.charclass.sanitize.description")

  private fun doTest(
    inspection: KClass<out LocalInspectionTool>,
    @PropertyKey(resourceBundle = EditorConfigBundle.BUNDLE) intentionKey: String
  ) {
    myFixture.enableInspections(inspection.java)
    myFixture.configureByFile("$testName/.editorconfig")
    val quickFix = findIntention(intentionKey)
    myFixture.launchAction(quickFix)
    myFixture.checkResultByFile("$testName/result.txt", true)
  }

  private fun findIntention(@PropertyKey(resourceBundle = EditorConfigBundle.BUNDLE) intentionKey: String): IntentionAction {
    val availableIntentions = myFixture.availableIntentions
    val intentionName = EditorConfigBundle[intentionKey]
    val result = availableIntentions.firstOrNull { it.text == intentionName }
    return result ?: throw AssertionError("Intention '$intentionName' not found among ${availableIntentions.map(IntentionAction::getText)}")
  }
}
