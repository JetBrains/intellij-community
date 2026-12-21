// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.intellij.util.concurrency.annotations.RequiresReadLock
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import java.nio.file.Path

/**
 * A state of the host. Each write to the host gives a later version.
 *
 * A reader of the host has seen a write when the version of its last read is at this version or later.
 */
@JvmInline
internal value class HostVersion(val value: Long) : Comparable<HostVersion> {
  override fun compareTo(other: HostVersion): Int = value.compareTo(other.value)
}

/**
 * One state of the host at [version], see [PyProjectHost.currentSnapshot]. It holds no copy of the projects: each call
 * reads the state. A question about one project, one module or one file reads only what it needs. Only [read] reads all
 * the projects.
 *
 * The questions about a file and about the roots go to the indexes of the platform where the host has modules. Those
 * indexes answer for the current state.
 */
internal interface HostSnapshot {
  val version: HostVersion

  /** The graph of all the projects, with the [PyProject] of each node, from one scan. */
  fun read(): HostRead

  /** The [PyProject] of each project. */
  fun pyProjects(): List<PyProject>

  /** The node of [pyProject], or `null` when the snapshot has no such project. */
  fun nodeOf(pyProject: PyProject): PyProjectNode?

  /** The [PyProject] of [key], or `null` when the snapshot has no such project. */
  fun pyProjectOf(key: NodeKey): PyProject?

  /** The [PyProject] that [module] maps to, or `null`. */
  fun pyProjectOf(module: Module): PyProject?

  /** [module] as a [PyProject] at its content root, also when it is no Python project yet, or `null`. */
  fun candidateOf(module: Module): PyProject?

  /** The projects of the snapshot that [pyProject] depends on. */
  fun dependenciesOf(pyProject: PyProject): List<PyProject>

  /** The directory of the `pyproject.toml` of [pyProject], or `null` when it has none. */
  fun pyProjectTomlDirOf(pyProject: PyProject): Path?

  /** The owner of [file]. */
  @RequiresReadLock
  fun ownerOf(file: VirtualFile): FileOwner

  /** The owner of the file of [element]. */
  @RequiresReadLock
  fun ownerOf(element: PsiElement): FileOwner

  /** The roots of [pyProject] as files. */
  fun rootFilesOf(pyProject: PyProject): PyProjectRootFiles

  /** Whether [pyProject] is still a project of the host, see [PyProject.isValid]. */
  fun isValid(pyProject: PyProject): Boolean
}

/** What holds a file: a Python project, a module of the platform, or nothing of the host. */
internal sealed interface FileOwner {
  /** The file is in [pyProject]. */
  class Project(val pyProject: PyProject) : FileOwner

  /** The file is in [module]. The module maps to a project, see [HostSnapshot.pyProjectOf], or it is no Python project. */
  class Module(val module: com.intellij.openapi.module.Module) : FileOwner

  /** No project and no module holds the file. */
  object None : FileOwner
}

/** The project that holds the file of [owner], or `null`. */
internal fun HostSnapshot.pyProjectOf(owner: FileOwner): PyProject? = when (owner) {
  is FileOwner.Project -> owner.pyProject
  is FileOwner.Module -> pyProjectOf(owner.module)
  FileOwner.None -> null
}

/** The project that holds the file of [owner], or the module of the file as a candidate, see [HostSnapshot.candidateOf], or `null`. */
internal fun HostSnapshot.candidateOf(owner: FileOwner): PyProject? = when (owner) {
  is FileOwner.Project -> owner.pyProject
  is FileOwner.Module -> candidateOf(owner.module)
  FileOwner.None -> null
}

/**
 * One read of all the projects of a [HostSnapshot]: the [graph] at [version] and the [PyProject] of each node. It is a
 * value. It holds no state of the host, so the pass of the graph and the snapshot of the model can keep it.
 *
 * The graph holds values, so two graphs can be compared. A module is an object: a module that the user removes and adds
 * again gives an equal graph and a new module. So [isSameAs] compares the modules too.
 *
 * @param pyProjects the [PyProject] of each node of [graph]. Each reader of this read gets the same objects.
 * @param keyOfOtherModule the key of the node that a module maps to, when the module is not the module of a node. A
 *   host without modules maps a module of the platform to the project at its content root.
 */
internal class HostRead(
  val version: HostVersion,
  val graph: PyProjectGraph,
  val pyProjects: Map<NodeKey, PyProject>,
  private val keyOfOtherModule: (Module) -> NodeKey? = { null },
) {
  private val keysByModule: Map<Module, NodeKey> =
    pyProjects.entries.mapNotNull { (key, pyProject) -> pyProject.platformModule?.let { it to key } }.toMap()

  private val keysByPyProject: Map<PyProject, NodeKey> = pyProjects.entries.associate { (key, pyProject) -> pyProject to key }

  /** The key of the node that [module] maps to, or `null`. */
  fun keyOf(module: Module): NodeKey? = keysByModule[module] ?: keyOfOtherModule(module)

  /**
   * The key of the node of [pyProject], or `null`. A project on a module matches by its module, because a module that
   * gets one more content root can get another base dir. A project without a module matches by its base dir.
   */
  fun keyOf(pyProject: PyProject): NodeKey? {
    val module = pyProject.platformModule
    return if (module != null) keysByModule[module] else keysByPyProject[pyProject]
  }

  /** The node of [pyProject] in this read, see [keyOf]. */
  fun nodeOf(pyProject: PyProject): PyProjectNode? = keyOf(pyProject)?.let(graph::get)

  /** Whether [other] states the same projects, on the same modules. The version does not count. */
  fun isSameAs(other: HostRead): Boolean =
    graph == other.graph && graph.projects.all { pyProjects[it.key]?.platformModule === other.pyProjects[it.key]?.platformModule }
}
