// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

/**
 * Checks the [setIfUnset][SettingsMutationBuilder.setIfUnset] entry of a batch (ADR 00PYHB). It stores its value only
 * when no layer that the key reads stores a value of the key, and only when the key reads another value.
 *
 * The tests use one in-memory [TestLayerProvider] per test, which takes a write at every context. So
 * [SettingsKey.values] shows each layer that holds a value, and [TestLayerProvider.saveAttempts] counts the saves.
 */
@TestApplication
class SettingsSetIfUnsetTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val provider = TestLayerProvider()
  private val app = SettingsContext.app()

  @BeforeEach
  fun mask() {
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(provider), disposable)
  }

  @Test
  fun `an unset key gets a value that differs from its default`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.unset", default = "def")

    app.mutate().setIfUnset(key, "imported").apply()

    assertEquals(listOf("imported"), key.values(app))
  }

  @Test
  fun `an unset key does not get its default`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.default", default = "def")

    app.mutate().setIfUnset(key, "def").apply()

    assertEquals(emptyList<String>(), key.values(app))
    assertEquals(0, provider.saveAttempts.get())
  }

  @Test
  fun `a key with a stored value keeps it`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.stored", default = "def")
    key[app] = "user"

    app.mutate().setIfUnset(key, "imported").apply()

    assertEquals(listOf("user"), key.values(app))
  }

  @Test
  fun `a key keeps the value that a wider context of the chain stores`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.inherited", default = "def")
    val projectContext = SettingsContext.project(projectFixture.get())
    key[app] = "user"

    projectContext.mutate().setIfUnset(key, "imported").apply()

    assertEquals(listOf("user"), key.values(projectContext), "only the application layer holds a value")
  }

  @Test
  fun `a stored value that does not parse counts as a stored value`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.malformed", default = 5)
    val malformed = StringValue("not a number")
    provider.put(app, key.identity, malformed)
    awaitEquals(malformed) { key.resolveRaw(app) }

    app.mutate().setIfUnset(key, 7).apply()

    assertEquals(malformed, key.resolveRaw(app), "the entry does not write over the stored value")
    assertEquals(5, key[app])
  }

  @Test
  fun `a batch stores only into the unset keys`(): Unit = runBlocking {
    val firstEmpty = SettingsKey("test.setIfUnset.batch.firstEmpty", default = "def")
    val stored = SettingsKey("test.setIfUnset.batch.stored", default = "def")
    val secondEmpty = SettingsKey("test.setIfUnset.batch.secondEmpty", default = 0)
    stored[app] = "user"

    app.mutate()
      .setIfUnset(firstEmpty, "imported")
      .setIfUnset(stored, "imported")
      .setIfUnset(secondEmpty, 3)
      .apply()

    assertEquals(listOf("imported"), firstEmpty.values(app))
    assertEquals(listOf("user"), stored.values(app))
    assertEquals(listOf(3), secondEmpty.values(app))
  }

  @Test
  fun `the entry fails on a read-only key`(): Unit = runBlocking {
    val key = SettingsKey("test.setIfUnset.readonly", default = "def", readonly = true)

    assertThrows<ReadOnlySettingsException> { app.mutate().setIfUnset(key, "imported").apply() }
  }
}
