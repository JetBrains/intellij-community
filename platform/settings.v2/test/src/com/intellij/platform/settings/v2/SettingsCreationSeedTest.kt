// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.platform.settings.v2.SettingsValue.BooleanValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.SettingsValue.StringValue
import com.intellij.platform.settings.v2.impl.providers.JsonConfigFile
import com.intellij.platform.settings.v2.impl.providers.ProjectLayerService
import com.intellij.platform.settings.v2.impl.providers.localityFileName
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

/**
 * Pins the creation seed (ADR 0146F1). The seed writes the environmental project file of a project that is created
 * and not open yet, before the call returns. Each test creates its own project instance on its own directory, as the
 * New Project wizard does, and never opens it. The load test then opens a project on the seeded directory with no
 * startup activities and runs the first reload itself.
 */
@TestApplication
class SettingsCreationSeedTest {
  companion object {
    private val envKey = SettingsKey("test.seed.env", default = "def", locality = KeyLocality.ENVIRONMENTAL)
    private val mapKey = SettingsKey<Map<String, Boolean>>("test.seed.map", default = emptyMap(),
                                                           serializer = BooleanSerializer.mapOf(),
                                                           locality = KeyLocality.ENVIRONMENTAL)
    private val shareKey = SettingsKey("test.seed.share", default = "def")  // SHAREABLE
    private val appOnlyKey = SettingsKey("test.seed.appOnly", default = "def", locality = KeyLocality.ENVIRONMENTAL,
                                         contextFilter = SettingsContextFilters.APP_ONLY)
    private val readonlyKey = SettingsKey("test.seed.readonly", default = "def", readonly = true,
                                          locality = KeyLocality.ENVIRONMENTAL)
    private val validatedKey = SettingsKey("test.seed.validated", default = "ok", locality = KeyLocality.ENVIRONMENTAL,
                                           validator = { if (it == "bad") "is bad" else null })
    private val discriminator = SettingsKey("test.seed.current", default = "dev", locality = KeyLocality.ENVIRONMENTAL)
    private val slots = SettingsMapKey("test.seed.slots", discriminatorKey = discriminator)
    private val slottedKey = SettingsKey("test.seed.slotted", default = "def", storageKey = slots,
                                         locality = KeyLocality.ENVIRONMENTAL)
  }

