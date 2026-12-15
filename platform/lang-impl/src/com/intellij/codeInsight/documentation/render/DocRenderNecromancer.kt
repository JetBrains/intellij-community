// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.documentation.render

import com.intellij.codeInsight.documentation.render.DocRenderPassFactory.Item
import com.intellij.codeInsight.documentation.render.DocRenderPassFactory.Items
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.writeIntentReadAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.CustomFoldRegion
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.FoldRegion
import com.intellij.openapi.editor.impl.zombie.CleaverNecromancer
import com.intellij.openapi.editor.impl.zombie.Necromancer
import com.intellij.openapi.editor.impl.zombie.NecromancerAwaker
import com.intellij.openapi.editor.impl.zombie.Recipe
import com.intellij.openapi.editor.impl.zombie.SpawnRecipe
import com.intellij.openapi.editor.impl.zombie.TurningRecipe
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.util.registry.Registry
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer.MarkupType
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal class DocRenderNecromancerAwaker : NecromancerAwaker<DocRenderZombie> {
  override fun awake(project: Project, coroutineScope: CoroutineScope): Necromancer<DocRenderZombie> {
    return DocRenderNecromancer(project, coroutineScope)
  }
}

private class DocRenderNecromancer(
  project: Project,
  coroutineScope: CoroutineScope,
) : CleaverNecromancer<DocRenderZombie, DocRenderZombie.Limb>(
  project,
  coroutineScope,
  "graved-doc-render",
  DocRenderZombie.Necromancy,
) {
  override fun enoughMana(recipe: Recipe): Boolean {
    return true
  }

  override fun isZombieFriendly(recipe: Recipe): Boolean {
    return Registry.`is`("cache.folding.model.on.disk", true)
  }

  override fun cutIntoLimbs(recipe: TurningRecipe): List<DocRenderZombie.Limb> {
    return recipe.editor.foldingModel.allFoldRegions.mapNotNull { foldRegion ->
      cutIntoLimb(foldRegion)
    }
  }

  override suspend fun spawnZombie(
    recipe: SpawnRecipe,
    limbs: List<DocRenderZombie.Limb>,
  ): ((Editor) -> Unit)? {
    if (!DocRenderManager.isDocRenderingEnabled(recipe.editorSupplier())) {
      return null
    }
    val items = limbsToItems(limbs)
    return { editor ->
      DocRenderPassFactory.applyItemsToRender(editor, recipe.project, items, true)
      DocRenderPassFactory.forceRefreshOnNextPass(editor)
      FUSProjectHotStartUpMeasurer.markupRestored(recipe, MarkupType.DOC_RENDER)
    }
  }

  override suspend fun spawnNoZombie(recipe: SpawnRecipe) {
    val editor = recipe.editorSupplier()
    if (!DocRenderManager.isDocRenderingEnabled(editor)) {
      // abort items calc asap IJPL-160508
      return
    }
    val (stamp, items) = calculateItems(recipe) ?: return
    if (!items.isEmpty) {
      applyItems(recipe, editor, stamp, items)
    }
  }

  private fun cutIntoLimb(foldRegion: FoldRegion): DocRenderZombie.Limb? {
    if (foldRegion.group != null || foldRegion !is CustomFoldRegion) {
      return null
    }
    val renderer = foldRegion.renderer as? DocRenderer ?: return null
    val text = renderer.item.textToRender ?: return null
    return DocRenderZombie.Limb(foldRegion.startOffset, foldRegion.endOffset, text)
  }

  private fun limbsToItems(limbs: List<DocRenderZombie.Limb>): Items {
    val items = limbs.map { limb ->
      Item(TextRange(limb.startOffset, limb.endOffset), limb.text)
    }
    return Items(items, true)
  }

  private suspend fun calculateItems(recipe: SpawnRecipe): Pair<Long, Items>? {
    val document = recipe.document
    val psiManager = recipe.project.serviceAsync<PsiManager>()
    val psiDocumentManager = recipe.project.serviceAsync<PsiDocumentManager>()
    return readAction {
      if (psiDocumentManager.isCommitted(document)) {
        psiManager.findFile(recipe.file)?.let { psiFile ->
          document.modificationStamp to DocRenderPassFactory.calculateItemsToRender(document, psiFile, true)
        }
      } else {
        null
      }
    }
  }

  private suspend fun applyItems(
    recipe: SpawnRecipe,
    editor: Editor,
    stamp: Long,
    items: Items,
  ) {
    val project = recipe.project
    withContext(Dispatchers.EDT) {
      if (!project.isDisposed && !editor.isDisposed && recipe.document.modificationStamp == stamp) {
        writeIntentReadAction {
          DocRenderPassFactory.applyItemsToRender(editor, project, items, true)
        }
      }
    }
  }
}
