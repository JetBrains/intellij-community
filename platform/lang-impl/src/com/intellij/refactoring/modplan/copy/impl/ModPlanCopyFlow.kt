// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.modplan.copy.impl

import com.intellij.model.SymbolPointer
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.refactoring.modplan.ModPlanOptionValues
import com.intellij.refactoring.modplan.ModPlanRequest
import com.intellij.refactoring.modplan.copy.ModPlanCopyOptions
import com.intellij.refactoring.modplan.copy.ModPlanCopyRefactoring
import com.intellij.refactoring.modplan.copy.impl.ModPlanCopyFlow.REGISTRY_KEY
import com.intellij.refactoring.modplan.impl.ModPlanFlow
import com.intellij.util.concurrency.annotations.RequiresEdt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.annotations.VisibleForTesting

/**
 * The interactive copy on the ModPlan engine: the request of [ModPlanFlow]. It is on only if the registry key [REGISTRY_KEY] is, and only
 * for elements that [ModPlanCopyRefactoring.isSupported]; the legacy copy runs for everything else.
 */
@ApiStatus.Internal
object ModPlanCopyFlow {
  private const val REGISTRY_KEY = "refactoring.copyClass.modPlan"

  /**
   * Runs the copy of [elements] if the flow handles them. The user is asked in an interactive run only, not in a unit test. A unit test
   * copies into [defaultTargetDirectory], as the legacy copy does.
   *
   * @param defaultTargetDirectory the directory of a paste or of a drop; the dialog starts with it
   * @return true if the flow handled the copy, also if the user cancelled it or it failed; false if the legacy copy has to run
   */
  @JvmStatic
  @RequiresEdt
  fun run(project: Project, elements: Array<out PsiElement>, defaultTargetDirectory: PsiDirectory?): Boolean {
    if (!Registry.`is`(REGISTRY_KEY)) return false
    return start(project, elements, defaultTargetDirectory, !ApplicationManager.getApplication().isUnitTestMode)
  }

  /**
   * Like [run], with [ask] chosen by the caller and without the registry key.
   *
   * For example, `defaultTargetDirectory` is `file:///p/target`, the directory of a paste or of a drop:
   * ```
   * ask = true   -> INITIAL_DIRECTORY = file:///p/target, the dialog starts there and the user answers
   * ask = false  -> TARGET_PATH = file:///p/target, no question: the copy goes there
   * ask = false, no directory  -> false, the legacy copy runs
   * ```
   */
  @VisibleForTesting
  @RequiresEdt
  fun start(project: Project, elements: Array<out PsiElement>, defaultTargetDirectory: PsiDirectory?, ask: Boolean): Boolean {
    val directoryUrl = defaultTargetDirectory?.virtualFile?.url
    if (!ask && directoryUrl == null) return false
    val request = runReadActionBlocking {
      val optionValues = when {
        directoryUrl == null -> ModPlanOptionValues.EMPTY
        ask -> ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.INITIAL_DIRECTORY, directoryUrl)
        else -> ModPlanOptionValues.EMPTY.with(ModPlanCopyOptions.TARGET_PATH, directoryUrl)
      }
      ModPlanRequest(project, PsiTreeUtil.filterAncestors(elements).map { SymbolPointer.of(it) }, optionValues)
    }
    return createCopyFlow().run(request, ask) {} != ModPlanFlow.Result.LEGACY
  }

  /** The flow of the copy. The copy only reads its subjects, so their files need not be writable: a class of a library is copied too. */
  @JvmStatic
  @VisibleForTesting
  fun createCopyFlow(): ModPlanFlow = object : ModPlanFlow(ModPlanCopyRefactoring.getInstance()) {
    override fun filesOf(elements: Collection<PsiElement>): Set<VirtualFile> = emptySet()
  }
}
