// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.externalSystem.service.execution

import com.intellij.execution.ExecutionBundle
import com.intellij.openapi.externalSystem.model.execution.ExternalSystemTaskExecutionSettings
import com.intellij.openapi.project.Project
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class AbstractExternalSystemTaskConfigurationTypeTest {

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myProject: Project get() = projectFixture.get()

  @Test
  fun `test correct name generated for empty task exec settings`() {
    val testSettings = ExternalSystemTaskExecutionSettings().apply {
      externalSystemIdString = "Test"
    }
    assertEquals(ExecutionBundle.message("run.configuration.unnamed.name.prefix"),
                 AbstractExternalSystemTaskConfigurationType.generateName(myProject,
                                                                          testSettings)
    )
  }
}
