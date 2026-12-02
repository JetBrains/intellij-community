// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.platform.containerEngine.EngineProviderId
import com.intellij.platform.containerEngine.settings.shared.AccessEnvironmentDto
import com.intellij.ui.dsl.builder.Panel
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus

/**
 * The editor of the connection parameters of one engine provider on the Container Engines settings page.
 *
 * Register one implementation for each provider ID. A provider without an editor has no provider section on the page.
 * Only first-party code registers an editor.
 */
@ApiStatus.Internal
interface EngineParameterEditor {
  val providerId: EngineProviderId

  /**
   * Adds the rows of the provider section to [panel] and returns the section.
   *
   * The page disables [panel] for a detected candidate and enables it when the user adds the candidate.
   * So an editor sets its own conditions with `enabledIf`, and never sets `isEnabled` of a component directly.
   */
  fun createSection(panel: Panel, context: EngineParameterContext): EngineParameterSection

  companion object {
    val EP_NAME: ExtensionPointName<EngineParameterEditor> =
      ExtensionPointName("com.intellij.platform.containerEngine.settings.parameterEditor")

    /** Returns the editor of the engine provider with the ID [providerId], or null when no editor has this ID. */
    fun find(providerId: String): EngineParameterEditor? = EP_NAME.extensionList.firstOrNull { it.providerId.value == providerId }
  }
}

/**
 * The input of [EngineParameterEditor.createSection].
 *
 * @property accessEnvironment the access environment of the connection. A path in the section is a path in this environment.
 * The section runs the CLI in it through [com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi].
 * @property parameters the connection parameters when the section opens.
 * @property scope the scope for background work of the section, for example a listing of the CLI.
 * The page cancels it when the section goes away.
 * @property onChanged the section calls it on the UI thread after each change of [EngineParameterSection.parameters] by the user.
 */
@ApiStatus.Internal
class EngineParameterContext(
  val accessEnvironment: AccessEnvironmentDto,
  val parameters: Map<String, String>,
  val scope: CoroutineScope,
  val onChanged: () -> Unit,
)

/** The rows of one provider section. */
@ApiStatus.Internal
fun interface EngineParameterSection {
  /** Returns the connection parameters that the rows show now. Call it on the UI thread. */
  fun parameters(): Map<String, String>
}
