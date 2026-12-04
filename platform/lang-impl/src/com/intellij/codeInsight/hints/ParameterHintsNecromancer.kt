// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.hints

import com.intellij.codeInsight.daemon.impl.HintRenderer
import com.intellij.codeInsight.daemon.impl.ParameterHintsPresentationManager
import com.intellij.codeInsight.hints.ParameterHintsPass.HintData
import com.intellij.openapi.application.readAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.editor.Inlay
import com.intellij.openapi.editor.impl.zombie.CleaverNecromancer
import com.intellij.openapi.editor.impl.zombie.Necromancer
import com.intellij.openapi.editor.impl.zombie.NecromancerAwaker
import com.intellij.openapi.editor.impl.zombie.Recipe
import com.intellij.openapi.editor.impl.zombie.SpawnRecipe
import com.intellij.openapi.editor.impl.zombie.TurningRecipe
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer
import com.intellij.platform.ide.diagnostic.startUpPerformanceReporter.FUSProjectHotStartUpMeasurer.MarkupType
import com.intellij.psi.PsiManager
import com.intellij.util.SmartList
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap
import kotlinx.coroutines.CoroutineScope

internal class ParameterHintsNecromancerAwaker : NecromancerAwaker<ParameterHintsZombie> {
  override fun awake(project: Project, coroutineScope: CoroutineScope): Necromancer<ParameterHintsZombie> {
    return ParameterHintsNecromancer(project, coroutineScope)
  }
}

private class ParameterHintsNecromancer(
  project: Project,
  coroutineScope: CoroutineScope,
) : CleaverNecromancer<ParameterHintsZombie, Pair<Int, HintData>>(
  project,
  coroutineScope,
  "graved-parameter-hints",
  ParameterHintsZombie.Necromancy,
) {

  override fun enoughMana(recipe: Recipe): Boolean {
    return Registry.`is`("cache.inlay.hints.on.disk", true)
  }

  override fun cutIntoLimbs(recipe: TurningRecipe): List<Pair<Int, HintData>> {
    val editor = recipe.editor
    return ParameterHintsPresentationManager.getInstance()
      .getParameterHintsInRange(editor, 0, editor.document.textLength)
      .mapNotNull { inlay -> inlay.toHintData() }
      .toList()
  }

  override suspend fun shouldSpawnZombie(recipe: SpawnRecipe): Boolean {
    return isEnabledForLang(recipe.project, recipe.file)
  }

  override suspend fun spawnZombie(
    recipe: SpawnRecipe,
    limbs: List<Pair<Int, HintData>>,
  ): (Editor) -> Unit {
    val zombieHints = Int2ObjectOpenHashMap<MutableList<HintData>>()
    for ((offset, hint) in limbs) {
      val list: MutableList<HintData> = zombieHints.getOrPut(offset) { SmartList() }
      val hint1 = if (isDebug()) {
        debugHintData(hint)
      } else {
        hint
      }
      list.add(hint1)
    }
    return { editor ->
      ParameterHintsUpdater(
        editor,
        listOf(),
        zombieHints,
        Int2ObjectOpenHashMap(0),
        true,
      ).update()
      FUSProjectHotStartUpMeasurer.markupRestored(recipe, MarkupType.PARAMETER_HINTS)
    }
  }

  private fun Inlay<*>.toHintData(): Pair<Int, HintData>? {
    val renderer = this.renderer as? HintRenderer
    val text = renderer?.text
    return if (renderer != null && text != null) {
      Pair(offset, HintData(text, isRelatedToPrecedingText, renderer.widthAdjustment))
    } else {
      null
    }
  }

  private fun debugHintData(hintData: HintData): HintData {
    val text = hintData.presentationText
    val colonIndex = text.lastIndexOf(':')
    val debugText = if (colonIndex == -1) {
      "$text?"
    } else {
      text.substring(0, colonIndex) + "?:"
    }
    return HintData(debugText, hintData.relatesToPrecedingText, hintData.widthAdjustment)
  }

  private suspend fun isEnabledForLang(project: Project, file: VirtualFile): Boolean {
    val psiManager = project.serviceAsync<PsiManager>()
    val language = readAction { psiManager.findFile(file)?.language }
    return language != null &&
           InlayParameterHintsExtension.forLanguage(language, project) != null &&
           isParameterHintsEnabledForLanguageWithOverriders(language)
  }

  private fun isDebug(): Boolean {
    return Registry.`is`("cache.markup.debug", false)
  }
}
