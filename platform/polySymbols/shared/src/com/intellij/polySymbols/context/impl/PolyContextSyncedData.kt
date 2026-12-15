// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.polySymbols.context.impl

import com.intellij.polySymbols.PolyContextKind
import com.intellij.polySymbols.PolyContextName
import com.intellij.polySymbols.context.PolyContextPackageVersion

/**
 * The PolyContext data of a file that the backend sends to the split-mode frontend.
 */
internal data class PolyContextSyncedData(
  val context: Map<PolyContextKind, PolyContextName>,
  /**
   * The version of each found registered package, by the key of the package, see [PolyContextPackageRegistry.packageKey].
   * A missing key means that the package is not found.
   */
  val packages: Map<String, SyncedPackageVersion>,
)

internal data class SyncedPackageVersion(
  val rawVersion: String,
  val isInstalled: Boolean,
  val isDirectDependency: Boolean,
)

internal fun PolyContextPackageVersion.toSyncedPackageVersion(): SyncedPackageVersion =
  SyncedPackageVersion(rawVersion, isInstalled, isDirectDependency)
