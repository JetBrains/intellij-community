// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION") // The only reader of the module roots. IJ Light replaces it.

package com.jetbrains.python.project

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.service
import com.intellij.openapi.module.Module
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.psi.search.DelegatingGlobalSearchScope
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.ProjectScope
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.project.impl.PyProjectService
import org.jetbrains.annotations.ApiStatus

/**
 * The content roots of this project that exist. [PyProject.baseDir] is the path of one of them when the project is read,
 * and it does not follow a later change. Empty for a project whose module is gone.
 *
 * Each root is valid during the read action of the caller. The module can still name a root whose directory is gone,
 * and a call on such a file throws, so this list leaves it out. The other roots of this file do the same.
 */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.contentRoots: List<VirtualFile> get() = rootFiles().contentRoots

/** The source roots of this project that exist, the test source roots too when [includingTests] is set. */
@ApiStatus.Internal
@RequiresReadLock(generateAssertion = false)
fun PyProject.sourceRoots(includingTests: Boolean = true): List<VirtualFile> = rootFiles().sourceRoots(includingTests)

/** The test source roots and the test resource roots of this project that exist. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.testSourceRoots: List<VirtualFile> get() = rootFiles().testSourceRoots

/** The excluded roots of this project that exist. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.excludeRoots: List<VirtualFile> get() = rootFiles().excludeRoots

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
fun PyProject.containsFile(file: VirtualFile): Boolean = rootFiles().containsFile(file)

/**
 * The files for which [containsFile] is true, as a scope for an index search. It has no file of a dependency.
 * It asks [containsFile] at each check, so it follows a later change of the roots.
 */
@get:ApiStatus.Internal
val PyProject.contentScope: GlobalSearchScope get() = PyProjectContentScope(this)

private class PyProjectContentScope(private val pyProject: PyProject) :
  DelegatingGlobalSearchScope(ProjectScope.getContentScope(pyProject.project), pyProject) {
  override fun contains(file: VirtualFile): Boolean = pyProject.containsFile(file)
}

/**
 * The Python projects that this project depends on directly, as they are now. For a project with a `pyproject.toml`,
 * these are the dependencies that the file declares. For another project, these are the project links that the user
 * set. Empty for a project whose module is gone.
 */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.dependencies: List<PyProject> get() = service.getDependencies(this)

/** The [dependencies] of this project, and their dependencies in turn. Each project comes once, and this project not. */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PyProject.allDependencies: List<PyProject>
  get() {
    val found = LinkedHashMap<String, PyProject>()
    val queue = ArrayDeque(dependencies)
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (next.name == name || found.putIfAbsent(next.name, next) != null) continue
      queue += next.dependencies
    }
    return found.values.toList()
  }

/**
 * The roots of one [PyProject] as files. Each list holds only the roots that exist, and each file is valid during the
 * read action of the caller. The Python project model gives them, see [PyProjectService.getRootFiles].
 */
@ApiStatus.Internal
interface PyProjectRootFiles {
  /** See [PyProject.contentRoots]. */
  val contentRoots: List<VirtualFile>

  /** See [PyProject.sourceRoots]. */
  fun sourceRoots(includingTests: Boolean): List<VirtualFile>

  /** See [PyProject.testSourceRoots]. */
  val testSourceRoots: List<VirtualFile>

  /** See [PyProject.excludeRoots]. */
  val excludeRoots: List<VirtualFile>

  /** See [PyProject.containsFile]. */
  fun containsFile(file: VirtualFile): Boolean
}

/** The roots of this project, see [PyProjectRootFiles]. */
private fun PyProject.rootFiles(): PyProjectRootFiles = service.getRootFiles(this)

/**
 * This module as a [PyProject] as it is now. [PyProject.Companion.asPyProject] waits for the synchronization with the
 * JPS model, and this property does not wait. `null` for a module that is no Python project. For a caller that cannot
 * suspend and gets a module from the platform, such as a run configuration or a PSI element.
 *
 * While the project opens, the answer can come from the cache of the last session. Use this property where the next
 * call corrects a stale answer, such as resolve, an inspection or the start of a run configuration. One-time work that
 * keeps its result, such as a facet setup, uses [PyProject.Companion.asPyProject].
 */
@get:ApiStatus.Internal
val Module.pyProject: PyProject? get() = service.getPyProjectWithoutJpsSync(this)

/**
 * The [PyProject] of this element, as it is now, see [Module.pyProject]. `null` for an element outside a Python
 * project, such as a library file.
 */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PsiElement.pyProject: PyProject? get() = service.findPyProject(this)

/** The [PyProject] of [file] in this project, as it is now. See [PsiElement.pyProject]. */
@ApiStatus.Internal
@RequiresReadLock(generateAssertion = false)
fun Project.findPyProjectForFile(file: VirtualFile): PyProject? = service.findPyProject(this, file)

/**
 * The [PyProject] of this element, or the module of its file as a candidate, see [asPyProjectCandidate]. For the
 * settings that a module keeps also when it is no Python project yet. `null` for an element outside each module.
 */
@get:ApiStatus.Internal
@get:RequiresReadLock(generateAssertion = false)
val PsiElement.pyProjectCandidate: PyProject? get() = service.findPyProjectCandidate(this)

/** The [PyProject] of [file] in this project, or the module of [file] as a candidate. See [PsiElement.pyProjectCandidate]. */
@ApiStatus.Internal
@RequiresReadLock(generateAssertion = false)
fun Project.findPyProjectCandidateForFile(file: VirtualFile): PyProject? = service.findPyProjectCandidate(this, file)

/** The [PyProject] whose [PyProject.name] is [name], as it is now, or `null`. See [pyProjects]. */
@ApiStatus.Internal
fun Project.findPyProjectByName(name: String): PyProject? = pyProjects.firstOrNull { it.name == name }

private val service get() = ApplicationManager.getApplication().service<PyProjectService>()
