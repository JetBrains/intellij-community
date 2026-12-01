// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.settings.v2.impl.providers.FileLayerService
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pins the [EDIT_TEAM_LAYER] switch through the real file layer provider (ADR 00OB5G). While the switch is on, a
 * [KeyLocality.SHAREABLE] key uses no local layer: a read, a write and a slot operation skip each one, and the local
 * config stays as it is. A plain write lands in the team config. A [KeyLocality.ENVIRONMENTAL] key does not depend on
 * the switch. The tests set the switch at the **project** context, because the key takes only the application and the
 * project. A directory read or write finds it up its context chain. The file provider creates a config only on its
 * first write (ADR 0152). So the one file that exists shows where the write landed, and no file is created before to
 * hide it.
 *
 * Each test starts with the switch off at the project, so the tests are order-independent within the shared project
 * of this class.
 */
@TestApplication
class SettingsTeamEditingModeTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()

    private val shareKey = SettingsKey("test.tem.share", default = "def")
    private val envKey = SettingsKey("test.tem.env", default = "def", locality = KeyLocality.ENVIRONMENTAL)

    private val current = SettingsKey("test.tem.current", default = "dev")
    private val data = SettingsMapKey("test.tem.data", discriminatorKey = current)
    private val style = SettingsKey("test.tem.style", default = "none", storageKey = data)
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val project get() = projectFixture.get()
  private val projectContext get() = SettingsContext.project(project)
  private val sourceRoot get() = sourceRootFixture.get().virtualFile

  @BeforeEach
  fun turnTheSwitchOff(): Unit = runBlocking {
    EDIT_TEAM_LAYER[projectContext] = false
  }

  @Test
  fun `with the switch off, a shareable write lands in the local config`(): Unit = runBlocking {
    val dir = directory("tem-off")
    val dirCtx = readAction { SettingsContext.file(dir, project) }

    shareKey[dirCtx] = "written"
    assertEquals("written", shareKey[dirCtx])

    awaitConfigContains(dir, LayerLocality.LOCAL, "written")  // the first write created the local config
    assertNull(readConfigOrNull(dir, LayerLocality.TEAM))     // and no team config was created
  }

  @Test
  fun `with the switch on, a shareable write lands in the team config`(): Unit = runBlocking {
    val dir = directory("tem-on")
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    EDIT_TEAM_LAYER[projectContext] = true

    shareKey[dirCtx] = "written"
    assertEquals("written", shareKey[dirCtx])

    awaitConfigContains(dir, LayerLocality.TEAM, "written")   // the first write created the team config instead
    assertNull(readConfigOrNull(dir, LayerLocality.LOCAL))    // and no local config was created
  }

  @Test
  fun `with the switch on, a shareable key reads its team value over its local value`(): Unit = runBlocking {
    val dir = seededDirectory("tem-read", mapOf(LayerLocality.TEAM to valueConfig(shareKey, "team"), LayerLocality.LOCAL to valueConfig(shareKey, "local")))
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    assertEquals("local", shareKey[dirCtx])
    val localConfig = readConfigOrNull(dir, LayerLocality.LOCAL)

    EDIT_TEAM_LAYER[projectContext] = true
    assertEquals("team", shareKey[dirCtx])
    assertEquals(listOf("team"), shareKey.values(dirCtx))

    EDIT_TEAM_LAYER[projectContext] = false
    assertEquals("local", shareKey[dirCtx])
    assertEquals(localConfig, readConfigOrNull(dir, LayerLocality.LOCAL))
  }

  @Test
  fun `with the switch on, a read skips the local layers of every context of its chain`(): Unit = runBlocking {
    val child = VfsTestUtil.createFile(sourceRoot, "tem-chain/child/anchor.txt").parent
    val parent = child.parent
    seedConfig(parent, LayerLocality.TEAM, valueConfig(shareKey, "parent team"))
    seedConfig(parent, LayerLocality.LOCAL, valueConfig(shareKey, "parent local"))
    seedConfig(child, LayerLocality.LOCAL, valueConfig(shareKey, "child local"))
    SettingsVault.getInstance().reload(readAction { SettingsContext.file(parent, project) })
    val childCtx = readAction { SettingsContext.file(child, project) }
    assertEquals("child local", shareKey[childCtx])

    EDIT_TEAM_LAYER[projectContext] = true

    assertEquals("parent team", shareKey[childCtx])
  }

  @Test
  fun `with the switch on and no team layer, a shareable write fails and does not fall back to the local layer`(): Unit = runBlocking {
    val appContext = SettingsContext.app()
    SettingsVault.getInstance().awaitReady(appContext)
    // No event, so the vault keeps the layers of the real providers. A read and a write see only the masked list.
    val localAndEnvironmentalOnly = TestLayerProvider(localitiesAt = { setOf(LayerLocality.LOCAL, LayerLocality.ENVIRONMENTAL) })
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(localAndEnvironmentalOnly), disposable, fireEvents = false)
    localAndEnvironmentalOnly.seed(appContext, shareKey, "local", LayerLocality.LOCAL)
    awaitEquals("local") { shareKey[appContext] }

    EDIT_TEAM_LAYER[appContext] = true
    val failure = runCatching { shareKey.set(appContext, "written") }.exceptionOrNull()
    EDIT_TEAM_LAYER[appContext] = false

    assertInstanceOf(IllegalStateException::class.java, failure)
    assertEquals("local", shareKey[appContext])
    SettingsVault.getInstance().flush(appContext)
    assertNull(localAndEnvironmentalOnly.saved(appContext, LayerLocality.LOCAL))
  }

  @Test
  fun `an environmental key resolves the same value in both states of the switch`(): Unit = runBlocking {
    val dir = seededDirectory("tem-env", mapOf(LayerLocality.ENVIRONMENTAL to valueConfig(envKey, "env")))
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    assertEquals("env", envKey[dirCtx])

    EDIT_TEAM_LAYER[projectContext] = true
    assertEquals("env", envKey[dirCtx])

    EDIT_TEAM_LAYER[projectContext] = false
    assertEquals("env", envKey[dirCtx])
  }

  @Test
  fun `a switch toggle fires a contextual listener only on a value change, and fires a key-only listener`(): Unit = runBlocking {
    val overridden = seededDirectory("tem-listen-local", mapOf(LayerLocality.TEAM to valueConfig(shareKey, "team"), LayerLocality.LOCAL to valueConfig(shareKey, "local")))
    val teamOnly = seededDirectory("tem-listen-team", mapOf(LayerLocality.TEAM to valueConfig(shareKey, "team")))
    val overriddenCtx = readAction { SettingsContext.file(overridden, project) }
    val teamOnlyCtx = readAction { SettingsContext.file(teamOnly, project) }
    val overriddenFires = AtomicInteger()
    val teamOnlyFires = AtomicInteger()
    val keyOnlyFires = AtomicInteger()
    shareKey.addListener(disposable, overriddenCtx) { _, _ -> overriddenFires.incrementAndGet() }
    shareKey.addListener(disposable, teamOnlyCtx) { _, _ -> teamOnlyFires.incrementAndGet() }
    shareKey.addListener(disposable) { _, _ -> keyOnlyFires.incrementAndGet() }

    EDIT_TEAM_LAYER[projectContext] = true
    awaitEquals(1) { overriddenFires.get() }
    awaitEquals(1) { keyOnlyFires.get() }

    EDIT_TEAM_LAYER[projectContext] = false
    awaitEquals(2) { overriddenFires.get() }
    awaitEquals(2) { keyOnlyFires.get() }
    assertEquals(0, teamOnlyFires.get())  // the same swaps delivered the other notifications
  }

  @Test
  fun `a switch toggle back to off fires a contextual listener again with the local value`(): Unit = runBlocking {
    val dir = seededDirectory("tem-listen-back", mapOf(LayerLocality.TEAM to valueConfig(shareKey, "team"), LayerLocality.LOCAL to valueConfig(shareKey, "local")))
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    val seen = CopyOnWriteArrayList<String>()
    shareKey.addListener(disposable, dirCtx) { _, context -> seen.add(shareKey[context]) }

    EDIT_TEAM_LAYER[projectContext] = true
    awaitEquals(listOf("team")) { seen.toList() }

    EDIT_TEAM_LAYER[projectContext] = false
    awaitEquals(listOf("team", "local")) { seen.toList() }
    assertEquals("local", shareKey[dirCtx])
  }

  @Test
  fun `a batch that turns the switch on routes its shareable write by the switch state before the batch`(): Unit = runBlocking {
    val dir = directory("tem-batch")
    val dirCtx = readAction { SettingsContext.file(dir, project) }

    dirCtx.mutate()
      .set(EDIT_TEAM_LAYER, true, context = projectContext)
      .set(shareKey, "written")
      .apply()

    assertEquals(true, EDIT_TEAM_LAYER[projectContext])
    awaitConfigContains(dir, LayerLocality.LOCAL, "written")  // the switch was off before the batch
    assertNull(readConfigOrNull(dir, LayerLocality.TEAM))
  }

  @Test
  fun `with the switch on, a slot operation leaves the local config untouched`(): Unit = runBlocking {
    val dir = seededDirectory("tem-slot", LayerLocality.entries.associateWith { slotConfig(it.name) })
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    val localConfig = readConfigOrNull(dir, LayerLocality.LOCAL)
    EDIT_TEAM_LAYER[projectContext] = true

    data.renameSlot(dirCtx, "dev", "dev2")
    SettingsVault.getInstance().flush(dirCtx)

    awaitConfigContains(dir, LayerLocality.TEAM, "dev2")
    awaitConfigContains(dir, LayerLocality.ENVIRONMENTAL, "dev2")
    assertEquals(localConfig, readConfigOrNull(dir, LayerLocality.LOCAL))
  }

  /** Creates a fresh directory under the source root through an anchor file, so each test owns its config. */
  private fun directory(name: String): VirtualFile = VfsTestUtil.createFile(sourceRoot, "$name/anchor.txt").parent

  /**
   * Creates a fresh directory with the [configs] of its localities, and reloads it into the vault.
   *
   * @param configs the JSON text of the config of each locality
   */
  private suspend fun seededDirectory(name: String, configs: Map<LayerLocality, String>): VirtualFile {
    val dir = directory(name)
    for ((locality, json) in configs) seedConfig(dir, locality, json)
    SettingsVault.getInstance().reload(readAction { SettingsContext.file(dir, project) })
    return dir
  }

  private fun seedConfig(dir: VirtualFile, locality: LayerLocality, json: String) {
    VfsTestUtil.createFile(dir, localityConfigName(FileLayerService.CONFIG_FILE, locality), json)
  }

  private fun valueConfig(key: SettingsKey<String>, value: String): String = """{"${key.identity}": "$value"}"""

  /** Returns a config whose `dev` slot of [data] holds [styleValue], so the layers of the localities differ. */
  private fun slotConfig(styleValue: String): String = """{"${data.identity}": {"dev": {"${style.identity}": "$styleValue"}}}"""
}
