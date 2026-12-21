// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.junit5Tests.unit.alsoWin.pyproject

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiElement
import com.intellij.python.pyproject.model.internal.discovery.DiscoveredPyProject
import com.intellij.python.pyproject.model.internal.discovery.HostInput
import com.intellij.python.pyproject.model.internal.graph.GraphWorkspace
import com.intellij.python.pyproject.model.internal.graph.NodeKey
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraph
import com.intellij.python.pyproject.model.internal.graph.PyProjectGraphService
import com.intellij.python.pyproject.model.internal.graph.PyProjectNode
import com.intellij.python.pyproject.model.internal.graph.ToolMembership
import com.intellij.python.pyproject.model.internal.host.HostRead
import com.intellij.python.pyproject.model.internal.host.HostSnapshot
import com.intellij.python.pyproject.model.internal.host.FileOwner
import com.intellij.python.pyproject.model.internal.host.HostVersion
import com.intellij.python.pyproject.model.internal.host.PyProjectHost
import com.intellij.python.pytools.common.FusId
import com.intellij.python.sdk.backend.PythonInterpreter
import com.intellij.python.sdk.backend.evolution.EvoPyProject
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.jetbrains.python.allure.Layers
import com.jetbrains.python.allure.Subsystems
import com.jetbrains.python.errorProcessing.PyResult
import com.jetbrains.python.project.PyProject
import com.jetbrains.python.project.PyProjectRootFiles
import com.jetbrains.python.project.PyProjectSettingsKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.time.Duration.Companion.seconds

/** Tests [PyProjectGraph.workspaceOf] and the pass of [PyProjectGraphService] with a fake host. */
@TestApplication
@Subsystems.IDE
@Layers.Functional
internal class PyProjectGraphServiceTest {
  private val uv = FusId("uv")
  private val pixi = FusId("pixi")

  @Test
  fun `a workspace has its root and its members`() {
    val graph = PyProjectGraph(listOf(node("root", ToolMembership(uv, null)), node("a", ToolMembership(uv, key("root"))), node("b")))

    val workspace = GraphWorkspace(uv, key("root"), listOf(key("a")))
    assertThat(graph.workspaceOf(key("root"))).isEqualTo(workspace)
    assertThat(graph.workspaceOf(key("a"))).isEqualTo(workspace)
    assertThat(graph.workspaceOf(key("b"))).isNull()
  }

  @Test
  fun `a workspace without members is no workspace`() {
    val graph = PyProjectGraph(listOf(node("root", ToolMembership(uv, null))))

    assertThat(graph.workspaceOf(key("root"))).isNull()
  }

  @Test
  fun `a workspace whose root is no node leaves its member standalone`() {
    val graph = PyProjectGraph(listOf(node("a", ToolMembership(uv, key("gone"))), node("b", ToolMembership(uv, key("gone")))))

    assertThat(graph.workspaceOf(key("a"))).isNull()
  }

  @Test
  fun `the first tool with a workspace wins`() {
    val graph = PyProjectGraph(listOf(
      node("uvRoot", ToolMembership(uv, null)),
      node("pixiRoot", ToolMembership(pixi, null)),
      node("a", ToolMembership(pixi, key("pixiRoot")), ToolMembership(uv, key("uvRoot"))),
    ))

    assertThat(graph.workspaceOf(key("a"))).isEqualTo(GraphWorkspace(pixi, key("pixiRoot"), listOf(key("a"))))
  }

  @Test
  fun `the tool order is part of the graph`() {
    val first = PyProjectGraph(listOf(node("a", ToolMembership(uv, null), ToolMembership(pixi, null))))
    val second = PyProjectGraph(listOf(node("a", ToolMembership(pixi, null), ToolMembership(uv, null))))

    assertThat(first).isNotEqualTo(second)
  }

  @Test
  fun `the wait ends without an event of the host`(): Unit = timeoutRunBlocking {
    val host = FakeHost(PyProjectGraph(listOf(node("a"))))
    withService(host) { service ->
      service.graph.filterNotNull().first()
      // A silent update: the host changes and sends no event.
      host.version.set(5)

      val read = service.awaitGraph(HostVersion(5))

      assertThat(read).isNotNull()
      assertThat(service.lastPass.value?.seenVersion).isEqualTo(HostVersion(5))
    }
  }

