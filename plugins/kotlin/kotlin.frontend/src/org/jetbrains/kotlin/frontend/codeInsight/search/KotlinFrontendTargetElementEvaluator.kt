// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.kotlin.frontend.codeInsight.search

import com.intellij.codeInsight.TargetElementEvaluatorEx2
import com.intellij.psi.PsiElement

internal class KotlinFrontendTargetElementEvaluator: TargetElementEvaluatorEx2() {
  override fun isAcceptableNamedParent(parent: PsiElement): Boolean {
    return false
  }
}