  @Test
  fun `the seed writes the environmental project file before it returns`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { project ->
      seedProjectSettings(project) { store(envKey, "seeded") }

      assertEquals(StringValue("seeded"), storedEntries(path)[envKey.identity])
    }
  }

  @Test
  fun `the seed merges into the stored file and keeps the other entries`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { project ->
      writeEnvFile(path, MapValue.wrapOwned(mapOf(
        "kept.entry" to StringValue("kept"),
        mapKey.identity to MapValue.wrapOwned(mapOf("a" to BooleanValue(true))),
      )))

      seedProjectSettings(project) { store(mapKey, get(mapKey) + ("b" to true)) }

      val entries = storedEntries(path)
      assertEquals(StringValue("kept"), entries["kept.entry"])
      assertEquals(MapValue.wrapOwned(mapOf("a" to BooleanValue(true), "b" to BooleanValue(true))),
                   entries[mapKey.identity])
    }
  }

  @Test
  fun `the seed stores a value in any case, also the default`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { project ->
      seedProjectSettings(project) { store(envKey, "def") }

      assertEquals(StringValue("def"), storedEntries(path)[envKey.identity])
    }
  }

  @Test
  fun `a seed of a project with no base path is dropped with a warning`(): Unit = runBlocking {
    val project = ProjectManager.getInstance().defaultProject
    assertNull(project.basePath)

    val (_, warnings) = collectingWarnings { seedProjectSettings(project) { store(envKey, "seeded") } }

    assertTrue(warnings.any { "base path" in it }) { "the drop is logged: $warnings" }
  }

  @Test
  fun `a seed of a directory with an open project is dropped with a warning`(@TempDir path: Path): Unit = runBlocking {
    val open = ProjectManagerEx.getInstanceEx().openProjectAsync(path, testOpenOptions())!!
    try {
      val (_, warnings) = collectingWarnings { seedProjectSettings(open) { store(envKey, "seeded") } }

      assertTrue(warnings.any { "is open" in it }) { "the drop is logged: $warnings" }
      assertNull(storedEntries(path)[envKey.identity])
    }
    finally {
      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(open, save = false)
    }
  }

  @Test
  fun `a seed over a malformed stored file is dropped and keeps the content`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { project ->
      val file = envFile(path)
      Files.createDirectories(file.parent)
      Files.writeString(file, "not json {")

      val (_, warnings) = collectingWarnings { seedProjectSettings(project) { store(envKey, "seeded") } }

      assertTrue(warnings.any { "malformed" in it }) { "the drop is logged: $warnings" }
      assertEquals("not json {", Files.readString(file))
    }
  }

  @Test
  fun `a seed rejects a key that the environmental layer or the project context does not accept, and a slotted key`(
    @TempDir path: Path,
  ): Unit = runBlocking {
    withCreatedProject(path) { project ->
      assertThrows<IllegalArgumentException> { runBlocking { seedProjectSettings(project) { store(shareKey, "seeded") } } }
      assertThrows<IllegalArgumentException> { runBlocking { seedProjectSettings(project) { store(appOnlyKey, "seeded") } } }
      assertThrows<IllegalArgumentException> { runBlocking { seedProjectSettings(project) { store(slottedKey, "seeded") } } }
      assertThrows<IllegalArgumentException> { runBlocking { seedProjectSettings(project) { get(slots) } } }
      assertFalse(Files.exists(envFile(path)))
    }
  }

  @Test
  fun `a seed of a read-only key or an invalid value fails and writes nothing`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { project ->
      assertThrows<ReadOnlySettingsException> {
        runBlocking {
          seedProjectSettings(project) {
            store(envKey, "staged")
            store(readonlyKey, "seeded")
          }
        }
      }
      assertThrows<SettingsValidationException> { runBlocking { seedProjectSettings(project) { store(validatedKey, "bad") } } }
      assertFalse(Files.exists(envFile(path)))
    }
  }

  @Test
  fun `the first load of a project on the directory installs the seeded values`(@TempDir path: Path): Unit = runBlocking {
    withCreatedProject(path) { created ->
      seedProjectSettings(created) { store(envKey, "seeded") }
    }

    val opened = ProjectManagerEx.getInstanceEx().openProjectAsync(path, testOpenOptions())!!
    try {
      val context = SettingsContext.project(opened)
      SettingsVault.getInstance().reload(context)

      assertEquals("seeded", envKey[context])
    }
    finally {
      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(opened, save = false)
    }
  }

  /** Creates a project at [path] without opening it, as the New Project wizard does, and closes it after [test]. */
  private suspend fun withCreatedProject(path: Path, test: suspend (Project) -> Unit) {
    val project = ProjectManagerEx.getInstanceEx().newProjectAsync(path, testOpenOptions())
    try {
      assertFalse(project.isOpen)
      test(project)
    }
    finally {
      ProjectManagerEx.getInstanceEx().forceCloseProjectAsync(project, save = false)
    }
  }

  /** Opens and creates with no startup activities, so no reload covers the project and the test drives the load itself. */
  private fun testOpenOptions() = createTestOpenProjectOptions(runPostStartUpActivities = false)

  private fun envFile(path: Path): Path =
    path.resolve(ProjectLayerService.CONFIG_DIR)
      .resolve(localityFileName(ProjectLayerService.FILE_NAME, LayerLocality.ENVIRONMENTAL))

  /** Returns the entries of the environmental project file of [path], or an empty map when the file is absent. */
  private fun storedEntries(path: Path): Map<String, SettingsValue> = JsonConfigFile.read(envFile(path)).values

  /** Writes [content] as the environmental project file of [path], as a stored file of an earlier session. */
  private fun writeEnvFile(path: Path, content: MapValue) {
    JsonConfigFile.write(envFile(path), content)
  }
}
