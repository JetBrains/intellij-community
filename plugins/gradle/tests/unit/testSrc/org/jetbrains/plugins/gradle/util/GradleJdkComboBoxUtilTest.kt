// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.util

import com.intellij.openapi.application.EDT
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.JAVA_HOME
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_JAVA_HOME
import com.intellij.openapi.roots.ui.configuration.SdkListItem.SdkReferenceItem
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.roots.ui.configuration.TestSdkGenerator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.plugins.gradle.properties.GRADLE_JAVA_HOME_PROPERTY
import org.junit.jupiter.api.Test

@TestApplication
class GradleJdkComboBoxUtilTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val externalProjectPathFixture = gradleExternalProjectPathFixture()
  private val externalProjectPath by externalProjectPathFixture
  private val combo by gradleJdkComboBoxFixture(projectFixture, externalProjectPathFixture)

  @Test
  fun `test gradle JVM combobox empty setup`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val comboBox = combo.createJdkComboBox()
      comboBox.addUsefulGradleJvmReferences(externalProjectPath)
      combo.assertComboBoxContent(comboBox)
        .nothing()
    }
  }

  @Test
  fun `test gradle JVM combobox setup`() {
    val javaHomeJdk = TestSdkGenerator.createNextSdk()
    val gradleJavaHomeJdk = TestSdkGenerator.createNextSdk()

    combo.environment.withVariables(JAVA_HOME to javaHomeJdk.homePath) {
      GradleJdkResolutionFixture.withGradleProperties(externalProjectPath, gradleJavaHomeJdk) {
        GradleJdkResolutionFixture.withGradleLocalProperties(externalProjectPath, gradleJavaHomeJdk) {
          timeoutRunBlocking(context = Dispatchers.EDT) {
            val comboBox = combo.createJdkComboBox()
            comboBox.addUsefulGradleJvmReferences(externalProjectPath)
            combo.assertComboBoxContent(comboBox)
              .reference<SdkReferenceItem>(USE_GRADLE_JAVA_HOME) { combo.assertReferenceItem(it, GRADLE_JAVA_HOME_PROPERTY, true) }
              .reference<SdkReferenceItem>(USE_GRADLE_LOCAL_JAVA_HOME) { combo.assertReferenceItem(it, GRADLE_LOCAL_JAVA_HOME, true) }
              .reference<SdkReferenceItem>(USE_JAVA_HOME) { combo.assertReferenceItem(it, JAVA_HOME, true) }
              .nothing()
          }
        }
      }
    }
  }

  @Test
  fun `test gradle JVM combobox setup (untrusted project)`() {
    val javaHomeJdk = TestSdkGenerator.createNextSdk()
    val gradleJavaHomeJdk = TestSdkGenerator.createNextSdk()

    combo.environment.withVariables(JAVA_HOME to javaHomeJdk.homePath) {
      GradleJdkResolutionFixture.withGradleProperties(externalProjectPath, gradleJavaHomeJdk) {
        GradleJdkResolutionFixture.withGradleLocalProperties(externalProjectPath, gradleJavaHomeJdk) {
          withUntrustedProject(projectFixture.get()) {
            timeoutRunBlocking(context = Dispatchers.EDT) {
              val comboBox = combo.createJdkComboBox()
              comboBox.addUsefulGradleJvmReferences(externalProjectPath)
              combo.assertComboBoxContent(comboBox)
                .reference<SdkReferenceItem>(USE_JAVA_HOME) { combo.assertReferenceItem(it, JAVA_HOME, true) }
                .nothing()
            }
          }
        }
      }
    }
  }

  @Test
  fun `test gradle JVM reference selection`(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      val comboBox = combo.createJdkComboBox()

      combo.setSelectedJdkReference(comboBox, USE_GRADLE_JAVA_HOME)
      combo.assertComboBoxSelection<SdkReferenceItem>(comboBox, null, USE_GRADLE_JAVA_HOME)
      combo.setSelectedJdkReference(comboBox, USE_GRADLE_LOCAL_JAVA_HOME)
      combo.assertComboBoxSelection<SdkReferenceItem>(comboBox, null, USE_GRADLE_LOCAL_JAVA_HOME)
      combo.setSelectedJdkReference(comboBox, USE_JAVA_HOME)
      combo.assertComboBoxSelection<SdkReferenceItem>(comboBox, null, USE_JAVA_HOME)

      combo.assertComboBoxContent(comboBox)
        .reference<SdkReferenceItem>(USE_GRADLE_JAVA_HOME) { combo.assertReferenceItem(it, GRADLE_JAVA_HOME_PROPERTY, false) }
        .reference<SdkReferenceItem>(USE_GRADLE_LOCAL_JAVA_HOME) { combo.assertReferenceItem(it, GRADLE_LOCAL_JAVA_HOME, false) }
        .reference<SdkReferenceItem>(USE_JAVA_HOME, isSelected = true) { combo.assertReferenceItem(it, JAVA_HOME, false) }
        .nothing()
    }
  }
}