// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.platform.settings.v2.impl.AppTeamLayerPort
import com.intellij.platform.settings.v2.impl.JsonSettingsCodec
import com.intellij.platform.settings.v2.impl.SettingsVaultImpl
import com.intellij.platform.settings.v2.impl.providers.AppLayerService
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks the port that gives the team layer of the application to Settings Sync, through the real application
 * layer and its `app.settings.json`. The port reads the layer, replaces it in one step, and reports its changes.
 *
 * The tests of the module share one application, so the layer can hold the values of other tests. A test here
 * changes and checks only its own keys.
 */
@TestApplication
class SettingsAppTeamLayerPortTest {
  companion object {
    private val first = SettingsKey("test.appTeamLayerPort.first", default = "def")
    private val second = SettingsKey("test.appTeamLayerPort.second", default = "def")
    private val environmental = SettingsKey("test.appTeamLayerPort.environmental", default = "def", locality = KeyLocality.ENVIRONMENTAL)
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val app = SettingsContext.app()
  private val port get() = AppTeamLayerPort.getInstance()
  private val vault get() = SettingsVault.getInstance()
  private val optionsDir get() = Path.of(PathManager.getOptionsPath())
  private val teamConfig get() = optionsDir.resolve(AppLayerService.FILE_NAME)

  /**
   * Clears the configs of the application layer and waits until the vault has seen each change of the team config.
   * A change of a config reaches the vault only when a VFS refresh sees it, as a push from the watcher of the layer.
   * Such a late push replaces a value that a test keeps only in the model. The refreshes of one config run in order.
   * So when the vault shows the value of a new file, and then the default after its deletion, no push is left.
   */
  @BeforeEach
  fun settleApplicationLayer(): Unit = runBlocking {
    clearApplicationConfigs()
    vault.reload(app)

    Files.createDirectories(optionsDir)
    Files.writeString(teamConfig, """{"${first.identity}": "settling"}""")
    refreshInVfs(teamConfig)
    awaitEquals("settling") { first[app] }

    clearApplicationConfigs()
    awaitEquals("def") { first[app] }
  }

  @AfterEach
  fun clearApplicationLayer(): Unit = runBlocking {
    vault.flush(app)
    clearApplicationConfigs()
    vault.reload(app)
  }

  /** Deletes the configs of the application layer, and makes the VFS see each deletion. */
  private fun clearApplicationConfigs() {
    for (name in localityConfigNames(AppLayerService.FILE_NAME)) {
      val config = optionsDir.resolve(name)
      Files.deleteIfExists(config)
      refreshInVfs(config)
    }
  }

  /**
   * Makes the VFS see the current state of [path]: a new file, a new content or a deletion. A lookup alone is not
   * sufficient, because it does not refresh a file that the VFS already knows.
   */
  private fun refreshInVfs(path: Path) {
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)?.refresh(false, false)
  }

  @Test
  fun `read returns the stored values of the team layer only`(): Unit = runBlocking {
    first[app] = "team"
    environmental[app] = "machine"

    val layer = port.read()

    assertEquals(StringValue("team"), layer[first])
    assertNull(layer[second])
    assertNull(layer[environmental])
  }

  @Test
  fun `update replaces the layer, and the file gets the new values`(): Unit = runBlocking {
    first[app] = "old"

    val updated = port.update { layer -> layer.with(first, "new").with(second, "added") }

    assertEquals(listOf("new", "added"), listOf(first[app], second[app]))
    assertSame(updated, port.read())
    vault.flush(app)
    assertEquals(listOf(StringValue("new"), StringValue("added")), listOf(storedValue(first), storedValue(second)))
  }

  @Test
  fun `update removes a value, and the key resolves its default`(): Unit = runBlocking {
    first[app] = "stored"
    second[app] = "kept"

    port.update { layer -> MapValue(layer.values - first.identity) }

    assertEquals(listOf("def", "kept"), listOf(first[app], second[app]))
    vault.flush(app)
    assertEquals(listOf(null, StringValue("kept")), listOf(storedValue(first), storedValue(second)))
  }

