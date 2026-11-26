// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.impl.JsonCachedValues.ID_CACHE_KEY
import com.jetbrains.jsonSchema.impl.JsonCachedValues.URL_CACHE_KEY
import com.jetbrains.jsonSchema.impl.light.nodes.JsonSchemaObjectStorage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

@TestApplication
class JsonCachedValuesDumbModeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `index reader gives a cache miss in dumb mode`() {
    val file = configureJson($$"{\"$schema\": \"the-schema\"}")

    val value = DumbModeTestUtils.computeInDumbModeSynchronously(project) {
      JsonSchemaFileValuesIndex.getCachedValue(project, file, URL_CACHE_KEY)
    }

    assertNull(value)
  }

  @Test
  fun `schema url in dumb mode`() {
    val file = configureJson($$"{\"$schema\": \"the-schema\"}")

    assertEquals("the-schema", inDumbMode { schemaUrl(file) })
  }

  @Test
  fun `no schema url in dumb mode`() {
    val file = configureJson("{\"a\": 1}")

    assertNull(inDumbMode { schemaUrl(file) })
  }

  @Test
  fun `schema url without index reader`() {
    val file = configureJson($$"{\"$schema\": \"the-schema\"}")
    maskIndexReader()

    assertEquals("the-schema", schemaUrl(file))
  }

  @Test
  fun `no schema url without index reader`() {
    val file = configureJson("{\"a\": 1}")
    maskIndexReader()

    assertNull(schemaUrl(file))
  }

  @Test
  fun `schema id in dumb mode`() {
    val file = configureUnparsableJson($$"$id", "the-id")

    assertEquals("the-id", inDumbMode { schemaId(file) })
  }

  @Test
  fun `obsolete schema id in dumb mode`() {
    val file = configureUnparsableJson("id", "the-obsolete-id")

    assertEquals("the-obsolete-id", inDumbMode { schemaId(file) })
  }

  @Test
  fun `schema id without index reader`() {
    val file = configureUnparsableJson($$"$id", "the-id")
    maskIndexReader()

    assertEquals("the-id", schemaId(file))
  }

  @Test
  fun `obsolete schema id without index reader`() {
    val file = configureUnparsableJson("id", "the-obsolete-id")
    maskIndexReader()

    assertEquals("the-obsolete-id", schemaId(file))
  }

  @Test
  fun `no schema id when the root is not parsed and the file has no id`() {
    val file = configureJson("{\"a\": ")
    assertNull(JsonSchemaObjectStorage.getInstance(project).getOrComputeSchemaRootObject(file))

    assertNull(inDumbMode { schemaId(file) })
  }

  @Test
  fun `index gives a null marker for a missing schema url in smart mode`() {
    val file = configureJson("{\"a\": 1}")
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertEquals(JsonSchemaTopLevelPropsReader.NULL, cachedValue(file, URL_CACHE_KEY))
  }

  @Test
  fun `index gives the schema url and the id in smart mode`() {
    val file = configureJson($$"{\"$schema\": \"the-schema\", \"$id\": \"the-id\"}")
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertEquals("the-schema", cachedValue(file, URL_CACHE_KEY))
    assertEquals("the-id", cachedValue(file, ID_CACHE_KEY))
  }

  @Test
  fun `index reader is registered`() {
    assertNotNull(JsonSchemaFileValuesIndexReader.EP_NAME.extensionList.singleOrNull())
  }

  private fun configureJson(text: String): VirtualFile = myFixture.configureByText("schema.json", text).virtualFile

  private fun configureUnparsableJson(idKey: String, id: String): VirtualFile {
    val file = configureJson("{\"$idKey\": \"$id\", \"a\": ")
    assertNull(JsonSchemaObjectStorage.getInstance(project).getOrComputeSchemaRootObject(file))
    return file
  }

  private fun maskIndexReader() {
    ExtensionTestUtil.maskExtensions(JsonSchemaFileValuesIndexReader.EP_NAME, emptyList(), disposable)
  }

  private fun <T> inDumbMode(action: () -> T): T = DumbModeTestUtils.computeInDumbModeSynchronously(project) { action() }

  private fun schemaUrl(file: VirtualFile): String? = runReadActionBlocking {
    JsonCachedValues.getSchemaUrlFromSchemaProperty(file, project)
  }

  private fun schemaId(file: VirtualFile): String? = runReadActionBlocking {
    JsonCachedValues.getSchemaId(file, project)
  }

  private fun cachedValue(file: VirtualFile, key: String): String? = runReadActionBlocking {
    JsonSchemaFileValuesIndexReader.findCachedValue(project, file, key)
  }
}
