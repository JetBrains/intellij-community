// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.wm.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.createTestOpenProjectOptions
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CopyOnWriteArrayList

/** Reactive frame flow exposed by [WindowManagerEx.projectFrameFlow] and [TestWindowManager]. */
@TestApplication
internal class ProjectFrameFlowTest {
  private val owner by projectFixture(openAfterCreation = true)
  private val tempDir by tempPathFixture()

  @TestDisposable
  private lateinit var disposable: Disposable

  @Test
  fun `TestWindowManager exposes immediate frame value and emits assign, replace, and release off the EDT`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      assertThat(EDT.isCurrentThreadEdt()).isFalse()
      val windowManager = WindowManagerEx.getInstanceEx() as TestWindowManager
      val firstFrame = stubFrameHelper(owner)
      val secondFrame = stubFrameHelper(owner)
      Disposer.register(disposable) {
        windowManager.releaseFrame(firstFrame)
        windowManager.releaseFrame(secondFrame)
      }

      val flow = windowManager.projectFrameFlow(owner)
      assertThat(flow.value).isNull()
      assertThat(windowManager.getFrameHelper(owner)).isNull()

      val seen = CopyOnWriteArrayList<ProjectFrameHelper?>()
      val collector = launch(start = CoroutineStart.UNDISPATCHED) {
        flow.collect { seen.add(it) }
      }
      try {
        assertThat(seen).containsExactly(null)

        windowManager.assignFrame(firstFrame, owner)
        awaitSeen(seen, listOf(null, firstFrame))
        assertThat(flow.value).isSameAs(firstFrame)
        assertThat(windowManager.getFrameHelper(owner)).isSameAs(firstFrame)
        assertThat(windowManager.projectFrameFlow(owner).value).isSameAs(firstFrame)
        assertThat(windowManager.projectFrameHelpers).contains(firstFrame)

        LoggedErrorProcessor.executeAndReturnLoggedError {
          windowManager.assignFrame(secondFrame, owner)
        }
        awaitSeen(seen, listOf(null, firstFrame, secondFrame))
        assertThat(windowManager.getFrameHelper(owner)).isSameAs(secondFrame)

        // Releasing a superseded frame helper leaves the active one untouched.
        windowManager.releaseFrame(firstFrame)
        yield()
        assertThat(flow.value).isSameAs(secondFrame)

        windowManager.releaseFrame(secondFrame)
        awaitSeen(seen, listOf(null, firstFrame, secondFrame, null))
        assertThat(flow.value).isNull()
        assertThat(windowManager.getFrameHelper(owner)).isNull()
        assertThat(windowManager.projectFrameHelpers).doesNotContain(firstFrame, secondFrame)
      }
      finally {
        collector.cancelAndJoin()
      }
    }

  @Test
  fun `closing a project clears its frame from projectFrameFlow without retaining the helper`(): Unit =
    timeoutRunBlocking(context = Dispatchers.Default) {
      val windowManager = WindowManagerEx.getInstanceEx() as TestWindowManager
      val project = ProjectManagerEx.getInstanceEx().openProjectAsync(tempDir, createTestOpenProjectOptions())!!
      val flow = windowManager.projectFrameFlow(project)

      try {
        val frame = stubFrameHelper(project)
        windowManager.assignFrame(frame, project)
        assertThat(flow.value).isSameAs(frame)
      }
      finally {
        PlatformTestUtil.forceCloseProjectWithoutSaving(project)
      }

      assertThat(flow.value).isNull()
      assertThat(windowManager.getFrameHelper(project)).isNull()
      assertThat(windowManager.projectFrameHelpers).isEmpty()
      LeakHunter.checkLeak(windowManager, ProjectFrameHelper::class.java)
      LeakHunter.checkLeak(flow, ProjectFrameHelper::class.java)
    }
}
