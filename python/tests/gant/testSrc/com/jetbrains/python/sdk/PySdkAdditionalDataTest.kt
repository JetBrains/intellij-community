// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.sdk

import com.intellij.openapi.project.guessProjectDir
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.python.venv.sdk.flavors.VirtualEnvSdkFlavor
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems

import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.sdk.flavors.PyFlavorAndData
import com.jetbrains.python.sdk.flavors.PyFlavorData

import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@Subsystems.Interpreters
@Layers.Functional
@TestApplication
class PySdkAdditionalDataTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  /**
   * Ensure data saved and loaded correctly
   */
  @Test
  fun saveLoadTest() {
    val sut = PythonSdkAdditionalData(
      PyFlavorAndData(PyFlavorData.Empty, VirtualEnvSdkFlavor.getInstance()),
      projectFixture.get().guessProjectDir()?.path?.toNioPathOrNull()!!
    )

    val element = Element("root")
    sut.save(element)
    val loadedSut = PythonSdkAdditionalData.loadFromElement(element)
    assertEquals(sut.uuid, loadedSut.uuid, "UUID hasn't been loaded")
  }

}