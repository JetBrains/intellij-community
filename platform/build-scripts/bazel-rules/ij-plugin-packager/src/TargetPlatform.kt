package com.intellij.tools.build.bazel.ijPluginPackager

/**
 * The OS and architecture of a platform-specific plugin variant, in the names that Marketplace expects.
 *
 * [versionSuffix] and [dependencyPluginIds] give the same text as `osArchPluginVersion` and `osArchDescriptorMarker` in
 * `community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/PluginLayout.kt`.
 */
internal class TargetPlatform(private val osId: String, private val marketplaceArch: String) {
  val versionSuffix: String
    get() = "-$osId-$marketplaceArch"

  val dependencyPluginIds: List<String>
    get() = listOf("com.intellij.modules.os.$osId", "com.intellij.modules.arch.$marketplaceArch")

  companion object {
    /**
     * Parses an entry of `IJ_TARGET_PLATFORMS`, for example `linux_x64`.
     * The list is in `community/platform/build-scripts/bazel-rules/ij-target-platforms/defs.bzl`.
     */
    fun parse(value: String): TargetPlatform {
      val os = value.substringBeforeLast('_', missingDelimiterValue = "")
      val arch = value.substringAfterLast('_')
      val osId = OS_IDS[os]
      val marketplaceArch = MARKETPLACE_ARCHITECTURES[arch]
      if (osId == null || marketplaceArch == null) {
        throw IjPluginPackagingException(
          "Unknown target platform '$value'; expected <os>_<arch> with os in ${OS_IDS.keys} and arch in ${MARKETPLACE_ARCHITECTURES.keys}"
        )
      }
      return TargetPlatform(osId, marketplaceArch)
    }
  }
}

/** Maps the OS of an `IJ_TARGET_PLATFORMS` entry to `OsFamily.osId`. */
private val OS_IDS = mapOf("darwin" to "mac", "linux" to "linux", "windows" to "windows")

/** Maps the architecture of an `IJ_TARGET_PLATFORMS` entry to `JvmArchitecture.marketplaceName`. */
private val MARKETPLACE_ARCHITECTURES = mapOf("x64" to "x86_64", "aarch64" to "arm64")

/** The text that the build scripts replace with the OS and architecture dependencies, see `OS_SPECIFIC_DEPENDENCIES_PLUGIN_XML_PLACEHOLDER`. */
internal const val OS_ARCH_DEPENDENCY_PLACEHOLDER: String = "<!-- OS/ARCH-DEPENDENCY-PLACEHOLDER -->"
