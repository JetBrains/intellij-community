// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.KeyedExtensionCollector
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.impl.PolyContextImpl
import com.intellij.polySymbols.context.impl.PolyContextProviderExtensionCollector
import com.intellij.polySymbols.context.impl.computeWithReadAccess
import com.intellij.polySymbols.context.impl.findPackageVersion
import com.intellij.polySymbols.context.impl.findPolyContext
import com.intellij.psi.PsiElement
import com.intellij.util.concurrency.annotations.RequiresReadLock
import org.jetbrains.annotations.TestOnly

interface PolyContext {

  operator fun get(kind: PolyContextKind): PolyContextName?

  @Suppress("MayBeConstant")
  companion object {

    @TestOnly
    @JvmField
    val POLY_SYMBOLS_CONTEXT_EP: KeyedExtensionCollector<PolyContextProvider, String> =
      PolyContextProviderExtensionCollector(ExtensionPointName("com.intellij.polySymbols.context"))

    @JvmField
    val VALUE_NONE: String = "none"

    /**
     * The name of the JSON file that sets the context of its folder and of the subfolders.
     */
    @JvmField
    val POLY_CONTEXT_FILE: String = ".jb-context"

    /**
     * The legacy name of [POLY_CONTEXT_FILE]. The context discovery still reads a file with this name.
     * In a folder with both files, [POLY_CONTEXT_FILE] wins.
     */
    @Deprecated("Use POLY_CONTEXT_FILE. A file with the legacy name still works.",
                ReplaceWith("PolyContext.POLY_CONTEXT_FILE", "com.intellij.polySymbols.context.PolyContext"))
    @JvmField
    val POLY_SYMBOLS_CONTEXT_FILE: String = ".ws-context"

    @Deprecated("Use the PolyContextPackageManagerId of the plugin that supports the package manager.")
    @JvmField
    val PKG_MANAGER_NODE_PACKAGES: String = "node-packages"

    @Deprecated("Use the PolyContextPackageManagerId of the plugin that supports the package manager.")
    @JvmField
    val PKG_MANAGER_RUBY_GEMS: String = "ruby-gems"

    @Deprecated("Use the PolyContextPackageManagerId of the plugin that supports the package manager.")
    @JvmField
    val PKG_MANAGER_SYMFONY_BUNDLES: String = "symfony-bundles"

    /**
     * Gives the name of the context [kind] at [location], or `null` if no context applies.
     *
     * The method takes a read action when the thread has no read access, so a caller can call it in any context.
     * On the EDT, the read action is blocking.
     * On another thread, the read action is cancellable: it throws a [com.intellij.openapi.progress.ProcessCanceledException]
     * when a write action is pending, so that the caller can try again later.
     */
    @JvmStatic
    fun get(kind: PolyContextKind, location: VirtualFile, project: Project): PolyContextName? =
      computeWithReadAccess { findPolyContext(kind, location, project) }

    @JvmStatic
    @RequiresReadLock(generateAssertion = false /* IJPL-115548 */)
    fun get(kind: PolyContextKind, location: PsiElement): PolyContextName? =
      findPolyContext(kind, location)

    /**
     * Gives the version of [pkg] at [location], or `null` if the package is not found.
     *
     * The version comes from a `.jb-context` override, or from the package manager of [pkg] at the closest proximity.
     * [pkg] must be registered, see [PolyContextPackage].
     * On the split-mode frontend, the version comes from the backend for each open file.
     */
    @JvmStatic
    fun <V : PolyContextPackageVersion> getPackageVersion(pkg: PolyContextPackage<V>, location: VirtualFile, project: Project): V? =
      findPackageVersion(pkg, location, project)

    /**
     * Gives the version of [pkg] at [location], or `null` if the package is not found.
     *
     * @see getPackageVersion
     */
    @JvmStatic
    @RequiresReadLock
    fun <V : PolyContextPackageVersion> getPackageVersion(pkg: PolyContextPackage<V>, location: PsiElement): V? =
      findPackageVersion(pkg, location)

    @JvmStatic
    fun empty(): PolyContext =
      PolyContextImpl.empty

    @JvmStatic
    fun create(map: Map<PolyContextKind, PolyContextName>): PolyContext =
      PolyContextImpl(map)

  }
}