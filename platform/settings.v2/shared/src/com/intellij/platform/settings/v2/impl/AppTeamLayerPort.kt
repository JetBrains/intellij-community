// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.settings.v2.impl

// @spec ../../../../../../../../spec/settings-sync.spec.md

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.Disposable
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.util.Disposer
import com.intellij.platform.settings.v2.LayerLocality
import com.intellij.platform.settings.v2.SettingsValue
import com.intellij.platform.settings.v2.SettingsValue.MapValue
import com.intellij.platform.settings.v2.SettingsVault
import com.intellij.platform.settings.v2.impl.providers.AppLayerProvider
import com.intellij.platform.settings.v2.impl.providers.layerProvider
import org.jetbrains.annotations.ApiStatus.Internal
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Gives the team layer of the application to Settings Sync (ADR 00R09K). Settings Sync is the only caller. The port
 * gives raw access to the whole layer, with no validator and no read-only check, so other code must use the key API.
 * The team layer of the application holds the values that `app.settings.json` stores. The vault implements the port,
 * so a change through it is a change of the model, with no race against a save of the file.
 */
@Internal
interface AppTeamLayerPort {
  /** Returns the team layer of the application. It takes no lock. */
  fun read(): MapValue

  /**
   * Replaces the team layer of the application with the result of [transform], and schedules the save of its file.
   * It first waits until the application context is ready. The read of the layer, [transform] and the replacement run
   * under the write lock of the vault, so no other write comes between them. The listeners of the changed keys fire
   * after the replacement. A result that equals the layer changes nothing.
   *
   * @param transform gets the layer and returns the new one. It must be fast, and it must not write a setting. When
   *   it throws, the layer stays as it was, and the exception goes to the caller.
   * @return the layer after the call
   */
  suspend fun update(transform: (MapValue) -> MapValue): MapValue

  /**
   * Calls [listener] after the layer changed, until [disposable] is disposed. The change can come from a write of a
   * key, an edit of the file, a reload, or [update]. It may also fire after a write that stores a value that was
   * already present. The listener runs with no lock of the vault, on the thread of the change, so it must return fast.
   */
  fun addChangeListener(disposable: Disposable, listener: () -> Unit)

  companion object {
    fun getInstance(): AppTeamLayerPort = (SettingsVault.getInstance() as SettingsVaultImpl).appTeamLayerPort
  }
}

/** Implements the port over the stored values and change events of [vault]. */
internal class AppTeamLayerPortImpl(private val vault: SettingsVaultImpl) : AppTeamLayerPort {
  private val listeners = CopyOnWriteArrayList<() -> Unit>()

  init {
    vault.addLayerSwapListener { changedLayers ->
      val coordinate = appTeamCoordinate() ?: return@addLayerSwapListener
      if ((AppSettingsContext.identity to coordinate) in changedLayers) notifyListeners()
    }
  }

  override fun read(): MapValue =
    appTeamCoordinate()?.let { vault.storedLayer(AppSettingsContext, it) } ?: SettingsValue.EMPTY_MAP

  override suspend fun update(transform: (MapValue) -> MapValue): MapValue {
    val coordinate = checkNotNull(appTeamCoordinate()) { "The provider of the application layer is not registered" }
    return vault.transformLayer(coordinate, transform)
  }

  override fun addChangeListener(disposable: Disposable, listener: () -> Unit) {
    listeners.add(listener)
    Disposer.register(disposable) { listeners.remove(listener) }
  }

  private fun appTeamCoordinate(): SettingsVaultImpl.LayerCoordinate? =
    layerProvider(AppLayerProvider::class.java)?.let { SettingsVaultImpl.LayerCoordinate(it, LayerLocality.TEAM) }

  private fun notifyListeners() {
    for (listener in listeners) {
      try {
        listener()
      }
      catch (e: Exception) {
        rethrowControlFlowException(e)
        LOG.error("A listener of the application team layer failed", e)
      }
    }
  }

  companion object {
    private val LOG = logger<AppTeamLayerPortImpl>()
  }
}
