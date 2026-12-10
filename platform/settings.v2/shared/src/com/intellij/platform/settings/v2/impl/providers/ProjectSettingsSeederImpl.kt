// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl.providers

// @spec ../../../../../../../../../spec/settings-writes.spec.md

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.settings.v2.LayerLocality
import com.intellij.platform.settings.v2.ProjectSettingsSeeder
import com.intellij.platform.settings.v2.ReadOnlySettingsException
import com.intellij.platform.settings.v2.SettingsKey
import com.intellij.platform.settings.v2.SettingsMapKey
import com.intellij.platform.settings.v2.SettingsSeed
import com.intellij.platform.settings.v2.SettingsValidationException
import com.intellij.platform.settings.v2.SettingsValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.impl.ProjectSettingsContext
import com.intellij.platform.settings.v2.impl.SettingsDecodingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.nio.file.Path

/**
 * Implements the creation seed (ADR 0146F1). It merges the staged entries into the environmental project file of the
 * project, `<basePath>/.jetbrains/project.settings.env.json`, and writes the file through [JsonConfigFile], as
 * [ProjectLayerService] does. The project is not open, so no vault state exists for it, and the first reload of a
 * project on the directory installs the written file.
 */
internal class ProjectSettingsSeederImpl : ProjectSettingsSeeder {
  override suspend fun seed(newProject: Project, seed: SettingsSeed.() -> Unit) {
    val basePath = newProject.basePath
    if (basePath == null) {
      LOG.warn("Dropping the seed of '${newProject.name}': the project has no base path")
      return
    }
    val openProject = ProjectManager.getInstance().openProjects.firstOrNull { it.basePath == basePath }
    if (openProject != null) {
      LOG.warn("Dropping the seed of '${newProject.name}': the project '${openProject.name}' is open on '$basePath'. " +
               "Write at the context of the open project instead.")
      return
    }
    val file = Path.of(basePath, ProjectLayerService.CONFIG_DIR,
                       localityFileName(ProjectLayerService.FILE_NAME, LayerLocality.ENVIRONMENTAL))
    withContext(Dispatchers.IO) {
      val stored = try {
        JsonConfigFile.read(file)
      }
      catch (e: SettingsDecodingException) {
        LOG.warn("Dropping the seed of '${newProject.name}': the stored settings in '$file' are malformed", e)
        return@withContext
      }
      val builder = SeedBuilder(ProjectSettingsContext(newProject), stored.values)
      builder.seed()
      val merged = builder.merged() ?: return@withContext
      JsonConfigFile.write(file, merged)
    }
  }

  private companion object {
    private val LOG = logger<ProjectSettingsSeederImpl>()
  }
}

/** Collects the staged entries of one seed over the [stored] file entries. [SettingsSeed] holds the contract. */
private class SeedBuilder(
  private val context: ProjectSettingsContext,
  private val stored: Map<String, SettingsValue>,
) : SettingsSeed {
  private val staged = LinkedHashMap<String, SettingsValue>()

  override fun <T> get(key: SettingsKey<T>): T {
    requirePlain(key)
    val raw = staged[key.identity] ?: stored[key.identity] ?: return key.default(context)
    return try {
      key.serializer.deserialize(raw)
    }
    catch (e: IllegalArgumentException) {
      LOG.warn("Ignoring malformed stored value for settings key '${key.identity}'.", e)
      key.default(context)
    }
  }

  override fun <T> store(key: SettingsKey<T>, value: T) {
    requirePlain(key)
    if (key.readonly) throw ReadOnlySettingsException(key)
    require(key.locality.isWritableTo(LayerLocality.ENVIRONMENTAL)) {
      "Settings key '${key.identity}' does not accept the environmental layer, the only layer a seed writes."
    }
    require(key.contextFilter(context)) {
      "The context filter of settings key '${key.identity}' rejects the project context '${context.identity}'."
    }
    key.validate(value)?.let { throw SettingsValidationException(key, value, it) }
    staged[key.identity] = key.serializer.serialize(value)
  }

  /** Returns the stored entries with the staged entries merged in, or `null` when the seed staged nothing. */
  fun merged(): MapValue? = if (staged.isEmpty()) null else MapValue.wrapOwned(stored + staged)

  private fun requirePlain(key: SettingsKey<*>) {
    require(key !is SettingsMapKey) { "Settings key '${key.identity}' is a map key, which holds slots and is never seeded directly." }
    require(key.storageKey == null) { "Settings key '${key.identity}' is slotted, which a seed does not support." }
  }

  private companion object {
    private val LOG = logger<SeedBuilder>()
  }
}
