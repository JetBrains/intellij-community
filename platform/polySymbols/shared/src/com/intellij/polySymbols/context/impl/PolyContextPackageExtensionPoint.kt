// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.extensions.RequiredElement
import com.intellij.util.xmlb.annotations.Attribute

/**
 * The bean of the `com.intellij.polySymbols.contextPackage` extension point.
 */
class PolyContextPackageExtensionPoint {

  // these must be public for scrambling compatibility
  @Attribute("packageManager")
  @RequiredElement
  var packageManager: String? = null

  @Attribute("name")
  @RequiredElement
  var name: String? = null

  @Attribute("rescanOnChange")
  var rescanOnChange: Boolean = false

  companion object {
    internal val EP_NAME: ExtensionPointName<PolyContextPackageExtensionPoint> =
      ExtensionPointName("com.intellij.polySymbols.contextPackage")
  }
}
