// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.productLayout

import org.jetbrains.annotations.ApiStatus
import tools.jackson.jr.ob.JSON
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties
import kotlin.io.path.nameWithoutExtension

@ApiStatus.Internal
data class PluginBundleSpec(
  @JvmField val id: String,
  @JvmField val name: String,
  @JvmField val vendor: String,
  @JvmField val description: String,
  @JvmField val included: List<String>,
  @JvmField val recommended: List<String> = emptyList(),
  @JvmField val iconSvg: Path? = null,
  @JvmField val productCode: String? = null,
  @JvmField val replaces: String? = null,
) {
  init {
    require(ID_PATTERN.matches(id)) { "Invalid plugin bundle ID '$id'" }
    require(name.isNotBlank() && vendor.isNotBlank()) { "Bundle '$id' requires a name and vendor" }
    val pluginIds = included + recommended
    require(pluginIds.none(String::isBlank) && pluginIds.toSet().size == pluginIds.size) {
      "Bundle '$id' requires distinct nonblank plugin IDs"
    }
  }
}

private val ID_PATTERN = Regex("[A-Za-z0-9_.-]+")

/** Reads the bundle manifest [file], its adjacent properties file and the icon paths relative to [assets]. */
@ApiStatus.Internal
fun readPluginBundleSpecs(file: Path, assets: Path): List<PluginBundleSpec> {
  val manifest = JSON.std.mapFrom(Files.readString(file))
  val propertiesFile = file.resolveSibling("${file.nameWithoutExtension}.properties")
  val properties = Properties().apply {
    Files.newBufferedReader(propertiesFile).use(::load)
  }
  fun required(key: String): String {
    return checkNotNull(properties.getProperty(key)) { "Missing '$key' in $propertiesFile" }
  }

  val vendor = required("vendor")
  return (manifest.get("bundles") as List<*>).map { bundle ->
    bundle as Map<*, *>
    val id = bundle.get("id") as String
    PluginBundleSpec(
      id = id,
      name = required("$id.name"),
      vendor = vendor,
      description = required("$id.description"),
      included = (bundle.get("included") as List<*>).map { it as String },
      recommended = (bundle.get("recommended") as List<*>?)?.map { it as String }.orEmpty(),
      iconSvg = (bundle.get("iconSvg") as String?)?.let(assets::resolve),
      productCode = bundle.get("productCode") as String?,
      replaces = properties.getProperty("$id.replaces"),
    )
  }
}
