// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.serialization.Serializable
import org.jetbrains.annotations.ApiStatus
import java.nio.file.Path

/**
 * A text file of the distribution of one OS that a template of the checkout renders.
 *
 * A distribution customizer declares it, and its `copyAdditionalFiles` renders it. A split distribution renders the same
 * file from the same declaration in its product files action, so a product declares the file here instead of copying it.
 *
 * The renderer replaces each `<marker><name><marker>` of [values] with the fact that the value names. Each placeholder
 * must occur in the template, and no placeholder may stay. Then the renderer converts the line ends to [lineSeparator].
 * [bundledModule] limits the file to a product that bundles that plugin module.
 *
 * [executable] is the mode a split distribution gives the file. A production build applies the executable patterns of
 * the OS instead.
 */
@ApiStatus.Internal
class DistTemplateFile(
  @JvmField val template: Path,
  @JvmField val relativePath: String,
  @JvmField val marker: String,
  @JvmField val values: Map<String, DistTemplateValue>,
  @JvmField val lineSeparator: String,
  @JvmField val executable: Boolean = false,
  @JvmField val bundledModule: String? = null,
) {
  init {
    require(lineSeparator == "\n" || lineSeparator == "\r\n") { "A template file ends its lines with LF or CRLF: $relativePath" }
    require(marker.isNotEmpty() && values.isNotEmpty()) { "A template file needs a marker and a value: $relativePath" }
  }

  override fun toString(): String = "$template -> $relativePath"
}

/** A fact of the product that a [DistTemplateFile] states. Both renderers derive each fact the same way. */
@ApiStatus.Internal
@Serializable
enum class DistTemplateValue {
  /** `ApplicationInfoProperties.fullProductName`. */
  FULL_PRODUCT_NAME,

  /** `ProductProperties.baseFileName`. */
  BASE_FILE_NAME,

  /** `ProductProperties.baseFileName` with `.sh`: the launcher script of Linux. */
  LAUNCHER_SCRIPT_NAME,

  /** The system selector, which is the data directory name. */
  SYSTEM_SELECTOR,

  /** `ApplicationInfoProperties.productCode`. */
  PRODUCT_CODE,

  /** `ProductProperties.getEnvironmentVariableBaseName`. */
  ENV_VAR_BASE_NAME,

  /** The first `-Xmx` line of the main vmoptions file of the OS, without surrounding whitespace. */
  DEFAULT_XMX,
}

/**
 * A copy of the native launcher under another name, with a copy of its license, for one OS.
 *
 * A distribution customizer declares it, and its `copyAdditionalFiles` copies it. [relativePath] has no `.exe`: the copy
 * of Windows adds it. Windows copies the console launcher. A split distribution places the same files from the launcher
 * archive. [bundledModule] limits the copy to a product that bundles that plugin module.
 */
@ApiStatus.Internal
class DistLauncherCopy(
  @JvmField val relativePath: String,
  @JvmField val licenseRelativePath: String,
  @JvmField val bundledModule: String? = null,
) {
  override fun toString(): String = "launcher -> $relativePath"
}
