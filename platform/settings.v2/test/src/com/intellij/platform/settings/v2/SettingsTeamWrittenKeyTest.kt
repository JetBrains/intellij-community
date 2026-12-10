// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.readAction
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files

/**
 * Checks a [KeyLocality.TEAM_WRITTEN] key (ADR 0159O3). It reads as a [KeyLocality.SHAREABLE] key: the local layer
 * wins over the team layer, and the team-editing mode ([EDIT_TEAM_LAYER]) turns the local layers off. A write lands
 * only in a team layer. It never puts or removes a value in a local layer.
 *
 * Most cases go through the real file layer provider of a directory, which offers every locality. The provider creates
 * a config only on its first write (ADR 0152), so the one file that exists shows where the write landed. The case of
 * a context with no team layer masks the providers with a [TestLayerProvider].
 *
 * Each test starts with the switch off at the project, so the tests are order-independent within the shared project
 * of this class.
 */
@TestApplication
class SettingsTeamWrittenKeyTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()

    private val teamWrittenKey = SettingsKey("test.twk.key", default = "def", locality = KeyLocality.TEAM_WRITTEN)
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
  fun `a team-written key resolves its local layer over its team layer`(): Unit = runBlocking {
    val dir = createSeededDirectory(sourceRoot, project, "twk-read", teamAndLocalConfigs())
    val dirCtx = readAction { SettingsContext.file(dir, project) }

    assertEquals("local", teamWrittenKey[dirCtx])
    assertEquals(listOf("team", "local"), teamWrittenKey.values(dirCtx))
  }

  @Test
  fun `with the switch on, a team-written key resolves from no local layer`(): Unit = runBlocking {
    val dir = createSeededDirectory(sourceRoot, project, "twk-switch-read", teamAndLocalConfigs())
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    assertEquals("local", teamWrittenKey[dirCtx])

    EDIT_TEAM_LAYER[projectContext] = true
    assertEquals("team", teamWrittenKey[dirCtx])
    assertEquals(listOf("team"), teamWrittenKey.values(dirCtx))

    EDIT_TEAM_LAYER[projectContext] = false
    assertEquals("local", teamWrittenKey[dirCtx])
  }

  @Test
  fun `a team-written write lands in the team config of a directory`(): Unit = runBlocking {
    val dir = createDirectory(sourceRoot, "twk-write")
    val dirCtx = readAction { SettingsContext.file(dir, project) }

    teamWrittenKey[dirCtx] = "written"
    assertEquals("written", teamWrittenKey[dirCtx])

    awaitConfigContains(dir, LayerLocality.TEAM, "written")
    // Pins the plain name of file-layers.spec.md. The other asserts derive it from FileLayerService.CONFIG_FILE.
    assertTrue(Files.exists(dir.toNioPath().resolve(".jetbrains.json")))
    assertNull(readConfigOrNull(dir, LayerLocality.LOCAL))
    assertNull(readConfigOrNull(dir, LayerLocality.ENVIRONMENTAL))
  }

  @Test
  fun `a team-written write lands in the team layer while the local layer holds a value of the key`(): Unit = runBlocking {
    val dir = createSeededDirectory(sourceRoot, project, "twk-write-over-local", teamAndLocalConfigs())
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    assertEquals("local", teamWrittenKey[dirCtx])
    val localConfig = readConfigOrNull(dir, LayerLocality.LOCAL)

    teamWrittenKey[dirCtx] = "written"

    assertEquals("local", teamWrittenKey[dirCtx])  // the local value still hides the team value
    assertEquals(listOf("written", "local"), teamWrittenKey.values(dirCtx))
    awaitConfigContains(dir, LayerLocality.TEAM, "written")
    assertEquals(localConfig, readConfigOrNull(dir, LayerLocality.LOCAL))
  }

  @Test
  fun `a team-written write of the team value leaves a hand-written local value untouched`(): Unit = runBlocking {
    // A shareable write of the team value drops the local value (SettingsWriteIfDiffersFileLayerTest).
    val dir = createSeededDirectory(sourceRoot, project, "twk-write-team-value", teamAndLocalConfigs())
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    assertEquals("local", teamWrittenKey[dirCtx])
    val localConfig = readConfigOrNull(dir, LayerLocality.LOCAL)

    teamWrittenKey[dirCtx] = "team"
    SettingsVault.getInstance().flush(dirCtx)

    assertEquals("local", teamWrittenKey[dirCtx])
    assertEquals(listOf("team", "local"), teamWrittenKey.values(dirCtx))
    assertEquals(localConfig, readConfigOrNull(dir, LayerLocality.LOCAL))
  }

  @Test
  fun `with the switch on, a team-written write lands in the team config`(): Unit = runBlocking {
    val dir = createSeededDirectory(sourceRoot, project, "twk-switch-write", mapOf(LayerLocality.LOCAL to valueConfig(teamWrittenKey, "local")))
    val dirCtx = readAction { SettingsContext.file(dir, project) }
    val localConfig = readConfigOrNull(dir, LayerLocality.LOCAL)
    EDIT_TEAM_LAYER[projectContext] = true

    teamWrittenKey[dirCtx] = "written"
    assertEquals("written", teamWrittenKey[dirCtx])

    awaitConfigContains(dir, LayerLocality.TEAM, "written")
    assertEquals(localConfig, readConfigOrNull(dir, LayerLocality.LOCAL))
  }

  @Test
  fun `a team-written write goes to the team layer of the wider context when its context offers only a local layer`(): Unit = runBlocking {
    SettingsVault.getInstance().awaitReady(projectContext)
    val teamAtAppOnly = TestLayerProvider(localitiesAt = {
      if (it.kind == SettingsContextKind.APPLICATION) setOf(LayerLocality.TEAM) else setOf(LayerLocality.LOCAL)
    })
    // No event, so the vault keeps the layers of the real providers. A read and a write see only the masked list.
    ExtensionTestUtil.maskExtensions(LayerProvider.EP_NAME, listOf(teamAtAppOnly), disposable, fireEvents = false)
    val appContext = SettingsContext.app()

    teamWrittenKey[projectContext] = "written"
    assertEquals("written", teamWrittenKey[projectContext])
    SettingsVault.getInstance().flush(appContext)

    assertEquals(StringValue("written"), teamAtAppOnly.saved(appContext, LayerLocality.TEAM)?.get(teamWrittenKey))
    assertNull(teamAtAppOnly.saved(projectContext, LayerLocality.LOCAL))
  }

  private fun teamAndLocalConfigs(): Map<LayerLocality, String> =
    mapOf(LayerLocality.TEAM to valueConfig(teamWrittenKey, "team"), LayerLocality.LOCAL to valueConfig(teamWrittenKey, "local"))
}