  @Test
  fun `update keeps a write whose save is pending`(): Unit = runBlocking {
    first[app] = "pending"

    port.update { layer -> layer.with(second, "updated") }

    assertEquals(listOf("pending", "updated"), listOf(first[app], second[app]))
    vault.flush(app)
    assertEquals(listOf(StringValue("pending"), StringValue("updated")), listOf(storedValue(first), storedValue(second)))
  }

  @Test
  fun `update waits during a reload and sees a file change`() = timeoutRunBlocking {
    first[app] = "before reload"
    vault.flush(app)
    val provider = GatedKindLayerProvider(APPLICATION_KINDS, second)
    registerGatedProvider(disposable, provider)
    val gate = provider.closeGate()
    val reloadJob = launch { vault.reload(app) }
    try {
      provider.awaitRequests(2)
      val pushHandled = async(start = CoroutineStart.UNDISPATCHED) {
        (vault as SettingsVaultImpl).modelChangedSignal.first()
      }
      Files.writeString(teamConfig, """{"${first.identity}": "file edit"}""")
      refreshInVfs(teamConfig)
      pushHandled.await()
      assertEquals("before reload", first[app])

      var layerAtTransform: MapValue? = null
      val update = async {
        port.update { layer ->
          layerAtTransform = layer
          layer.with(second, "updated")
        }
      }
      yield()
      assertFalse(update.isCompleted)

      gate.complete(Unit)
      reloadJob.join()
      val updatedLayer = update.await()
      assertEquals(StringValue("file edit"), layerAtTransform?.get(first))
      assertEquals(StringValue("file edit"), updatedLayer[first])
      assertEquals("updated", second[app])
    }
    finally {
      gate.complete(Unit)
      reloadJob.join()
    }
  }

  @Test
  fun `update fires the listener of a changed key`(): Unit = runBlocking {
    val calls = AtomicInteger()
    first.addListener(disposable, app) { _, _ -> calls.incrementAndGet() }

    port.update { layer -> layer.with(first, "listened") }

    assertEquals(1, calls.get())
  }

  @Test
  fun `a transform that throws leaves the layer as it was`(): Unit = runBlocking {
    first[app] = "stays"
    val before = port.read()

    assertThrows<IllegalStateException> { runBlocking { port.update { error("the transform fails") } } }

    assertSame(before, port.read())
    assertEquals("stays", first[app])
  }

  @Test
  fun `the change listener fires for a write of a key, for an edit of the file and for an update`(): Unit = runBlocking {
    val calls = AtomicInteger()
    port.addChangeListener(disposable) { calls.incrementAndGet() }

    first[app] = "written"
    assertEquals(1, calls.get())

    vault.flush(app)
    Files.writeString(teamConfig, """{"${first.identity}": "edited"}""")
    refreshInVfs(teamConfig)
    awaitEquals("edited") { first[app] }
    // The listener runs after the model swap, so a reader can see the edit before the call.
    awaitEquals(true) { calls.get() >= 2 }
    val callsAfterEdit = calls.get()

    port.update { layer -> layer.with(first, "updated") }
    assertEquals(callsAfterEdit + 1, calls.get())
  }

  @Test
  fun `the change listener does not fire when the layer stays the same`(): Unit = runBlocking {
    first[app] = "same"
    val calls = AtomicInteger()
    port.addChangeListener(disposable) { calls.incrementAndGet() }

    port.update { layer -> layer }
    port.update { layer -> layer.with(first, "same") }
    environmental[app] = "machine"

    assertEquals(0, calls.get())
  }

  @Test
  fun `a disposed change listener does not fire`(): Unit = runBlocking {
    val calls = AtomicInteger()
    val registration = Disposer.newDisposable(disposable)
    port.addChangeListener(registration) { calls.incrementAndGet() }
    Disposer.dispose(registration)

    first[app] = "after the disposal"

    assertEquals(0, calls.get())
  }

  private fun <T> MapValue.with(key: SettingsKey<T>, value: T): MapValue =
    MapValue(values + (key.identity to key.serializer.serialize(value)))

  private fun storedValue(key: SettingsKey<*>): SettingsValue? = JsonSettingsCodec.decode(Files.readString(teamConfig)).values[key.identity]
}
