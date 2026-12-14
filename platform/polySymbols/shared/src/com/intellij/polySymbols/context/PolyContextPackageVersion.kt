// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

/**
 * The version of a package that a [PolyContextPackageManager] found.
 *
 * Each package manager defines its own implementation with the comparison rules of its versioning scheme.
 * A version is a function of [rawVersion] and [isInstalled] only.
 * [PolyContextPackageManagerId.createVersion] must give an equal object for the same two values,
 * because the split-mode frontend builds the version from these two values.
 * An implementation must implement [equals] and [hashCode].
 */
interface PolyContextPackageVersion {

  /**
   * The installed version, or the declared version specification if the package is not installed.
   */
  val rawVersion: String

  /**
   * `true` if the package manager found the installed package, `false` if it found only a declaration of the package.
   */
  val isInstalled: Boolean

}
