// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.impl.EditorSplitterState
import org.jdom.Element

/**
 * The saved editor state that [com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl.loadState] read, and the element
 * that it read it from.
 */
internal class LoadedEditorState(val splitterState: EditorSplitterState, val element: Element)
