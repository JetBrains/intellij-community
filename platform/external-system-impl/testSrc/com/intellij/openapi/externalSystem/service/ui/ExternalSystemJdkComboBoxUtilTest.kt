// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.externalSystem.service.ui

import com.intellij.openapi.application.EDT
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_PROJECT_JDK
import com.intellij.openapi.roots.ui.configuration.SdkListItem.InvalidSdkItem
import com.intellij.openapi.roots.ui.configuration.SdkListItem.NoneSdkItem
import com.intellij.openapi.roots.ui.configuration.SdkListItem.ProjectSdkItem
import com.intellij.openapi.roots.ui.configuration.SdkListItem.SdkItem
import com.intellij.openapi.roots.ui.configuration.SdkListItem.SdkReferenceItem
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Test

@TestApplication
class ExternalSystemJdkComboBoxUtilTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val combo by externalSystemJdkComboBoxFixture(projectFixture)

  @Test
  fun `test reference usage`(): Unit = timeoutRunBlocking {
    val sdk1 = combo.createAndRegisterSdk()
    val sdk2 = combo.createAndRegisterSdk(isProjectSdk = true)
    val sdk3 = combo.createAndRegisterSdk()
    val javaHomeJdk = TestSdkGenerator.createNextSdk()
    val invalidSdk = TestSdkGenerator.createNextSdk()

    combo.environment.variables(JAVA_HOME to javaHomeJdk.homePath)

    withContext(Dispatchers.EDT) {
      val comboBox = combo.createJdkComboBox()

      combo.assertComboBoxContent(comboBox)
        .reference<ProjectSdkItem>(USE_PROJECT_JDK)
        .reference<SdkItem>(sdk1)
        .reference<SdkItem>(sdk2)
        .reference<SdkItem>(sdk3)
        .nothing()

      combo.setSelectedJdkReference(comboBox, USE_PROJECT_JDK)
      combo.assertComboBoxSelection<ProjectSdkItem>(comboBox, sdk2, USE_PROJECT_JDK)
      combo.setSelectedJdkReference(comboBox, USE_JAVA_HOME)
      combo.assertComboBoxSelection<SdkReferenceItem>(comboBox, null, USE_JAVA_HOME)
      combo.setSelectedJdkReference(comboBox, sdk1.name)
      combo.assertComboBoxSelection<SdkItem>(comboBox, sdk1, sdk1.name)
      combo.setSelectedJdkReference(comboBox, sdk2.name)
      combo.assertComboBoxSelection<SdkItem>(comboBox, sdk2, sdk2.name)
      combo.setSelectedJdkReference(comboBox, sdk3.name)
      combo.assertComboBoxSelection<SdkItem>(comboBox, sdk3, sdk3.name)
      combo.setSelectedJdkReference(comboBox, invalidSdk.name)
      combo.assertComboBoxSelection<InvalidSdkItem>(comboBox, null, invalidSdk.name)
      combo.setSelectedJdkReference(comboBox, null)
      combo.assertComboBoxSelection<NoneSdkItem>(comboBox, null, null)

      combo.assertComboBoxContent(comboBox)
        .reference<NoneSdkItem>(null, isSelected = true)
        .reference<ProjectSdkItem>(USE_PROJECT_JDK)
        .reference<InvalidSdkItem>(invalidSdk.name)
        .reference<SdkReferenceItem>(USE_JAVA_HOME) { combo.assertReferenceItem(it, JAVA_HOME, true) }
        .reference<SdkItem>(sdk1)
        .reference<SdkItem>(sdk2)
        .reference<SdkItem>(sdk3)
        .nothing()
    }
  }
}
