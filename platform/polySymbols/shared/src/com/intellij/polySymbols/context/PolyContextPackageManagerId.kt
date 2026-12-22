// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

/**
 * The typed identity of a package manager, for example `node-packages`.
 *
 * The plugin that supports the package manager declares the id as a constant.
 * The [id] is also the key of the package manager in the context rules and in a `.jb-context` override.
 * The [versionFactory] builds a [PolyContextPackageVersion] from its raw version, its install state and its dependency kind.
 * It must be available in each process that reads a package version, also on the split-mode frontend.
 * Two ids are equal if their [id] values are equal.
 */
class PolyContextPackageManagerId<V : PolyContextPackageVersion> @PublishedApi internal constructor(
  val id: String,
  val versionClass: Class<V>,
  private val versionFactory: (rawVersion: String, isInstalled: Boolean, isDirectDependency: Boolean) -> V,
) {

  /**
   * Creates the package handle for [name], for example `@angular/core`.
   */
  fun pkg(name: String): PolyContextPackage<V> =
    PolyContextPackage(this, name)

  /**
   * Builds the version from its raw version, its install state and its dependency kind.
   */
  fun createVersion(rawVersion: String, isInstalled: Boolean, isDirectDependency: Boolean): V =
    versionFactory(rawVersion, isInstalled, isDirectDependency)

  override fun equals(other: Any?): Boolean =
    other === this || other is PolyContextPackageManagerId<*> && other.id == id

  override fun hashCode(): Int =
    id.hashCode()

  override fun toString(): String =
    id

  companion object {

    @JvmStatic
    fun <V : PolyContextPackageVersion> create(
      id: String,
      versionClass: Class<V>,
      versionFactory: (rawVersion: String, isInstalled: Boolean, isDirectDependency: Boolean) -> V,
    ): PolyContextPackageManagerId<V> =
      PolyContextPackageManagerId(id, versionClass, versionFactory)

    inline fun <reified V : PolyContextPackageVersion> create(
      id: String,
      noinline versionFactory: (rawVersion: String, isInstalled: Boolean, isDirectDependency: Boolean) -> V,
    ): PolyContextPackageManagerId<V> =
      PolyContextPackageManagerId(id, V::class.java, versionFactory)

  }
}
