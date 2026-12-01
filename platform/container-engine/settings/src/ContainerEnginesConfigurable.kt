// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings

import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.platform.containerEngine.EngineConnectionList
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import javax.swing.JComponent

/** The parent of the coroutine scope of each open Container Engines page. The platform cancels it when the module unloads. */
@Service(Service.Level.APP)
internal class ContainerEngineSettingsScope(val scope: CoroutineScope)

/**
 * The application settings page Container Engines. It shows the saved engine connections of each access environment,
 * so it does not depend on the open project.
 *
 * The page starts the discovery when it opens, and cancels it when the platform disposes the page.
 */
internal class ContainerEnginesConfigurable : Configurable, Configurable.NoScroll {
  private var page: ContainerEnginesPage? = null
  private var pageScope: CoroutineScope? = null

  override fun getDisplayName(): String = ContainerEngineSettingsBundle.message("configurable.display.name")

  override fun createComponent(): JComponent {
    val store = EngineConnectionList.getInstanceOrNull() as MutableEngineConnectionList
    val scope = service<ContainerEngineSettingsScope>().scope.childScope("Container Engines settings page", Dispatchers.Default)
    val page = ContainerEnginesPage(store, scope)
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
}
