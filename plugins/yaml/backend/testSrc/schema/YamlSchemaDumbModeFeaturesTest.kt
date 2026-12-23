// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.yaml.schema

import com.intellij.json.networknt.wrapper.NetworkntValidationBridgeImpl
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.NetworkntValidationBridge
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class YamlSchemaDumbModeFeaturesTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private const val SCHEMA = """{"type": "object", "properties": {"count": {"type": "integer"}, "alpha": {}, "beta": {}}}"""
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @BeforeEach
  fun useNetworknt() {
    Registry.get("json.schema.use.networknt.validation").setValue(true, disposable)
    project.replaceService(NetworkntValidationBridge::class.java, NetworkntValidationBridgeImpl(project), disposable)
  }

  @Test
  fun `highlighting inspection reports a schema error in dumb mode`() {
    myFixture.addFileToProject("local.schema.json", SCHEMA)
    myFixture.enableInspections(YamlJsonSchemaHighlightingInspection::class.java)
    val schemaError = "Schema validation: Incompatible types.\n Required: integer. Actual: string."
    myFixture.configureByText(
      "data.yaml",
      $$"# yaml-language-server: $schema=./local.schema.json\ncount: <warning descr=\"$$schemaError\">many</warning>")

    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposable)
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.checkHighlighting()
    }
  }

  @Test
  fun `completion suggests the schema keys in dumb mode`() {
    myFixture.addFileToProject("local.schema.json", SCHEMA)
    myFixture.configureByText(
      "data.yaml",
      $$"""
        # yaml-language-server: $schema=./local.schema.json
        <caret>
      """.trimIndent())

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.completeBasic()
    }

    assertEquals(listOf("alpha", "beta", "count"), myFixture.lookupElementStrings!!.sorted())
  }

  @Test
  fun `completion offers the schema comment in dumb mode`() {
    myFixture.configureByText("data.yaml", $$"# $sch<caret>")

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.completeBasic()
    }

    myFixture.checkResult($$"# $schema: <caret>")
  }

  @Test
  fun `language injection from schema works in dumb mode`() {
    myFixture.addFileToProject(
      "inject.schema.json",
      """
      {
        "type": "object",
        "properties": {
          "payload": {"type": "string", "x-intellij-language-injection": "XML"}
        }
      }
      """.trimIndent(),
    )
    val hostText = $$"""
      # yaml-language-server: $schema=./inject.schema.json
      payload: '<a></a>'
    """.trimIndent()
    val offset = hostText.indexOf("<a>") + 1
    val vFile = myFixture.addFileToProject("inject.yaml", hostText).virtualFile

    val injectedLanguageId = DumbModeTestUtils.computeInDumbModeSynchronously(project) {
      runReadActionBlocking {
        val hostFile = PsiManager.getInstance(project).findFile(vFile)!!
        InjectedLanguageManager.getInstance(project)
          .findInjectedElementAt(hostFile, offset)
          ?.language
          ?.id
      }
    }

    assertEquals("XML", injectedLanguageId)
  }

  @Test
  fun `add optional properties intention works in dumb mode`() {
    myFixture.addFileToProject("optional.schema.json", SCHEMA)
    val file = myFixture.configureByText(
      "optional.yaml",
      $$"""
      # yaml-language-server: $schema=./optional.schema.json
      count<caret>: 1
      """.trimIndent(),
    )
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposable)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertNotNull(runReadActionBlocking { JsonSchemaService.Impl.get(project).getSchemaObject(file) })
      myFixture.launchAction(myFixture.findSingleIntention("Fill in all properties from JSON schema"))
    }

    assertTrue(myFixture.file.text.contains("alpha:"), myFixture.file.text)
    assertTrue(myFixture.file.text.contains("beta:"), myFixture.file.text)
  }
}
