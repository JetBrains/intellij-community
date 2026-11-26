// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class JsonSchemaDocumentationTrustTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val siblingProjectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()
  private val siblingProject get() = siblingProjectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun setUp() {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
  }

  @AfterEach
  fun tearDown() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, true)
  }

  @Test
  fun `html description is kept for a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)

    assertEquals(HTML, documentation(project))
  }

  @Test
  fun `html description is escaped for an untrusted project`() {
    TrustedProjects.setProjectTrusted(project, false)

    assertEquals(ESCAPED_HTML, documentation(project))
  }

  @Test
  fun `untrusted sibling project does not escape html of a trusted project`() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, false)

    assertEquals(HTML, documentation(project))
  }

  @Test
  fun `html description is escaped when any open project is untrusted and no project is given`() {
    TrustedProjects.setProjectTrusted(project, true)
    TrustedProjects.setProjectTrusted(siblingProject, false)

    assertEquals(ESCAPED_HTML, documentation(null))
  }

  private fun documentation(documentationProject: Project?): String? {
    val schemaFile = myFixture.configureByText("schema.json", SCHEMA).virtualFile
    return runReadActionBlocking {
      val schema = JsonSchemaReader.readFromFile(project, schemaFile)
      JsonSchemaDocumentationProvider.getBestDocumentation(false, schema, documentationProject)
    }
  }
}

private const val HTML = "<b>bold</b>"
private const val ESCAPED_HTML = "&lt;b&gt;bold&lt;/b&gt;"
private const val SCHEMA = """{"x-intellij-html-description": "$HTML"}"""
