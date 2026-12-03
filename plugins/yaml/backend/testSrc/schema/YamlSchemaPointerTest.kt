// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.schema

import com.intellij.codeInsight.TargetElementUtil
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.psi.impl.source.resolve.reference.PsiReferenceUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.jsonSchema.JsonSchemaMappingsProjectConfiguration
import com.jetbrains.jsonSchema.UserDefinedJsonSchemaConfiguration
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.JsonSchemaVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.yaml.JsonSchemaIdReference
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class YamlSchemaPointerTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking {
    val schema = myFixture.configureByText("schema.json", """
          {
            "${'$'}id": "https://example.com/schemas/address",
            "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
            "type": "object",
            "properties": {
              "city": { "type": "string" }
            },
            "required": ["city"]
          }
        """.trimIndent()).virtualFile

    JsonSchemaMappingsProjectConfiguration.getInstance(myFixture.project).setState(mapOf(
      UserDefinedJsonSchemaConfiguration("my-schema", JsonSchemaVersion.SCHEMA_7, schema.url, false, emptyList()).let { it.name to it }
    ))
    JsonSchemaService.Impl.get(myFixture.project).reset()
    withContext(Dispatchers.EDT) {
      PsiManager.getInstance(myFixture.project).dropPsiCaches()
    }
  }

  @Test
  fun `test schema configured by ref`() {
    myFixture.configureByText("document.yaml", """
          {
            "${'$'}schema": https://example.com/schemas/address,
            <caret>
          }
        """.trimIndent()).virtualFile

    myFixture.testCompletionVariants("document.yaml", "city")
  }

  @Test
  fun `test schema configured by language server comment`() {
    myFixture.configureByText("document.yaml", """
          # yaml-language-server: ${'$'}schema=https://example.com/schemas/address
          <caret>
        """.trimIndent())

    myFixture.testCompletionVariants("document.yaml", "city")
  }

  @Test
  fun `test schema ref available`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("document.yaml", """
          # yaml-language-server: ${'$'}schema=https://<caret>example.com/schemas/address
          
        """.trimIndent())
    val refs = readAction { TargetElementUtil.findReference(myFixture.editor)?.let(PsiReferenceUtil::unwrapMultiReference).orEmpty() }
    assertTrue(refs.filterIsInstance<JsonSchemaIdReference>().isNotEmpty())
  }

  @Test
  fun `test schema ls completion`() {
    myFixture.configureByText("document.yaml", """
          # yaml-language-server: ${'$'}schema=<caret>
          
        """.trimIndent())
    assertThat(myFixture.getCompletionVariants("document.yaml").orEmpty()).contains("http://json-schema.org/draft-06/schema")
  }

  @Test
  fun `test schema ls completion in complex comment`() {
    myFixture.configureByText("document.yaml", """
          # Copyright 2019 The Kubernetes Authors.
          # SPDX-License-Identifier: Apache-2.0
          # yaml-language-server: ${'$'}schema=<caret>
          
          run:
            deadline: 5m
            go: '1.20'
          
          
          linters:
            enable-all: true
            disable:
              - cyclop
              - exhaustivestruct
              - forbidigo
          
        """.trimIndent())
    assertThat(myFixture.getCompletionVariants("document.yaml").orEmpty()).contains("http://json-schema.org/draft-06/schema")
  }

  @Test
  fun `test schema ref completion`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("document.yaml", """
          # <caret>
          
        """.trimIndent())
    assertThat(myFixture.getCompletionVariants("document.yaml").orEmpty()).contains("\$schema: ")
    withContext(Dispatchers.EDT) {
      myFixture.type("\$schema: ")
      PsiDocumentManager.getInstance(myFixture.project).commitAllDocuments()
      FileDocumentManager.getInstance().saveDocument(myFixture.editor.document)
    }
    assertThat(myFixture.getCompletionVariants("document.yaml").orEmpty()).contains("http://json-schema.org/draft-04/schema")
  }

  @Test
  fun `test schema detected`(): Unit = timeoutRunBlocking {
    myFixture.configureByText("document.yaml", """
          # ${"\$"}schema: https://myexternal-schema-service.com/schemas/def
          
          <caret>
          
        """.trimIndent())

    val schemaFilesForFile = readAction { JsonSchemaService.Impl.get(myFixture.project).getSchemaFilesForFile(myFixture.file.virtualFile) }
    assertThat(schemaFilesForFile).isEmpty()
  }
}