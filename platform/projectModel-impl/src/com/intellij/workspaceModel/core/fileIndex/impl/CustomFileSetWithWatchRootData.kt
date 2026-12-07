// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.core.fileIndex.impl

import com.intellij.workspaceModel.core.fileIndex.WorkspaceFileSetData
import org.jetbrains.annotations.ApiStatus

/** Lets the VFS watch a [com.intellij.workspaceModel.core.fileIndex.WorkspaceFileKind.CUSTOM] file set root. */
@ApiStatus.Internal
interface CustomFileSetWithWatchRootData : WorkspaceFileSetData
