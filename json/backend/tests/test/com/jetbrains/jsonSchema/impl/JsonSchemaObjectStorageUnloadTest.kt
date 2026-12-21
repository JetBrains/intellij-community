// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.json.JsonFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.extension.ContentAwareJsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.impl.light.nodes.JsonSchemaObjectStorage
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@TestApplication
class JsonSchemaObjectStorageUnloadTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  @Test
  fun `cached schema file is evicted when schema provider extension point changes`() {
    val storage = JsonSchemaObjectStorage.getInstance(project)
    val schemaFile = LightVirtualFile("provider-schema.json", JsonFileType.INSTANCE, SIMPLE_SCHEMA)

    val epDisposable = Disposer.newDisposable()
    try {
      JsonSchemaProviderFactory.EP_NAME.point.registerExtension(JsonSchemaProviderFactory { emptyList() }, epDisposable)
      assertNotNull(storage.getOrComputeSchemaRootObject(schemaFile))
      assertNotNull(storage.getComputedSchemaRootOrNull(schemaFile))
    }
    finally {
      Disposer.dispose(epDisposable)
    }

    assertNull(storage.getComputedSchemaRootOrNull(schemaFile))
  }

  @Test
  fun `cached schema file is evicted when content-aware schema provider extension point changes`() {
    val storage = JsonSchemaObjectStorage.getInstance(project)
    val schemaFile = LightVirtualFile("content-aware-schema.json", JsonFileType.INSTANCE, SIMPLE_SCHEMA)

    val epDisposable = Disposer.newDisposable()
    try {
      ContentAwareJsonSchemaFileProvider.EP_NAME.point.registerExtension(ContentAwareJsonSchemaFileProvider { null }, epDisposable)
      assertNotNull(storage.getOrComputeSchemaRootObject(schemaFile))
      assertNotNull(storage.getComputedSchemaRootOrNull(schemaFile))
    }
    finally {
      Disposer.dispose(epDisposable)
    }

    assertNull(storage.getComputedSchemaRootOrNull(schemaFile))
  }

  @Test
  fun `cached schema file is evicted on dynamic plugin group unload`() {
    val storage = JsonSchemaObjectStorage.getInstance(project)
    val schemaFile = LightVirtualFile("group-unload-schema.json", JsonFileType.INSTANCE, SIMPLE_SCHEMA)

    assertNotNull(storage.getOrComputeSchemaRootObject(schemaFile))
    assertNotNull(storage.getComputedSchemaRootOrNull(schemaFile))

    ApplicationManager.getApplication().messageBus.syncPublisher(DynamicPluginListener.TOPIC).pluginsUnloaded()

    assertNull(storage.getComputedSchemaRootOrNull(schemaFile))
  }

  @Test
  fun `in-flight parse started before unload does not repopulate the cache`() {
    val storage = JsonSchemaObjectStorage.getInstance(project)
    val parseStarted = CountDownLatch(1)
    val allowParseToFinish = CountDownLatch(1)
    val schemaFile = object : LightVirtualFile("racing-schema.json", JsonFileType.INSTANCE, SIMPLE_SCHEMA) {
      override fun getInputStream(): InputStream {
        parseStarted.countDown()
        assertTrue(allowParseToFinish.await(5, TimeUnit.SECONDS))
        return super.getInputStream()
      }
    }

    val parseFuture = ApplicationManager.getApplication().executeOnPooledThread<JsonSchemaObject?> {
      storage.getOrComputeSchemaRootObject(schemaFile)
    }
    try {
      assertTrue(parseStarted.await(5, TimeUnit.SECONDS))
      ApplicationManager.getApplication().messageBus.syncPublisher(DynamicPluginListener.TOPIC).pluginsUnloaded()
    }
    finally {
      allowParseToFinish.countDown()
    }

    assertNotNull(parseFuture.get(5, TimeUnit.SECONDS))
    assertNull(storage.getComputedSchemaRootOrNull(schemaFile))
  }
}

private const val SIMPLE_SCHEMA = """{"type": "object", "properties": {"a": {"type": "string"}}}"""
