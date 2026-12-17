// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.extensions.DefaultPluginDescriptor
import com.intellij.openapi.extensions.RequiredElement
import com.intellij.polySymbols.context.PolyContextProvider
import com.intellij.serviceContainer.BaseKeyedLazyInstance
import com.intellij.util.KeyedLazyInstance
import com.intellij.util.xmlb.annotations.Attribute
import org.jetbrains.annotations.TestOnly

class PolyContextProviderExtensionPoint : BaseKeyedLazyInstance<PolyContextProvider>, KeyedLazyInstance<PolyContextProvider> {
  // these must be public for scrambling compatibility
  @Attribute("kind")
  var kind: String? = null

  /**
   * The only context name that the provider gives, with the deprecated `isEnabled` methods.
   * The name `any` and a registration without a name use the `getContextName` methods of the provider.
   */
  @Deprecated("Register the provider without a name and implement the getContextName methods of PolyContextProvider")
  @Attribute("name")
  var name: String? = null

  @Attribute("implementation")
  @RequiredElement
  var implementation: String? = null

  constructor() : super()

  @TestOnly
  constructor(kind: String?, instance: PolyContextProvider) : super(instance) {
    this.kind = kind
    implementation = instance::class.java.name
    pluginDescriptor = DefaultPluginDescriptor("test")
  }

  @Suppress("DEPRECATION")
  @TestOnly
  @Deprecated("Register the provider without a name and implement the getContextName methods of PolyContextProvider")
  constructor(kind: String?, name: String, instance: PolyContextProvider) : this(kind, instance) {
    this.name = name
  }

  override fun getImplementationClassName(): String? {
    return implementation
  }

  @Suppress("DEPRECATION")
  override fun getKey(): String = "$kind:${name ?: ANY_NAME}"

  internal companion object {
    /** The registration name that gives each name of the kind with the `getContextName` methods. */
    const val ANY_NAME: String = "any"
  }
}