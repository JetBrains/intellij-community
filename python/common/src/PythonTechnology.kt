// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.community.common

import com.intellij.ide.plugins.PluginManager
import com.intellij.ide.plugins.PluginManagerCore
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.diagnostic.isControlFlowException
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.extensions.TechnologyFilter
import com.intellij.openapi.extensions.TechnologyFilterListener
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.CheckedDisposable
import com.intellij.openapi.util.Disposer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import java.util.function.Consumer

@ApiStatus.Internal
object PythonTechnology {
  @JvmField
  val PLUGIN_ID: PluginId = PluginId.getId("PythonCore")

  @JvmStatic
  fun isEnabled(project: Project): Boolean {
    val module = PluginManager.getPluginByClass(PythonTechnology::class.java) ?: PluginManagerCore.getPlugin(PLUGIN_ID) ?: return true
    return TechnologyFilter.getInstance().isApplicable(module, project)
  }

  /**
   * Runs [block] on a background thread each time the Python technology of [project] turns on.
   * The block gets a lifetime that ends when the technology turns off or the project closes.
   * A disable ends the lifetime only after a running block returns.
   * The block stays registered until the project closes, so call it only from code that lives as long as the project.
   */
  @JvmStatic
  fun whileEnabled(project: Project, block: Consumer<Disposable>) {
    project.service<PythonTechnologyLifetime>().add(block)
  }

  suspend fun awaitEnabled(project: Project) {
    project.serviceAsync<PythonTechnologyLifetime>().awaitEnabled()
  }

  @TestOnly
  suspend fun awaitLifetime(project: Project) {
    project.serviceAsync<PythonTechnologyLifetime>().awaitApplied()
  }
}

@Service(Service.Level.PROJECT)
internal class PythonTechnologyLifetime(private val project: Project, private val coroutineScope: CoroutineScope) : Disposable {
  private val enabled = MutableStateFlow(isEnabled())
  private val applied = MutableStateFlow<Boolean?>(null)
  private val dispatcher = Dispatchers.Default.limitedParallelism(1)
  private val blocks = ArrayList<Consumer<Disposable>>()
  private var lifetime: CheckedDisposable? = null

  init {
    coroutineScope.launch(dispatcher) {
      enabled.collect {
        if (it) start() else end()
        applied.value = it
      }
    }
  }

  fun add(block: Consumer<Disposable>) {
    coroutineScope.launch(dispatcher) {
      blocks.add(block)
      lifetime?.let { runBlock(block, it) }
    }
  }

  suspend fun awaitEnabled() {
    enabled.first { it }
  }

  suspend fun awaitApplied() {
    combine(enabled, applied) { enabled, applied -> enabled == applied }.first { it }
  }

  fun update() {
    enabled.value = isEnabled()
  }

  private fun start() {
    if (lifetime != null) return
    val newLifetime = Disposer.newCheckedDisposable("Python technology")
    if (!Disposer.tryRegister(this, newLifetime)) return
    lifetime = newLifetime
    for (block in blocks.toList()) {
      runBlock(block, newLifetime)
    }
  }

  private fun end() {
    lifetime?.let(Disposer::dispose)
    lifetime = null
  }

  override fun dispose() {
  }

  private fun isEnabled(): Boolean = !project.isDisposed && PythonTechnology.isEnabled(project)

  @Suppress("PyExceptionTooBroad")
  private fun runBlock(block: Consumer<Disposable>, lifetime: CheckedDisposable) {
    if (lifetime.isDisposed) return
    try {
      block.accept(lifetime)
    }
    catch (e: Throwable) {
      if (e.isControlFlowException) {
        coroutineScope.ensureActive()
        LOG.debug("A block of the Python technology was cancelled", e)
      }
      else if (lifetime.isDisposed) {
        LOG.debug("A block of the Python technology failed in a project that closes", e)
      }
      else {
        LOG.error(e)
      }
    }
  }

  private companion object {
    private val LOG = logger<PythonTechnologyLifetime>()
  }
}

internal class PythonTechnologyListener : TechnologyFilterListener {
  override fun applicabilityChanged(project: Project) {
    if (!project.isDisposed) {
      project.service<PythonTechnologyLifetime>().update()
    }
  }
}
