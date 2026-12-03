// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.codeStyle

import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.codeStyle.CodeStyleManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.LocalTimeCounter
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

val xmlContent = """<root>
<body>
<arm>
<hand/>
</arm>
<arm></arm>
<leg></leg>
<leg>
<foot/>
</leg>
</body>
</root>"""

val lineIndents = listOf(
  "",
  "    ",
  "        ",
  "            ",
  "        ",
  "        ",
  "        ",
  "        ",
  "            ",
  "        ",
  "    ",
  ""
)

@TestApplication
class GetLineIndentsTest {
  companion object {
    private val projectFixture = projectFixture()
  }

  private val project get() = projectFixture.get()

  @Test
  fun testGetLineIndentsEmpty(): Unit = timeoutRunBlocking {
    val codeStyleManager = CodeStyleManager.getInstance(project)
    val file = createFile("a.xml", "")
    assertEquals(emptyList<String>(), readAction { codeStyleManager.getLineIndents(file) })
  }

  @Test
  fun testGetLineIndentsXml(): Unit = timeoutRunBlocking {
    val codeStyleManager = CodeStyleManager.getInstance(project)
    val file = createFile("a.xml", xmlContent)
    assertEquals(lineIndents.toVisual(), readAction { codeStyleManager.getLineIndents(file) }?.toVisual())
  }

  private fun createFile(fileName: String, text: String): PsiFile {
    val fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName)
    return PsiFileFactory.getInstance(project).createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false)
  }

  private fun Iterable<String>.toVisual() =
    joinToString("\n") { "*".repeat(it.length) }

}
