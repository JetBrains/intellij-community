// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

/**
 * Files of an unpacked archive that each product places in the directory of a bundled plugin, selected for that product.
 *
 * A split distribution places them through the `platform_assets` component of the product, not through the plugin
 * component, so all products share one plan of the plugin. [repository] is an `extracted_download_repo` with an
 * executable list. [include] is a glob of archive paths. [PLATFORM_PREFIX_TOKEN] in it stands for the platform prefix of
 * the product, `Idea` without one. An archive with no file for the product places nothing.
 *
 * The build scripts place the same files in the callback of the layout that declares the tree.
 */
data class ProductArchiveTree(
  @JvmField val repository: String,
  @JvmField val include: String,
) {
  /** The include for the product with [platformPrefix]. */
  fun includeFor(platformPrefix: String?): String = include.replace(PLATFORM_PREFIX_TOKEN, platformPrefix ?: "Idea")

  companion object {
    const val PLATFORM_PREFIX_TOKEN: String = "{platformPrefix}"
  }
}
