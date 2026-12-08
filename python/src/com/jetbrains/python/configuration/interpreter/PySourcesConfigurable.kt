// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import com.intellij.openapi.application.EDT
import com.intellij.openapi.options.Configurable
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.jetbrains.python.PyBundle
import com.jetbrains.python.project.PyProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.BorderLayout
import javax.swing.JComponent
import javax.swing.JPanel

/** Sources tab (PY-89840). Owns the active [PySourcesModel.Session] + Swing panel. */
internal class PySourcesConfigurable(pyProject: PyProject) : Configurable {
  private val model = PySourcesModel(pyProject)
  private val moduleScope = PyModuleEditorScopes.of(pyProject)
  private val topPanel: JPanel = JPanel(BorderLayout())

  /** Null = "not yet built" or "disposed". Real state. */
  @Volatile
  private var session: PySourcesModel.Session? = null

  /** The in-flight editor attach — cancelled in [disposeUIResources] so a session created after dispose does not leak. */
  @Volatile
  private var attachJob: Job? = null

  /** Lazy — platform may call `createComponent` twice per open (PY-92513). */
  private val panel: JPanel by lazy {
    launchEditorAttach()
    topPanel
  }

  override fun getDisplayName(): String = PyBundle.message("configurable.PyWorkspaceStructureConfigurable.tab.sources")
  override fun getHelpTopic(): String? = null

  override fun createComponent(): JComponent = panel

  override fun isModified(): Boolean = session?.isModified == true

  /** Commits the active session synchronously on the EDT, detaches the Swing editor, and launches a fresh one. */
  @RequiresEdt
  override fun apply() {
    val active = session ?: return
    if (!active.applyAndCommit()) return
    session = null
    detachEditor()
    moduleScope.launch { active.disposeAsync() }
    launchEditorAttach()
  }

  /** Detaches the editor at once, so that no editor on the screen holds the model that this reset disposes. */
  @RequiresEdt
  override fun reset() {
    val previous = session ?: return
    session = null
    detachEditor()
    attachJob?.cancel()
    attachJob = moduleScope.launch {
      previous.disposeAsync()
      attachFreshSession()
    }
  }

  override fun disposeUIResources() {
    attachJob?.cancel()
    attachJob = null
    val active = session ?: return
    session = null
    topPanel.removeAll()
    moduleScope.launch { active.disposeAsync() }
  }

  /** Teardown from any dispatcher. */
  suspend fun disposeAsync() {
    attachJob?.cancel()
    attachJob = null
    val active = session ?: return
    session = null
    withContext(Dispatchers.EDT) { topPanel.removeAll() }
    active.disposeAsync()
  }

  private fun launchEditorAttach() {
    attachJob?.cancel()
    attachJob = moduleScope.launch { attachFreshSession() }
  }

  private suspend fun attachFreshSession() {
    val fresh = model.createSession()
    // `handled` is set once the EDT block either disposes `fresh` itself or hands it over to [session]. The
    // `finally` must not run `fresh.disposeAsync()` again after either — a second dispose tears the same model
    // down twice, and the handover-to-[session] case lets [disposeUIResources] own the teardown.
    var handled = false
    try {
      withContext(Dispatchers.EDT) {
        if (topPanel.componentCount > 0 || session != null) {
          handled = true
          withContext(NonCancellable) { fresh.disposeAsync() }
          return@withContext
        }
        val component = fresh.createComponent()
        if (component == null) {
          handled = true
          withContext(NonCancellable) { fresh.disposeAsync() }
          return@withContext
        }
        session = fresh
        handled = true
        topPanel.add(component, BorderLayout.CENTER)
        topPanel.revalidate()
        topPanel.repaint()
      }
    }
    finally {
      if (!handled) {
        withContext(NonCancellable) { fresh.disposeAsync() }
      }
    }
  }

  private fun detachEditor() {
    topPanel.removeAll()
    topPanel.revalidate()
    topPanel.repaint()
  }
}
