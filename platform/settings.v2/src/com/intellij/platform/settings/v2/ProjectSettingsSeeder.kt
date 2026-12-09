// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2

// @spec ../../../../../../spec/settings-writes.spec.md

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus.Internal

/**
 * Seeds the settings of [newProject], a created project that is not open yet (ADR 0146F1).
 *
 * The New Project wizard creates a project and configures it before the platform opens it. A normal write there is
 * dropped, because the project is not open (ADR 0155). The seed writes the environmental project file of the project
 * instead, `<basePath>/.jetbrains/project.settings.env.json`, through the file code of the project layer. The first
 * open of a project on that directory then loads the seeded values, also after an IDE restart, and also when an
 * attach opens another instance on the directory.
 *
 * The seed merges the [seed] entries into the stored file and writes the file before it returns. It is dropped with
 * a warning when the project has no base path, when a project with the same base path is open, or when the stored
 * file does not parse. For an open project, write at its context instead.
 *
 * ```
 * seedProjectSettings(newProject) {
 *   store(ENABLED_TECHNOLOGIES, get(ENABLED_TECHNOLOGIES) + (id to true))
 * }
 * ```
 */
@Internal
suspend fun seedProjectSettings(newProject: Project, seed: SettingsSeed.() -> Unit) {
  service<ProjectSettingsSeeder>().seed(newProject, seed)
}

/**
 * Backs [seedProjectSettings], which holds the contract. This interface is in the API module, so the entry point can
 * reach it. `ProjectSettingsSeederImpl` in `intellij.platform.settings.v2.shared` implements it as an application
 * service.
 */
@Internal
interface ProjectSettingsSeeder {
  suspend fun seed(newProject: Project, seed: SettingsSeed.() -> Unit)
}

/** Collects the entries of one [seedProjectSettings] call. */
@Internal
interface SettingsSeed {
  /**
   * Returns the value of [key] in the seed: the value a [store] of this seed staged, else the stored file value, else
   * the default of the key. A malformed stored value gives the default, as a read does.
   *
   * @throws IllegalArgumentException when [key] is a [SettingsMapKey] or a slotted key, which the seed does not support
   */
  fun <T> get(key: SettingsKey<T>): T

  /**
   * Stages [value] for [key]. The seed stores it in any case, as [SettingsKey.store] does: a project that is not open
   * resolves no project layer, so a compare with the read value has no base (ADR 0146F1).
   *
   * @throws IllegalArgumentException when [key] is a [SettingsMapKey] or a slotted key, which the seed does not
   *   support, when the [locality][SettingsKey.locality] of [key] rejects the environmental layer, or when the
   *   [contextFilter][SettingsKey.contextFilter] of [key] rejects the project context
   * @throws ReadOnlySettingsException when [key] is [readonly][SettingsKey.readonly]
   * @throws SettingsValidationException when [value] fails the [validator][SettingsKey.validator]
   */
  fun <T> store(key: SettingsKey<T>, value: T)
}
