// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.jsonSchema.impl

import com.intellij.ide.TrustedFiles
import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readActionBlocking
import com.intellij.openapi.util.io.NioFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.impl.VfsRootAccess
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightModuleFixture
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.TrustedProjectsTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.RegistryKey
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.jetbrains.jsonSchema.ide.JsonSchemaService
import com.jetbrains.jsonSchema.impl.light.nodes.JsonSchemaObjectStorage
import com.jetbrains.jsonSchema.remote.http.CachedFile
import com.jetbrains.jsonSchema.remote.http.CachedSchema
import com.jetbrains.jsonSchema.remote.http.DownloadResult
import com.jetbrains.jsonSchema.remote.http.SchemaContent
import com.jetbrains.jsonSchema.remote.http.SchemaContentCache
import com.jetbrains.jsonSchema.remote.http.SchemaHttpTransport
import com.jetbrains.jsonSchema.remote.http.SchemaUrl
import com.jetbrains.jsonSchema.remote.http.replaceRemoteSchemaServices
import com.jetbrains.jsonSchema.remote.http.setRemoteSchemaAccessAllowed
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger

@TestApplication
class JsonSchemaVocabularyTrustTest {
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
    TrustedProjectsTestUtil.enableTrustedProjectsCheck(disposable)
  }

  @AfterEach
  fun tearDown() {
    TrustedProjects.setProjectTrusted(project, true)
    if (::scope.isInitialized) scope.cancel()
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `remote vocabulary is not resolved for a safe-mode schema file in a trusted project`(): Unit = timeoutRunBlocking {
    TrustedProjects.setProjectTrusted(project, true)
    val cache = CountingSchemaCache(cached = null)
    val transport = CountingFailingTransport()
    setRemoteSchemaAccessAllowed(true, disposable)
    val remoteService = replaceRemoteSchemaServices(project, scope, disposable, cache, transport)

    val outsideDir = Files.createTempDirectory("json-schema-vocab-safe-mode")
    try {
      VfsRootAccess.allowRootAccess(disposable, outsideDir.toString())
      val schemaPath = Files.writeString(outsideDir.resolve("safe-mode-vocab.schema.json"), VOCABULARY_SCHEMA)
      val schemaFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(schemaPath)!!
      TrustedFiles.markExternallyOpened(schemaFile)
      assertTrue(TrustedProjects.isProjectTrusted(project))
      assertFalse(TrustedFiles.isTrusted(schemaFile, project))

      val resolved = readActionBlocking {
        val service = JsonSchemaService.Impl.get(project)
        val rootSchema = JsonSchemaObjectStorage.getInstance(project).getOrComputeSchemaRootObject(schemaFile)!!
        rootSchema.resolveRefSchema(service)
      }

      assertNull(resolved)
      assertEquals(0, cache.lookupCalls.get())
      assertFalse(remoteService.hasInFlight(REMOTE_VOCAB_URL))
      assertEquals(0, transport.calls.get())
    }
    finally {
      NioFiles.deleteRecursively(outsideDir)
    }
  }

  @Test
  @RegistryKey(key = TrustedFiles.SAFE_MODE_REGISTRY_KEY, value = "true")
  fun `remote vocabulary resolves for a trusted schema file`(): Unit = timeoutRunBlocking {
    TrustedProjects.setProjectTrusted(project, true)
    val vocabContent = """{"title": "$VOCAB_TITLE"}"""
    val cache = CountingSchemaCache(CachedSchema.Content(SchemaContent(vocabContent.toByteArray())))
    val transport = CountingFailingTransport()
    setRemoteSchemaAccessAllowed(true, disposable)
    replaceRemoteSchemaServices(project, scope, disposable, cache, transport)

    val schemaPsi = myFixture.addFileToProject("trusted-vocab.schema.json", VOCABULARY_SCHEMA)
    assertTrue(TrustedFiles.isTrusted(schemaPsi.virtualFile, project))

    val resolved = readActionBlocking {
      val service = JsonSchemaService.Impl.get(project)
      val rootSchema = JsonSchemaObjectStorage.getInstance(project).getOrComputeSchemaRootObject(schemaPsi.virtualFile)!!
      rootSchema.resolveRefSchema(service)
    }

    assertNotNull(resolved)
    assertEquals(VOCAB_TITLE, resolved!!.title)
    assertTrue(cache.lookupCalls.get() > 0)
  }

  private class CountingSchemaCache(private val cached: CachedSchema?) : SchemaContentCache {
    val lookupCalls = AtomicInteger()

    override fun read(url: SchemaUrl): CachedSchema? = cached

    override fun lookupFile(url: SchemaUrl): CachedFile? {
      lookupCalls.incrementAndGet()
      return when (cached) {
        is CachedSchema.Content -> CachedFile.Available(LightVirtualFile("vocab.json", String(cached.content.bytes)), cached.isStale)
        is CachedSchema.Unavailable -> CachedFile.Unavailable(cached.code, cached.message)
        null -> null
      }
    }

    override suspend fun write(url: SchemaUrl, result: DownloadResult) = Unit
  }

  private class CountingFailingTransport : SchemaHttpTransport {
    val calls = AtomicInteger()

    override suspend fun download(url: SchemaUrl): DownloadResult {
      calls.incrementAndGet()
      return DownloadResult.Failed(IOException("unexpected transport call"))
    }
  }
}

private const val REMOTE_VOCAB_URL = "https://example.test/vocab/custom"
private const val VOCAB_TITLE = "Custom Remote Vocabulary"
private const val VOCABULARY_SCHEMA = """{
  "${'$'}schema": "https://json-schema.org/draft/2020-12/schema",
  "${'$'}vocabulary": {
    "$REMOTE_VOCAB_URL": true
  },
  "${'$'}ref": "vocab/custom"
}"""
