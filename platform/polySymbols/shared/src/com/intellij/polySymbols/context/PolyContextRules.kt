// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.model.Pointer
import com.intellij.openapi.util.ModificationTracker
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.context.impl.StaticPolyContextRules
import com.intellij.util.containers.MultiMap
import org.jetbrains.annotations.ApiStatus

/**
 * The rules that give the names of the [PolyContext] kinds, for example by the packages that a project declares.
 * [PolyContext] evaluates the rules, so many rules need only one search for the packages and the files of a folder.
 *
 * A [PolyContextRulesProvider] gives the rules.
 */
interface PolyContextRules {

  val modificationTracker: ModificationTracker

  val rules: MultiMap<PolyContextKind, PolyContextKindRules>

  fun createPointer(): Pointer<out PolyContextRules>

  @PolyContextRulesDsl
  @ApiStatus.NonExtendable
  interface Builder {
    /**
     * Adds the rules of the context names of [kind].
     */
    fun contextKind(kind: PolyContextKind, builder: PolyContextKindRules.Builder.() -> Unit)
  }

}

/**
 * Prevents a call to the builder of an outer block, for example a call to `contextKind` in `contextName { }`.
 */
@DslMarker
@Target(AnnotationTarget.CLASS)
annotation class PolyContextRulesDsl

/**
 * Builds rules that never change. Each call builds a new object.
 * Use a [StaticPolyContextRulesProvider] for the rules of a plugin.
 */
fun contextRules(builder: PolyContextRules.Builder.() -> Unit): PolyContextRules =
  StaticPolyContextRules.create(builder)
