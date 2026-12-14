// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.ModificationTracker
import com.intellij.openapi.vfs.VirtualFile
import org.jetbrains.annotations.TestOnly

/**
 * Finds the packages of a package manager for a directory, for example the node packages of the `package.json` files.
 *
 * Register an implementation with the `com.intellij.polySymbols.packageManager` extension point.
 * The context rules use the proximity of a package. [PolyContext.getPackageVersion] uses its version.
 * Each process that has the package data needs the implementation.
 * The split-mode frontend gets the package versions from the backend.
 */
interface PolyContextPackageManager<V : PolyContextPackageVersion> {

  val id: PolyContextPackageManagerId<V>

  /**
   * Finds each package of [names] that applies to [dir].
   *
   * For each found package, the result holds the proximity of the closest declaration or installation,
   * and the version at that proximity. A lower proximity is a closer match.
   * Build each version with [PolyContextPackageManagerId.createVersion] of [id].
   * The platform caches the result until a modification tracker of the result changes.
   */
  fun findPackages(project: Project, dir: VirtualFile, names: Set<String>): Result<V>

  class Result<V : PolyContextPackageVersion>(
    val packages: Map<String, FoundPackage<V>>,
    val modificationTrackers: Collection<ModificationTracker>,
  ) {
    companion object {
      @JvmStatic
      fun <V : PolyContextPackageVersion> empty(): Result<V> =
        Result(emptyMap(), emptyList())
    }
  }

  /**
   * A found package. The context rules read only [proximity].
   * Give a [versionProvider] if the version is expensive to find.
   * The platform calls it only for a version query, and on the split-mode backend for the sync of each open file.
   */
  class FoundPackage<V : PolyContextPackageVersion>(
    val proximity: Double,
    versionProvider: () -> V,
  ) {
    constructor(proximity: Double, version: V) : this(proximity, { version })

    val version: V by lazy(LazyThreadSafetyMode.PUBLICATION, versionProvider)
  }

  companion object {
    @TestOnly
    @JvmField
    val EP_NAME: ExtensionPointName<PolyContextPackageManager<*>> =
      ExtensionPointName("com.intellij.polySymbols.packageManager")

    internal fun find(id: String): PolyContextPackageManager<*>? =
      @Suppress("TestOnlyProblems")
      EP_NAME.extensionList.firstOrNull { it.id.id == id }
  }
}
