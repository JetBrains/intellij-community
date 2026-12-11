// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.xdebugger

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.loadProject
import com.intellij.xdebugger.breakpoints.SuspendPolicy
import com.intellij.xdebugger.breakpoints.XBreakpointProperties
import com.intellij.xdebugger.breakpoints.XBreakpointType
import com.intellij.xdebugger.breakpoints.XLineBreakpointTypeBase
import com.intellij.xdebugger.impl.BreakpointManagerState
import com.intellij.xdebugger.impl.breakpoints.LineBreakpointState
import com.intellij.xdebugger.impl.breakpoints.XBreakpointDependencyState
import com.intellij.xdebugger.impl.breakpoints.XBreakpointManagerImpl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.io.path.writeText

@TestApplication
internal class XPendingBreakpointTest {
  private val projectDir = tempPathFixture()
  private val type = object : XLineBreakpointTypeBase("pending-line", "Test Line", null) {}

  @Test
  fun pendingBreakpointsSurviveProjectClose(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
    val projects = ProjectManagerEx.getInstanceEx()
    val project = requireNotNull(projects.openProjectAsync(projectDir.get(), createTestOpenProjectOptions()))
    try {
      loadPendingBreakpoints(project)
    }
    finally {
      projects.forceCloseProjectAsync(project, save = true)
    }

    assertThat(projectDir.get().resolve(".idea/workspace.xml")).isRegularFile()
    loadProject(projectDir.get()) { reopened ->
      val manager = XDebuggerManager.getInstance(reopened).breakpointManager as XBreakpointManagerImpl
      assertThat(manager.getBreakpoints(type)).isEmpty()
      XBreakpointType.EXTENSION_POINT_NAME.point.registerExtension(type, disposable)
      assertLinkedBreakpoints(manager)
    }
  }

  @Test
  fun bindBreakpointToFileAtSavedUrlDuringRegistration(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
    loadProject(projectDir.get()) { project ->
      val path = projectDir.get().resolve("source.txt")
      path.writeText("first\n")
      val original = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path))
      val url = original.url
      val lateType = object : XLineBreakpointTypeBase("replaced-file", "Test Line", null) {
        override fun createProperties(): XBreakpointProperties<*>? {
          original.rename(this, "moved.txt")
          original.parent.createChildData(this, "source.txt")
          return null
        }
      }
      val manager = XDebuggerManager.getInstance(project).breakpointManager as XBreakpointManagerImpl
      manager.loadState(BreakpointManagerState().apply {
        breakpoints.add(LineBreakpointState(true, lateType.id, url, 0, 1, SuspendPolicy.ALL))
      })
      withContext(Dispatchers.EDT) {
        writeAction {
          XBreakpointType.EXTENSION_POINT_NAME.point.registerExtension(lateType, disposable)
          original.delete(this@XPendingBreakpointTest)
        }
      }
      val replacement = requireNotNull(VirtualFileManager.getInstance().findFileByUrl(url))
      assertThat(manager.findBreakpointAtLine(lateType, replacement, 0)).isNotNull()
      assertThat(manager.lineBreakpointManager.getFileBreakpoints(replacement)).hasSize(1)
    }
  }

  @Test
  fun failedRegistrationSavesEachPendingBreakpointOnce(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
    loadProject(projectDir.get()) { project ->
      val manager = XDebuggerManager.getInstance(project).breakpointManager as XBreakpointManagerImpl
      val failure = IllegalStateException("File lookup failed during registration")
      val url = projectDir.get().resolve("source.txt").toUri().toString()
      val failing = object : LineBreakpointState(true, type.id, url, 0, 0, SuspendPolicy.ALL) {
        private var failNextLookup = true

        override fun getFileUrl(): String {
          if (failNextLookup && manager.getBreakpoints(type).any { it.line == line }) {
            failNextLookup = false
            throw failure
          }
          return super.getFileUrl()
        }
      }
      loadPendingBreakpoints(project, failing)
      val error = LoggedErrorProcessor.executeAndReturnLoggedError {
        XBreakpointType.EXTENSION_POINT_NAME.point.registerExtension(type, disposable)
      }
      assertThat(error).isSameAs(failure)
      assertThat(manager.getBreakpoints(type)).isEmpty()
      assertThat(manager.lineBreakpointManager.getAllBreakpoints().filter { it.type.id == type.id }).isEmpty()
      val source = requireNotNull(VirtualFileManager.getInstance().findFileByNioPath(projectDir.get().resolve("source.txt")))
      assertThat(manager.lineBreakpointManager.getFileBreakpoints(source)).isEmpty()

      val saved = manager.saveState(BreakpointManagerState())
      assertThat(saved.breakpoints.filter { it.typeId == type.id }.map { (it as LineBreakpointState).line })
        .containsExactlyInAnyOrder(0, 1, 2)
      manager.loadState(saved)
      assertThat(manager.getBreakpoints(type).map { it.line }).containsExactlyInAnyOrder(0, 1, 2)
    }
  }

  @Test
  fun restoreLinkedBreakpointsAroundRecordWithoutUrl(@TestDisposable disposable: Disposable) = timeoutRunBlocking {
    loadProject(projectDir.get()) { project ->
      val missingUrl = LineBreakpointState().apply { typeId = type.id }
      val manager = loadPendingBreakpoints(project, missingUrl)
      XBreakpointType.EXTENSION_POINT_NAME.point.registerExtension(type, disposable)
      assertLinkedBreakpoints(manager)

      val saved = manager.saveState(BreakpointManagerState())
      saved.breakpoints.add(0, missingUrl)
      manager.loadState(saved)
      assertLinkedBreakpoints(manager)
    }
  }

  private fun assertLinkedBreakpoints(manager: XBreakpointManagerImpl) {
    val file = requireNotNull(VirtualFileManager.getInstance().findFileByNioPath(projectDir.get().resolve("source.txt")))
    val master = requireNotNull(manager.findBreakpointAtLine(type, file, 1))
    val dependent = requireNotNull(manager.findBreakpointAtLine(type, file, 2))
    assertThat(manager.getBreakpoints(type)).containsExactlyInAnyOrder(master, dependent)
    assertThat(manager.dependentBreakpointManager.getMasterBreakpoint(dependent)).isSameAs(master)
    assertThat(manager.dependentBreakpointManager.isLeaveEnabled(dependent)).isTrue()
  }

  private fun loadPendingBreakpoints(project: Project, invalid: LineBreakpointState? = null): XBreakpointManagerImpl {
    val path = projectDir.get().resolve("source.txt")
    path.writeText("first\nsecond\nthird\n")
    val url = requireNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(path)).url
    val state = BreakpointManagerState()
    state.breakpoints.add(LineBreakpointState(true, type.id, url, 1, 1, SuspendPolicy.ALL).apply {
      dependencyState = XBreakpointDependencyState("0")
    })
    if (invalid != null) state.breakpoints.add(invalid)
    state.breakpoints.add(LineBreakpointState(true, type.id, url, 2, 2, SuspendPolicy.ALL).apply {
      dependencyState = XBreakpointDependencyState(null, "0", true)
    })
    val manager = XDebuggerManager.getInstance(project).breakpointManager as XBreakpointManagerImpl
    manager.loadState(state)
    assertThat(manager.getBreakpoints(type)).isEmpty()
    return manager
  }
}
