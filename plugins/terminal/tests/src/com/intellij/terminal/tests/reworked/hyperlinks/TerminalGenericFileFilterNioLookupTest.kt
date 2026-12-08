// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.terminal.tests.reworked.hyperlinks

import com.intellij.openapi.project.Project
import com.intellij.platform.eel.provider.asEelPath
import com.intellij.platform.testFramework.junit5.eel.params.api.EelHolder
import com.intellij.terminal.backend.hyperlinks.TerminalHyperlinkFilterContextImpl
import com.intellij.terminal.backend.hyperlinks.filter.TerminalGenericFileFilter
import com.intellij.terminal.backend.hyperlinks.filter.TerminalNioFileLookup
import com.intellij.terminal.tests.eel.TerminalTestApplicationWithEel
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.plugins.terminal.hyperlinks.TerminalFileHyperlinkInfo
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import org.mockito.Mockito.mock
import java.nio.file.Files
import java.nio.file.Path

/**
 * Runs the file path filter against the file system of the target Eel environment, as the hover mode does.
 */
@TerminalTestApplicationWithEel
@ParameterizedClass
internal class TerminalGenericFileFilterNioLookupTest(private val eelHolder: EelHolder) {

  private val tempDir: Path by tempPathFixture()

  private val project = mock(Project::class.java)

  @Test
  fun `trailing dot after an existing file`() {
    val eelDescriptor = eelHolder.eel.descriptor
    val eelFile = Files.createFile(tempDir.resolve("a.txt")).asEelPath()
    val absolutePath = eelFile.toString()
    val line = "see $absolutePath."
    val filter = TerminalGenericFileFilter(project, eelDescriptor, null, TerminalNioFileLookup())
    val item = filter.applyFilter(line, line.length)!!.resultItems.single()
    assertThat(line.substring(item.highlightStartOffset, item.highlightEndOffset)).isEqualTo(absolutePath)
    assertThat((item.hyperlinkInfo as TerminalFileHyperlinkInfo).path).isEqualTo(eelFile)
  }

  @Test
  fun `trailing dots after an existing relative file are not a part of the link`() {
    val eelDescriptor = eelHolder.eel.descriptor
    val file = Files.createFile(tempDir.resolve("a.txt")).asEelPath()
    val workingDirectory = tempDir.asEelPath()
    val context = TerminalHyperlinkFilterContextImpl(eelDescriptor, workingDirectory)
    context.updateCurrentDirectory(workingDirectory.toString())
    val filter = TerminalGenericFileFilter(project, eelDescriptor, context, TerminalNioFileLookup())
    for ((line, expectedPaths) in listOf("Compiling a.txt..." to listOf(file), "see a.txt.:10" to emptyList())) {
      val linkedPaths = filter.applyFilter(line, line.length)?.resultItems.orEmpty().map {
        (it.hyperlinkInfo as TerminalFileHyperlinkInfo).path
      }
      assertThat(linkedPaths).`as`(line).isEqualTo(expectedPaths)
    }
  }
}
