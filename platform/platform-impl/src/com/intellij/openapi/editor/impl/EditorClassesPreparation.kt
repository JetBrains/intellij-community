// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl

import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.EditorFactory
import org.jetbrains.annotations.ApiStatus

/**
 * Waits for the BG preparation of the editor classes.
 * Call it before the EDT creates an editor.
 */
@ApiStatus.Internal
suspend fun awaitEditorClassesPreparation() {
  (serviceAsync<EditorFactory>() as? EditorFactoryImpl)?.prepareEditorClasses()
}
