// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context

import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.polySymbols.context.impl.PolyContextPackageRegistry

/**
 * A package that [PolyContext] watches, for example the `@angular/core` node package.
 *
 * [PolyContext.getPackageVersion] gives the version of a registered package only.
 * Register a package with the `com.intellij.polySymbols.contextPackage` extension point:
 * ```xml
 * <polySymbols.contextPackage packageManager="node-packages" name="@angular/core" rescanOnChange="true"/>
 * ```
 * or with [register].
 *
 * If a package has `rescanOnChange`, a change of its version, or a change between present and absent, rescans the project.
 * Use it for a package whose version changes the parsing of files.
 * A change of another package restarts the code analysis only.
 *
 * The split-mode frontend gets the version of each package that the backend registers, for each open file.
 * Register a package with `rescanOnChange` in a module that both sides load,
 * because the frontend reads the flag from its own registrations.
 */
data class PolyContextPackage<V : PolyContextPackageVersion>(
  val manager: PolyContextPackageManagerId<V>,
  val name: String,
) {

  override fun toString(): String =
    "${manager.id}:$name"

  companion object {

    /**
     * Registers [pkg] for [project] until [parentDisposable] is disposed.
     * The registration holds [project], so [parentDisposable] must not live longer than [project].
     */
    @JvmStatic
    @JvmOverloads
    fun register(project: Project, pkg: PolyContextPackage<*>, parentDisposable: Disposable, rescanOnChange: Boolean = false) {
      PolyContextPackageRegistry.getInstance(project).register(pkg.manager.id, pkg.name, rescanOnChange, parentDisposable)
    }

  }
}
