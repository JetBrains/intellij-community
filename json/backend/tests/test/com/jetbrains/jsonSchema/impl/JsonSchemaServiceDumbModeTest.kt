// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.concurrency.installThreadContext
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.DumbModeTestUtils
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.concurrency.AppExecutorUtil
import com.intellij.util.concurrency.BlockingJob
import com.jetbrains.jsonSchema.JsonMappingKind
import com.jetbrains.jsonSchema.JsonSchemaMappingsProjectConfiguration
import com.jetbrains.jsonSchema.UserDefinedJsonSchemaConfiguration
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.SchemaType
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import kotlinx.coroutines.Job
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.writeText

@TestApplication
class JsonSchemaServiceDumbModeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val heldBackProjectFixture1 = projectFixture(openAfterCreation = true)
    private val heldBackProjectFixture2 = projectFixture(openAfterCreation = true)
    private val schemaDirFixture = tempPathFixture()
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()
  private val service get() = JsonSchemaService.Impl.get(project) as JsonSchemaServiceImpl
  private val file: VirtualFile = LightVirtualFile("data.json")

  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `dumb mode serves only dumb aware factories`() {
    registerFactories(DumbAwareFactory(), SmartOnlyFactory())

    val names = DumbModeTestUtils.computeInDumbModeSynchronously(project) { providerNames() }

    assertEquals(listOf(DUMB_AWARE), names)
  }

  @Test
  fun `smart mode serves all factories`() {
    registerFactories(DumbAwareFactory(), SmartOnlyFactory())

    assertEquals(listOf(DUMB_AWARE, SMART_ONLY), providerNames())
  }

  @Test
  fun `skipped factories become active when dumb mode exits`() {
    registerFactories(DumbAwareFactory(), SmartOnlyFactory())
    val resets = countResets()
    val exits = countDumbModeExits()

    inDumbMode {
      assertEquals(listOf(DUMB_AWARE), providerNames())
    }

    await(exits)
    flushEdt()
    assertEquals(1, resets.get())
    assertEquals(listOf(DUMB_AWARE, SMART_ONLY), providerNames())
  }

  @Test
  fun `exit of dumb mode does not reset when no factory was skipped`() {
    registerFactories(DumbAwareFactory())
    val resets = countResets()
    val exits = countDumbModeExits()
    providerNames()

    inDumbMode {
      assertEquals(listOf(DUMB_AWARE), providerNames())
    }

    await(exits)
    flushEdt()
    assertEquals(0, resets.get())
    assertEquals(listOf(DUMB_AWARE), providerNames())
  }

  @Test
  fun `smart cache warmed before dumb mode is reused and not reset on exit`() {
    registerFactories(DumbAwareFactory(), SmartOnlyFactory())
    val resets = countResets()
    val exits = countDumbModeExits()
    assertEquals(listOf(DUMB_AWARE, SMART_ONLY), providerNames())

    inDumbMode {
      assertEquals(listOf(DUMB_AWARE, SMART_ONLY), providerNames())
    }

    await(exits)
    flushEdt()
    assertEquals(0, resets.get())
  }

  @Test
  fun `smart read replaces an incomplete generation before the exit listener of the service runs`() {
    val held = heldBackService(heldBackProjectFixture1)
    val token = DumbModeTestUtils.startEternalDumbModeTask(held.project)
    try {
      assertEquals(listOf(DUMB_AWARE), held.providerNames())
      DumbModeTestUtils.endEternalDumbModeTask(token)
      await(held.listenerEntered)
      val modificationCount = held.service.modificationCount
      assertEquals(listOf(DUMB_AWARE, SMART_ONLY), held.providerNames())
      assertTrue(held.service.modificationCount > modificationCount, "the smart read must replace the incomplete generation")
    }
    finally {
      held.listenerRelease.countDown()
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(held.project, token)
    }

    flushEdt()
    assertEquals(1, held.resets.get())
    assertEquals(listOf(DUMB_AWARE, SMART_ONLY), held.providerNames())
  }

  @Test
  fun `cancelled reader does not drop the reset notification of the generation it published`() {
    val held = heldBackService(heldBackProjectFixture2)
    val token = DumbModeTestUtils.startEternalDumbModeTask(held.project)
    try {
      assertEquals(listOf(DUMB_AWARE), held.providerNames())
      DumbModeTestUtils.endEternalDumbModeTask(token)
      await(held.listenerEntered)
      val readerJob = Job()
      val reader = CompletableFuture.supplyAsync(
        { installThreadContext(readerJob + BlockingJob(readerJob), true) { held.providerNames() } },
        AppExecutorUtil.getAppExecutorService()
      )
      assertEquals(listOf(DUMB_AWARE, SMART_ONLY), reader.get(30, TimeUnit.SECONDS))
      readerJob.cancel()
    }
    finally {
      held.listenerRelease.countDown()
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(held.project, token)
    }

    flushEdt()
    assertEquals(1, held.resets.get())
  }

  @Test
  fun `regular provider lookup initializes the index used by the mapped schema check`() {
    val schema = myFixture.configureByText("schema.json", schemaText("index-id")).virtualFile
    registerFactories(SchemaFactory(schema))
    assertFalse(service.isMappedSchema(schema, false))

    assertEquals(listOf("schema"), providerNames())

    assertTrue(service.isMappedSchema(schema, false))
  }

  @Test
  fun `generation computed in dumb mode is published before dumb mode can end`() {
    val gate = GatedFactory()
    registerFactories(gate, SmartOnlyFactory())
    val resets = countResets()
    val exits = countDumbModeExits()
    val token = DumbModeTestUtils.startEternalDumbModeTask(project)
    try {
      var dumbRead: CompletableFuture<List<String>>? = null
      try {
        dumbRead = CompletableFuture.supplyAsync({ providerNames() }, AppExecutorUtil.getAppExecutorService())
        await(gate.entered)
        DumbModeTestUtils.endEternalDumbModeTask(token)
      }
      finally {
        gate.release.countDown()
        dumbRead?.get(30, TimeUnit.SECONDS)
      }
      IndexingTestUtil.waitUntilIndexesAreReady(project)
    }
    finally {
      DumbModeTestUtils.endEternalDumbModeTask(token)
    }

    await(exits)
    flushEdt()
    assertEquals(1, resets.get())
    assertEquals(listOf(DUMB_AWARE, SMART_ONLY), providerNames())
  }

  @Test
  fun `reset during a factory call keeps the old build out of the new generation`() {
    val gate = GatedFactory()
    registerFactories(gate)
    var build: CompletableFuture<List<String>>? = null
    try {
      build = CompletableFuture.supplyAsync({ providerNames() }, AppExecutorUtil.getAppExecutorService())
      await(gate.entered)
      service.reset()
    }
    finally {
      gate.release.countDown()
      build?.get(30, TimeUnit.SECONDS)
    }

    assertEquals(1, gate.calls.get())
    assertEquals(listOf(DUMB_AWARE), providerNames())
    assertEquals(2, gate.calls.get())
  }

  @Test
  fun `concurrent provider lookups return the same published schema file`() {
    val target = myFixture.configureByText("target.json", "{}").virtualFile
    val factory = BarrierLightFileFactory()
    val schemaService = service
    registerFactories(factory)

    val first = CompletableFuture.supplyAsync({ runReadActionBlocking { schemaService.getSchemaFilesForFile(target) } },
                                              AppExecutorUtil.getAppExecutorService())
    val second = CompletableFuture.supplyAsync({ runReadActionBlocking { schemaService.getSchemaFilesForFile(target) } },
                                               AppExecutorUtil.getAppExecutorService())
    try {
      await(factory.bothEntered)
    }
    finally {
      factory.release.countDown()
    }

    val firstFile = first.get(30, TimeUnit.SECONDS).single()
    val secondFile = second.get(30, TimeUnit.SECONDS).single()
    assertSame(firstFile, secondFile)
    assertNotNull(schemaService.getSchemaProvider(firstFile))
  }

  @Test
  fun `concurrent provider index builds do not serialize getSchemaFile calls`() {
    val schema = myFixture.configureByText("index-barrier.json", "{}").virtualFile
    val provider = BarrierSchemaFileProvider(schema)
    val schemaService = service
    registerFactories(StaticProviderFactory(provider))

    val first = CompletableFuture.supplyAsync({ schemaService.getSchemaProvider(schema) },
                                              AppExecutorUtil.getAppExecutorService())
    val second = try {
      await(provider.firstEntered)
      CompletableFuture.supplyAsync({ runReadActionBlocking { schemaService.getSchemaProvider(schema) } },
                                    AppExecutorUtil.getAppExecutorService()).also {
        await(provider.bothEntered)
      }
    }
    finally {
      provider.release.countDown()
    }

    assertSame(provider, first.get(30, TimeUnit.SECONDS))
    assertSame(provider, second.get(30, TimeUnit.SECONDS))
    assertSame(provider, schemaService.getSchemaProvider(schema))
    assertEquals(2, provider.calls.get())
  }

  @Test
  fun `built-in schema ids are recomputed after dumb mode exits`() {
    val schema = myFixture.configureByText("schema.json", schemaText("id-one")).virtualFile
    registerFactories(SchemaFactory(schema))
    val exits = countDumbModeExits()
    val token = DumbModeTestUtils.startEternalDumbModeTask(project)
    try {
      assertNotNull(findBuiltInSchema("id-one"))
      runWriteAction { VfsUtil.saveText(schema, schemaText("id-two")) }
      assertNull(findBuiltInSchema("id-two"))
    }
    finally {
      DumbModeTestUtils.endEternalDumbModeTaskAndWaitForSmartMode(project, token)
    }

    await(exits)
    flushEdt()
    assertNotNull(findBuiltInSchema("id-two"))
    assertNull(findBuiltInSchema("id-one"))
  }

  @Test
  fun `cold lookup of a mapped schema outside the VFS works on a background thread`() {
    val schemaDir = schemaDirFixture.get()
    VfsRootAccess.allowRootAccess(disposable, schemaDir.toString())
    val schemaDirFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(schemaDir)!!
    schemaDirFile.children
    val schemaPath = schemaDir.resolve("schema.json")
    schemaPath.writeText(schemaText("cold-id"))
    val configuration = JsonSchemaMappingsProjectConfiguration.getInstance(project)
    val previousState = configuration.stateMap
    Disposer.register(disposable) {
      configuration.setState(previousState)
      service.reset()
    }
    val dataMapping = UserDefinedJsonSchemaConfiguration.Item("cold-data.json", JsonMappingKind.File)
    val mapping = UserDefinedJsonSchemaConfiguration("cold", JsonSchemaVersion.SCHEMA_7, schemaPath.toString(), false, listOf(dataMapping))
    configuration.setState(mapOf(mapping.name to mapping))
    service.reset()
    assertNull(LocalFileSystem.getInstance().findFileByPathIfCached(schemaPath.toString()), "the schema file must not be in the VFS yet")

    val provider = CompletableFuture.supplyAsync(
      { service.getSchemaProvider(LightVirtualFile("any.json")) },
      AppExecutorUtil.getAppExecutorService()
    ).get(30, TimeUnit.SECONDS)

    assertNull(provider)
    val schemaFile = LocalFileSystem.getInstance().findFileByPath(schemaPath.toString())
    assertNotNull(schemaFile, "the provider must resolve and load the schema file")
    assertNotNull(service.getSchemaProvider(schemaFile!!))
  }

  private fun registerFactories(vararg factories: JsonSchemaProviderFactory) {
    ExtensionTestUtil.maskExtensions(JsonSchemaProviderFactory.EP_NAME, factories.toList(), disposable)
  }

  private fun schemaText(id: String): String =
    $$"""{"$schema": "http://json-schema.org/draft-07/schema#", "$id": "$$id"}"""

  private fun findBuiltInSchema(id: String): VirtualFile? = runReadActionBlocking { service.findBuiltInSchemaByReference(id) }

  private fun providerNames(): List<String> = service.getProvidersForFile(file).map { it.name }

  private fun inDumbMode(action: () -> Unit) {
    DumbModeTestUtils.runInDumbModeSynchronously(project) { action() }
  }

  private fun flushEdt() {
    runInEdtAndWait { }
  }

  private fun await(latch: CountDownLatch) {
    assertTrue(latch.await(10, TimeUnit.SECONDS), "Timed out while waiting for a latch")
  }

  private class HeldBackService(
    val project: Project,
    val service: JsonSchemaServiceImpl,
    val listenerEntered: CountDownLatch,
    val listenerRelease: CountDownLatch,
    val resets: AtomicInteger,
  ) {
    fun providerNames(): List<String> = service.getProvidersForFile(LightVirtualFile("data.json")).map { it.name }
  }

  /**
   * Creates the service of a project whose own exit listener is registered after a blocking test listener.
   * The EDT then holds back the exit listener of the service until `listenerRelease` is counted down.
   */
  private fun heldBackService(projectFixture: TestFixture<Project>): HeldBackService {
    val heldBackProject = projectFixture.get()
    assertNull(heldBackProject.getServiceIfCreated(JsonSchemaService::class.java), "the service must not exist before the test listener")
    val listenerEntered = CountDownLatch(1)
    val listenerRelease = CountDownLatch(1)
    heldBackProject.messageBus.connect(disposable).subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
      override fun exitDumbMode() {
        listenerEntered.countDown()
        check(listenerRelease.await(30, TimeUnit.SECONDS)) { "The listener was not released" }
      }
    })
    registerFactories(DumbAwareFactory(), SmartOnlyFactory())
    val heldBackService = JsonSchemaService.Impl.get(heldBackProject) as JsonSchemaServiceImpl
    val resets = AtomicInteger()
    val resetAction = Runnable { resets.incrementAndGet() }
    heldBackService.registerResetAction(resetAction)
    Disposer.register(disposable) { heldBackService.unregisterResetAction(resetAction) }
    return HeldBackService(heldBackProject, heldBackService, listenerEntered, listenerRelease, resets)
  }

  private fun countResets(): AtomicInteger {
    val resets = AtomicInteger()
    val resetAction = Runnable { resets.incrementAndGet() }
    service.registerResetAction(resetAction)
    Disposer.register(disposable) { service.unregisterResetAction(resetAction) }
    return resets
  }

  private fun countDumbModeExits(): CountDownLatch {
    service
    val exits = CountDownLatch(1)
    project.messageBus.connect(disposable).subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
      override fun exitDumbMode() {
        exits.countDown()
      }
    })
    return exits
  }
}

