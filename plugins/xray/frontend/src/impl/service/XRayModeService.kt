// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xray.frontend.impl.service

import com.intellij.codeInsight.hints.InlayHintsRefresher
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.TextEditor
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ProjectManager
import com.intellij.platform.ide.productMode.IdeProductMode
import com.intellij.util.application
import com.intellij.util.concurrency.annotations.RequiresEdt
import com.intellij.xray.shared.api.XRayMode
import com.intellij.xray.frontend.api.editorTracking.XRAY_CURRENT_LINE
import com.intellij.xray.frontend.api.editorTracking.XRAY_CURRENT_LINE_POSITION
import com.intellij.xray.frontend.api.editorTracking.XRAY_EDITOR_MODE
import com.intellij.xray.frontend.api.editorTracking.XRAY_EDITOR_USE_MODE
import com.intellij.xray.frontend.api.editorTracking.XRayEditorUseMode
import com.intellij.xray.shared.api.InlayHintStage
import com.intellij.xray.shared.api.XRayModeRemoteApi
import com.intellij.xray.shared.api.XRayModeState
import fleet.rpc.client.durable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

private const val REFRESH_REASON = "X-Ray mode"

private sealed interface XRayHostRequest {
  data class Mode(val mode: XRayMode) : XRayHostRequest
  data class Stage(val key: String, val stage: InlayHintStage) : XRayHostRequest
}

/**
 * The main service for X-Ray Mode feature.
 *
 * The service is the parent disposable for the peek gestures and the mouse wheel patcher.
 * Therefore, we need to make it implement [Disposable].
 */
@Service(Service.Level.APP)
internal class XRayModeService(coroutineScope: CoroutineScope) : Disposable {

  private val hostRequests = Channel<XRayHostRequest>(Channel.UNLIMITED)

  init {
    coroutineScope.launch {
      for (request in hostRequests) {
        durable {
          val api = XRayModeRemoteApi.getInstance()
          when (request) {
            is XRayHostRequest.Mode -> api.setMode(request.mode)
            is XRayHostRequest.Stage -> api.setStage(request.key, request.stage)
          }
        }
      }
    }
  }

  companion object {
    @JvmStatic
    fun getInstance(): XRayModeService = application.service()
  }

  private var holdActive: Boolean = false

  fun isXRayModeEnabled(): Boolean = (XRayModeState.getInstance().mode != XRayMode.DISABLED)

  fun getXRayModeState(): XRayMode = XRayModeState.getInstance().mode

  fun isHoldActive(): Boolean = holdActive

  @RequiresEdt
  fun beginPeek() {
    holdActive = true
  }

  @RequiresEdt
  fun endPeek() {
    holdActive = false
  }

  fun setStageToHost(key: String, stage: InlayHintStage) {
    hostRequests.trySend(XRayHostRequest.Stage(key, stage))
  }

  @RequiresEdt
  fun setXRayMode(state: XRayMode, editor: Editor) {
    XRayModeState.getInstance().mode = state
    if (IdeProductMode.isFrontend) {
      hostRequests.trySend(XRayHostRequest.Mode(state))
    }

    if (state != XRayMode.DISABLED) {
      editor.putUserData(XRAY_CURRENT_LINE, editor.caretModel.logicalPosition.line)
      editor.putUserData(XRAY_CURRENT_LINE_POSITION, editor.caretModel.logicalPosition.column)
    }

    refreshAllHints()
  }

  @RequiresEdt
  fun cycleXRayMode(editor: Editor) {

    val next = when (XRayModeState.getInstance().mode) {
      XRayMode.DISABLED -> XRayMode.BASIC
      XRayMode.BASIC -> XRayMode.EXTENDED
      XRayMode.EXTENDED -> XRayMode.DISABLED
    }

    setXRayMode(next, editor)
  }

  @RequiresEdt
  fun refreshEditorIfStale(editor: Editor) {
    if ((editor.getUserData(XRAY_EDITOR_MODE) ?: XRayMode.DISABLED) != XRayModeState.getInstance().mode) {
      refreshActiveEditorHints(editor)
    }
  }

  fun setDebuggingUseMode(project: Project, debugging: Boolean) {
    val mode = if (debugging) XRayEditorUseMode.DEBUGGING else XRayEditorUseMode.READING
    for (textEditor in projectTextEditors(project)) {
      textEditor.editor.putUserData(XRAY_EDITOR_USE_MODE, mode)
    }
    refreshProjectHints(project)
  }

  @RequiresEdt
  fun refreshActiveEditorHints(editor: Editor) {
    editor.putUserData(XRAY_EDITOR_MODE, XRayModeState.getInstance().mode)
    InlayHintsRefresher.refreshEditor(editor, REFRESH_REASON)
  }

  @RequiresEdt
  fun refreshAllHints() {
    for (project in ProjectManager.getInstance().openProjects) {
      if (project.isDisposed) continue
      refreshProjectHints(project)
    }
  }

  @RequiresEdt
  fun refreshProjectHints(project: Project) {
    for (textEditor in projectTextEditors(project)) {
      textEditor.editor.putUserData(XRAY_EDITOR_MODE, XRayModeState.getInstance().mode)
    }
    InlayHintsRefresher.refreshAll(project, REFRESH_REASON)
  }

  private fun projectTextEditors(project: Project): List<TextEditor> =
    FileEditorManager.getInstance(project).allEditors.filterIsInstance<TextEditor>()

  override fun dispose() {}

}
