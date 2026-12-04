// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.lang.lsWidget.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.wm.WindowManager
import com.intellij.openapi.wm.ex.WindowManagerEx
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItem
import com.intellij.platform.lang.lsWidget.LanguageServiceWidgetItemsProvider
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout
import java.util.concurrent.ConcurrentHashMap

/**
 * The widget of a frame owner collects items and registers updaters for the owner and for every frame guest.
 * When a guest leaves the frame, the widget drops the items and the updaters of the guest.
 */
@TestApplication
@Timeout(30)
class LanguageServiceWidgetFrameGuestTest {
  private val ownerFixture = projectFixture(openAfterCreation = true)
  private val guestFixture = projectFixture(openAfterCreation = true)
  private val maskDisposableFixture = disposableFixture()

  private val owner: Project
    get() = ownerFixture.get()

  private val guest: Project
    get() = guestFixture.get()

  @BeforeEach
  fun joinGuest() {
    WindowManagerEx.getInstanceEx().addFrameGuest(owner, guest)
  }

  @AfterEach
  fun leaveGuest() {
    WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
  }

  @Test
  fun `the widget queries the owner and its guest, and drops a guest that leaves`(): Unit = timeoutRunBlocking {
    val provider = RecordingProvider()
    ExtensionTestUtil.maskExtensions(LanguageServiceWidgetItemsProvider.EP_NAME, listOf(provider), maskDisposableFixture.get())
    val widgetScope = CoroutineScope(coroutineContext + Job())
    val widget = LanguageServiceWidget(owner, widgetScope)
    try {
      widget.install(WindowManager.getInstance().getStatusBar(owner))
      withContext(Dispatchers.EDT) { widget.updateInTests(immediately = true) }
      assertEquals(setOf(owner, guest), provider.itemProjects)
      assertEquals(setOf(owner, guest), provider.updaterProjects)

      provider.itemProjects.clear()
      provider.updaterProjects.clear()
      WindowManagerEx.getInstanceEx().removeFrameGuest(guest)
      withContext(Dispatchers.EDT) { widget.updateInTests(immediately = true) }
      assertEquals(setOf(owner), provider.itemProjects)
      assertEquals(setOf(owner), provider.updaterProjects)
      assertTrue(guest in provider.disposedUpdaterProjects, "The updaters of the guest must be disposed")
    }
    finally {
      Disposer.dispose(widget)
      widgetScope.cancel()
    }
  }

  private class RecordingProvider : LanguageServiceWidgetItemsProvider() {
    val itemProjects: MutableSet<Project> = ConcurrentHashMap.newKeySet()
    val updaterProjects: MutableSet<Project> = ConcurrentHashMap.newKeySet()
    val disposedUpdaterProjects: MutableSet<Project> = ConcurrentHashMap.newKeySet()

    override fun createWidgetItems(project: Project, currentFile: VirtualFile?): List<LanguageServiceWidgetItem> {
      itemProjects.add(project)
      return emptyList()
    }

    override fun registerWidgetUpdaters(project: Project, widgetDisposable: Disposable, updateWidget: () -> Unit) {
      updaterProjects.add(project)
      Disposer.register(widgetDisposable) { disposedUpdaterProjects.add(project) }
    }
  }
}
