// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.backend

import com.intellij.execution.filters.FileHyperlinkInfo
import com.intellij.execution.filters.HyperlinkInfo
import com.intellij.mock.MockProjectEx
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.eel.provider.getEelDescriptor
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import kotlinx.coroutines.Dispatchers
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.hyperlinks.TerminalFileHyperlinkDescriptors
import org.jetbrains.plugins.terminal.hyperlinks.TerminalHyperlinkId
import org.jetbrains.plugins.terminal.hyperlinks.session.TerminalHyperlinksSessionId
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.nio.file.Files
import java.nio.file.Path

private val SESSION_ID = TerminalHyperlinksSessionId(3)
private val HYPERLINK_ID = TerminalHyperlinkId(7)

/** The descriptor of a file hyperlink, read in the owner project of the hyperlinks session. */
@TerminalTestApplicationWithEel
@ParameterizedClass
class TerminalFileHyperlinkDescriptorsTest(private val eelHolder: EelHolder) {
  private val ownerProject: Project by projectFixture()
  private val tempDir: Path by tempPathFixture()

  @Test
  fun aFileHyperlinkAnswersItsDescriptorFromTheOwnerProject(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    assertThat(ownerProject.getEelDescriptor()).isEqualTo(eelHolder.eel.descriptor)
    val nioFile = Files.writeString(tempDir.resolve("Main.kt"), "fun main() {}")
    val file = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(nioFile))
    assertThat(file.toNioPath().asEelPath().descriptor).isEqualTo(eelHolder.eel.descriptor)
    val requests = mutableListOf<Triple<Project, TerminalHyperlinksSessionId, TerminalHyperlinkId>>()
    val descriptors = TerminalFileHyperlinkDescriptors { project, sessionId, hyperlinkId ->
      requests += Triple(project, sessionId, hyperlinkId)
      TestFileHyperlinkInfo(OpenFileDescriptor(ownerProject, file, 4, 2))
    }

    val descriptor = descriptors.descriptorOf(ownerProject, SESSION_ID, HYPERLINK_ID)

    assertThat(requests).containsExactly(Triple(ownerProject, SESSION_ID, HYPERLINK_ID))
    assertThat(descriptor?.file).isSameAs(file)
    assertThat(descriptor?.line).isEqualTo(4)
    assertThat(descriptor?.column).isEqualTo(2)
  }

  @Test
  fun aHyperlinkThatNamesNoFileAnswersNothing(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val descriptors = TerminalFileHyperlinkDescriptors { _, _, _ -> TestPlainHyperlinkInfo() }

    assertThat(descriptors.descriptorOf(ownerProject, SESSION_ID, HYPERLINK_ID)).isNull()
  }

  @Test
  fun aGoneHyperlinkAnswersNothing(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val descriptors = TerminalFileHyperlinkDescriptors { _, _, _ -> null }

    assertThat(descriptors.descriptorOf(ownerProject, SESSION_ID, HYPERLINK_ID)).isNull()
  }

  @Test
  fun anInvalidFileAnswersNothing(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val file = TestInvalidVirtualFile()
    val descriptors = TerminalFileHyperlinkDescriptors { _, _, _ -> TestFileHyperlinkInfo(OpenFileDescriptor(ownerProject, file, 1, 0)) }

    assertThat(descriptors.descriptorOf(ownerProject, SESSION_ID, HYPERLINK_ID)).isNull()
  }

  @Test
  fun aDisposedOwnerProjectReadsNoHyperlink(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val disposable = Disposer.newDisposable("TerminalFileHyperlinkDescriptorsTest")
    val disposedProject = MockProjectEx(disposable)
    Disposer.dispose(disposable)
    val descriptors = TerminalFileHyperlinkDescriptors { _, _, _ -> error("a disposed project reads no hyperlink") }

    assertThat(descriptors.descriptorOf(disposedProject, SESSION_ID, HYPERLINK_ID)).isNull()
  }
}

private class TestFileHyperlinkInfo(private val openFileDescriptor: OpenFileDescriptor?) : FileHyperlinkInfo {
  override fun getDescriptor(): OpenFileDescriptor? = openFileDescriptor

  override fun navigate(project: Project) = error("the descriptor read navigates nothing")
}

private class TestPlainHyperlinkInfo : HyperlinkInfo {
  override fun navigate(project: Project) = error("the descriptor read navigates nothing")
}

private class TestInvalidVirtualFile : LightVirtualFile("Gone.kt", "") {
  override fun isValid(): Boolean = false
}
