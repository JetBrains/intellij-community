// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.json.JsonFileType
import com.intellij.json.networknt.wrapper.NetworkntValidationBridgeImpl
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.modcommand.PsiUpdateModCommandAction
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.jetbrains.jsonSchema.extension.ContentAwareJsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.JsonSchemaQuickFixSuppressor
import com.jetbrains.jsonSchema.extension.SchemaType
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.inspections.JsonSchemaComplianceInspection
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@TestApplication
class JsonSchemaDumbModeFeaturesTest {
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
  fun `compliance inspection reports a schema error in dumb mode`() {
    myFixture.addFileToProject("local.schema.json", SCHEMA)
    myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
    myFixture.configureByText(
      "data.json",
      $$"""{"$schema": "./local.schema.json", "count": <warning descr="Incompatible types.
 Required: integer. Actual: string.">"many"</warning>}""")

    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposable)
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.checkHighlighting()
    }
  }

  @Test
  fun `completion suggests the schema properties in dumb mode`() {
    myFixture.addFileToProject("local.schema.json", SCHEMA)
    myFixture.configureByText("data.json", $$"""{"$schema": "./local.schema.json", "<caret>"}""")

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.completeBasic()
    }

    assertEquals(listOf("alpha", "beta", "count"), myFixture.lookupElementStrings!!.sorted())
  }

  @Test
  fun `content aware provider that is not dumb aware is skipped in dumb mode`() {
    val provider = ContentAwareJsonSchemaFileProvider { throw IndexNotReadyException.create() }
    ExtensionTestUtil.maskExtensions(ContentAwareJsonSchemaFileProvider.EP_NAME, listOf(provider), disposable)
    val file = myFixture.configureByText("data.json", "{}")

    val schema = DumbModeTestUtils.computeInDumbModeSynchronously(project) { schemaObject(file) }

    assertNull(schema)
  }

  @Test
  fun `schema missed in dumb mode is found after dumb mode ends`() {
    val schemaFile = myFixture.addFileToProject("local.schema.json", SCHEMA).virtualFile
    ExtensionTestUtil.maskExtensions(JsonSchemaProviderFactory.EP_NAME, listOf(SmartOnlyMatchFactory(schemaFile)), disposable)
    val file = myFixture.configureByText("data.json", "{}")
    val service = JsonSchemaService.Impl.get(project)
    service.getSchemaFilesForFile(LightVirtualFile("warm-up.json"))

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertNull(schemaObject(file))
    }

    assertNotNull(schemaObject(file))
  }

  @Test
  fun `schema missed in dumb mode is found after dumb mode ends for a light file`() {
    val schemaFile = myFixture.addFileToProject("local.schema.json", SCHEMA).virtualFile
    ExtensionTestUtil.maskExtensions(JsonSchemaProviderFactory.EP_NAME, listOf(SmartOnlyMatchFactory(schemaFile)), disposable)
    val lightFile = LightVirtualFile("light.json", JsonFileType.INSTANCE, "{}")
    val file = runReadActionBlocking { PsiManager.getInstance(project).findFile(lightFile)!! }
    JsonSchemaService.Impl.get(project).getSchemaFilesForFile(LightVirtualFile("warm-up.json"))

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertNull(schemaObject(file))
    }

    assertNotNull(schemaObject(file))
  }

  @Test
  fun `schema validation quick fixes are available and apply in dumb mode`() {
    myFixture.addFileToProject(
      "fixes.schema.json",
      """
      {
        "type": "object",
        "required": ["requiredProp"],
        "additionalProperties": false,
        "properties": {
          "${'$'}schema": {"type": "string"},
          "requiredProp": {"type": "string", "default": "ok"},
          "alpha": {"type": "string", "enum": ["one", "two"]},
          "items": {"type": "array", "uniqueItems": true}
        }
      }
      """.trimIndent(),
    )
    myFixture.enableInspections(JsonSchemaComplianceInspection::class.java)
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposable)

    myFixture.configureByText("missing.json", $$"""{"$schema": "./fixes.schema.json"<caret>}""")
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.launchAction(myFixture.findSingleIntention("Add missing property 'requiredProp'"))
    }
    assertEquals(
      $$"""
      {
        "$schema": "./fixes.schema.json",
        "requiredProp": "ok"
      }
      """.trimIndent(),
      myFixture.file.text,
    )

    myFixture.configureByText("prohibited.json", $$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "<caret>extra": 1}""")
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.launchAction(myFixture.findSingleIntention("Remove prohibited property 'extra'"))
    }
    assertEquals($$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok"}""", myFixture.file.text)

    myFixture.configureByText("enum.json", $$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "alpha": "<caret>bad"}""")
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.launchAction(myFixture.findSingleIntention("Replace with allowed value"))
    }
    assertEquals($$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "alpha": "one"}""", myFixture.file.text)

    myFixture.configureByText("dup.json", $$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "items": [1, <caret>1]}""")
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.launchAction(myFixture.findSingleIntention("Remove duplicated items"))
    }
    assertEquals($$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "items": [1]}""",
                 myFixture.file.text.replace(Regex("""\[\s+1]"""), "[1]"))

    // NetworkntErrorMapper currently emits empty typoCandidates; FixPropertyNameTypoFix runs under legacy validation.
    Registry.get("json.schema.use.networknt.validation").setValue(false, disposable)
    myFixture.configureByText("typo.json", $$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "<caret>alpa": "one"}""")
    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      myFixture.launchAction(myFixture.findSingleIntention("Adjust spelling to 'alpha'"))
    }
    assertEquals($$"""{"$schema": "./fixes.schema.json", "requiredProp": "ok", "alpha": "one"}""", myFixture.file.text)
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
    val hostText = $$"""{"$schema": "./inject.schema.json", "payload": "<a></a>"}"""
    val offset = hostText.indexOf("<a>") + 1
    val vFile = myFixture.addFileToProject("inject.json", hostText).virtualFile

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
  fun `add optional properties intention works in dumb mode and skips smart-only suppressors`() {
    val smartOnlySuppressor = object : JsonSchemaQuickFixSuppressor {
      override fun shouldSuppressFix(file: PsiFile, quickFixClass: Class<out PsiUpdateModCommandAction<PsiElement>>): Boolean {
        throw IndexNotReadyException.create()
      }
    }
    ExtensionTestUtil.maskExtensions(JsonSchemaQuickFixSuppressor.EXTENSION_POINT_NAME, listOf(smartOnlySuppressor), disposable)
    myFixture.addFileToProject("optional.schema.json", SCHEMA)
    val file = myFixture.configureByText("optional.json", $$"""{"$schema": "./optional.schema.json"<caret>}""")
    CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, disposable)

    DumbModeTestUtils.runInDumbModeSynchronously(project) {
      assertNotNull(schemaObject(file))
      myFixture.launchAction(myFixture.findSingleIntention("Fill in all properties from JSON schema"))
    }

    assertTrue(myFixture.file.text.contains("\"count\""), myFixture.file.text)
    assertTrue(myFixture.file.text.contains("\"alpha\""), myFixture.file.text)
    assertTrue(myFixture.file.text.contains("\"beta\""), myFixture.file.text)
  }

  private fun schemaObject(file: PsiFile): JsonSchemaObject? = runReadActionBlocking {
    JsonSchemaService.Impl.get(project).getSchemaObject(file)
  }
}

private class SmartOnlyMatchFactory(private val matchedSchema: VirtualFile) : JsonSchemaProviderFactory, DumbAware {
  override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(object : JsonSchemaFileProvider {
    override fun isAvailable(file: VirtualFile): Boolean = !DumbService.isDumb(project)
    override fun getName(): String = "smart-only-match"
    override fun getSchemaFile(): VirtualFile = matchedSchema
    override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema
  })
}
