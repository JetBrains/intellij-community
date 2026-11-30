// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.env

import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.sdk.PythonSdkAdditionalData
import com.jetbrains.python.sdk.PythonSdkType
import com.jetbrains.python.sdk.pySdkAdditionalData
import org.jdom.Element
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test

@Disabled("AT-3959")
@TestApplication
class PySdkAdditionalDataSaveRestoreTest {
  @Test
  fun test(): Unit = invokeAndWaitIfNeeded {
    val sdk = ProjectJdkTable.getInstance().createSdk("mySdk", PythonSdkType.getInstance())
    val data = sdk.pySdkAdditionalData
    val uuid = data.uuid
    val elem = Element("root")
    data.save(elem)

    val newData = PythonSdkAdditionalData.loadFromElement(elem)
    assertEquals(uuid, newData.uuid, "uuid didn't survive reloading")
  }
}