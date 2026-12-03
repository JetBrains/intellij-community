// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.internal.statistics.metadata.storage

import com.intellij.internal.statistic.eventLog.validator.IntellijSensitiveDataValidator
import com.intellij.internal.statistic.eventLog.validator.rules.EventContext
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRule
import com.intellij.internal.statistic.eventLog.validator.storage.GroupValidationTestRule
import com.intellij.internal.statistic.eventLog.validator.storage.ValidationTestRulesPersistedStorage
import com.intellij.openapi.Disposable
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.api.FUSRule
import com.jetbrains.fus.reporting.api.IEventContext
import com.jetbrains.fus.reporting.api.ValidationResultType
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
internal class CustomRuleReferenceTest {
  private val storageFixture = validationRulesStorageFixture()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun testRuleFollowsTheRegistrationOfTheExtension() {
    val validator = IntellijSensitiveDataValidator.getInstance(TEST_RECORDER_ID)
    val rule = ReferenceTestRule()
    val ruleDisposable = Disposer.newDisposable(disposable)
    CustomValidationRule.EP_NAME.point.registerExtension(rule, ruleDisposable)
    ValidationTestRulesPersistedStorage.getTestStorage(TEST_RECORDER_ID, true)!!.addTestGroup(GroupValidationTestRule(
      TEST_GROUP_ID,
      true,
      """{ "event_id" : [ "{enum:started}" ], "event_data" : { "name" : [ "{util#${rule.ruleId}}" ] } }"""
    ))
    val fieldRule = eventDataRules(validator).single()
    assertThat(fieldRule).isNotSameAs(rule)
    assertThat(validate(fieldRule)).isEqualTo(ValidationResultType.ACCEPTED)

    Disposer.dispose(ruleDisposable)
    assertThat(validate(fieldRule)).isEqualTo(ValidationResultType.INCORRECT_RULE)

    CustomValidationRule.EP_NAME.point.registerExtension(ReferenceTestRule(), disposable)
    assertThat(validate(fieldRule)).isEqualTo(ValidationResultType.ACCEPTED)
    assertThat(IntellijSensitiveDataValidator.getInstance(TEST_RECORDER_ID)).isSameAs(validator)
  }

  private fun validate(rule: FUSRule): ValidationResultType = rule.validate("value", EventContext.create("started", emptyMap()))

  private fun eventDataRules(validator: IntellijSensitiveDataValidator): List<FUSRule> {
    val groupRules = validator.validationRulesStorage.getGroupValidators(TEST_GROUP_ID).eventGroupRules ?: return emptyList()
    return groupRules.getEventDataRules().values.flatMap { it.asList() }
  }
}

private class ReferenceTestRule : CustomValidationRule() {
  override fun getRuleId(): String = "reference_test_rule"

  override fun doValidate(data: String, context: IEventContext): ValidationResultType = ValidationResultType.ACCEPTED
}
