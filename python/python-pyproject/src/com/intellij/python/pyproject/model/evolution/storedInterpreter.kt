// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.evolution

import com.intellij.openapi.project.Project
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.PythonInterpreterKey
import com.intellij.python.sdk.backend.PythonInterpreterRegistry
import com.intellij.python.sdk.backend.isInterpreterLibraryFlowEnabled
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.pyProject
import com.jetbrains.python.sdk.legacy.findBySdkName
import org.jetbrains.annotations.ApiStatus
import com.intellij.python.sdk.backend.PyInterpreterLibraryName
import com.intellij.python.sdk.backend.interpreterOwnerProjectDir

/**
 * The owner directory and the ref of the interpreter that [name] names, or `null` when the project has no directory.
 * The module stores the interpreter of its [com.jetbrains.python.project.PyProject], so the name alone decides. A member
 * of a tool workspace names the interpreter of the workspace root.
 */
internal fun Project.keyOf(name: PyInterpreterLibraryName): PythonInterpreterKey? {
  val projectDir = interpreterOwnerProjectDir ?: return null
  return PythonInterpreterKey(name.ownerDir.resolveIn(projectDir), name.ref)
}

/**
 * What a module stores to name its interpreter: the interpreter library entry, see [PyInterpreterLibraryName], or the
 * name of its Python SDK when [isInterpreterLibraryFlowEnabled] is off, see [sdkReferenceOf].
 */
internal sealed interface StoredInterpreterReference {
  data class Library(val key: PythonInterpreterKey) : StoredInterpreterReference
  data class SdkName(val name: String) : StoredInterpreterReference
}

/**
 * Whether [module] names an interpreter itself: an interpreter library entry, or in the legacy flow its own Python SDK,
 * see [ownSdkReferenceOf]. An inherited project SDK does not count. A module that names one is a Python project,
 * whatever its type, see [com.intellij.python.pyproject.model.internal.pyProject.baseDirOf].
 */
internal fun namesInterpreter(module: ModuleEntity): Boolean =
  if (isInterpreterLibraryFlowEnabled()) interpreterLibraryOf(module) != null
  else ownSdkReferenceOf(module) != null

/** What [module] stores to name its interpreter, read from [storage], see [StoredInterpreterReference]. */
internal fun Project.storedInterpreterReferenceOf(module: ModuleEntity, storage: EntityStorage): StoredInterpreterReference? =
  if (isInterpreterLibraryFlowEnabled()) interpreterLibraryOf(module)?.let { keyOf(it) }?.let(StoredInterpreterReference::Library)
  else sdkReferenceOf(module, storage)?.let(StoredInterpreterReference::SdkName)

/** The interpreter that [reference] names, see [StoredInterpreterReference]. Waits for the first list of the registry. */
internal suspend fun PythonInterpreterRegistry.find(reference: StoredInterpreterReference): PythonInterpreter? = when (reference) {
  is StoredInterpreterReference.Library -> find(reference.key)
  is StoredInterpreterReference.SdkName -> findBySdkName(reference.name)
}

/**
 * What this project stores to name its interpreter now, see [StoredInterpreterReference], or `null`. It reads the host
 * at its current version, see [com.intellij.python.pyproject.model.internal.host.PyProjectHost.currentSnapshot], not the
 * snapshot of the model.
 */
private fun PyProject.storedInterpreterReference(): StoredInterpreterReference? =
  PyProjectGraphService.getInstance(project).host.currentSnapshot.nodeOf(this)?.interpreter

/**
 * The key that the interpreter library entry of this project names, or `null`: the project has no entry, or the legacy
 * flow names the interpreter by its SDK. It reads the host itself, not the snapshot.
 */
internal fun PyProject.storedInterpreterKey(): PythonInterpreterKey? =
  when (val reference = storedInterpreterReference()) {
    is StoredInterpreterReference.Library -> reference.key
    is StoredInterpreterReference.SdkName, null -> null
  }

/**
 * The interpreter that this project stores now, see [StoredInterpreterReference], or `null`. It reads the host itself,
 * not the snapshot.
 *
 * For the code that writes interpreters and builds the project structure from them, such as the registry and the
 * configuration lock, which need the stored value at this instant. Every other caller asks the interpreter of its
 * Python project, `PyProject.getInterpreter`.
 */
@ApiStatus.Internal
suspend fun PyProject.readStoredInterpreter(): PythonInterpreter? =
  storedInterpreterReference()?.let { PythonInterpreterRegistry.getInstance(project).find(it) }
