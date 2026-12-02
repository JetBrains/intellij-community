// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.ex

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.fileEditor.FileEditorOpenMode
import com.intellij.openapi.fileEditor.FileEditorOpenRequest
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptions
import com.intellij.openapi.fileEditor.impl.getOpenMode
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.ui.EDT
import org.jetbrains.annotations.ApiStatus

internal fun resolveOpenMode(request: FileEditorOpenRequest): FileEditorOpenRequest {
  if (request.openMode != FileEditorOpenMode.MANAGED) {
    return request
  }
  if (!EDT.isCurrentThreadEdt()) {
    return request.withOpenMode(FileEditorOpenMode.DEFAULT)
  }
  // Please let's prefer explicitness to inference
  val mode = when (getOpenMode(IdeEventQueue.getInstance().trueCurrentEvent)) {
    FileEditorManagerImpl.OpenMode.DEFAULT -> FileEditorOpenMode.DEFAULT
    FileEditorManagerImpl.OpenMode.RIGHT_SPLIT -> FileEditorOpenMode.RIGHT_SPLIT
    FileEditorManagerImpl.OpenMode.NEW_WINDOW -> FileEditorOpenMode.NEW_WINDOW
  }
  return request.withOpenMode(mode)
}

/**
 * The platform request of [file] with the flags of this public request. `MANAGED` gives the [EditorTabPlace.Default]
 * place: `resolveOpenMode` reads the input event before, where a method of the public API promises that.
 */
@ApiStatus.Internal
@JvmOverloads
fun FileEditorOpenRequest.toEditorOpenRequest(file: VirtualFile, place: EditorTabPlace = tabPlace()): EditorOpenRequest {
  return EditorOpenRequest(
    file = file,
    activation = when {
      !selectAsCurrent -> EditorTabActivation.BACKGROUND
      requestFocus -> EditorTabActivation.FOCUS
      else -> EditorTabActivation.SELECT
    },
    place = place,
    reuseOpen = reuseOpen,
    pin = pin,
    preview = if (usePreviewTab) EditorTabPreview.PREVIEW else EditorTabPreview.SETTINGS,
  )
}

/** The place of the open mode of this public request. */
@ApiStatus.Internal
fun FileEditorOpenRequest.tabPlace(): EditorTabPlace {
  return when (openMode) {
    FileEditorOpenMode.MANAGED, FileEditorOpenMode.DEFAULT -> EditorTabPlace.Default
    FileEditorOpenMode.RIGHT_SPLIT -> EditorTabPlace.RightSplit
    FileEditorOpenMode.NEW_WINDOW -> EditorTabPlace.NewWindow(singleEditor = false)
  }
}

/** Interim. Use [toEditorOpenRequest]. The removal of the open options deletes this function. */
@ApiStatus.Internal
fun buildFileEditorOpenOptions(request: FileEditorOpenRequest, waitForCompositeOpen: Boolean = true): FileEditorOpenOptions =
  FileEditorOpenOptions(
    selectAsCurrent = request.selectAsCurrent,
    reuseOpen = request.reuseOpen,
    usePreviewTab = request.usePreviewTab,
    requestFocus = request.requestFocus,
    pin = request.pin,
    openMode = when (request.openMode) {
      FileEditorOpenMode.MANAGED, FileEditorOpenMode.DEFAULT -> FileEditorManagerImpl.OpenMode.DEFAULT
      FileEditorOpenMode.RIGHT_SPLIT -> FileEditorManagerImpl.OpenMode.RIGHT_SPLIT
      FileEditorOpenMode.NEW_WINDOW -> FileEditorManagerImpl.OpenMode.NEW_WINDOW
    },
    waitForCompositeOpen = waitForCompositeOpen,
  )
