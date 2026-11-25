// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.project.Project
import com.intellij.platform.util.coroutines.childScope
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus

/** The scope of a new composite. */
@ApiStatus.Internal
@Suppress("UNUSED_PARAMETER")
fun compositeScopeFor(project: Project, splitters: EditorsSplitters, name: String): CoroutineScope {
  return splitters.coroutineScope.childScope(name)
}
