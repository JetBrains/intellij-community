// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.execution

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskId
import com.intellij.openapi.externalSystem.service.project.ExternalSystemOperationDescriptor
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.util.Ref
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.plugins.gradle.importing.syncAction.whenModelFetchCompleted
import org.jetbrains.plugins.gradle.util.GradleConstants.SYSTEM_ID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass

@TestApplication
@ParameterizedClass(name = "{index}: with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource
class GradleOperationDescriptorPropagationTest(gradleVersion: String) {

  private val importing by gradleImportingFixture(gradleVersion)

  @Test
  fun testProjectImport() {
    val externalSystemTaskId = Ref<ExternalSystemTaskId>()
    whenModelFetchCompleted(importing.testRootDisposable) { resolverContext ->
      externalSystemTaskId.set(resolverContext.externalSystemTaskId)
    }

    importing.createSettingsFile("")
    importing.importProject()

    val projectNode = ExternalSystemApiUtil.findProjectNode(importing.project, SYSTEM_ID, importing.projectPath)!!
    val operationDescriptorNode = ExternalSystemApiUtil.find(projectNode, ExternalSystemOperationDescriptor.OPERATION_DESCRIPTOR_KEY)!!
    val operationId = operationDescriptorNode.data.activityId
    val expectedOperationId = externalSystemTaskId.get().id
    assertEquals(expectedOperationId, operationId)
  }
}
