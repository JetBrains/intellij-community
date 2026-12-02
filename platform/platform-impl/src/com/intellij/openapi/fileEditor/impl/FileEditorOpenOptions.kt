// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.fileEditor.workspace.EditorTabPlace
import com.intellij.openapi.fileEditor.workspace.EditorTabPreview
import com.intellij.openapi.fileEditor.workspace.inputEventTabPlace
import com.intellij.openapi.fileEditor.workspace.toTabPlace
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.Contract

/** Interim. Use [EditorOpenRequest]. The removal of the open options deletes this class. */
@ApiStatus.Internal
data class FileEditorOpenOptions(
  @JvmField val selectAsCurrent: Boolean = true,
  @JvmField val reuseOpen: Boolean = false,
  @JvmField val usePreviewTab: Boolean = false,
  @JvmField val requestFocus: Boolean = false,
  @JvmField val pin: Boolean = false,
  @JvmField val index: Int = -1,
  @JvmField val isExactState: Boolean = false,
  @Internal @JvmField val openMode: FileEditorManagerImpl.OpenMode? = null,
  /**
   * Takes precedence over [openMode]; when `null` or disposed, the window is chosen by the implementation.
   *
   * NB: do not retain it, the window may get disposed of.
   * Ignored by Remote Development client managers (windows are a local concept).
   */
  @Internal @JvmField val window: EditorWindow? = null,
  @Internal @JvmField val waitForCompositeOpen: Boolean = true,
  // it makes sense only if openMode == NEW_WINDOW
  @Internal @JvmField val isSingletonEditorInWindow: Boolean = false,
  @Internal @JvmField val forceFocus: Boolean = false,
  /** Requests a preview tab even when automatic preview is disabled. Existing permanent tabs remain permanent. */
  @Internal @JvmField val forcePreviewTab: Boolean = false,
  /**
   * **DO NOT USE!**
   **/
  @Internal @JvmField val internalHint: FileEditorOpenOptionsHint? = null,
) {
  @Contract(pure = true)
  // no arg copying for Java
  fun clone(): FileEditorOpenOptions = copy()

  @Suppress("unused")
  @Contract(pure = true)
  @JvmOverloads
  fun withSelectAsCurrent(value: Boolean = true): FileEditorOpenOptions = copy(selectAsCurrent = value)

  @Contract(pure = true)
  @JvmOverloads
  fun withReuseOpen(value: Boolean = true): FileEditorOpenOptions = copy(reuseOpen = value)

  @Contract(pure = true)
  @JvmOverloads
  fun withUsePreviewTab(value: Boolean = true): FileEditorOpenOptions = copy(usePreviewTab = value)

  @Contract(pure = true)
  @JvmOverloads
  fun withRequestFocus(value: Boolean = true): FileEditorOpenOptions = copy(requestFocus = value)

  @Experimental
  @Contract(pure = true)
  fun withOpenMode(openMode: FileEditorManagerImpl.OpenMode?): FileEditorOpenOptions = copy(openMode = openMode)
}

@Internal
interface FileEditorOpenOptionsHint {
}

/**
 * Interim. The request of these options for [file]. A live [window] wins, then the window of the options. Then the open
 * mode gives the place. With no open mode, a [blocking] open takes the place of the current input event.
 */
internal fun FileEditorOpenOptions.toEditorOpenRequest(file: VirtualFile, window: EditorWindow?, blocking: Boolean): EditorOpenRequest {
  val activation = when {
    !selectAsCurrent -> EditorTabActivation.BACKGROUND
    !requestFocus -> EditorTabActivation.SELECT
    forceFocus -> EditorTabActivation.FORCE_FOCUS
    else -> EditorTabActivation.FOCUS
  }
  val preview = when {
    forcePreviewTab -> EditorTabPreview.FORCED_PREVIEW
    usePreviewTab -> EditorTabPreview.PREVIEW
    else -> EditorTabPreview.SETTINGS
  }
  val liveWindow = (window ?: this.window)?.takeUnless { it.isDisposed }
  val place = when {
    liveWindow != null -> liveWindow.tabPlace(index)
    openMode != null -> openMode.toTabPlace(isSingletonEditorInWindow)
    blocking -> inputEventTabPlace(isSingletonEditorInWindow)
    else -> EditorTabPlace.Default
  }
  return EditorOpenRequest(file, activation, place, reuseOpen, pin, preview, internalHint)
}
