// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.yaml

import com.intellij.openapi.application.EDT
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.yaml.schema.YamlJsonSchemaHighlightingInspection
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
internal class GitlabYamlJsonSchemaValidationTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @BeforeEach
  fun setUp() {
    myFixture.enableInspections(YamlJsonSchemaHighlightingInspection::class.java)
    JsonSchemaHighlightingTestFixture.registerJsonSchema(myFixture, """
      {
        "${"$"}schema": "http://json-schema.org/draft-07/schema#",
        "properties": {
          "script": {
            "oneOf": [
              {
                "type": "string",
                "minLength": 1
              },
              {
                "type": "array",
                "items": {
                  "anyOf": [
                    {
                      "type": "string"
                    },
                    {
                      "type": "array",
                      "items": {
                        "type": "string"
                      }
                    }
                  ]
                },
                "minItems": 1
              }
            ]
          }
        }
      }
    """.trimIndent(), ".json") { true }
  }

  @Test
  fun `test custom gitlab ci yaml tags does not produce warnings`(): Unit = timeoutRunBlocking {
    val text = """
      script:
        - !reference [.setup, script]
    """.trimIndent()
    configureGitlabCi(text)
    myFixture.checkHighlighting(true, false, true)
  }

  @Test
  @RegistryKey(key = "json.schema.use.networknt.validation", value = "false")
  fun `test unknown tag produces warning`(): Unit = timeoutRunBlocking {
    val text = """
      script:
        - <warning descr="Schema validation: Incompatible types.
       Required one of: array, string.">!unknownTag [.setup, script]</warning>
    """.trimIndent()
    configureGitlabCi(text)
    myFixture.checkHighlighting(true, false, true)
  }

  private suspend fun configureGitlabCi(text: String) {
    val file = myFixture.addFileToProject(".gitlab-ci.yml", text)
    withContext(Dispatchers.EDT) {
      myFixture.configureFromExistingVirtualFile(file.virtualFile)
    }
  }
}
