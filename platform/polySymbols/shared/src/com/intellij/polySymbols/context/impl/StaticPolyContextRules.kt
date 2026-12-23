// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.model.Pointer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.context.PolyContextKindRules
import com.intellij.polySymbols.context.PolyContextRules
import com.intellij.util.containers.MultiMap

internal class StaticPolyContextRules private constructor(
  override val rules: MultiMap<PolyContextKind, PolyContextKindRules>,
) : PolyContextRules {

  override val modificationTracker: ModificationTracker
    get() = ModificationTracker.NEVER_CHANGED

  override fun createPointer(): Pointer<out PolyContextRules> =
    Pointer.hardPointer(this)

  private class BuilderImpl : PolyContextRules.Builder {
    val rules: MultiMap<PolyContextKind, PolyContextKindRules> = MultiMap.createLinked()

    override fun contextKind(kind: PolyContextKind, builder: PolyContextKindRules.Builder.() -> Unit) {
      rules.putValue(kind, PolyContextKindRules.create(builder))
    }
  }

  companion object {
    fun create(builder: PolyContextRules.Builder.() -> Unit): PolyContextRules =
      StaticPolyContextRules(BuilderImpl().apply(builder).rules)
  }
}