private const val DUMB_AWARE = "dumb-aware"
private const val SMART_ONLY = "smart-only"

private class DumbAwareFactory : JsonSchemaProviderFactory, DumbAware {
  override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(TestProvider(DUMB_AWARE))
}

private class SmartOnlyFactory : JsonSchemaProviderFactory {
  override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(TestProvider(SMART_ONLY))
}

private class SchemaFactory(private val schema: VirtualFile) : JsonSchemaProviderFactory, DumbAware {
  override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(TestProvider("schema", schema))
}

private class GatedFactory : JsonSchemaProviderFactory, DumbAware {
  val entered = CountDownLatch(1)
  val release = CountDownLatch(1)
  val calls = AtomicInteger()
  private val gated = AtomicBoolean(true)

  override fun getProviders(project: Project): List<JsonSchemaFileProvider> {
    calls.incrementAndGet()
    if (gated.compareAndSet(true, false)) {
      entered.countDown()
      check(release.await(30, TimeUnit.SECONDS)) { "The gate was not released" }
    }
    return listOf(TestProvider(DUMB_AWARE))
  }
}

private class BarrierLightFileFactory : JsonSchemaProviderFactory, DumbAware {
  val bothEntered = CountDownLatch(2)
  val release = CountDownLatch(1)
  private val calls = AtomicInteger()

