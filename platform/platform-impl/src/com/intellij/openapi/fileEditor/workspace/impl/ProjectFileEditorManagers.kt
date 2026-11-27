// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor.workspace.impl

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project

/** The project manager of this project, for a call with a composite in hand. */
internal val Project.fileEditorManager: FileEditorManagerImpl
  get() = FileEditorManager.getInstance(this) as FileEditorManagerImpl
