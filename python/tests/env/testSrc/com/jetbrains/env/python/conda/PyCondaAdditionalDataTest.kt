// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env.python.conda

import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.util.io.toNioPathOrNull
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.flavors.PyFlavorAndData
import com.jetbrains.python.sdk.flavors.conda.CondaEnvSdkFlavor
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnv
import com.jetbrains.python.sdk.flavors.conda.PyCondaEnvIdentity
import com.jetbrains.python.sdk.flavors.conda.PyCondaFlavorData
import org.jdom.Element
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`

@TestApplication
class PyCondaAdditionalDataTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  @Test
  fun testSerialize() {
    val flavorData = PyCondaFlavorData(
      env = PyCondaEnv(
        envIdentity = PyCondaEnvIdentity.NamedEnv("D"),
        fullCondaPathOnTarget = "foo",
      )
    )
    val data = PythonSdkAdditionalData(
      PyFlavorAndData(flavorData, CondaEnvSdkFlavor), projectFixture.get().basePath?.toNioPathOrNull()!!)
    val rootElement = Element("root")
    data.save(rootElement)

    val sdk = mock(Sdk::class.java)
    `when`(sdk.homePath).thenReturn("foo")


    val reloadedData = PythonSdkAdditionalData.loadFromElement(rootElement)
    Assertions.assertEquals(reloadedData.flavor, CondaEnvSdkFlavor)
    Assertions.assertEquals(reloadedData.flavorAndData.data, flavorData)
  }
}