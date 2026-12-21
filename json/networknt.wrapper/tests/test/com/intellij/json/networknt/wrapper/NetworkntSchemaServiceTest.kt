// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.json.networknt.wrapper

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.json.JsonFileType
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TestModeFlags
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntilAssertSucceedsBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.replaceService
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.SchemaType
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.remote.JsonFileResolver
import com.jetbrains.jsonSchema.remote.http.CachedSchema
import com.jetbrains.jsonSchema.remote.http.CachedStatus
import com.jetbrains.jsonSchema.remote.http.DownloadResult
import com.jetbrains.jsonSchema.remote.http.JsonSchemaRemoteContentService
import com.jetbrains.jsonSchema.remote.http.SchemaContent
import com.jetbrains.jsonSchema.remote.http.SchemaContentCache
import com.jetbrains.jsonSchema.remote.http.SchemaHttpTransport
import com.jetbrains.jsonSchema.remote.http.SchemaUrl
import com.networknt.schema.AbsoluteIri
import com.networknt.schema.SpecificationVersion
import com.networknt.schema.resource.SchemaLoader
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@TestApplication
class NetworkntSchemaServiceTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  companion object {
    private const val SMALL_SCHEMA = """{"type": "object", "properties": {"name": {"type": "string"}}, "required": ["name"]}"""
    private val VERSION = SpecificationVersion.DRAFT_7
    private const val AZURE_SCHEMA_FILE = "azure-arm-schema.json"
    private const val AZURE_INSTANCE_FILE = "azure-instance.json"
    private const val REFERENCED_SCHEMA = """{"type": "string"}"""
    private const val REMOTE_REFERENCE = "https://schema.example.test/remote.json"
    private const val MAPPED_SCHEMA_ID = "https://schema.example.test/mapped.json"
    private const val MAPPED_SCHEMA = """{"${'$'}schema": "http://json-schema.org/draft-07/schema#", "${'$'}id": "$MAPPED_SCHEMA_ID", "type": "string"}"""
  }

  private val filesToDelete = mutableListOf<Path>()

  private fun getTestDataPath(): String =
    PathManager.getCommunityHomePath() + "/json/networknt.wrapper/tests/testData"

  private fun service() = NetworkntSchemaService.getInstance(myFixture.project)

  @BeforeEach
  fun setUp() {
    myFixture.testDataPath = getTestDataPath()
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(myFixture.testRootDisposable)
    TrustedProjects.setProjectTrusted(myFixture.project, true)
    service().invalidateAllCaches("test setUp")
  }

  @AfterEach
  fun tearDown() {
    TrustedProjects.setProjectTrusted(myFixture.project, true)
    filesToDelete.forEach { Files.deleteIfExists(it) }
  }

  private fun loadAzureSchema(): String =
    File(getTestDataPath(), AZURE_SCHEMA_FILE).readText()

  @Test
  fun `test resource loader rechecks trust after construction`() {
    val outsideSchema = createOutsideSchema()
    val schemaFile = myFixture.addFileToProject(
      "outside-reference.json",
      schemaWithReference(outsideSchema.toUri().toString()),
    ).virtualFile

    TrustedProjects.setProjectTrusted(myFixture.project, true)
    val loader = IntelliJSchemaLoader(myFixture.project, schemaFile)

    TrustedProjects.setProjectTrusted(myFixture.project, false)
    assertReferenceIsForbidden(loader, outsideSchema.toUri().toString())
  }

  @Test
  fun `test in-project reference is allowed when project is untrusted`() {
    val referencedSchema = createProjectFile("schemas/referenced.json", REFERENCED_SCHEMA)
    val schemaFile = createProjectFile(
      "in-project-reference.json",
      schemaWithReference(referencedSchema.url),
    )

    TrustedProjects.setProjectTrusted(myFixture.project, false)
    val schema = service().getNetworkntSchema(schemaFile, VERSION)
    runReadActionBlocking { schema.initializeValidators() }
  }

  @Test
  fun `test outside file reference is allowed when project is trusted`() {
    val outsideSchema = createOutsideSchema()
    val schemaFile = myFixture.addFileToProject(
      "trusted-outside-reference.json",
      schemaWithReference(outsideSchema.toUri().toString()),
    ).virtualFile

    TrustedProjects.setProjectTrusted(myFixture.project, true)
    val schema = service().getNetworkntSchema(schemaFile, VERSION)
    runReadActionBlocking { schema.initializeValidators() }
  }

  @Test
  fun `test remote reference is blocked when project is untrusted`() {
    val schemaFile = myFixture.addFileToProject(
      "remote-reference.json",
      schemaWithReference("https://schema.example.test/attacker.json"),
    ).virtualFile

    TrustedProjects.setProjectTrusted(myFixture.project, false)
    assertReferenceIsForbidden(IntelliJSchemaLoader(myFixture.project, schemaFile), "https://schema.example.test/attacker.json")
  }

  @Test
  fun `test HTTP id of a user mapping outside the project is blocked when project is untrusted`() {
    val schemaFile = mapOutsideSchemaById()

    TrustedProjects.setProjectTrusted(myFixture.project, false)
    assertReferenceIsForbidden(IntelliJSchemaLoader(myFixture.project, schemaFile), MAPPED_SCHEMA_ID)
  }

  @Test
  fun `test HTTP id of a user mapping outside the project resolves when project is trusted`() {
    val schemaFile = mapOutsideSchemaById()

    val source = requireNotNull(runReadActionBlocking { IntelliJSchemaLoader(myFixture.project, schemaFile).getSchemaResource(AbsoluteIri.of(MAPPED_SCHEMA_ID)) })
    assertEquals(MAPPED_SCHEMA, source.inputStream.reader().use { it.readText() })
  }

  @Test
  fun `test HTTP cache hit returns bytes without IRI loader`() {
    val schemaFile = myFixture.addFileToProject("remote-cache-hit.json", SMALL_SCHEMA).virtualFile
    val remote = installRemoteContent(cached = "cached schema".toByteArray())
    val loader = IntelliJSchemaLoader(myFixture.project, schemaFile)

    val source = requireNotNull(runReadActionBlocking { loader.getSchemaResource(AbsoluteIri.of(REMOTE_REFERENCE)) })

    assertEquals("cached schema", source.inputStream.reader().use { it.readText() })
    assertEquals(1, remote.cacheReads.get())
    assertEquals(0, remote.downloads.get())
  }

  @Test
  fun `test HTTP cache miss schedules one prefetch and returns null`() {
    val schemaFile = myFixture.addFileToProject("remote-cache-miss.json", SMALL_SCHEMA).virtualFile
    val remote = installRemoteContent()
    val loader = IntelliJSchemaLoader(myFixture.project, schemaFile)

    assertNull(runReadActionBlocking { loader.getSchemaResource(AbsoluteIri.of(REMOTE_REFERENCE)) })
    assertEquals(1, remote.cacheReads.get())
    assertTrue(remote.downloadStarted.await(5, TimeUnit.SECONDS))
    assertEquals(1, remote.downloads.get())
  }

  @Test
  fun `test remote root schema cache miss does not read HTTP VFS content`() {
    val schemaFile = requireNotNull(VirtualFileManager.getInstance().findFileByUrl(REMOTE_REFERENCE))

    assertNotNull(service().getNetworkntSchema(schemaFile, VERSION))
  }

  @Test
  fun `test untrusted HTTP denial reads neither cache nor IRI`(): Unit = assertRemotePolicyDenial(forbidden = true) {
    TrustedProjects.setProjectTrusted(myFixture.project, false)
  }

  @Test
  fun `test remote-disabled HTTP denial reads neither cache nor IRI`(): Unit = assertRemotePolicyDenial(forbidden = false) {
    TestModeFlags.set(JsonFileResolver.REMOTE_ENABLED_IN_TESTS, false, myFixture.testRootDisposable)
  }

  @Test
  @RegistryKey(key = "json.schema.networknt.resolve.remote.refs", value = "false")
  fun `test registry-disabled HTTP denial reads neither cache nor IRI`(): Unit = assertRemotePolicyDenial(forbidden = false) {}

  @Test
  fun `test disabled remote reference fails as not found`() {
    TestModeFlags.set(JsonFileResolver.REMOTE_ENABLED_IN_TESTS, false, myFixture.testRootDisposable)
    val schemaFile = myFixture.addFileToProject("remote-disabled-ref.json", schemaWithReference(REMOTE_REFERENCE)).virtualFile
    val schema = service().getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_7)

    val failure = runCatching { runReadActionBlocking { schema.initializeValidators() } }.exceptionOrNull()

    assertInstanceOf(FileNotFoundException::class.java, failure?.cause)
  }

  /** @param forbidden `true` when the loader must return a source that throws [AccessDeniedException], `false` when it must return `null`. */
  private fun assertRemotePolicyDenial(forbidden: Boolean, denyAccess: () -> Unit) {
    val schemaFile = myFixture.addFileToProject("remote-denied-${System.nanoTime()}.json", SMALL_SCHEMA).virtualFile
    val remote = installRemoteContent()
    denyAccess()
    val loader = IntelliJSchemaLoader(myFixture.project, schemaFile)

    if (forbidden) {
      assertReferenceIsForbidden(loader, REMOTE_REFERENCE)
    }
    else {
      assertNull(runReadActionBlocking { loader.getSchemaResource(AbsoluteIri.of(REMOTE_REFERENCE)) })
    }
    assertEquals(0, remote.cacheReads.get())
    assertEquals(0, remote.downloads.get())
  }

  private fun createOutsideSchema(): Path {
    val schema = Files.writeString(Files.createTempFile("networknt-outside-schema", ".json"), REFERENCED_SCHEMA)
    filesToDelete.add(schema)
    VfsRootAccess.allowRootAccess(myFixture.testRootDisposable, schema.parent.toString())
    return schema
  }

  /** Registers a user schema outside the project and returns a project schema that refers to its `${'$'}id`. */
  private fun mapOutsideSchemaById(): VirtualFile {
    val outsideSchema = Files.writeString(Files.createTempFile("networknt-mapped-schema", ".json"), MAPPED_SCHEMA)
    filesToDelete.add(outsideSchema)
    VfsRootAccess.allowRootAccess(myFixture.testRootDisposable, outsideSchema.parent.toString())
    val outsideFile = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(outsideSchema))
    val provider = object : JsonSchemaFileProvider {
      override fun isAvailable(file: VirtualFile): Boolean = false
      override fun getName(): String = "outside"
      override fun getSchemaFile(): VirtualFile = outsideFile
      override fun getSchemaType(): SchemaType = SchemaType.userSchema
    }
    val factory = object : JsonSchemaProviderFactory, DumbAware {
      override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(provider)
    }
    JsonSchemaProviderFactory.EP_NAME.point.registerExtension(factory, myFixture.testRootDisposable)
    JsonSchemaService.Impl.get(myFixture.project).reset()
    return myFixture.addFileToProject("mapped-reference.json", schemaWithReference(MAPPED_SCHEMA_ID)).virtualFile
  }

  private fun createProjectFile(relativePath: String, content: String): VirtualFile {
    val projectPath = Path.of(myFixture.tempDirFixture.tempDirPath).resolve(relativePath)
    Files.createDirectories(projectPath.parent)
    Files.writeString(projectPath, content)
    filesToDelete.add(projectPath)
    return requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectPath))
  }

  private fun schemaWithReference(reference: String): String = """
    {
      "${'$'}schema": "http://json-schema.org/draft-07/schema#",
      "${'$'}ref": "$reference"
    }
  """.trimIndent()

  private fun assertReferenceIsForbidden(loader: SchemaLoader, reference: String) {
    val source = requireNotNull(runReadActionBlocking { loader.getSchemaResource(AbsoluteIri.of(reference)) })
    try {
      source.inputStream.use { it.read() }
      fail("The schema reference should have been rejected")
    }
    catch (_: AccessDeniedException) {
      // Expected: a non-null denying source prevents Networknt from trying another loader.
    }
  }

  private fun installRemoteContent(cached: ByteArray? = null): RecordingRemoteContent {
    val remote = RecordingRemoteContent(cached)
    val scope = CoroutineScope(SupervisorJob())
    Disposer.register(myFixture.testRootDisposable) { scope.cancel() }
    TestModeFlags.set(JsonFileResolver.REMOTE_ENABLED_IN_TESTS, true, myFixture.testRootDisposable)
    val application = ApplicationManager.getApplication()
    application.replaceService(SchemaContentCache::class.java, remote, myFixture.testRootDisposable)
    application.replaceService(SchemaHttpTransport::class.java, remote, myFixture.testRootDisposable)
    myFixture.project.replaceService(JsonSchemaRemoteContentService::class.java, JsonSchemaRemoteContentService(myFixture.project, scope), myFixture.testRootDisposable)
    return remote
  }

  /** Counts the content reads of the loader and the downloads it schedules. A download never ends. */
  private class RecordingRemoteContent(private val cached: ByteArray?) : SchemaContentCache, SchemaHttpTransport {
    val cacheReads = AtomicInteger()
    val downloads = AtomicInteger()
    val downloadStarted = CountDownLatch(1)

    override fun read(url: SchemaUrl): CachedSchema? {
      cacheReads.incrementAndGet()
      return cached?.let { CachedSchema.Content(SchemaContent(it)) }
    }

    override fun readStatus(url: SchemaUrl): CachedStatus? = null

    override suspend fun write(url: SchemaUrl, result: DownloadResult) {}

    override suspend fun download(url: SchemaUrl): DownloadResult {
      downloads.incrementAndGet()
      downloadStarted.countDown()
      awaitCancellation()
    }
  }

  /**
   * Verifies that schema is available after cache invalidation + async recompilation.
   * Even if a cancelled indicator is in effect, the background compilation completes
   * and the schema becomes available on the next call.
   */
  @Test
  fun `test schema available after invalidation and async recompilation`() {
    val schemaFile = myFixture.addFileToProject("azure-schema.json", loadAzureSchema()).virtualFile
    val service = service()

    // First call — populate cache
    val schema1 = service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
    assertNotNull(schema1)

    // Invalidate — forces recompilation on next access
    service.invalidateAllCaches("test")

    // Access with cancelled indicator — compilation starts async, may or may not throw PCE
    val indicator = EmptyProgressIndicator()
    indicator.cancel()
    try {
      ProgressManager.getInstance().runProcess({
        service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
      }, indicator)
    }
    catch (_: ProcessCanceledException) { }

    // Schema must be available — either returned directly (fast compile) or via background future
    val schema2 = waitUntilAssertSucceedsBlocking {
      service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
    }
    assertNotNull(schema2, "Schema should be available after async recompilation")
  }

  /**
   * Verifies that write actions are not blocked by background schema compilation.
   * If the compilation held a read lock, `runWriteAction` from EDT would block.
   */
  @Test
  fun `test write action completes during background compilation`(): Unit = timeoutRunBlocking {
    val schemaFile = myFixture.addFileToProject("azure-schema-wr.json", loadAzureSchema()).virtualFile
    val service = service()

    // Trigger compilation, cancel to release calling thread
    val indicator = EmptyProgressIndicator()
    indicator.cancel()
    try {
      ProgressManager.getInstance().runProcess({
        service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
      }, indicator)
    }
    catch (_: ProcessCanceledException) { }

    // Write action should complete immediately — no read lock held by background compilation
    val writeCompleted = AtomicBoolean(false)
    withContext(Dispatchers.EDT) {
      ApplicationManager.getApplication().runWriteAction {
        writeCompleted.set(true)
      }
    }
    assertTrue(writeCompleted.get(), "Write action should not be blocked by background compilation")
  }

  @Test
  fun `test second call returns cached schema`() {
    val schemaFile = myFixture.configureByText(JsonFileType.INSTANCE, SMALL_SCHEMA).virtualFile
    val service = service()

    val schema1 = service.getNetworkntSchema(schemaFile, VERSION)

    val t0 = System.nanoTime()
    val schema2 = service.getNetworkntSchema(schemaFile, VERSION)
    val durationMs = (System.nanoTime() - t0) / 1_000_000.0

    assertSame(schema1, schema2, "Second call should return the same cached Schema instance")
    assertTrue(durationMs < 10.0, "Cache hit should be fast (< 5ms), was ${durationMs}ms")
  }

  /**
   * Measures Azure schema compilation and validation performance.
   * Schema: 346KB ARM deployment template. Instance: 77KB application gateway config.
   */
  @Test
  fun `test azure schema compilation and validation timing`() {
    val schemaContent = loadAzureSchema()
    val instanceContent = File(getTestDataPath(), AZURE_INSTANCE_FILE).readText()

    val schemaFile = myFixture.addFileToProject("azure-schema-timing.json", schemaContent).virtualFile
    val service = service()

    runReadActionBlocking {
      // Warm up: compile schema + first validation
      val schema = service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
      schema.validate(instanceContent, com.networknt.schema.InputFormat.JSON)

      Benchmark.newBenchmark("Azure networknt validation") {
        val s = service.getNetworkntSchema(schemaFile, SpecificationVersion.DRAFT_4)
        s.validate(instanceContent, com.networknt.schema.InputFormat.JSON)
      }.warmupIterations(3).attempts(10).runAsStressTest().start()
    }
  }

  /**
   * Measures PSI→JsonNode + PsiLocationIndex conversion timing for the Azure instance file.
   * This conversion runs on every daemon pass under read action.
   */
  @Test
  fun `test azure PSI to JsonNode conversion timing`() {
    val instanceContent = File(getTestDataPath(), AZURE_INSTANCE_FILE).readText()
    val psiFile = myFixture.configureByText(JsonFileType.INSTANCE, instanceContent)
    runReadActionBlocking {
      val walker = com.jetbrains.jsonSchema.extension.JsonLikePsiWalker.getWalker(psiFile.firstChild!!)!!
      val rootElement = walker.getRoots(psiFile)?.firstOrNull() ?: psiFile.firstChild!!

      // Warm up
      convertPsiToJsonNode(walker, rootElement)

      Benchmark.newBenchmark("Azure PSI to JsonNode conversion") {
        assertNotNull(convertPsiToJsonNode(walker, rootElement), "Conversion should succeed")
      }.warmupIterations(3).attempts(10).runAsStressTest().start()
    }
  }

  @Test
  fun `test invalidateAllCaches forces recompilation`() {
    val schemaFile = myFixture.configureByText(JsonFileType.INSTANCE, SMALL_SCHEMA).virtualFile
    val service = service()

    val schema1 = service.getNetworkntSchema(schemaFile, VERSION)
    service.invalidateAllCaches("test")
    val schema2 = service.getNetworkntSchema(schemaFile, VERSION)

    assertNotSame(schema1, schema2, "After invalidation, a new Schema instance should be compiled")
  }

  @Test
  fun `test granting project trust invalidates schema cache`() {
    val schemaFile = myFixture.configureByText(JsonFileType.INSTANCE, SMALL_SCHEMA).virtualFile
    val service = service()

    TrustedProjects.setProjectTrusted(myFixture.project, false)
    val schemaBeforeTrust = service.getNetworkntSchema(schemaFile, VERSION)

    TrustedProjects.setProjectTrusted(myFixture.project, true)
    val schemaAfterTrust = service.getNetworkntSchema(schemaFile, VERSION)

    assertNotSame(schemaBeforeTrust,
                  schemaAfterTrust, "Granting project trust must invalidate Networknt schemas compiled under the previous policy")
  }

  @Test
  fun `test plugin unload cancels in-flight compilation and allows fresh compilation afterwards`() {
    val service = service()
    val compilationStarted = CountDownLatch(1)
    val releaseRead = CountDownLatch(1)
    val readFinished = CountDownLatch(1)
    val callerCompleted = CountDownLatch(1)
    val callerFailure = AtomicReference<Throwable?>()
    val reads = AtomicInteger(0)

    val blockingSchemaFile = object : LightVirtualFile("unloading-provider.json", SMALL_SCHEMA) {
      override fun contentsToByteArray(): ByteArray {
        if (reads.incrementAndGet() == 1) {
          compilationStarted.countDown()
          try {
            releaseRead.await(5, TimeUnit.SECONDS)
          }
          finally {
            readFinished.countDown()
          }
        }
        return super.contentsToByteArray()
      }
    }

    val worker = Thread {
      try {
        service.getNetworkntSchema(blockingSchemaFile, VERSION)
      }
      catch (t: Throwable) {
        callerFailure.set(t)
      }
      finally {
        callerCompleted.countDown()
      }
    }
    worker.start()

    try {
      assertTrue(compilationStarted.await(5, TimeUnit.SECONDS), "Background compilation did not start")

      service.pluginUnloadListener.beforePluginsUnloaded()

      assertTrue(callerCompleted.await(5, TimeUnit.SECONDS), "Caller waiting on cancelled compilation did not unblock")
      assertInstanceOf(ProcessCanceledException::class.java, callerFailure.get(), "Cancelled compilation must propagate PCE")
    }
    finally {
      releaseRead.countDown()
      worker.join(5_000)
    }

    assertTrue(readFinished.await(5, TimeUnit.SECONDS), "Cancelled background read did not exit")
    val freshSchema = service.getNetworkntSchema(blockingSchemaFile, VERSION)
    assertNotNull(freshSchema, "New generation must compile cleanly after unload invalidation")
    assertEquals(2, reads.get(), "Cancelled compilation must not repopulate the cache after unload")
  }
}