  override fun getProviders(project: Project): List<JsonSchemaFileProvider> {
    val index = calls.incrementAndGet()
    bothEntered.countDown()
    check(release.await(30, TimeUnit.SECONDS)) { "The barrier was not released" }
    return listOf(TestProvider("dynamic", LightVirtualFile("dynamic-$index.json", "{}")))
  }
}

private class StaticProviderFactory(private val provider: JsonSchemaFileProvider) : JsonSchemaProviderFactory, DumbAware {
  override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(provider)
}

private class BarrierSchemaFileProvider(private val schemaFile: VirtualFile) : JsonSchemaFileProvider {
  val firstEntered = CountDownLatch(1)
  val bothEntered = CountDownLatch(2)
  val release = CountDownLatch(1)
  val calls = AtomicInteger()

  override fun isAvailable(file: VirtualFile): Boolean = true
  override fun getName(): String = "barrier-schema"
  override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema

  override fun getSchemaFile(): VirtualFile {
    calls.incrementAndGet()
    firstEntered.countDown()
    bothEntered.countDown()
    check(release.await(30, TimeUnit.SECONDS)) { "The barrier was not released" }
    return schemaFile
  }
}

private class TestProvider(private val providerName: String, private val schemaFile: VirtualFile? = null) : JsonSchemaFileProvider {
  override fun isAvailable(file: VirtualFile): Boolean = true
  override fun getName(): String = providerName
  override fun getSchemaFile(): VirtualFile? = schemaFile
  override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema
}
