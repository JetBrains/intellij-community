// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.widget

import com.intellij.codeInsight.completion.CompletionUtilCore
import com.intellij.ide.TrustedFiles
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.json.JsonBundle
import com.intellij.json.psi.JsonStringLiteral
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.psi.PsiManager
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.ProcessingContext
import com.jetbrains.jsonSchema.extension.JsonSchemaFileProvider
import com.jetbrains.jsonSchema.extension.JsonSchemaInfo
import com.jetbrains.jsonSchema.extension.JsonSchemaProviderFactory
import com.jetbrains.jsonSchema.extension.SchemaType
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.JsonCachedValues
import com.jetbrains.jsonSchema.impl.JsonPointerReferenceProvider
import com.jetbrains.jsonSchema.impl.JsonSchemaByCommentProvider
import com.jetbrains.jsonSchema.remote.JsonFileResolver
import com.jetbrains.jsonSchema.remote.http.CachedFile
import com.jetbrains.jsonSchema.remote.http.CachedSchema
import com.jetbrains.jsonSchema.remote.http.DownloadResult
import com.jetbrains.jsonSchema.remote.http.JsonSchemaRemoteContentService
import com.jetbrains.jsonSchema.remote.http.SchemaContent
import com.jetbrains.jsonSchema.remote.http.SchemaContentCache
import com.jetbrains.jsonSchema.remote.http.SchemaHttpTransport
import com.jetbrains.jsonSchema.remote.http.SchemaUrl
import com.jetbrains.jsonSchema.remote.http.replaceRemoteSchemaServices
import com.jetbrains.jsonSchema.remote.http.setRemoteSchemaAccessAllowed
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class JsonSchemaStatusWidgetPendingTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val myFixture by codeInsightModuleFixture(projectFixture)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var scope: CoroutineScope

  @BeforeEach
  fun setUp() {
    scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  }

  @AfterEach
  fun tearDown() {
    if (::scope.isInitialized) scope.cancel()
  }

  @Test
  fun testPendingRemoteSchemaUrlIsDerivedFromSchemaProperty(): Unit = timeoutRunBlocking {
    val schemaUrl = "https://example.test/unique-pending-schema.json"
    val psiFile = myFixture.configureByText("pending-widget-unique.json", """{"${'$'}schema": "$schemaUrl"}""")

    val url = readAction { JsonCachedValues.getSchemaUrlFromSchemaProperty(psiFile.virtualFile, project) }
    assertEquals(schemaUrl, url)
    assertTrue(JsonFileResolver.isHttpPath(url!!))
    val schemaName = JsonSchemaInfo(url).description
    assertEquals("unique-pending-schema.json", schemaName)
    assertFalse(schemaName.contains(JsonBundle.message("schema.widget.no.schema.label"), ignoreCase = true))
  }

  @Test
  fun testFileWithoutRemoteSchemaHasNoPendingUrl(): Unit = timeoutRunBlocking {
    val psiFile = myFixture.configureByText("no-schema-widget-unique.json", """{"foo": 1}""")

    assertNull(readAction { JsonCachedValues.getSchemaUrlFromSchemaProperty(psiFile.virtualFile, project) })
    assertNull(readAction { JsonSchemaByCommentProvider.getCommentSchema(psiFile.virtualFile, project) })
  }

  @Test
  fun testUnavailableStatusQuery() {
    val service = JsonSchemaRemoteContentService.getInstance(project)
    assertFalse(service.isUnavailable("https://example.test/not-in-cache.json"))
  }

  @Test
  fun testPeekHitDoesNotRecurseIntoDoGetWidgetState(): Unit = timeoutRunBlocking {
    val url = "https://example.test/widget-peek.json"
    val cache = StatusCache(CachedSchema.Content(SchemaContent("{}".toByteArray())))
    installService(cache)
    val psi = myFixture.configureByText("w.json", """{"${'$'}schema": "$url"}""")
    val state = readActionBlocking { JsonSchemaStatusWidget.pendingStateForTests(project, psi.virtualFile, true) }
    assertFalse(state.text.contains(JsonBundle.message("schema.widget.download.failed.label")))
    assertFalse(state.text.contains(JsonBundle.message("schema.widget.download.in.progress.label")))
    assertFalse(state.text.contains(JsonBundle.message("schema.widget.no.schema.label")))
  }

  @Test
  fun testInFlightShowsDownloading(): Unit = timeoutRunBlocking {
    val url = "https://example.test/widget-inflight.json"
    val gate = CompletableDeferred<Unit>()
    installService(StatusCache(), GatedTransport(gate))
    val parsed = JsonSchemaRemoteContentService.parseOrNull(url)!!
    JsonSchemaRemoteContentService.getInstance(project).prefetch(parsed)
    val psi = myFixture.configureByText("w.json", """{"${'$'}schema": "$url"}""")
    val state = readActionBlocking { JsonSchemaStatusWidget.pendingStateForTests(project, psi.virtualFile, true) }
    assertEquals(JsonBundle.message("schema.widget.download.in.progress.label"), state.text)
    gate.complete(Unit)
  }

  @Test
  fun testFailedShowsFailedAndDoesNotPrefetchAgain(): Unit = timeoutRunBlocking {
    val url = "https://example.test/widget-failed.json"
    val transport = CountingFailingTransport()
    val service = installService(StatusCache(), transport)
    assertNull(service.downloadAndWaitForTest(JsonSchemaRemoteContentService.parseOrNull(url)!!))
    assertEquals(1, transport.calls.get())
    val psi = myFixture.configureByText("w.json", """{"${'$'}schema": "$url"}""")
    val state = readActionBlocking { JsonSchemaStatusWidget.widgetStateForTests(project, psi.virtualFile) }
    assertEquals(JsonBundle.message("schema.widget.download.failed.label"), state.text)
    assertEquals(1, transport.calls.get())
  }

  @Test
  fun testUnavailableShowsFailedNotNoSchema(): Unit = timeoutRunBlocking {
    val url = "https://example.test/widget-404.json"
    installService(StatusCache(CachedSchema.Unavailable(404, "Not Found")))
    val psi = myFixture.configureByText("w.json", """{"${'$'}schema": "$url"}""")
    val state = readActionBlocking { JsonSchemaStatusWidget.pendingStateForTests(project, psi.virtualFile, true) }
    assertEquals(JsonBundle.message("schema.widget.download.failed.label"), state.text)
    assertFalse(state.text.contains(JsonBundle.message("schema.widget.no.schema.label")))
  }

  @Test
  fun testColdPrefetchesAndShowsDownloading(): Unit = timeoutRunBlocking {
    val url = "https://example.test/widget-cold.json"
    val gate = CompletableDeferred<Unit>()
    installService(StatusCache(), GatedTransport(gate))
    val psi = myFixture.configureByText("w.json", """{"${'$'}schema": "$url"}""")
    val state = readActionBlocking { JsonSchemaStatusWidget.pendingStateForTests(project, psi.virtualFile, true) }
    assertEquals(JsonBundle.message("schema.widget.download.in.progress.label"), state.text)
    assertTrue(JsonSchemaRemoteContentService.getInstance(project).hasInFlight(url))
    gate.complete(Unit)
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun testSafeModeFileInTrustedProjectDoesNotPrefetchRemoteSchema(): Unit = timeoutRunBlocking {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
    TrustedProjects.setProjectTrusted(project, true)
    val url = "https://example.test/safe-mode-attacker.json"
    val transport = CountingFailingTransport()
    val remoteService = installService(StatusCache(), transport)

    val outsideDir = Files.createTempDirectory("json-schema-widget-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val filePath = Files.writeString(outsideDir.resolve("external.json"), """{"${'$'}schema": "$url"}""")
      val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath)!!
      TrustedFiles.markExternallyOpened(virtualFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(virtualFile, project))

      val pendingState = readActionBlocking { JsonSchemaStatusWidget.pendingStateForTests(project, virtualFile, true) }
      assertEquals(JsonBundle.message("schema.widget.no.schema.label"), pendingState.text)
      assertFalse(remoteService.hasInFlight(url))
      assertEquals(0, transport.calls.get())

      val widgetState = readActionBlocking { JsonSchemaStatusWidget.widgetStateForTests(project, virtualFile) }
      assertEquals(JsonBundle.message("schema.widget.no.schema.label"), widgetState.text)
      assertFalse(remoteService.hasInFlight(url))
      assertEquals(0, transport.calls.get())
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun testSafeModeHasConflictsDoesNotFetchRemoteUserSchema(): Unit = timeoutRunBlocking {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
    TrustedProjects.setProjectTrusted(project, true)
    val remoteUrl = "https://example.test/safe-mode-conflict-user-schema.json"
    val cache = StatusCache(CachedSchema.Content(SchemaContent("""{"type": "object"}""".toByteArray())))
    val transport = CountingFailingTransport()
    val remoteService = installService(cache, transport)

    val outsideDir = Files.createTempDirectory("json-schema-widget-safe-mode-conflicts")
    val service = JsonSchemaService.Impl.get(project)
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val safeModePath = Files.writeString(outsideDir.resolve("external-conflict.json"), "{}")
      val safeModeFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(safeModePath)!!
      TrustedFiles.markExternallyOpened(safeModeFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(safeModeFile, project))

      val trustedFile = myFixture.addFileToProject("trusted-conflict.json", "{}").virtualFile
      assertTrue(TrustedFiles.isTrusted(trustedFile, project))

      val bundledOne = LightVirtualFile("bundled-one.schema.json", """{"type": "object"}""")
      val bundledTwo = LightVirtualFile("bundled-two.schema.json", """{"type": "object"}""")
      val factory = object : JsonSchemaProviderFactory, DumbAware {
        override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(
          bundledProvider("Bundled One", bundledOne, safeModeFile, trustedFile),
          bundledProvider("Bundled Two", bundledTwo, safeModeFile, trustedFile),
          object : JsonSchemaFileProvider {
            override fun isAvailable(file: VirtualFile): Boolean = file == safeModeFile || file == trustedFile
            override fun getName(): String = "Remote User Schema"
            override fun getSchemaFile(): VirtualFile? = null
            override fun getSchemaType(): SchemaType = SchemaType.userSchema
            override fun getRemoteSource(): String = remoteUrl
          },
        )
      }
      JsonSchemaProviderFactory.EP_NAME.point.registerExtension(factory, disposable)
      service.reset()

      val safeModeState = readActionBlocking { JsonSchemaStatusWidget.widgetStateForTests(project, safeModeFile) }
      assertEquals(JsonBundle.message("schema.widget.no.schema.label"), safeModeState.text)
      assertEquals(0, cache.lookupCalls.get())
      assertFalse(remoteService.hasInFlight(remoteUrl))
      assertEquals(0, transport.calls.get())

      val trustedState = readActionBlocking { JsonSchemaStatusWidget.widgetStateForTests(project, trustedFile) }
      assertTrue(cache.lookupCalls.get() > 0)
      assertFalse(trustedState.text == JsonBundle.message("schema.widget.no.schema.label"),
                  "Expected trusted file to resolve cached remote user schema in hasConflicts, got: ${trustedState.text}")
    }
    finally {
      service.reset()
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun testSafeModeFilePopupDoesNotLoadRemoteCatalog(): Unit = timeoutRunBlocking {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
    TrustedProjects.setProjectTrusted(project, true)
    val service = JsonSchemaService.Impl.get(project)
    val catalogLoads = AtomicInteger()
    service.catalogManager.registerTestCatalogLoader({
      catalogLoads.incrementAndGet()
      null
    }, disposable)

    val remoteOnlyProviderName = "Remote Only Popup Schema"
    val factory = object : JsonSchemaProviderFactory, DumbAware {
      override fun getProviders(project: Project): List<JsonSchemaFileProvider> = listOf(object : JsonSchemaFileProvider {
        override fun isAvailable(file: VirtualFile): Boolean = false
        override fun getName(): String = remoteOnlyProviderName
        override fun getSchemaFile(): VirtualFile? = null
        override fun getSchemaType(): SchemaType = SchemaType.userSchema
        override fun getRemoteSource(): String = "https://example.test/remote-only-popup.json"
      })
    }
    JsonSchemaProviderFactory.EP_NAME.point.registerExtension(factory, disposable)
    service.reset()

    val outsideDir = Files.createTempDirectory("json-schema-popup-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val filePath = Files.writeString(outsideDir.resolve("external.json"), "{}")
      val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath)!!
      TrustedFiles.markExternallyOpened(virtualFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(virtualFile, project))

      val step = readActionBlocking {
        JsonSchemaStatusPopup.createPopupStep(service, project, virtualFile, false)
      }

      assertEquals(0, catalogLoads.get())
      assertFalse(step.values.contains(JsonSchemaStatusPopup.LOAD_REMOTE))
      assertFalse(step.values.any { it.provider?.name == remoteOnlyProviderName })
    }
    finally {
      service.reset()
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun testSafeModeSchemaPropertyCompletionDoesNotLoadRemoteCatalog(): Unit = timeoutRunBlocking {
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
    TrustedProjects.setProjectTrusted(project, true)
    val service = JsonSchemaService.Impl.get(project)
    val catalogLoads = AtomicInteger()
    service.catalogManager.registerTestCatalogLoader({
      catalogLoads.incrementAndGet()
      null
    }, disposable)

    val text = """{"${'$'}schema": "${CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED}"}"""
    val outsideDir = Files.createTempDirectory("json-schema-completion-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val filePath = Files.writeString(outsideDir.resolve("external-completion.json"), text)
      val virtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(filePath)!!
      TrustedFiles.markExternallyOpened(virtualFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(virtualFile, project))

      readActionBlocking {
        val psiFile = PsiManager.getInstance(project).findFile(virtualFile)!!
        val valueLiteral = PsiTreeUtil.findChildrenOfType(psiFile, JsonStringLiteral::class.java)
          .single { it.value == CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED }
        val refs = JsonPointerReferenceProvider(true).getReferencesByElement(valueLiteral, ProcessingContext())
        assertTrue(refs.isNotEmpty())
        refs.forEach { it.variants }
      }
      assertEquals(0, catalogLoads.get())

      val trustedPsi = myFixture.addFileToProject("trusted-completion.json", text)
      assertTrue(TrustedFiles.isTrusted(trustedPsi.virtualFile, project))
      readActionBlocking {
        val valueLiteral = PsiTreeUtil.findChildrenOfType(trustedPsi, JsonStringLiteral::class.java)
          .single { it.value == CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED }
        val refs = JsonPointerReferenceProvider(true).getReferencesByElement(valueLiteral, ProcessingContext())
        assertTrue(refs.isNotEmpty())
        refs.forEach { it.variants }
      }
      assertTrue(catalogLoads.get() > 0)
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  private fun installService(
    cache: SchemaContentCache,
    transport: SchemaHttpTransport = GatedTransport(CompletableDeferred()),
  ): JsonSchemaRemoteContentService {
    setRemoteSchemaAccessAllowed(true, disposable)
    return replaceRemoteSchemaServices(project, scope, disposable, cache, transport)
  }

  private fun bundledProvider(
    providerName: String,
    schemaFile: VirtualFile,
    vararg targets: VirtualFile,
  ): JsonSchemaFileProvider = object : JsonSchemaFileProvider {
    override fun isAvailable(file: VirtualFile): Boolean = file in targets
    override fun getName(): String = providerName
    override fun getSchemaFile(): VirtualFile = schemaFile
    override fun getSchemaType(): SchemaType = SchemaType.embeddedSchema
  }

  private class StatusCache(private var cached: CachedSchema? = null) : SchemaContentCache {
    val lookupCalls = AtomicInteger()

    override fun read(url: SchemaUrl): CachedSchema? = cached

    override fun lookupFile(url: SchemaUrl): CachedFile? {
      lookupCalls.incrementAndGet()
      return when (val value = cached) {
        is CachedSchema.Content -> CachedFile.Available(LightVirtualFile("schema.json", String(value.content.bytes)), value.isStale)
        is CachedSchema.Unavailable -> CachedFile.Unavailable(value.code, value.message)
        null -> null
      }
    }

    override suspend fun write(url: SchemaUrl, result: DownloadResult) {
      when (result) {
        is DownloadResult.Success -> cached = CachedSchema.Content(result.content)
        is DownloadResult.Error -> cached = CachedSchema.Unavailable(result.code, result.message)
        else -> Unit
      }
    }
  }

  private class GatedTransport(private val gate: CompletableDeferred<Unit>) : SchemaHttpTransport {
    override suspend fun download(url: SchemaUrl): DownloadResult {
      gate.await()
      return DownloadResult.Success(SchemaContent(url.value.toByteArray()), null, null, url.value)
    }
  }

  private class CountingFailingTransport : SchemaHttpTransport {
    val calls = AtomicInteger()

    override suspend fun download(url: SchemaUrl): DownloadResult {
      calls.incrementAndGet()
      return DownloadResult.Failed(IOException("boom"))
    }
  }
}
