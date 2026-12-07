// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.folding.impl

import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.codeInsight.daemon.impl.DaemonCodeAnalyzerEx
import com.intellij.codeInsight.folding.CodeFoldingManager
import com.intellij.codeInsight.multiverse.EditorContextManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.EditorFactory
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.impl.FoldingKeys
import com.intellij.openapi.editor.impl.zombie.CodeFoldingZombieUtils
import com.intellij.openapi.editor.impl.zombie.LimbedZombie
import com.intellij.openapi.editor.impl.zombie.Necromancer
import com.intellij.openapi.editor.impl.zombie.Necropolis
import com.intellij.openapi.editor.impl.zombie.TurningRecipe
import com.intellij.openapi.editor.impl.zombie.Zombie
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.impl.text.TextEditorProvider
import com.intellij.openapi.project.Project
import com.intellij.testFramework.EditorTestUtil
import com.intellij.testFramework.IndexingTestUtil.Companion.suspendUntilIndexesAreReady
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test

@TestApplication
class CodeFoldingNecromancerTest {
  private companion object {
    val projectFixture = projectFixture(openAfterCreation = true)
  }

  @Test
  fun `the cache skips a custom fold region`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val necromancer = codeFoldingNecromancer(project)
    withContext(Dispatchers.EDT) {
      val file = LightVirtualFile("sample.txt", "line1\nline2\nline3\n")
      val document = requireNotNull(FileDocumentManager.getInstance().getDocument(file))
      val editor = EditorFactory.getInstance().createEditor(document, project)
      try {
        editor.foldingModel.runBatchFoldingOperation {
          requireNotNull(editor.foldingModel.addFoldRegion(0, 5, "..."))
        }
        requireNotNull(EditorTestUtil.addCustomFoldRegion(editor, 1, 1))
        val recipe = TurningRecipe(project, 0, file, document, document.modificationStamp, editor)
        val zombie = necromancer.turnIntoZombie(recipe) as LimbedZombie<*>
        assertThat(zombie.limbs()).hasSize(1)
      } finally {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  @Test
  fun `completed highlighting removes only the zombies of the folding passes`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    suspendUntilIndexesAreReady(project)
    codeFoldingNecromancer(project)
    val file = LightVirtualFile("sample.txt", "0123456789")
    val document = readAction {
      requireNotNull(FileDocumentManager.getInstance().getDocument(file))
    }
    val editor = withContext(Dispatchers.EDT) {
      EditorFactory.getInstance().createEditor(document, project)
    }
    val suppressor = object : CodeFoldingZombieUtils.ReapingSuppressor {}
    suppressor.suppress()
    try {
      val update = readAction {
        CodeFoldingManager.getInstance(project).updateFoldRegionsAsync(editor, true)
      }
      val (passZombie, otherZombie) = withContext(Dispatchers.EDT) {
        requireNotNull(update).run()
        val passZombie = addZombie(editor, 0, 3, fromFoldingPass = true)
        val otherZombie = addZombie(editor, 5, 8, fromFoldingPass = false)
        val context = requireNotNull(EditorContextManager.getCachedEditorContext(editor, project))
        DaemonCodeAnalyzerEx.getInstanceEx(project).fileStatusMap.markFileUpToDateForAllPasses(document, context)
        val textEditor = TextEditorProvider.getInstance().getTextEditor(editor)
        project.messageBus.syncPublisher(DaemonCodeAnalyzer.DAEMON_EVENT_TOPIC).daemonFinished(listOf(textEditor))
        passZombie to otherZombie
      }
      waitUntil("the zombie of a folding pass is removed") {
        !passZombie.isValid
      }
      assertThat(otherZombie.isValid).isTrue()
    } finally {
      suppressor.unsuppress()
      withContext(Dispatchers.EDT) {
        CodeFoldingManager.getInstance(project).releaseFoldings(editor)
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  @Test
  fun `the cache keeps a zombie that no producer replaced`(): Unit = timeoutRunBlocking {
    val project = projectFixture.get()
    val necromancer = codeFoldingNecromancer(project)
    withContext(Dispatchers.EDT) {
      val file = LightVirtualFile("sample.txt", "0123456789")
      val document = requireNotNull(FileDocumentManager.getInstance().getDocument(file))
      val editor = EditorFactory.getInstance().createEditor(document, project)
      try {
        addZombie(editor, 0, 3, fromFoldingPass = false)
        val recipe = TurningRecipe(project, 0, file, document, document.modificationStamp, editor)
        val zombie = necromancer.turnIntoZombie(recipe) as LimbedZombie<*>?
        assertThat(zombie?.limbs()).hasSize(1)
      } finally {
        EditorFactory.getInstance().releaseEditor(editor)
      }
    }
  }

  private fun addZombie(editor: Editor, startOffset: Int, endOffset: Int, fromFoldingPass: Boolean): FoldRegion {
    var zombie: FoldRegion? = null
    editor.foldingModel.runBatchFoldingOperation {
      zombie = editor.foldingModel.addFoldRegion(startOffset, endOffset, "zombie")
    }
    val region = requireNotNull(zombie)
    region.putUserData(FoldingKeys.ZOMBIE_REGION_KEY, true)
    if (fromFoldingPass) {
      CodeFoldingManagerImpl.markAsFrontendCreated(region)
    }
    CodeFoldingZombieUtils.setZombieRaised(editor, true)
    return region
  }

  private suspend fun codeFoldingNecromancer(project: Project): Necromancer<Zombie> {
    val necropolis = requireNotNull(Necropolis.getInstanceAsync(project))
    var necromancer: Necromancer<Zombie>? = null
    waitUntil("the necromancers are awake") {
      try {
        necromancer = necropolis.necromancerByName("graved-code-folding")
        true
      } catch (_: IllegalStateException) {
        false
      }
    }
    return requireNotNull(necromancer)
  }
}
