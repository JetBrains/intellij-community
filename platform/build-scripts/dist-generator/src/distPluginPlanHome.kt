// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("ReplaceGetOrSet", "ReplacePutWithAssignment")

package com.intellij.platform.buildScripts.distGenerator

import kotlin.io.path.invariantSeparatorsPathString

/** A Windows device name, which no path component may spell. */
private val RESERVED_PATH_COMPONENT = Regex("(?i)(con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\\..*)?")

/**
 * The package home of one plugin's `dev_plugin` / `dev_plugin_platforms` calls.
 *
 * A plugin of the half of the run keeps its calls in its own package, in its `dev` section. The ultimate half cannot
 * write a community package, so it homes a community plugin in the product package. When the calls equal the ones of
 * the community half, the ultimate half reuses them from the own package and writes no copy, see [DistOwnPackagePlans].
 */
internal class DistPluginPlanHome(
  /** The project-relative directory: `community/plugins/kotlin/plugin`, `plugins/tailwindcss`, or `build/dist-descriptors/intellij.java.plugin`. */
  @JvmField val directory: String,
  /** The absolute package label the call states: `@community//plugins/kotlin/plugin`, `//plugins/tailwindcss`, or `//build/dist-descriptors/intellij.java.plugin`. */
  @JvmField val packageLabel: String,
  /** Whether the call lives in the product package, and not in the own `dev` section. */
  @JvmField val callIsCrossHalf: Boolean,
  /**
   * The repositories that the community calls in this home name. The ultimate half renders a reused call into this
   * home, and that call can name them, see [isCommunityCallLabel]. Empty for every other home.
   */
  @JvmField val callRepositories: Set<String> = emptySet(),
) {
  init {
    require(packageLabel.startsWith("//") || packageLabel.startsWith(COMMUNITY_REPOSITORY_PREFIX)) {
      "A plan home is a package of the main repository or of the community half: '$packageLabel'"
    }
    require(':' !in packageLabel) { "A plan home is a package, not a target: '$packageLabel'" }
    validatePlanPath(directory)
  }

  /** Whether [directory] is the package of the plugin's main module. A product package is a generated package instead. */
  val isModulePackage: Boolean
    get() = !callIsCrossHalf
}

/**
 * Resolves the plan home of [mainModule].
 *
 * A module the [index] does not place fails the run: a plan file needs a package to sit in.
 *
 * The community half homes a complex plugin in its own package with the call in its `dev` section, and the directory is
 * relative to `community/`. The ultimate half homes an ultimate plugin in its own package, and a community plugin in the
 * product package, because it writes no community package.
 */
internal fun distPluginPlanHome(mainModule: String, index: DistBazelIndex): DistPluginPlanHome {
  val location = requireNotNull(index.location(mainModule)) { "Plugin '$mainModule' has no Bazel package, so its plan files have no home" }
  if (index.planPackageIsCommunity) {
    val directory = index.communityRoot.relativize(requireNotNull(index.packageDir(mainModule))).invariantSeparatorsPathString
    return DistPluginPlanHome(directory = directory, packageLabel = location.absolutePackage, callIsCrossHalf = false)
  }
  if (location.half == RepositoryHalf.COMMUNITY) {
    val directory = crossHalfPackageDirectory(mainModule, product = null)
    return DistPluginPlanHome(directory = directory, packageLabel = "//$directory", callIsCrossHalf = true)
  }
  val packageDir = index.projectRoot.relativize(requireNotNull(index.packageDir(mainModule))).invariantSeparatorsPathString
  return DistPluginPlanHome(directory = packageDir, packageLabel = location.absolutePackage, callIsCrossHalf = false)
}

/** Fails for a path with an empty, relative, or reserved component, or with a character outside `[A-Za-z0-9._+-]`. */
private fun validatePlanPath(path: String) {
  if (path.isEmpty()) return
  require(path.split('/').all { component ->
    component.isNotBlank() && component != "." && component != ".." && !component.endsWith('.') &&
    component.all { it.isLetterOrDigit() || it in "._-+" } && !RESERVED_PATH_COMPONENT.matches(component)
  }) { "Unsafe plan home directory: '$path'" }
}
