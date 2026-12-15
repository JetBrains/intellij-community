// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

@file:ApiStatus.Internal
@file:JvmName("ModuleScopeUtil")

package com.intellij.openapi.module.impl.scopes

import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.util.BitUtil.isSet
import com.intellij.util.containers.ContainerUtil
import org.intellij.lang.annotations.MagicConstant
import org.jetbrains.annotations.ApiStatus

internal fun getOrderEnumeratorForOptions(module: Module, options: Int): OrderEnumerator {
  val en = ModuleRootManager.getInstance(module).orderEntries()
  en.recursively()
  if (options.hasOption(COMPILE_ONLY)) en.exportedOnly().compileOnly()
  if (!options.hasOption(LIBRARIES)) en.withoutLibraries().withoutSdk()
  if (!options.hasOption(MODULES)) en.withoutDepModules()
  if (!options.hasOption(TESTS)) en.productionOnly()
  return en
}

internal fun Int.hasOption(@ScopeConstant option: Int): Boolean {
  return isSet(this, option)
}

internal fun calcModules(module: Module, myOptions: Int): Set<Module> {
  val modules = HashSet<Module>()
  val en = getOrderEnumeratorForOptions(module, myOptions)
  en.forEach { each ->
    if (each is ModuleOrderEntry) {
      ContainerUtil.addIfNotNull(modules, each.getModule())
    }
    else if (each is ModuleSourceOrderEntry) {
      ContainerUtil.addIfNotNull(modules, each.getOwnerModule())
    }
    true
  }
  return modules
}

@MagicConstant(flags = [COMPILE_ONLY.toLong(), LIBRARIES.toLong(), MODULES.toLong(), TESTS.toLong()])
internal annotation class ScopeConstant

const val COMPILE_ONLY: Int = 0x01
const val LIBRARIES: Int = 0x02
const val MODULES: Int = 0x04
const val TESTS: Int = 0x08
