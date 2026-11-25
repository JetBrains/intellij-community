// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal
@file:JvmName("EditorOpenRequests")

package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.FileEditorOpenOptionsHint
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.FileEntry
import org.jetbrains.annotations.ApiStatus

/**
 * What to open in a project: the file, the place of the tab, and how the tab shows.
 *
 * The [EditorOpenRequest] function creates a request. Only this module can give a request a saved editor state:
 * the constructor is internal.
 */
@ApiStatus.Internal
class EditorOpenRequest internal constructor(
  val file: VirtualFile,
  val activation: EditorTabActivation,
  val place: EditorTabPlace = EditorTabPlace.Default,
  /** `true`: the open shows a tab of the file that another window has, and creates no second tab. */
  val reuseOpen: Boolean = false,
  /** `true`: the open pins the tab. `false` keeps the pin of an open tab. */
  val pin: Boolean = false,
  val preview: EditorTabPreview = EditorTabPreview.SETTINGS,
  /** The hint for the composite of a new tab. `null`: the request has none. */
  internal val hint: FileEditorOpenOptionsHint? = null,
  /**
   * `true`: the open waits for the editors of the tab, and gives `EMPTY` for a tab with no editor.
   * `false`: the open returns when the tab shows. A tab with no editor closes later.
   */
  val waitForAvailability: Boolean = true,
  /** The editor state of a new composite or of a reused tab. `null`: the request has none. */
  internal val fileEntry: FileEntry?,
) {
  /** The same request with other values. The hint stays. */
  internal fun copy(
    file: VirtualFile = this.file,
    place: EditorTabPlace = this.place,
    activation: EditorTabActivation = this.activation,
    pin: Boolean = this.pin,
    reuseOpen: Boolean = this.reuseOpen,
    waitForAvailability: Boolean = this.waitForAvailability,
    fileEntry: FileEntry? = this.fileEntry,
  ): EditorOpenRequest {
    return EditorOpenRequest(
      file = file,
      activation = activation,
      place = place,
      reuseOpen = reuseOpen,
      pin = pin,
      preview = preview,
      hint = hint,
      waitForAvailability = waitForAvailability,
      fileEntry = fileEntry,
    )
  }

  override fun toString(): String {
    val entry = if (fileEntry == null) "" else " with a file entry"
    return "EditorOpenRequest(file=$file, place=$place, activation=$activation, preview=$preview, pin=$pin, reuseOpen=$reuseOpen, waitForAvailability=$waitForAvailability)$entry"
  }
}

/**
 * The request of a tab of [file]. [hint] goes to the composite creation of a new tab.
 * Java code calls `EditorOpenRequests.of`.
 */
@ApiStatus.Internal
@JvmName("of")
@JvmOverloads
fun EditorOpenRequest(
  file: VirtualFile,
  activation: EditorTabActivation,
  place: EditorTabPlace = EditorTabPlace.Default,
  reuseOpen: Boolean = false,
  pin: Boolean = false,
  preview: EditorTabPreview = EditorTabPreview.SETTINGS,
  hint: FileEditorOpenOptionsHint? = null,
  waitForAvailability: Boolean = true,
): EditorOpenRequest {
  return EditorOpenRequest(file, activation, place, reuseOpen, pin, preview, hint, waitForAvailability, fileEntry = null)
}