  @Test
  fun `an equal read publishes nothing`(): Unit = timeoutRunBlocking {
    val host = FakeHost(PyProjectGraph(listOf(node("a"))))
    withService(host) { service ->
      val first = service.graph.filterNotNull().first()
      host.version.set(3)

      service.awaitGraph(HostVersion(3))

      assertThat(service.graph.value).isSameAs(first)
      assertThat(service.lastPass.value?.seenVersion).isEqualTo(HostVersion(3))
    }
  }

  @Test
  fun `a changed read is published on an event of the host`(): Unit = timeoutRunBlocking {
    val host = FakeHost(PyProjectGraph(listOf(node("a"))))
    withService(host) { service ->
      service.graph.filterNotNull().first()
      val changed = PyProjectGraph(listOf(node("a"), node("b")))
      host.graph.set(changed)
      host.version.set(2)
      host.events.subscriptionCount.first { it > 0 }

      host.events.emit(Unit)

      assertThat(service.graph.filterNotNull().first { it.graph == changed }.version).isEqualTo(HostVersion(2))
    }
  }

  private suspend fun withService(host: FakeHost, test: suspend (PyProjectGraphService) -> Unit) {
    val scope = CoroutineScope(Job())
    try {
      test(PyProjectGraphService(host, scope, 10.seconds))
    }
    finally {
      scope.cancel()
    }
  }

  private fun key(name: String): NodeKey = NodeKey.Dir(Path.of("/projects", name))

  private fun node(name: String, vararg tools: ToolMembership): PyProjectNode = PyProjectNode(
    key = key(name),
    baseDir = Path.of("/projects", name),
    name = name,
    contentRoots = setOf(Path.of("/projects", name)),
    sourceRoots = emptySet(),
    excludedRoots = emptySet(),
    dependencies = emptySet(),
    tools = tools.toList(),
    interpreter = null,
  )

  /** A host without modules: each read gives the current [graph] at the current [version]. The pass uses nothing else. */
  private class FakeHost(graph: PyProjectGraph) : PyProjectHost {
    val graph = AtomicReference(graph)
    val version = AtomicLong(1)
    val events = MutableSharedFlow<Unit>()

    override val currentSnapshot: HostSnapshot get() = FakeSnapshot(HostVersion(version.get()), graph.get())

    override val changes: Flow<Unit> get() = events

    override suspend fun write(projects: List<DiscoveredPyProject>): HostVersion = unused()
    override suspend fun cleanup(): HostVersion = unused()
    override suspend fun awaitLoaded(): Unit = unused()
    override suspend fun readInput(): HostInput = unused()
    override fun <S : Any> readSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>): S = unused()
    override fun <S : Any> writeSettings(pyProject: PyProject, key: PyProjectSettingsKey<S>, state: S): Unit = unused()
    override suspend fun writeInterpreter(pyProject: PyProject, interpreter: PythonInterpreter?): PyResult<Unit> = unused()
    override suspend fun syncInterpreterLibraries(projects: Sequence<EvoPyProject>): Unit = unused()

  }

  /** A snapshot of [graph] at [version]. The pass reads only [read]. */
  private class FakeSnapshot(override val version: HostVersion, private val graph: PyProjectGraph) : HostSnapshot {
    override fun read(): HostRead = HostRead(version, graph, emptyMap())

    override fun pyProjects(): List<PyProject> = unused()
    override fun nodeOf(pyProject: PyProject): PyProjectNode = unused()
    override fun pyProjectOf(key: NodeKey): PyProject = unused()
    override fun pyProjectOf(module: Module): PyProject = unused()
    override fun candidateOf(module: Module): PyProject = unused()
    override fun dependenciesOf(pyProject: PyProject): List<PyProject> = unused()
    override fun pyProjectTomlDirOf(pyProject: PyProject): Path = unused()
    override fun ownerOf(file: VirtualFile): FileOwner = unused()
    override fun ownerOf(element: PsiElement): FileOwner = unused()
    override fun rootFilesOf(pyProject: PyProject): PyProjectRootFiles = unused()
    override fun isValid(pyProject: PyProject): Boolean = unused()
  }
}

private fun unused(): Nothing = throw UnsupportedOperationException("The pass of the graph does not call it")
