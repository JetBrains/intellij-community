// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionChangesDto
import com.intellij.platform.containerEngine.settings.shared.EngineConnectionDto
import com.intellij.platform.containerEngine.settings.shared.EngineSaveResultDto
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import javax.swing.JComponent

private val LOG = logger<ContainerEngineSettingsScope>()

/**
 * The parent of the coroutine scope of each open Container Engines page.
 * The platform cancels [scope] when the module unloads.
 */
@Service(Service.Level.APP)
internal class ContainerEngineSettingsScope(val scope: CoroutineScope)

/**
 * Saves [changes] through [save] and returns the saved engine connections of the store.
 *
 * @throws ConfigurationException with the text to show when the store refuses the changes or when the call fails.
 * The log gets the exception of a failed call.
 */
@Throws(ConfigurationException::class)
internal suspend fun saveChanges(
  changes: EngineConnectionChanges,
  save: suspend (EngineConnectionChangesDto) -> EngineSaveResultDto,
): List<EngineConnectionDto> {
  val result = try {
    save(changes.toDto())
  }
  catch (e: Throwable) {
    rethrowControlFlowException(e)
    LOG.warn("The store did not save the engine connections", e)
    throw ConfigurationException(ContainerEngineSettingsBundle.message("error.save.failed"))
  }
  return when (result) {
    is EngineSaveResultDto.Saved -> result.connections
    is EngineSaveResultDto.Failed -> throw ConfigurationException(saveProblemText(result.problem))
  }
}

/**
 * The application settings page Container Engines. It shows the saved engine connections of each access environment,
 * so it does not depend on the open project.
 *
 * The page starts the discovery when it opens, and cancels it when the platform disposes the page.
 * [apply] waits for the save under a modal progress. A refused save throws [ConfigurationException], and the page stays modified.
 */
internal class ContainerEnginesConfigurable : Configurable, Configurable.NoScroll {
  private var page: ContainerEnginesPage? = null
  private var pageScope: CoroutineScope? = null

  override fun getDisplayName(): String = ContainerEngineSettingsBundle.message("configurable.display.name")

  override fun createComponent(): JComponent {
    val settingsScope = service<ContainerEngineSettingsScope>()
    val scope = settingsScope.scope.childScope("Container Engines settings page", Dispatchers.Default)
    val page = ContainerEnginesPage(scope)
    this.page = page
    pageScope = scope
    page.start()
    return page.component
  }

  override fun isModified(): Boolean = page?.isModified == true

  @Throws(ConfigurationException::class)
  override fun apply() {
    page?.apply()
  }

  override fun reset() {
    page?.reset()
  }

  override fun disposeUIResources() {
    pageScope?.cancel()
    pageScope = null
    page = null
  }

  companion object {
    /** The ID of the page in the `applicationConfigurable` registration. */
    const val ID: String = "containerEngines"
  }
}
