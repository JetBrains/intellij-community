// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.remote

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.concurrency.AppExecutorUtil
import com.jetbrains.jsonSchema.JsonSchemaCatalogProjectConfiguration
import com.jetbrains.jsonSchema.impl.JsonSchemaServiceImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@TestApplication
class JsonSchemaCatalogManagerLazyInitTest {
  private companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    // Mirrors the package-private JsonSchemaCatalogManager.DEFAULT_CATALOG_HTTPS, not visible from this test module.
    const val CATALOG_URL = "https://schemastore.org/api/json/catalog.json"
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  private val loads = AtomicInteger()
  private val catalog = AtomicReference<VirtualFile?>()

  private fun manager(loader: () -> VirtualFile? = { catalog.get() }): JsonSchemaCatalogManager {
    val manager = JsonSchemaCatalogManager(project)
    manager.registerTestCatalogLoader({
      loads.incrementAndGet()
      loader()
    }, disposable)
    manager.startUpdates(disposable)
    return manager
  }

  private fun catalogFile(entryName: String): VirtualFile {
    val text = """{"schemas": [{"name": "$entryName", "url": "https://example.test/$entryName.json", "fileMatch": ["$entryName.json"]}]}"""
    return myFixture.configureByText("$entryName-catalog.json", text).virtualFile
  }

  private fun JsonSchemaCatalogManager.entryNames(): List<String> = runReadActionBlocking { allCatalogEntries.map { it.name } }

  @Test
  fun `service construction and start of updates do not load the catalog`() {
    val manager = manager()
    val service = JsonSchemaServiceImpl(project)
    Disposer.register(disposable, service)

    assertEquals(0, loads.get())
    assertFalse(manager.isCatalogLoaded)
    assertFalse(service.catalogManager.isCatalogLoaded)
  }

  @Test
  fun `trusting the project drops the catalog loaded while it was untrusted`() {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
    Disposer.register(disposable) { TrustedProjects.setProjectTrusted(project, true) }
    val service = JsonSchemaServiceImpl(project)
    Disposer.register(disposable, service)
    TrustedProjects.setProjectTrusted(project, false)
    service.catalogManager.entryNames()
    assertTrue(service.catalogManager.isCatalogLoaded)

    TrustedProjects.setProjectTrusted(project, true)

    assertFalse(service.catalogManager.isCatalogLoaded)
  }

  @Test
  fun `first catalog query loads the catalog once`() {
    catalog.set(catalogFile("first"))
    val manager = manager()

    assertEquals(listOf("first"), manager.entryNames())
    assertEquals(listOf("first"), manager.entryNames())

    assertEquals(1, loads.get())
    assertTrue(manager.isCatalogLoaded)
  }

  @Test
  fun `registering a test catalog loader invalidates a loaded catalog`() {
    val manager = JsonSchemaCatalogManager(project)
    manager.startUpdates(disposable)
    assertEquals(emptyList<String>(), manager.entryNames())
    assertTrue(manager.isCatalogLoaded)

    val replacement = catalogFile("replacement")
    manager.registerTestCatalogLoader({ replacement }, disposable)

    assertFalse(manager.isCatalogLoaded)
    assertEquals(listOf("replacement"), manager.entryNames())
  }

  @Test
  fun `catalog entry for a file loads the catalog`() {
    catalog.set(catalogFile("matched"))
    val manager = manager()
    val file = myFixture.configureByText("matched.json", "{}").virtualFile

    val entry = runReadActionBlocking { manager.getSchemaCatalogEntryForFile(file) }

    assertNotNull(entry)
    assertEquals("matched", entry!!.name)
    assertEquals(1, loads.get())
  }

  @Test
  fun `disabled catalog is not loaded`() {
    catalog.set(catalogFile("disabled"))
    val manager = manager()
    val configuration = JsonSchemaCatalogProjectConfiguration.getInstance(project)
    val catalogEnabled = configuration.isCatalogEnabled
    Disposer.register(disposable) { configuration.setCatalogEnabled(catalogEnabled) }
    configuration.setCatalogEnabled(false)
    val file = myFixture.configureByText("disabled.json", "{}").virtualFile

    assertNull(runReadActionBlocking { manager.getSchemaCatalogEntryForFile(file) })

    assertEquals(0, loads.get())
  }

  @Test
  fun `settings change drops the catalog and does not load it`() {
    catalog.set(catalogFile("settings"))
    val manager = manager()
    manager.entryNames()
    val configuration = JsonSchemaCatalogProjectConfiguration.getInstance(project)
    val remoteActivityEnabled = configuration.isRemoteActivityEnabled
    Disposer.register(disposable) {
      configuration.setState(configuration.isCatalogEnabled, remoteActivityEnabled, configuration.isPreferRemoteSchemas)
    }

    configuration.setState(configuration.isCatalogEnabled, !remoteActivityEnabled, configuration.isPreferRemoteSchemas)

    assertFalse(manager.isCatalogLoaded)
    assertEquals(1, loads.get())
    manager.entryNames()
    assertEquals(2, loads.get())
  }

  @Test
  fun `finished catalog download loads the catalog`() {
    catalog.set(catalogFile("downloaded"))
    val manager = manager()

    manager.updateIfDownloaded(listOf(CATALOG_URL))

    assertTrue(manager.isCatalogLoaded)
    assertEquals(listOf("downloaded"), manager.entryNames())
    assertEquals(1, loads.get())
  }

  @Test
  fun `download of another schema does not load the catalog`() {
    val manager = manager()

    manager.updateIfDownloaded(listOf("https://example.test/other-schema.json"))

    assertFalse(manager.isCatalogLoaded)
    assertEquals(0, loads.get())
  }

  @Test
  fun `invalidation during a load drops the stale result`() {
    val stale = catalogFile("stale")
    val fresh = catalogFile("fresh")
    catalog.set(stale)
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val manager = manager {
      val result = catalog.get()
      if (loads.get() == 1) {
        entered.countDown()
        release.await(30, TimeUnit.SECONDS)
      }
      result
    }

    val gatedQuery = CompletableFuture.supplyAsync({ manager.entryNames() }, AppExecutorUtil.getAppExecutorService())
    assertTrue(entered.await(10, TimeUnit.SECONDS))
    catalog.set(fresh)
    manager.invalidate()
    release.countDown()

    assertEquals(emptyList<String>(), gatedQuery.get(10, TimeUnit.SECONDS))
    assertFalse(manager.isCatalogLoaded)
    assertEquals(listOf("fresh"), manager.entryNames())
  }

  @Test
  fun `cold miss does not overwrite a finished download`() {
    val downloaded = catalogFile("downloaded")
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val manager = manager {
      val result = catalog.get()
      if (loads.get() == 1) {
        entered.countDown()
        release.await(30, TimeUnit.SECONDS)
      }
      result
    }

    val coldQuery = CompletableFuture.supplyAsync({ manager.entryNames() }, AppExecutorUtil.getAppExecutorService())
    assertTrue(entered.await(10, TimeUnit.SECONDS))
    catalog.set(downloaded)
    manager.updateIfDownloaded(listOf(CATALOG_URL))
    release.countDown()

    assertEquals(listOf("downloaded"), coldQuery.get(10, TimeUnit.SECONDS))
    assertEquals(listOf("downloaded"), manager.entryNames())
    assertEquals(2, loads.get())
  }
}
