// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.fileEditor

import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.fileEditor.impl.EditorComposite
import com.intellij.openapi.fileEditor.impl.FileEditorManagerImpl
import com.intellij.openapi.fileEditor.workspace.EditorOpenRequest
import com.intellij.openapi.fileEditor.workspace.EditorTabActivation
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.fileEditor.parseFileEntry
import com.intellij.platform.fileEditor.writeWindow
import com.intellij.platform.ide.ideFingerprint
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.TwoProjectWorkspace
import com.intellij.testFramework.junit5.fixture.twoProjectWorkspaceFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test

/** The saved layout of a workspace with two members. */
@TestApplication
internal class WorkspaceEditorLayoutTest {
  private val fixture = twoProjectWorkspaceFixture()

  @Test
  fun fileEntryWritesTheMemberKey(): Unit = timeoutRunBlocking(context = Dispatchers.UiWithModelAccess) {
    val setup = fixture.get()
    val hostFile = setup.createFile(setup.hostProject, "a.txt")
    val memberFile = setup.createFile(setup.memberProject, "b.txt")
    val memberKey = FileUtil.toSystemIndependentName(checkNotNull(setup.memberProject.basePath))

    val hostElement = writtenFileElement(setup, setup.hostManager, hostFile)
    val memberElement = writtenFileElement(setup, setup.memberManager, memberFile)

    assertThat(hostElement.getAttributeValue("member")).isNull()
    assertThat(memberElement.getAttributeValue("member")).isEqualTo(memberKey)
    assertThat(parseFileEntry(hostElement, ideFingerprint()).memberKey).isNull()
    assertThat(parseFileEntry(memberElement, ideFingerprint()).memberKey).isEqualTo(memberKey)
  }

  /** Opens [file] through [manager] and gives the `file` element that the save of its window writes. */
  private suspend fun writtenFileElement(setup: TwoProjectWorkspace, manager: FileEditorManagerImpl, file: VirtualFile): Element {
    val composite = manager.open(EditorOpenRequest(file, EditorTabActivation.SELECT)) as EditorComposite
    val window = setup.workspaceManager.windowOf(composite)!!
    val leaf = Element("leaf")
    writeWindow(leaf, window, emptyMap())
    return leaf.getChildren("file").single { parseFileEntry(it, ideFingerprint()).url == file.url }
  }
}
