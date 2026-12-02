// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.impl

import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import org.jetbrains.annotations.ApiStatus

/**
 * The data of an [EditorCompositeProvider] for the composite of a new tab. A provider reads its own hint type.
 * The [EditorOpenRequest] function takes a hint, and only the composite creation reads it.
 */
@ApiStatus.Internal
interface FileEditorOpenOptionsHint
