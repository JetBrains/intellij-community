// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.model.Pointer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.context.impl.StaticPolyContextRulesProvider
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.ApiStatus

interface PolyContextRulesProvider {

  val modificationTracker: ModificationTracker

  fun getContextRules(): MultiMap<PolyContextKind, PolyContextKindRules>

  fun createPointer(): Pointer<out PolyContextRulesProvider>

  @ApiStatus.NonExtendable
  interface Builder {
    /**
     * Adds the rules of the context names of [kind].
     */
    fun contextKind(kind: PolyContextKind, builder: PolyContextKindRules.Builder.() -> Unit)
  }

  companion object {

    /**
     * Creates a provider of static rules.
     * The rules never change, so all projects can share the provider.
     * A [com.intellij.polySymbols.query.PolySymbolQueryConfigurator] returns the provider from
     * [com.intellij.polySymbols.query.PolySymbolQueryConfigurator.getContextRulesProviders].
     * It replaces the `contexts-config` and the `framework-config` of a web-types file.
     */
    @JvmStatic
    fun create(builder: Builder.() -> Unit): PolyContextRulesProvider =
      StaticPolyContextRulesProvider.create(builder)
  }

}
