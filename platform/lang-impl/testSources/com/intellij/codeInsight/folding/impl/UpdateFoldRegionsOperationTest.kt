// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.folding.impl

import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.lang.folding.FoldingDescriptor
import com.intellij.openapi.application.EDT
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.FoldingGroup
import com.intellij.openapi.editor.ex.EditorEx
import com.intellij.openapi.editor.ex.FoldingModelEx
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class UpdateFoldRegionsOperationTest {
  private companion object {
    val projectFixture = projectFixture(openAfterCreation = true)
    const val TEXT = "class Sample {\n  void first() {\n  }\n  void second() {\n  }\n}\n"
  }

  @Test
  fun `a zombie that does not match goes away with the other zombies of its group`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val firstRange = TextRange.from(TEXT.indexOf("first"), "first".length)
    val secondRange = TextRange.from(TEXT.indexOf("second"), "second".length)
    withEditor { editor, psiFile ->
      withContext(Dispatchers.EDT) {
        val zombieGroup = FoldingGroup.newGroup("zombie-group")
        var firstZombie: FoldRegion? = null
        var secondZombie: FoldRegion? = null
        editor.foldingModel.runBatchFoldingOperation {
          firstZombie = addZombie(editor, firstRange, zombieGroup)
          secondZombie = addZombie(editor, secondRange, zombieGroup)
          requireNotNull(firstZombie).isExpanded = false
        }
        val descriptor = FoldingDescriptor(psiFile.node, firstRange, FoldingGroup.newGroup("pass-group"), emptySet(), false, "{...}", false)
        val regionInfo = FoldingUpdate.RegionInfo(descriptor, psiFile, null, false, false)
        val operation = UpdateFoldRegionsOperation(
          project,
          editor,
          psiFile,
          listOf(regionInfo),
          UpdateFoldRegionsOperation.ApplyDefaultStateMode.NO,
          true,
          false,
        )
        editor.foldingModel.runBatchFoldingOperation(operation)
        assertThat(requireNotNull(firstZombie).isValid).isFalse()
        assertThat(requireNotNull(secondZombie).isValid).isFalse()
        assertThat(editor.foldingModel.getFoldRegion(firstRange.startOffset, firstRange.endOffset)).isNotNull()
      }
    }
  }

  private fun addZombie(editor: Editor, range: TextRange, group: FoldingGroup): FoldRegion {
    val model = editor.foldingModel as FoldingModelEx
    val zombie = requireNotNull(model.createFoldRegion(range.startOffset, range.endOffset, "zombie", group, false))
    zombie.putUserData(FoldingKeys.ZOMBIE_REGION_KEY, true)
    return zombie
  }

  private suspend fun withEditor(action: suspend (Editor, PsiFile) -> Unit) {
    val (editor, psiFile) = withContext(Dispatchers.EDT) {
      val project = projectFixture.get()
      val fileType = FileTypeManager.getInstance().getFileTypeByExtension("java")
      val psiFile = PsiFileFactory.getInstance(project).createFileFromText("Sample.java", fileType, TEXT, 0, true)
      val document = requireNotNull(PsiDocumentManager.getInstance(project).getDocument(psiFile))
      val file = requireNotNull(FileDocumentManager.getInstance().getFile(document))
      val editor = EditorFactory.getInstance().createEditor(document, project, file, false) as EditorEx
      editor.setFile(file)
      editor to psiFile
    }
    try {
      action(editor, psiFile)
    } finally {
      withContext(Dispatchers.EDT) {
        CodeFoldingManager.getInstance(projectFixture.get()).releaseFoldings(editor)
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }
}
