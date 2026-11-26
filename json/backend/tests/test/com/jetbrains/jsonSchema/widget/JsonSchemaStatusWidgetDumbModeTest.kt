// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.widget

import com.intellij.json.JsonBundle
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.platform.productMode.ProductMode
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.indexing.IndexingBundle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class JsonSchemaStatusWidgetDumbModeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `widget shows the schema resolved in dumb mode`() {
    val schemaFile = myFixture.addFileToProject("local.schema.json", """{"type": "object"}""").virtualFile
    val dataFile = myFixture.configureByText("data.json", $$"""{"$schema": "./local.schema.json"}""").virtualFile

    val text = DumbModeTestUtils.computeInDumbModeSynchronously(project) { widgetText(dataFile) }

    assertEquals(JsonBundle.message("schema.widget.prefix.json.files") + schemaFile.nameWithoutExtension, text)
  }

  @Test
  fun `widget waits for indexing in dumb mode when no schema matches`() {
    val dataFile = myFixture.configureByText("data.json", "{}").virtualFile

    val text = DumbModeTestUtils.computeInDumbModeSynchronously(project) { widgetText(dataFile) }

    assertEquals(dumbModeText(), text)
  }

  @Test
  fun `widget does not wait for indexing in light mode when no schema matches`() {
    val dataFile = myFixture.configureByText("data.json", "{}").virtualFile
    ApplicationManager.getApplication().replaceService(IdeProductMode::class.java, LightProductMode, disposable)

    val text = DumbModeTestUtils.computeInDumbModeSynchronously(project) { widgetText(dataFile) }

    assertEquals(JsonBundle.message("schema.widget.no.schema.label"), text)
  }

  private fun widgetText(file: VirtualFile): String =
    runReadActionBlocking { JsonSchemaStatusWidget.widgetStateForTests(project, file) }.text

  private fun dumbModeText(): String =
    JsonBundle.message("schema.widget.prefix.json.files") + IndexingBundle.message("progress.indexing.updating")

  private object LightProductMode : IdeProductMode {
    override val currentMode: ProductMode = ProductMode.LIGHT_MONOLITH
  }
}
