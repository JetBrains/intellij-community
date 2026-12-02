// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.sdk

import com.intellij.idea.TestFor
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.sdk.PythonSdkType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test

@TestFor(issues = ["PY-93968"], classes = [PythonSdkType::class])
@Subsystems.Interpreters
@Layers.Functional
@TestApplication
internal class PythonSdkTypeDetectionTest {
  @Test
  fun `detected SDK entries hold no Python home`(): Unit = runBlocking {
    val sdkType = PythonSdkType.getInstance()
    withContext(Dispatchers.IO) {
      assumeTrue(sdkType.suggestHomePaths(null).isNotEmpty(), "The test needs a system Python")
      assertEquals(emptyList<String>(), sdkType.collectSdkEntries(null).map { it.homePath() })
    }
  }
}
