// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl.view;

import com.intellij.openapi.editor.VisualPosition;

/**
 * A visual position and the x of its point in the editor.
 */
record VisualPoint(VisualPosition position, float x) {
}
