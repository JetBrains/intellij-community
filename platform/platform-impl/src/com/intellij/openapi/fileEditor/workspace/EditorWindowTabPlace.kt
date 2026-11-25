// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorWindow

/**
 * The tab goes into [window], at [index]. `-1`: the window chooses the index. A disposed window is the
 * [EditorTabPlace.Default] place. Do not keep a place.
 */
internal class EditorWindowTabPlace(@JvmField val window: EditorWindow, @JvmField val index: Int) : EditorTabPlace
