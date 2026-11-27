// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInspection.ex

import com.intellij.codeInspection.ex.InspectionMetaInformationService
import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import com.intellij.testFramework.TemporaryDirectoryExtension
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.loadAndUseProjectInLoadComponentStateMode
import com.intellij.testFramework.runInInitMode
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Paths

@TestApplication
class InspectionMetaInformationServiceTest {
  @JvmField
  @RegisterExtension
  val tempDirManager = TemporaryDirectoryExtension()

  @AfterEach
  fun invalidateMetaInformationService() {
    service<InspectionMetaInformationService>().invalidateState()
  }

  private fun doTest(task: suspend (Project) -> Unit) {
    runInInitMode {
      runBlocking {
        loadAndUseProjectInLoadComponentStateMode(tempDirManager, { Paths.get(it.path) }, task)
      }
    }
  }

  @Test
  fun testCWEids() {
    doTest {
      val state = service<InspectionMetaInformationService>().getState()
      assertEquals(listOf(570, 571), state.inspections["ConstantValue"]?.cweIds)
      assertEquals(listOf(476, 754), state.inspections["NullableProblems"]?.cweIds)
    }
  }
}