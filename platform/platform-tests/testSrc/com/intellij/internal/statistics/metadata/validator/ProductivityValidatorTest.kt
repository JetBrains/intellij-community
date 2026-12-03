// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.internal.statistics.metadata.validator

import com.intellij.featureStatistics.FeatureDescriptor
import com.intellij.featureStatistics.FeatureUsageTrackerImpl
import com.intellij.featureStatistics.GroupDescriptor
import com.intellij.featureStatistics.ProductivityFeaturesProvider
import com.intellij.featureStatistics.ProductivityFeaturesTest
import com.intellij.internal.statistic.eventLog.FeatureUsageData
import com.intellij.openapi.Disposable
import com.intellij.testFramework.junit5.TestDisposable
import com.jetbrains.fus.reporting.api.ValidationResultType
import com.intellij.internal.statistic.eventLog.validator.rules.EventContext
import com.intellij.internal.statistic.eventLog.validator.rules.impl.CustomValidationRule
import com.intellij.openapi.application.ApplicationManager
import com.intellij.testFramework.registerExtension
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class ProductivityValidatorTest : ProductivityFeaturesTest() {
  @TestDisposable
  lateinit var disposable: Disposable

  private fun doValidateEventData(validator: CustomValidationRule, name: String, eventData: FeatureUsageData) {
    val context = EventContext.create("event_id", eventData.build())
    val data = context.eventData[name] as String
    assertEquals(ValidationResultType.ACCEPTED, validator.validate(data, context))
  }

  @BeforeEach
  fun registerTestProductivityFeatureProvider() {
    ApplicationManager.getApplication().registerExtension(
      ProductivityFeaturesProvider.EP_NAME, TestProductivityFeatureProvider(),
      disposable
    )
  }

  @Test
  fun `test validate productivity feature by id`() {
    val validator = FeatureUsageTrackerImpl.ProductivityUtilValidator()
    val data = FeatureUsageData().addData("id", "testFeatureId").addData("group", "testFeatureGroup")
    doValidateEventData(validator, "id", data)
  }

  @Test
  fun `test validate productivity feature by group`() {
    val validator = FeatureUsageTrackerImpl.ProductivityUtilValidator()
    val data = FeatureUsageData().addData("id", "testFeatureId").addData("group", "testFeatureGroup")
    doValidateEventData(validator, "group", data)
  }

  @Test
  fun `test validate productivity feature by id without group`() {
    val validator = FeatureUsageTrackerImpl.ProductivityUtilValidator()
    val data = FeatureUsageData().addData("id", "secondTestFeatureId").addData("group", "unknown")
    doValidateEventData(validator, "id", data)
  }

  @Test
  fun `test validate productivity feature by unknown group`() {
    val validator = FeatureUsageTrackerImpl.ProductivityUtilValidator()
    val data = FeatureUsageData().addData("id", "secondTestFeatureId").addData("group", "unknown")
    doValidateEventData(validator, "group", data)
  }
}

class TestProductivityFeatureProvider : ProductivityFeaturesProvider() {
  override fun getFeatureDescriptors(): Array<FeatureDescriptor> {
    val withGroup = FeatureDescriptor("testFeatureId", "testFeatureGroup", "TestTip", "test", 0, 0, null, 0, this)
    val noGroup = FeatureDescriptor("secondTestFeatureId", null, "TestTip", "test", 0, 0, null, 0, this)
    return arrayOf(withGroup, noGroup)
  }

  override fun getGroupDescriptors(): Array<GroupDescriptor> {
    return arrayOf(GroupDescriptor("testFeatureGroup", "test"))
  }
}