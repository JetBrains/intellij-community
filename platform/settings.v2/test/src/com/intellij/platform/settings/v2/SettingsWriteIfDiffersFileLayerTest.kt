// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.application.readAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.settings.v2.impl.providers.FileLayerService
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * Checks the removal of a stored value by a plain write through the real file layer provider (ADR 00OKD4). The
 * removal of [SettingsWriteIfDiffersTest] is checked here across the team and the local config of one directory. It
 * is a class of its own, because [SettingsWriteIfDiffersTest] replaces every layer provider with a test provider.
 */
@TestApplication
class SettingsWriteIfDiffersFileLayerTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
    private val moduleFixture = projectFixture.moduleFixture()
    private val sourceRootFixture = moduleFixture.sourceRootFixture()

    private val key = SettingsKey("test.writeIfDiffersFileLayer.key", default = "def")
  }

  private val project get() = projectFixture.get()
  private val sourceRoot get() = sourceRootFixture.get().virtualFile

  @Test
  fun `a write of the team value over a local value drops the local value and keeps the team config`(): Unit = runBlocking {
    val dir = VfsTestUtil.createFile(sourceRoot, "drop-local/anchor.txt").parent
    seedConfig(dir, LayerLocality.TEAM, "team")
    seedConfig(dir, LayerLocality.LOCAL, "local")
    val dirContext = readAction { SettingsContext.file(dir, project) }
    SettingsVault.getInstance().reload(dirContext)
    assertEquals("local", key[dirContext])
    val teamConfig = readConfigOrNull(dir, LayerLocality.TEAM)

    key[dirContext] = "team"

    assertEquals(listOf("team"), key.values(dirContext), "only the team layer holds the value")
    assertEquals("team", key[dirContext])
    awaitConfigLacks(dir, LayerLocality.LOCAL, "local")
    assertEquals(teamConfig, readConfigOrNull(dir, LayerLocality.TEAM))
  }

  private fun seedConfig(dir: VirtualFile, locality: LayerLocality, value: String) {
    VfsTestUtil.createFile(dir, localityConfigName(FileLayerService.CONFIG_FILE, locality), """{"${key.identity}": "$value"}""")
  }
}
