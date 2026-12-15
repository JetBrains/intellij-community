// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.model.Pointer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.context.PolyContextKindRules
import com.intellij.polySymbols.context.PolyContextRulesProvider
import com.intellij.util.containers.MultiMap

internal class StaticPolyContextRulesProvider private constructor(
  private val rules: MultiMap<PolyContextKind, PolyContextKindRules>,
) : PolyContextRulesProvider {

  override val modificationTracker: ModificationTracker
    get() = ModificationTracker.NEVER_CHANGED

  override fun getContextRules(): MultiMap<PolyContextKind, PolyContextKindRules> =
    rules

  override fun createPointer(): Pointer<out PolyContextRulesProvider> =
    Pointer.hardPointer(this)

  private class BuilderImpl : PolyContextRulesProvider.Builder {
    val rules: MultiMap<PolyContextKind, PolyContextKindRules> = MultiMap.createLinked()

    override fun contextKind(kind: PolyContextKind, builder: PolyContextKindRules.Builder.() -> Unit) {
      rules.putValue(kind, PolyContextKindRules.create(builder))
    }
  }

  companion object {
    fun create(builder: PolyContextRulesProvider.Builder.() -> Unit): PolyContextRulesProvider =
      StaticPolyContextRulesProvider(BuilderImpl().apply(builder).rules)
  }
}
