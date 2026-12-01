// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.util.concurrent.atomic.AtomicInteger

/**
 * Checks what a write stores (ADR 00OKD4). A plain write stores its value only when the key reads another value at
 * the context of the write, at the moment when the vault applies the write. [SettingsKey.store] and the
 * [store][SettingsMutationBuilder.store] entry of a batch store the value in any case.
 *
 * The tests use one in-memory [TestLayerProvider] per test, which takes a write at every context. So
 * [SettingsKey.values] shows each layer that holds a value, and [TestLayerProvider.saveAttempts] counts the saves.
 */
@TestApplication
class SettingsWriteIfDiffersTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val provider = TestLayerProvider()
  private val app = SettingsContext.app()
  private val vault get() = SettingsVault.getInstance()

  @BeforeEach
  fun mask() {
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(provider), disposable)
  }

  @Test
  fun `a write of the value that the key reads changes no layer, saves nothing and fires no listener`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.same", default = "def")
    key[app] = "stored"
    vault.flush(app)
    val savesBefore = provider.saveAttempts.get()
    val contextualFires = AtomicInteger()
    val keyOnlyFires = AtomicInteger()
    key.addListener(disposable, app) { _, _ -> contextualFires.incrementAndGet() }
    key.addListener(disposable) { _, _ -> keyOnlyFires.incrementAndGet() }

    key[app] = "stored"
    vault.flush(app)

    assertEquals(listOf("stored"), key.values(app))
    assertEquals(savesBefore, provider.saveAttempts.get(), "a skipped write schedules no save")
    assertEquals(0, contextualFires.get())
    assertEquals(0, keyOnlyFires.get())
  }

  @Test
  fun `a write of the default stores nothing when no layer holds a value`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.default", default = "def")

    key[app] = "def"
    vault.flush(app)

    assertEquals(emptyList<String>(), key.values(app))
    assertEquals(0, provider.saveAttempts.get())
  }

  @Test
  fun `a write at a project of the value that the application holds stores nothing at the project`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.inherited", default = "def")
    val projectContext = SettingsContext.project(projectFixture.get())
    key[app] = "inherited"

    key[projectContext] = "inherited"

    assertEquals(listOf("inherited"), key.values(projectContext), "only the application layer holds the value")
  }

  @Test
  fun `each set entry of a batch is checked on its own, against the values before the batch`(): Unit = runBlocking {
    val changed = SettingsKey("test.writeIfDiffers.batchChanged", default = 5)
    val unchanged = SettingsKey("test.writeIfDiffers.batchUnchanged", default = "def")

    app.mutate().set(changed, 1).set(unchanged, "def").apply()

    assertEquals(listOf(1), changed.values(app), "the entry with a new value is stored")
    assertEquals(emptyList<String>(), unchanged.values(app), "the entry with the value that the key reads is skipped")
  }

  @Test
  fun `an asynchronous write is checked at its turn, not at the call`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.async", default = 5)
    key[app] = 0

    key.setAsync(app, 1)
    key.setAsync(app, 0)
    vault.flush(app)

    assertEquals(0, key[app], "the second write compares with the value of the first one, not with the stored 0")
  }

  @Test
  fun `a skipped write of a read-only key still fails`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.readonly", default = "def", readonly = true)

    assertThrows<ReadOnlySettingsException> { key[app] = "def" }
  }

  @Test
  fun `a skipped write of an invalid value still fails`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.invalid", default = "def", validator = { if (it == "bad") "bad value" else null })
    provider.seed(app, key, "bad")
    awaitEquals("bad") { key[app] }

    assertThrows<SettingsValidationException> { key[app] = "bad" }
  }

  @Test
  fun `a skipped write of a slotted key with no pinned slot still fails`(): Unit = runBlocking {
    val discriminator = SettingsKey("test.writeIfDiffers.slot.current", default = "first")
    val mapKey = SettingsMapKey("test.writeIfDiffers.slot.data", discriminator)
    val child = SettingsKey("test.writeIfDiffers.slot.child", default = "def", storageKey = mapKey)

    assertThrows<UnpinnedDiscriminatorException> { child[app] = "def" }
  }

  @Test
  fun `a skipped write of a map key still fails`(): Unit = runBlocking {
    val discriminator = SettingsKey("test.writeIfDiffers.direct.current", default = "first")
    val mapKey = SettingsMapKey("test.writeIfDiffers.direct.data", discriminator)

    assertThrows<IllegalArgumentException> { mapKey[app] = SettingsValue.EMPTY_MAP }
  }

  @Test
  fun `a store of the default stores it and fires a contextual listener`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.store", default = "def")
    val fires = AtomicInteger()
    key.addListener(disposable, app) { _, _ -> fires.incrementAndGet() }

    key.store(app, "def")

    assertEquals(listOf("def"), key.values(app))
    assertEquals(1, fires.get())  // a synchronous write delivers its listeners before returning
  }

  @Test
  fun `a store entry of a batch stores the default and fires a contextual listener`(): Unit = runBlocking {
    val key = SettingsKey("test.writeIfDiffers.batchStore", default = "def")
    val fires = AtomicInteger()
    key.addListener(disposable, app) { _, _ -> fires.incrementAndGet() }

    app.mutate().store(key, "def").apply()

    assertEquals(listOf("def"), key.values(app))
    assertEquals(1, fires.get())  // a synchronous write delivers its listeners before returning
  }
}
