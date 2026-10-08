/*
 * Copyright (C) 2020 The Android Open Source Project
 * Modified 2026 by JetBrains s.r.o.
 * Copyright (C) 2026 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.compose.ide.plugin.codeInsight.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionResult
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementDecorator
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.compose.ide.plugin.shared.icons.ComposeIdePluginSharedIcons
import com.intellij.compose.ide.plugin.shared.isAndroidModule
import com.intellij.compose.ide.plugin.shared.isComposableFunction
import com.intellij.compose.ide.plugin.shared.isComposeEnabledInModule
import com.intellij.openapi.module.ModuleUtilCore
import org.jetbrains.kotlin.psi.KtFile

/** Shows the composable function icon on the [LookupElement]s of `@Composable` functions. */
internal class ComposableFunctionCompletionContributor : CompletionContributor() {
  override fun fillCompletionVariants(parameters: CompletionParameters, resultSet: CompletionResultSet) {
    if (parameters.originalFile !is KtFile) return

    val module = ModuleUtilCore.findModuleForPsiElement(parameters.position) ?: return
    if (isAndroidModule(module)) return
    if (!isComposeEnabledInModule(module)) return

    resultSet.runRemainingContributors(parameters) { completionResult ->
      resultSet.passResult(transformCompletionResult(completionResult))
    }
  }

  private fun transformCompletionResult(completionResult: CompletionResult): CompletionResult {
    val lookupElement = completionResult.lookupElement
    if (lookupElement.psiElement?.isComposableFunction() != true) return completionResult

    return completionResult.withLookupElement(ComposableFunctionLookupElement(lookupElement))
  }
}

private class ComposableFunctionLookupElement(original: LookupElement) : LookupElementDecorator<LookupElement>(original) {
  override fun renderElement(presentation: LookupElementPresentation) {
    super.renderElement(presentation)
    presentation.icon =
      ComposeIdePluginSharedIcons.ComposableFunction
  }
}
