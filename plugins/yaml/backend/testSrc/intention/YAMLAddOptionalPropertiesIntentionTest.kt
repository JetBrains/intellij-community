// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.intention

import com.intellij.json.JsonBundle
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.sharedCodeInsightProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.jsonSchema.JsonSchemaHighlightingTestFixture
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.fixes.AddOptionalPropertiesIntention
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class YAMLAddOptionalPropertiesIntentionTest {
  companion object {
    private val projectFixture = sharedCodeInsightProjectFixture()
  }

  private val myFixture by sharedCodeInsightFixture(projectFixture)

  private fun addSchema() {
    JsonSchemaHighlightingTestFixture.registerJsonSchema(
      myFixture,
      """
        {
          "${"$"}schema":"http://json-schema.org/draft-04/schema#", 
          "properties": {
            "aa": {
              "type": "object",
              "properties": {
                "bb" : {
                  "type": "object",
                  "properties": {
                    "cc": {
                      "type": "string"
                    },
                    "dd": {
                      "type": "integer"
                    }
                  }
                }
              }
            },
            "ee": {
              "type": "object",
              "example": {
                "ff": {
                  "gg": 12345
                }
              },
              "properties": {
                "ff": {
                  "type": "object",
                  "properties": {
                    "gg": {
                      "type": "integer"
                    }
                  }
                }
              }
            }
          }
        }
      """.trimIndent(),
      "json"
    ) { true }
  }

  private suspend fun ensureSchemaIsCached(json: PsiFile) {
    assertNotNull(readAction { JsonSchemaService.Impl.get(myFixture.project).getSchemaObject(json) })
  }

  private suspend fun doTest(@Language("yaml") before: String, @Language("yaml") after: String) {
    addSchema()

    val yaml = myFixture.configureByText("test.yaml", before)
    ensureSchemaIsCached(yaml)
    val intentionText = JsonBundle.message("intention.add.not.required.properties.text")
    val intention = myFixture.getAvailableIntention(intentionText)!!

    val previewText = myFixture.getIntentionPreviewText(intention)
    assertEquals(after, previewText)

    withContext(Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention)
    }
    myFixture.checkResult(after)
  }

  @Test
  fun `test insert properties in non-empty object`(): Unit = timeoutRunBlocking {
    doTest(
      """
        some<caret>thing: 
          else:
        
      """.trimIndent(),
      """
        something:
          else:
        
        aa:
        ee:
        
      """.trimIndent()
    )
  }

  @Test
  fun `test insert properties in deep object`(): Unit = timeoutRunBlocking {
    doTest(
      """
        aa:
          bb:
            some<caret>thing: 
      """.trimIndent(),
      """
        aa:
          bb:
            something:
            cc:
            dd: 0
      """.trimIndent()
    )
  }


  @Test
  fun `test intention unavailable if all properties are present`() {
    JsonSchemaHighlightingTestFixture.registerJsonSchema(myFixture, """
      {
        "properties": {
          "aa" : {}
        }
      }
    """.trimIndent(), "json") { true }
    myFixture.configureByText("test.yaml", """
      a<caret>a:
    """.trimIndent())
    assertNull(myFixture.getAvailableIntention(AddOptionalPropertiesIntention().getText()))
  }

  @Test
  fun `test add example from schema as default value`(): Unit = timeoutRunBlocking {
    doTest(
      """
        ee:
          some<caret>thing:
      """.trimIndent(),
      """
        ee:
          something:
          ff:
            gg: 12345
      """.trimIndent()
    )
  }
}
