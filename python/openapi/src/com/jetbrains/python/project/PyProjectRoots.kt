// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION") // The only reader of the module roots. IJ Light replaces it.

package com.jetbrains.python.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.project.impl.PyProjectService
import kotlinx.coroutines.flow.Flow
import org.jetbrains.annotations.ApiStatus

/**
 * The content roots of this project that exist. [PyProject.baseDir] is the path of one of them when the project is read,
 * and it does not follow a later change. Empty for a project whose module is gone.
 */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.contentRoots: List<VirtualFile> get() = rootManager()?.contentRoots?.toList().orEmpty()

/** The source roots of this project, the test source roots too when [includingTests] is set. */
@ApiStatus.Internal
@RequiresReadLock(generateAssertion = false)
fun PyProject.sourceRoots(includingTests: Boolean = true): List<VirtualFile> =
  rootManager()?.getSourceRoots(includingTests)?.toList().orEmpty()

/** The test source roots and the test resource roots of this project. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.testSourceRoots: List<VirtualFile>
  get() = rootManager()?.contentEntries.orEmpty().flatMap { it.sourceFolders.asList() }.filter { it.isTestSource }.mapNotNull { it.file }

/** The excluded roots of this project. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.excludeRoots: List<VirtualFile> get() = rootManager()?.excludeRoots?.toList().orEmpty()

/** The source roots and then the content roots of this project, each root once. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.sourceAndContentRoots: Set<VirtualFile> get() = LinkedHashSet(sourceRoots()) + contentRoots

/**
 * Whether [file] is in a content root of this project, and is not excluded. A file of the interpreter or of a library
 * is not in a content root.
 */
@ApiStatus.Internal
@RequiresReadLock(generateAssertion = false)
fun PyProject.containsFile(file: VirtualFile): Boolean = rootManager()?.fileIndex?.isInContent(file) == true

/** The root manager of the module of this project, or `null` when the module is gone. */
private fun PyProject.rootManager(): ModuleRootManager? = residesOnModule.takeUnless { it.isDisposed }?.let(ModuleRootManager::getInstance)

/**
 * This module as a [PyProject] in the current workspace model, without the wait for the synchronization with the JPS
 * model that [PyProject.Companion.asPyProject] makes. `null` for a module that is no Python project. For a caller that
 * cannot suspend and gets a module from the platform, such as a run configuration or a PSI element.
 *
 * While the project opens, the workspace model can be the cache of the last session. Use this function where a stale
 * answer is corrected by the next call, such as resolve, an inspection or the start of a run configuration. One-time work
 * that keeps its result, such as a facet setup, uses [PyProject.Companion.asPyProject].
 */
@ApiStatus.Internal
fun Module.asPyProjectWithoutJpsSync(): PyProject? = service.getPyProjectWithoutJpsSync(this)

/** The [PyProject] whose [PyProject.name] is [name], in the current workspace model, or `null`. */
@ApiStatus.Internal
fun Project.findPyProjectByName(name: String): PyProject? = getPyProjectsWithoutJpsSync().firstOrNull { it.name == name }

/**
 * An event for the current snapshot of the Python projects, and then an event after each new snapshot: a [PyProject] is
 * added or removed, its interpreter changes, or its content roots, source roots or exclusions change. The snapshot is
 * the one of `EvoPyProjectModel`, so a reader of the model sees the new state when the event arrives. A root directory
 * that appears or disappears on disk with no change of the project model gives no event.
 *
 * The first event comes at once, so a collector loses no change between its first read and the subscription. A
 * collector compares the state that it reads with the state that it applied before, and does nothing when they are
 * equal. The collector holds no read lock.
 *
 * For a caller below `intellij.python.pyproject` that reads the roots or the [PyProject]s again on each change. A
 * caller that can see `EvoPyProjectModel` follows its `snapshotFlow()` instead.
 */
@ApiStatus.Internal
fun Project.pyProjectRootsChanges(): Flow<Unit> = service.pyProjectRootsChanges(this)

private val service get() = ApplicationManager.getApplication().service<PyProjectService>()
