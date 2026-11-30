// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.searchEverywhere.backend.providers.calculator

import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.project.Project
import com.intellij.platform.searchEverywhere.SeItemsProvider
import com.intellij.platform.searchEverywhere.SeItemsProviderFactory
import com.intellij.platform.searchEverywhere.SeProviderIdUtils
import org.jetbrains.annotations.ApiStatus

/**
 * Creates [SeCalculatorProvider]. The calculator needs no project, so the welcome screen has it too.
 */
@ApiStatus.Internal
class SeCalculatorProviderFactory : SeItemsProviderFactory {
  override val id: String get() = SeProviderIdUtils.CALCULATOR_ID

  override suspend fun getItemsProvider(project: Project?, dataContext: DataContext): SeItemsProvider = SeCalculatorProvider()
}
