// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gitlab.yaml

import com.intellij.openapi.util.registry.Registry
import com.intellij.testFramework.fixtures.BasePlatformTestCase
import com.intellij.testFramework.runInEdtAndWait
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture
import org.jetbrains.yaml.schema.YamlJsonSchemaHighlightingInspection

internal class GitlabYamlJsonSchemaValidationTest : BasePlatformTestCase() {
  override fun runInDispatchThread(): Boolean = false

  override fun setUp() = runInEdtAndWait {
    super.setUp()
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

  fun `test custom gitlab ci yaml tags does not produce warnings`() {
    val text = """
      script:
        - !reference [.setup, script]
    """.trimIndent()
    runInEdtAndWait { myFixture.configureByText(".gitlab-ci.yml", text) }
    myFixture.checkHighlighting(true, false, true)
  }

  fun `test unknown tag produces warning`() {
    val text = """
      script:
        - <warning descr="Schema validation: Incompatible types.
       Required one of: array, string.">!unknownTag [.setup, script]</warning>
    """.trimIndent()
    runInEdtAndWait {
      Registry.get("json.schema.use.networknt.validation").setValue(false, testRootDisposable)
      myFixture.configureByText(".gitlab-ci.yml", text)
    }
    myFixture.checkHighlighting(true, false, true)
  }
}
