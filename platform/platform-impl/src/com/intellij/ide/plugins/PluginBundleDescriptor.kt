// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins

import com.intellij.openapi.extensions.PluginId
import com.intellij.openapi.util.BuildNumber

// @spec platform/platform-impl/spec/plugin-manager/plugin-bundles.spec.md
internal data class PluginBundleId(val value: String) {
  init {
    require(BUNDLE_ID_REGEX.matches(value)) { "Bundle id '$value' must match ${BUNDLE_ID_REGEX.pattern}" }
  }
}

private val BUNDLE_ID_REGEX = Regex("[A-Za-z0-9_.-]+")

internal data class PluginBundleDescriptor(
  val id: PluginBundleId,
  val name: String,
  val vendor: String,
  val version: String,
  val description: String,
  val buildRange: PluginBundleBuildRange,
  val included: List<PluginId>,
  val recommended: List<PluginId>,
  val icon: String?,
  val productCode: String?,
  val replaces: String?,
) {
  fun isCompatibleWith(build: BuildNumber): Boolean = build in buildRange
}

internal data class PluginBundleBuildRange(val since: BuildNumber?, val until: BuildNumber?) {
  init {
    require(since == null || until == null || since <= until) { "Bundle build field 'since' must be at or before 'until'" }
  }

  operator fun contains(build: BuildNumber): Boolean = (since == null || since <= build) && (until == null || build <= until)

  companion object {
    fun parse(since: String?, until: String?): PluginBundleBuildRange = PluginBundleBuildRange(
      parseBound("since", since),
      parseBound("until", PluginManager.convertExplicitBigNumberInUntilBuildToStar(until)),
    )

    private fun parseBound(field: String, value: String?): BuildNumber? = value?.let {
      requireNotNull(BuildNumber.fromStringOrNull(it)) { "Bundle build field '$field' must be a build number" }
        .withoutProductCode()
    }
  }
}

internal fun readBundlePluginId(value: String?, field: String, index: Int, seen: MutableSet<PluginId>): PluginId {
  require(!value.isNullOrBlank()) { "Missing plugin ID at $field[$index]" }
  val id = PluginId.getId(value)
  require(seen.add(id)) { "Duplicate plugin ID '$id' at $field[$index]" }
  return id
}
