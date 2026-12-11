// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.ui

import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.USE_PROJECT_JDK
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil.getJavaSdkType
import com.intellij.openapi.project.Project
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.File
import java.util.Properties

@Suppress("PropertyName")
@TestApplication
class ExternalSystemJdkComboBoxTest {

  private val projectFixture = projectFixture(openAfterCreation = true)
  private val myProject: Project get() = projectFixture.get()

  private val tempDir by tempPathFixture()
  private val projectPath: String get() = tempDir.toString()

  private val JDK6 by lazy { createFakeJdk("6", "1.6") }
  private val JDK7 by lazy { createFakeJdk("7", "1.7") }
  private val JDK8 by lazy { createFakeJdk("8", "1.8") }
  private val JDK9 by lazy { createFakeJdk("9", "9") }
  private val JDK10 by lazy { createFakeJdk("10", "10") }
  private val JDK11 by lazy { createFakeJdk("11", "11") }

  private val comboBox by lazy {
    invokeAndWaitIfNeeded {
      runWriteAction {
        val jdkTable = ProjectJdkTable.getInstance(myProject)
        jdkTable.addJdk(JDK6, myProject)
        jdkTable.addJdk(JDK7, myProject)
        jdkTable.addJdk(JDK8, myProject)
        jdkTable.addJdk(JDK9, myProject)
        jdkTable.addJdk(JDK10, myProject)
        jdkTable.addJdk(JDK11, myProject)
      }
    }
    ExternalSystemJdkComboBox()
  }

  @Test
  fun `test simple usage`() {
    comboBox.refreshData(USE_PROJECT_JDK, JDK10)
    assertSelectedJdk(JDK6.name, JDK6)
    assertSelectedJdk(JDK7.name, JDK7)
    assertSelectedJdk(JDK8.name, JDK8)
    assertSelectedJdk(JDK9.name, JDK9)
    assertSelectedJdk(JDK10.name, JDK10)
    assertSelectedJdk(JDK11.name, JDK11)
    assertSelectedJdk(USE_PROJECT_JDK, JDK10)
  }

  @Test
  fun `test undefined project jdk`() {
    comboBox.refreshData(USE_PROJECT_JDK, null)
    assertEquals(null, comboBox.selectedJdk)
  }

  private fun assertSelectedJdk(selectionName: String, jdk: Sdk) {
    comboBox.select(selectionName)
    val selectedJdk = comboBox.selectedJdk!!
    assertEquals(jdk.name, selectedJdk.name)
    assertEquals(jdk.versionString, selectedJdk.versionString)
    assertEquals(jdk.homePath, selectedJdk.homePath)
  }

  /**
   * Creates fake jdk with specified version
   * @see com.intellij.openapi.projectRoots.JdkUtil.checkForJdk
   */
  private fun createFakeJdk(name: String, version: String): Sdk {
    val sdk = ProjectJdkTable.getInstance(myProject).createSdk(name, getJavaSdkType())
    val sdkModificator = sdk.sdkModificator
    sdkModificator.homePath = "$projectPath/jdk-$name"
    sdkModificator.commitChanges()
    createSubFile("jdk-$name/release")
    createSubFile("jdk-$name/jre/lib/rt.jar")
    createSubFile("jdk-$name/bin/javac")
    createSubFile("jdk-$name/bin/java")
    val properties = Properties()
    properties.setProperty("JAVA_FULL_VERSION", version)
    File("$projectPath/jdk-$name/release").outputStream().use {
      properties.store(it, null)
    }
    return sdk
  }

  private fun createSubFile(relativePath: String) {
    val file = File(projectPath, relativePath)
    FileUtil.ensureExists(file.parentFile)
    file.createNewFile()
    StandardFileSystems.local().refreshAndFindFileByPath(file.absolutePath)
  }
}
