// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.drainUncaughtExceptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Checks the asynchronous writes, [setAsync] and [SettingsMutationBuilder.applyAsync]. The vault
 * applies them one by one, in the order of the calls, and [SettingsVault.flush] waits for them (ADR 00O7S2). So a test
 * awaits a write through a flush, not through a poll.
 *
 * A test that must see a write wait holds a reload of the application with a [GatedKindLayerProvider]. A write waits
 * until its context is ready (ADR 0063), so the queued write stays pending until the test opens the gate.
 */
@TestApplication
class SettingsAsyncWriteTest {
  @TestDisposable
  private lateinit var disposable: Disposable

  private val vault get() = SettingsVault.getInstance()

  @Test
  fun `an asynchronous write returns on the EDT before it applies, and a flush lands it`(): Unit = runBlocking {
    val key = SettingsKey("test.async.returns", default = "def")
    holdAppReload(key) { releaseReload ->
      withContext(Dispatchers.EDT) { key.setAsync("written") }

      assertEquals("def", key.getValue(), "the write waits for the held reload")
      releaseReload()
    }
    vault.flush(SettingsContext.app())

    assertEquals("written", key.getValue())
  }

  @Test
  fun `quick asynchronous writes of one key land in the order of the calls`(): Unit = runBlocking {
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(TestLayerProvider()), disposable)
    val app = SettingsContext.app()
    val key = SettingsKey("test.async.order", default = "def")
    val seen = CopyOnWriteArrayList<String>()
    key.addListener(disposable, app) { _, ctx -> seen.add(key[ctx]) }
    val values = List(100) { "v$it" }

    values.forEach { key.setAsync(it) }
    vault.flush(app)

    assertEquals("v99", key[app])
    assertEquals(values, seen.toList(), "each write lands after the write of the call before it")
  }

  @Test
  fun `an asynchronous batch stays atomic`(): Unit = runBlocking {
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(TestLayerProvider()), disposable)
    val app = SettingsContext.app()
    val a = SettingsKey("test.async.batch.a", default = "da")
    val b = SettingsKey("test.async.batch.b", default = "db")
    val seen = CopyOnWriteArrayList<Pair<String, String>>()
    a.addListener(disposable, app) { _, ctx -> seen.add(a[ctx] to b[ctx]) }
    b.addListener(disposable, app) { _, ctx -> seen.add(a[ctx] to b[ctx]) }

    app.mutate().set(a, "A").set(b, "B").applyAsync()
    vault.flush(app)

    assertEquals(setOf("A" to "B"), seen.toSet(), "a listener of the batch saw a part of it")
  }

  @Test
  fun `a failed asynchronous write is logged and the next write still applies`(): Unit = runBlocking {
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(TestLayerProvider()), disposable)
    val app = SettingsContext.app()
    val readonly = SettingsKey("test.async.failed.readonly", default = "d", readonly = true)
    val next = SettingsKey("test.async.failed.next", default = "d")

    val (_, errors) = collectingErrors {
      readonly.setAsync("rejected")
      next.setAsync("written")
      vault.flush(app)
    }

    assertEquals(1, errors.size, "the failed write is logged once: $errors")
    // The scope of the vault also passes the failure to the uncaught exception handler of the thread.
    assertEquals(1, drainUncaughtExceptions { it is ReadOnlySettingsException }.size)
    assertEquals("d", readonly[app])
    assertEquals("written", next[app])
  }

  @Test
  fun `a flush waits for the asynchronous writes queued before it`(): Unit = runBlocking {
    val key = SettingsKey("test.async.flush", default = "def")
    holdAppReload(key) { releaseReload ->
      key.setAsync("written")
      val flushJob = launch { vault.flush(SettingsContext.app()) }
      delay(200)
      assertTrue(flushJob.isActive, "the flush waits behind the held write")

      releaseReload()
      flushJob.join()
      assertEquals("written", key.getValue(), "the flush returns after the queued write")
    }
  }

  /**
   * Masks the providers with one [GatedKindLayerProvider] of the application, which takes the writes. Then runs a
   * reload of the application that waits at the gate of the provider, and runs [block] while it waits. So the
   * application context is dirty, and a write there waits.
   *
   * @param block gets the function that opens the gate. The gate also opens when [block] returns or throws.
   */
  private suspend fun holdAppReload(key: SettingsKey<String>, block: suspend (releaseReload: () -> Unit) -> Unit) {
    val provider = GatedKindLayerProvider(APPLICATION_KINDS, key)
    maskWithGatedProviders(disposable, provider)
    val gate = provider.closeGate()
    coroutineScope {
      val reloadJob = launch { vault.reload(SettingsContext.app()) }
      try {
        provider.awaitRequests(2)
        block { gate.complete(Unit) }
      }
      finally {
        gate.complete(Unit)
      }
      reloadJob.join()
    }
  }
}
