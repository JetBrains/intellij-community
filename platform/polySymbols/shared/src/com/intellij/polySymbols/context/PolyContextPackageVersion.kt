// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

/**
 * The version of a package that a [PolyContextPackageManager] found.
 *
 * Each package manager defines its own implementation with the comparison rules of its versioning scheme.
 * A version is a function of [rawVersion], [isInstalled] and [isDirectDependency] only.
 * [PolyContextPackageManagerId.createVersion] must give an equal object for the same three values,
 * because the split-mode frontend builds the version from these three values.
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

  /**
   * `true` if a manifest of the project declares the package, such as a `package.json` file.
   * `false` if the package manager found the package only as a dependency of another package.
   * A `.ws-context` override gives a direct dependency.
   */
  val isDirectDependency: Boolean

}
