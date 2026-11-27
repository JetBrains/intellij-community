// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.tasks.context

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test

/** The editors context of one project of a workspace with two projects in one window. */
@TestApplication
internal class EditorsContextWorkspaceTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun clearOfTheHostContextKeepsThePendingTabsOfTheMember(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val a = setup.createFile(setup.hostProject, "a.txt")
    val b = setup.createFile(setup.memberProject, "b.txt")
    val memberKey = FileUtil.toSystemIndependentName(checkNotNull(setup.memberProject.basePath))
    @Suppress("UNCHECKED_CAST")
    (setup.workspaceManager as PersistentStateComponent<Element>).loadState(Element("state").addContent(Element("leaf")
      .addContent(savedFileElement(a, memberKey = null))
      .addContent(savedFileElement(b, memberKey = memberKey))))
    // the member does not restore its tabs, so the tab of b stays pending in the window, as after a close of the member
    assertThat(setup.hostManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    assertThat(setup.hostManager.openFiles).containsExactly(a)

    WorkingContextManager.getInstance(setup.hostProject).clearContext()

    assertThat(setup.hostManager.openFiles).isEmpty()
    assertThat(setup.memberManager.restoreTabs(requestFocus = false, isLazyComposite = false)).isTrue()
    assertThat(setup.memberManager.openFiles).containsExactly(b)
  }

  /** A saved `file` element of [file] with no editor state. */
  private fun savedFileElement(file: VirtualFile, memberKey: String?): Element {
    val element = Element("file").addContent(Element("entry").setAttribute("file", file.url))
    if (memberKey != null) {
      element.setAttribute("member", memberKey)
    }
    return element
  }
}
