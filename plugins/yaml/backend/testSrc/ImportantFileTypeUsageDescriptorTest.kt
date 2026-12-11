// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml

import com.intellij.openapi.application.writeAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class ImportantFileTypeUsageDescriptorTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @Test
  fun testK8s() {
    val podFile = myFixture.addFileToProject("deployment.yaml", """
      apiVersion: v1
      kind: Pod
    """.trimIndent())

    assertTrue(K8sFileTypeUsageDescriptor().describes(myFixture.project, podFile.virtualFile),
               "K8s file described by content")
  }

  @Test
  fun testOpenApi() {
    val podFile = myFixture.addFileToProject("api.yaml", """
      openapi: 3.0.1
      paths:
    """.trimIndent())

    assertTrue(OpenapiFileTypeUsageDescriptor().describes(myFixture.project, podFile.virtualFile),
               "OpenAPI file described by content")
  }

  @Test
  fun testDeletedOpenApiFile(): Unit = timeoutRunBlocking {
    val file = myFixture.addFileToProject("deleted/api.yaml", "openapi: 3.0.1").virtualFile
    writeAction {
      file.parent.delete(this@ImportantFileTypeUsageDescriptorTest)
    }

    assertFalse(file.isValid)
    assertFalse(OpenapiFileTypeUsageDescriptor().describes(myFixture.project, file))
  }

  @Test
  fun testSwagger() {
    val podFile = myFixture.addFileToProject("api.yaml", """
      swagger: 2.0
      paths:
    """.trimIndent())

    assertTrue(SwaggerFileTypeUsageDescriptor().describes(myFixture.project, podFile.virtualFile),
               "Swagger file described by content")
  }

  @Test
  fun testDockerCompose() {
    val podFile = myFixture.addFileToProject("compose.yaml", """
      version: 3.0.7
      services:
    """.trimIndent())

    assertTrue(DockerComposeFileTypeUsageDescriptor().describes(myFixture.project, podFile.virtualFile),
               "Docker Compose file described by content")
  }

  @Test
  fun testCloudFormation() {
    val podFile = myFixture.addFileToProject("cloud.yaml", """
      AWSTemplateFormatVersion: '2010-09-09'
      Resources:
    """.trimIndent())

    assertTrue(CloudFormationFileTypeUsageDescriptor().describes(myFixture.project, podFile.virtualFile),
               "CloudFormation file described by content")
  }
}