// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:ApiStatus.Internal

package com.intellij.openapi.fileEditor.workspace

import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.impl.EditorsSplitters
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.project.Project
import kotlinx.coroutines.CoroutineScope
import org.jetbrains.annotations.ApiStatus

/**
 * The scope of a new composite: a child of the scope of the project manager of [project].
 * The scope of [splitters] is its second parent. The call creates the project manager when it does not exist.
 * A project manager that is not a [FileEditorManagerImpl] has no composite scope.
 */
@ApiStatus.Internal
fun compositeScopeFor(project: Project, splitters: EditorsSplitters, name: String): CoroutineScope {
  val manager = FileEditorManager.getInstance(project) as? FileEditorManagerImpl
                ?: error("No FileEditorManagerImpl for $project, so no scope for the composite $name")
  return manager.compositeScope(name, splitters.coroutineScope)
}

/**
 * The scope of a new composite with no window: a child of the scope of the project manager of [project].
 * The call creates the project manager when it does not exist.
 * A project manager that is not a [FileEditorManagerImpl] has no composite scope.
 */
@ApiStatus.Internal
fun compositeScopeFor(project: Project, name: String): CoroutineScope {
  val manager = FileEditorManager.getInstance(project) as? FileEditorManagerImpl
                ?: error("No FileEditorManagerImpl for $project, so no scope for the composite $name")
  return manager.compositeScope(name)
}
