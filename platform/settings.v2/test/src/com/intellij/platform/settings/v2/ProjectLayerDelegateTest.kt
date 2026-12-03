// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.Disposable
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.impl.providers.ProjectLayerService
import com.intellij.platform.settings.v2.impl.providers.SupersedingProjectLayerProviderDelegate
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.registerOrReplaceServiceInstance
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.milliseconds

/**
 * Pins the delegate of the project layer (ADR 00SB2Z). With a [SupersedingProjectLayerProviderDelegate] registered for a
 * project, the project layer provider takes its layers from that service and gives it the writes. It reads, writes and
 * watches no project config file then.
 */
@TestApplication
class ProjectLayerDelegateTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private val key = SettingsKey("test.projectLayerDelegate.value", default = "def")

    /** Holds how long a test waits to see that something does not happen. */
    private val QUIET_PERIOD = 500.milliseconds
  }

  @TestDisposable
  private lateinit var disposable: Disposable

  private val project get() = projectFixture.get()
  private val projectContext get() = SettingsContext.project(project)
  private val vault get() = SettingsVault.getInstance()
  private val configDir: Path get() = Path.of(project.basePath!!, ProjectLayerService.CONFIG_DIR)
  private val teamConfig: Path get() = configDir.resolve(ProjectLayerService.FILE_NAME)

  @Test
  fun `with a superseding delegate the project layer skips the load and the write of the config files`(): Unit = runBlocking {
    Files.createDirectories(configDir)
    Files.writeString(teamConfig, """{ "${key.name}": "file value" }""")
    vault.reload(projectContext)
    assertEquals("file value", key[projectContext])
    val configsBefore = configFiles()

    val delegate = RecordingProjectLayerDelegate()
    supersedeProjectLayer(delegate)
    vault.reload(projectContext)
    assertEquals("def", key[projectContext])  // the reload asked the delegate, not the file

    key[projectContext] = "written"
    vault.flush(projectContext)

    assertEquals("written", key[projectContext])  // the write stays in the model
    assertFalse(delegate.writtenStorageContexts.isEmpty())
    assertEquals(configsBefore, configFiles())  // no config file changed
  }

  @Test
  fun `a save that is pending when a superseding delegate is registered goes to that delegate`(): Unit = runBlocking {
    Files.createDirectories(configDir)
    Files.writeString(teamConfig, """{ "${key.name}": "file value" }""")
    vault.reload(projectContext)
    val configsBefore = configFiles()

    key[projectContext] = "pending"  // the vault saves it after its debounce, so the save is pending now
    val delegate = RecordingProjectLayerDelegate()
    supersedeProjectLayer(delegate)
    vault.flush(projectContext)

    assertFalse(delegate.writtenStorageContexts.isEmpty())  // the pending save went to the superseding delegate
    assertEquals(configsBefore, configFiles())  // no config file changed
  }

  @Test
  fun `with a superseding delegate an edit of a config file pushes nothing`(): Unit = runBlocking {
    Files.createDirectories(configDir)
    Files.writeString(teamConfig, """{ "${key.name}": "file value" }""")
    vault.reload(projectContext)  // the file-based project layer and its watcher exist before the delegate arrives
    assertEquals("file value", key[projectContext])
    editTeamConfig("edited before")
    awaitEquals("edited before") { key[projectContext] }  // the watcher pushes an edit while the files are the source

    supersedeProjectLayer(RecordingProjectLayerDelegate())
    vault.reload(projectContext)
    assertEquals("def", key[projectContext])
    editTeamConfig("edited after")
    delay(QUIET_PERIOD)

    assertEquals("def", key[projectContext])  // the watcher of the project config file pushed nothing
  }

  /** Writes [value] of the key into the team config file and refreshes the file, as the native watcher does. */
  private fun editTeamConfig(value: String) {
    Files.writeString(teamConfig, """{ "${key.name}": "$value" }""")
    VirtualFileManager.getInstance().refreshAndFindFileByNioPath(teamConfig)!!.refresh(false, false)
  }

  /** Registers [delegate] as the [SupersedingProjectLayerProviderDelegate] of the project until the test ends. */
  private fun supersedeProjectLayer(delegate: SupersedingProjectLayerProviderDelegate) {
    project.registerOrReplaceServiceInstance(SupersedingProjectLayerProviderDelegate::class.java, delegate, disposable)
  }

  /** Returns the content of each config file of the project layer, by its name. */
  private fun configFiles(): Map<String, String> =
    Files.list(configDir).use { files -> files.toList().associate { it.fileName.toString() to Files.readString(it) } }

  /** Gives no layers, takes a write at each locality, and records the storage context of each write. Stores nothing. */
  private class RecordingProjectLayerDelegate : SupersedingProjectLayerProviderDelegate {
    val writtenStorageContexts: MutableList<SettingsContext> = CopyOnWriteArrayList()

    override fun availableLocalities(context: SettingsContext): Set<LayerLocality> = LayerLocality.entries.toSet()

    override suspend fun requestData(scopeContext: SettingsContext): List<LayerData> = emptyList()

    override suspend fun writeData(
      storageContext: SettingsContext,
      locality: LayerLocality,
      slices: Map<SettingsContext, MapValue>,
    ): SaveResult {
      writtenStorageContexts.add(storageContext)
      return SaveResult.SAVED
    }
  }
}
