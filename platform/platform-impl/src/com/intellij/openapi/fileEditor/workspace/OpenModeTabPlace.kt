// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal
@file:JvmName("EditorTabPlaces")

package com.intellij.openapi.fileEditor.workspace

import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.impl.getOpenMode
import com.intellij.util.ui.EDT
import org.jetbrains.annotations.ApiStatus

/** The place of an open mode. [singleEditor] is for the new window. */
@ApiStatus.Internal
@JvmOverloads
fun FileEditorManagerImpl.OpenMode.toTabPlace(singleEditor: Boolean = false): EditorTabPlace {
  return when (this) {
    FileEditorManagerImpl.OpenMode.DEFAULT -> EditorTabPlace.Default
    FileEditorManagerImpl.OpenMode.RIGHT_SPLIT -> EditorTabPlace.RightSplit
    FileEditorManagerImpl.OpenMode.NEW_WINDOW -> EditorTabPlace.NewWindow(singleEditor)
  }
}

/**
 * The place that the current input event names: a click with Shift is a new window, and the shortcuts of
 * "Open in New Window" and "Open in Right Split" are their places. Each other event is [EditorTabPlace.Default].
 * Off the EDT the place is [EditorTabPlace.Default]. [singleEditor] is for the new window.
 *
 * Call it where a user gesture starts the open. New code names the place.
 */
@ApiStatus.Internal
@ApiStatus.Obsolete
@JvmOverloads
fun inputEventTabPlace(singleEditor: Boolean = false): EditorTabPlace {
  if (!EDT.isCurrentThreadEdt()) {
    return EditorTabPlace.Default
  }
  return getOpenMode(IdeEventQueue.getInstance().trueCurrentEvent).toTabPlace(singleEditor)
}
