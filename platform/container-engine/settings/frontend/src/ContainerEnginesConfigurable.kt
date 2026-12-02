// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.containerEngine.settings.frontend

import com.intellij.diagnostic.rethrowControlFlowException
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.platform.containerEngine.settings.shared.ContainerEngineSettingsApi
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.swing.JComponent

private val LOG = logger<ContainerEngineSettingsScope>()

/**
 * The parent of the coroutine scope of each open Container Engines page, and the writer of the changes of each page.
 * The platform cancels [scope] when the module unloads.
 */
@Service(Service.Level.APP)
internal class ContainerEngineSettingsScope(val scope: CoroutineScope) {
  private val writes = Mutex()

  /**
   * Writes [changes] to the store through [ContainerEngineSettingsApi] in the background.
   *
   * The writes keep the order of the calls, and they go on after the page goes away.
   * A write that the store refuses goes to the log.
   */
  fun write(changes: EngineConnectionChanges) {
    // The coroutine takes the lock before the call returns, so the next write and the next read wait for it.
    scope.launch(start = CoroutineStart.UNDISPATCHED) {
      writes.withLock {
        withContext(Dispatchers.Default) {
          writeNow(changes)
        }
      }
    }
  }

  /** Runs [read] after each write that started before this call. */
  suspend fun <T> afterWrites(read: suspend () -> T): T = writes.withLock { read() }

  private suspend fun writeNow(changes: EngineConnectionChanges) {
    try {
      val api = ContainerEngineSettingsApi.getInstance()
      for (id in changes.removed) {
        if (!api.remove(id)) LOG.warn("The store has no engine connection $id to remove")
      }
      for (connection in changes.updated) {
        if (!api.update(connection)) LOG.warn("The store did not update the engine connection ${connection.id}")
      }
      for (connection in changes.added) {
        if (!api.add(connection)) LOG.warn("The store did not add the engine connection ${connection.id}")
      }
    }
    catch (e: Throwable) {
      rethrowControlFlowException(e)
      LOG.warn("The store did not save the engine connections", e)
    }
  }
}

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
    val settingsScope = service<ContainerEngineSettingsScope>()
    val scope = settingsScope.scope.childScope("Container Engines settings page", Dispatchers.Default)
    val page = ContainerEnginesPage(scope, settingsScope)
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
