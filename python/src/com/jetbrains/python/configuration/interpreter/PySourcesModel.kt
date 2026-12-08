// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration.interpreter

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.module.impl.ModuleConfigurationStateImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ContentEntry
import com.intellij.openapi.roots.ModifiableRootModel
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ui.configuration.ContentEntryEditor
import com.intellij.openapi.roots.ui.configuration.ContentRootPanel
import com.intellij.openapi.roots.ui.configuration.DefaultModulesProvider
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.jetbrains.python.module.PyContentEntriesEditor
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.project
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.TestOnly
import org.jetbrains.jps.model.java.JavaSourceRootType
import javax.swing.JComponent

/**
 * Factory for a Sources-tab editing session. Session fields are non-null `val` — no has-editor
 * null-checks leak out. Module access confined to [createSession]; lifecycle driven by the
 * per-module scope from [PyModuleEditorScopes], so no `module.isDisposed` fences in callers.
 */
@ApiStatus.Internal
class PySourcesModel(private val pyProject: PyProject) {

  fun project(): Project = pyProject.project

  /**
   * Build a session. The `ModifiableRootModel` is read before the EDT hop, so a cancellation that aborts the
   * `withContext(EDT)` block would leave it ownerless — the `finally` disposes it in that case.
   */
  suspend fun createSession(): Session {
    val module = pyProject.residesOnModule
    val project = pyProject.project
    val model = readAction { ModuleRootManager.getInstance(module).modifiableModel }
    var built = false
    try {
      return withContext(Dispatchers.EDT) {
        val state = object : ModuleConfigurationStateImpl(project, DefaultModulesProvider(project)) {
          override fun getModifiableRootModel(): ModifiableRootModel = model
          override fun getCurrentRootModel(): ModifiableRootModel = model
        }
        val editor = object : PyContentEntriesEditor(module, state, true, JavaSourceRootType.SOURCE, JavaSourceRootType.TEST_SOURCE) {
          override fun createContentEntryEditor(contentEntryUrl: String): ContentEntryEditor {
            val customEditor = object : MyContentEntryEditor(contentEntryUrl, editHandlers) {
              public override fun getContentEntry(): ContentEntry? = super.getContentEntry()
              override fun createContentRootPane(): ContentRootPanel {
                val ownEditor = this
                return object : ContentRootPanel(ownEditor, editHandlers) {
                  override fun getContentEntry(): ContentEntry? = ownEditor.getContentEntry()
                  override fun addFolderGroupComponents() {}
                  override fun setSelected(selected: Boolean) {}
                }
              }
            }
            contentEntryEditor = customEditor
            return customEditor
          }
        }
        Session(editor, model).also { built = true }
      }
    }
    finally {
      if (!built) model.dispose()
    }
  }

  /** One editor lifecycle. All fields non-null `val`. */
  class Session internal constructor(
    private val editor: PyContentEntriesEditor,
    private val model: ModifiableRootModel,
  ) {

    val isModified: Boolean get() = editor.isModified

    @RequiresEdt
    fun createComponent(): JComponent? = editor.createComponent()

    /**
     * Flushes the editor state to the cached [ModifiableRootModel] and commits it under the EDT write lock.
     * Returns `true` when the editor was modified and the commit ran; `false` for a no-op.
     */
    @RequiresEdt
    fun applyAndCommit(): Boolean {
      val wasModified = editor.isModified
      editor.apply()
      if (!wasModified) return false
      runWriteAction { model.commit() }
      return true
    }

    /** Explicit teardown. Hops to EDT for the Swing-only `disposeUIResources`. */
    suspend fun disposeAsync() {
      withContext(Dispatchers.EDT) { editor.disposeUIResources() }
      model.dispose()
    }

    /** Stages [folder] as an exclude root on the first content entry, so tests exercise the apply + commit path. */
    @TestOnly
    @RequiresEdt
    fun addExcludeFolderForTests(folder: VirtualFile) {
      model.contentEntries.first().addExcludeFolder(folder)
    }
  }
}
