// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.plugins.marketplace

import com.fasterxml.jackson.annotation.JsonIgnoreProperties

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class BundleSearchResult(
  val bundleId: String,
  val name: String,
  val version: String,
  val downloadUrl: String,
  val corePlugins: List<BundlePlugin>,
  val recommendedPlugins: List<BundlePlugin>,
  val replaces: String? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
internal data class BundlePlugin(
  val xmlId: String,
)
