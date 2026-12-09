// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.wizard.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.project.Project
import org.jetbrains.annotations.ApiStatus

/**
 * Seeds a project that the New Project wizard created, before its first open. The created project is not open, so a
 * normal settings write there is dropped. A seeder stores a creation fact where the opened project finds it, for
 * example through the Settings v2 creation seed. The platform calls every seeder once per created project, also when
 * the open then attaches the directory to a workspace. A failed seeder is logged, and the creation goes on.
 *
 * Register in `com.intellij.newProjectSeeder`.
 */
@ApiStatus.Internal
@ApiStatus.OverrideOnly
interface NewProjectSeeder {
  /**
   * Seeds [newProject], which is created and not open yet.
   *
   * @param creatorModule the plugin content module that declares the wizard of the builder, or `null` for a wizard of
   *   the platform itself
   */
  suspend fun seed(newProject: Project, creatorModule: PluginDescriptor?)

  @ApiStatus.Internal
  companion object {
    val EP_NAME: ExtensionPointName<NewProjectSeeder> = ExtensionPointName("com.intellij.newProjectSeeder")
  }
}
