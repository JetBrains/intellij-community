// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("RetrievingService")

package com.intellij.ide.ui.laf

import com.intellij.ide.plugins.DynamicPluginListener
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.ui.LafManager
import com.intellij.ide.ui.UIThemeProvider
import com.intellij.idea.AppMode
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceIfCreated
import com.intellij.openapi.editor.colors.EditorColorsManager
import com.intellij.openapi.editor.colors.impl.BundledColorSchemeEPName
import com.intellij.openapi.extensions.ExtensionPointListener
import com.intellij.openapi.extensions.PluginDescriptor
import com.intellij.openapi.extensions.PluginId
import com.intellij.util.concurrency.annotations.RequiresEdt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.jetbrains.annotations.VisibleForTesting
import java.util.concurrent.atomic.AtomicBoolean

private class LafAndEditorColorSchemeDynamicPluginListener : DynamicPluginListener {
  override fun beforePluginsLoaded() {
    forceLafDynamicPluginManagerCreation()
  }

  override fun pluginsLoaded() {
    service<LafDynamicPluginManager>().pluginsLoaded()
  }

  override fun beforePluginsUnloaded() {
    service<LafDynamicPluginManager>().beforePluginsUnloaded(serviceIfCreated<LafManager>()?.currentUIThemeLookAndFeel?.id)
  }

  override fun beforePluginUnload(pluginDescriptor: IdeaPluginDescriptor, isUpdate: Boolean) {
    service<LafDynamicPluginManager>().beforePluginUnload(pluginDescriptor.pluginId, isUpdate)
  }

  override fun pluginsUnloaded() {
    service<LafDynamicPluginManager>().reloadColorSchemesAndApplyScheduledLaF()
  }

  // creates the service before the plugins register their extensions, so that its extension point listeners see them
  private fun forceLafDynamicPluginManagerCreation() {
    service<LafDynamicPluginManager>()
  }
}

@Service
internal class LafDynamicPluginManager(private val coroutineScope: CoroutineScope) {
  // access only from EDT
  private val updatingPluginIds = HashSet<PluginId>()

  // access only from EDT
  private val uninstallingPluginIds = HashSet<PluginId>()

  // access only from EDT
  private val reloadingThemeIds = HashSet<String>()

  // access only from EDT
  private var themeIdBeforePluginUpdate: String? = null

  // access only from EDT
  private var scheduledLaF: UIThemeLookAndFeelInfo? = null

  private val isColorSchemesReloadRequested = AtomicBoolean()

  init {
    UIThemeProvider.EP_NAME.addExtensionPointListener(coroutineScope, ColorSchemesReloadRequester())
    BundledColorSchemeEPName.addExtensionPointListener(coroutineScope, ColorSchemesReloadRequester())
  }

  @RequiresEdt
  fun reloadColorSchemesAndApplyScheduledLaF() {
    if (isColorSchemesReloadRequested.getAndSet(false)) {
      serviceIfCreated<EditorColorsManager>()?.let { manager ->
        runWriteAction {
          manager.reloadKeepingActiveScheme()
        }
      }
    }
    applyScheduledLaF()
  }

  fun createUiThemeEpListener(manager: LafManagerImpl): ExtensionPointListener<UIThemeProvider> {
    return object : ExtensionPointListener<UIThemeProvider> {
      override fun extensionAdded(extension: UIThemeProvider, pluginDescriptor: PluginDescriptor) {
        val newItem = UiThemeProviderListManager.getInstance().themeProviderAdded(extension, pluginDescriptor) ?: return
        manager.updateLafComboboxModel()

        if (!AppMode.isRemoteDevHost() && !manager.autodetect && selectsAddedTheme(pluginDescriptor.pluginId, newItem.id)) {
          scheduleLafChange(newItem.theme.get())
        }
      }

      override fun extensionRemoved(extension: UIThemeProvider, pluginDescriptor: PluginDescriptor) {
        extension.id?.let { themeProviderRemoved(pluginDescriptor.pluginId, it) }
        val oldLaF = UiThemeProviderListManager.getInstance().themeProviderRemoved(extension) ?: return
        oldLaF.theme.setProviderClassLoader(null)
        val isDark = oldLaF.isDark
        val defaultLaF = if (oldLaF === manager.currentUIThemeLookAndFeel) {
          getDefaultLaf(isDark = isDark)
        }
        else {
          null
        }
        manager.updateLafComboboxModel()
        if (defaultLaF != null) {
          scheduleLafChange(defaultLaF)
        }
      }
    }
  }

  /**
   * Tells whether the theme [themeId] of the loaded plugin [pluginId] becomes the current theme.
   * An updated plugin and a reloaded theme provider give only the theme that was current before the unload.
   * A newly installed plugin gives each of its themes.
   */
  @VisibleForTesting
  fun selectsAddedTheme(pluginId: PluginId, themeId: String): Boolean {
    val isReload = pluginId in updatingPluginIds || themeId in reloadingThemeIds
    return !isReload || themeId == themeIdBeforePluginUpdate
  }

  /**
   * Records the theme [themeId] as reloaded when the batch removes its provider and does not uninstall the plugin [pluginId].
   * An update of a dependency can reload a content module of a plugin that stays loaded.
   */
  @VisibleForTesting
  fun themeProviderRemoved(pluginId: PluginId, themeId: String) {
    if (pluginId !in uninstallingPluginIds) {
      reloadingThemeIds.add(themeId)
    }
  }

  internal fun scheduleLafChange(defaultLaF: UIThemeLookAndFeelInfo?) {
    scheduledLaF = defaultLaF
    coroutineScope.launch(Dispatchers.EDT) {
      applyScheduledLaF()
    }
  }

  private fun applyScheduledLaF() {
    val laf = scheduledLaF ?: return
    scheduledLaF = null
    (serviceIfCreated<LafManager>() as? LafManagerImpl)?.applyScheduledLaF(laf)
  }

  fun pluginsLoaded() {
    reloadColorSchemesAndApplyScheduledLaF()
    clearBatch()
    themeIdBeforePluginUpdate = null
  }

  /**
   * Starts an unload batch. [currentThemeId] is the current theme before the first unload of the batch.
   */
  fun beforePluginsUnloaded(currentThemeId: String?) {
    clearBatch()
    themeIdBeforePluginUpdate = currentThemeId
  }

  /**
   * Records [pluginId] as updated when [isUpdate] is true, and as uninstalled otherwise. The batch keeps the record for each plugin.
   */
  fun beforePluginUnload(pluginId: PluginId, isUpdate: Boolean) {
    if (isUpdate) {
      updatingPluginIds.add(pluginId)
    }
    else {
      uninstallingPluginIds.add(pluginId)
    }
  }

  private fun clearBatch() {
    updatingPluginIds.clear()
    uninstallingPluginIds.clear()
    reloadingThemeIds.clear()
  }

  private inner class ColorSchemesReloadRequester<T> : ExtensionPointListener<T> {
    override fun extensionAdded(extension: T, pluginDescriptor: PluginDescriptor) {
      isColorSchemesReloadRequested.set(true)
    }

    override fun extensionRemoved(extension: T, pluginDescriptor: PluginDescriptor) {
      isColorSchemesReloadRequested.set(true)
    }
  }
}
