// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.internal.host

import com.intellij.openapi.module.Module
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import kotlinx.coroutines.flow.Flow

/** Reads the Python projects from the host. Each mode has its own implementation. */
internal interface HostReader {
  /** Reads the host version and the graph from one state of the host. */
  fun read(): HostRead

  /** The current version of the host, without a read of the graph. */
  fun version(): HostVersion

  /** An event for each change of the host that can change [read]. It only triggers a read: a read gets the version itself. */
  val changes: Flow<Unit>
}

/**
 * One read of the host: the [graph] at [version], and the module of each node that is on a module.
 *
 * The graph holds values, so two graphs can be compared. A module is an object: a module that the user removes and adds
 * again gives an equal graph and a new module. So [modules] comes from the same state as the graph, and [isSameAs]
 * compares the modules too.
 */
internal class HostRead(val version: HostVersion, val graph: PyProjectGraph, val modules: Map<NodeKey, Module>) {
  /** Whether [other] states the same projects, on the same modules. The version does not count. */
  fun isSameAs(other: HostRead): Boolean =
    graph == other.graph && modules.size == other.modules.size && modules.all { (key, module) -> other.modules[key] === module }
}
