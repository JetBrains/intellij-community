// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import org.jetbrains.intellij.build.impl.commonExecutableFilePatterns
import org.jetbrains.intellij.build.impl.support.RepairUtilityBuilder
import org.jetbrains.intellij.build.impl.copyDeclaredDistFiles
import org.jetbrains.intellij.build.impl.support.bundleRepairUtility
import java.nio.file.Path

/**
 * DSL marker annotation for Linux customizer builder DSL.
 * Prevents implicit receiver leakage in nested scopes.
 */
@DslMarker
annotation class LinuxCustomizerDsl

/**
 * Creates a [LinuxDistributionCustomizer] using a builder DSL.
 *
 * Example usage:
 * ```kotlin
 * linuxCustomizer(projectHome) {
 *   iconPngPath = "build/images/linux/icon_128.png"
 *   iconPngPathForEAP = "build/images/linux/icon_EAP_128.png"
 *   snaps += Snap(name = "product-name", description = "Product description")
 *   extraExecutables += "bin/custom-tool"
 *
 *   copyAdditionalFiles { targetDir, arch, context ->
 *     // Custom file copying logic
 *   }
 *
 *   rootDirectoryName { appInfo, buildNumber ->
 *     "product-$buildNumber"
 *   }
 *
 *   executableFilePatterns { base, includeRuntime, arch, targetLibcImpl, context ->
 *     base + listOf("bin/custom/$arch/tool")
 *   }
 * }
 * ```
 */
inline fun linuxCustomizer(projectHome: Path, configure: LinuxCustomizerBuilder.() -> Unit): LinuxDistributionCustomizer {
  return LinuxCustomizerBuilder(projectHome).apply(configure).build()
}

/**
 * Builder class for creating [LinuxDistributionCustomizer] instances using a DSL.
 */
@LinuxCustomizerDsl
class LinuxCustomizerBuilder @PublishedApi internal constructor(private val projectHome: Path) {
  /**
   * Path to a 128x128 .png product icon for the Linux distribution, relative to [projectHome].
   * Specify as a relative string path (e.g., "build/images/linux/icon.png").
   * If omitted, only an SVG icon will be included.
   */
  @Deprecated("Use ProductProperties.imagesDirectoryPath instead")
  var iconPngPath: String? = null

  /**
   * Path to PNG product icon for EAP builds, relative to [projectHome].
   * If `null`, [iconPngPath] will be used.
   */
  @Deprecated("Use ProductProperties.imagesDirectoryPath instead")
  var iconPngPathForEAP: String? = null

  /**
   * Relative paths to files in the Linux distribution which should have 'executable' permissions.
   */
  var extraExecutables: PersistentList<String> = persistentListOf()

  /**
   * If `true`, a separate `*[org.jetbrains.intellij.build.impl.NO_RUNTIME_SUFFIX].tar.gz` artifact without a runtime will be produced.
   */
  var buildArtifactWithoutRuntime: Boolean = false

  /**
   * Add an instance of [LinuxDistributionCustomizer.Snap] if a .snap package should be produced.
   */
  var snaps: PersistentList<LinuxDistributionCustomizer.Snap> = persistentListOf()

  /**
   * The text files of the distribution that templates of the checkout render, see [DistTemplateFile]. A split
   * distribution renders them too.
   */
  var templateFiles: PersistentList<DistTemplateFile> = persistentListOf()

  /** The copies of the native launcher under another name, see [DistLauncherCopy]. A split distribution places them too. */
  var launcherCopies: PersistentList<DistLauncherCopy> = persistentListOf()

  // Method override handlers (stored as lambdas)
  private var copyAdditionalFilesHandler: ((Path, JvmArchitecture, BuildContext) -> Unit)? = null
  private var rootDirectoryNameHandler: ((ApplicationInfoProperties, String) -> String)? = null
  private var executableFilePatternsHandler: ((Sequence<String>, Boolean, JvmArchitecture, LibcImpl, BuildContext) -> Sequence<String>)? = null

  /**
   * Gets the current copyAdditionalFiles handler for wrapping purposes.
   * @return the current handler, or `null` if none is set
   */
  fun getCopyAdditionalFilesHandler(): ((Path, JvmArchitecture, BuildContext) -> Unit)? = copyAdditionalFilesHandler

  /** Returns the handler that [executableFilePatterns] set, so that a wrapper can extend it, or `null`. */
  fun getExecutableFilePatternsHandler(): ((Sequence<String>, Boolean, JvmArchitecture, LibcImpl, BuildContext) -> Sequence<String>)? = executableFilePatternsHandler

  /**
   * Adds custom logic for copying additional files to the Linux distribution.
   * This handler is called after the base copyAdditionalFiles logic.
   *
   * @see [ProductProperties.copyAdditionalOsSpecificFiles]
   */
  fun copyAdditionalFiles(handler: (targetDir: Path, arch: JvmArchitecture, context: BuildContext) -> Unit) {
    copyAdditionalFilesHandler = handler
  }

  /**
   * Sets a custom root directory name inside the .tar.gz archive.
   */
  fun rootDirectoryName(handler: (ApplicationInfoProperties, String) -> String) {
    rootDirectoryNameHandler = handler
  }

  /**
   * Sets custom executable file patterns generator.
   * The handler receives base patterns from the parent customizer, making it easy to extend or filter them.
   *
   * Note: Linux-specific parameter `targetLibcImpl` indicates Glibc or Musl variant.
   *
   * Example:
   * ```kotlin
   * executableFilePatterns { base, _, arch, _, _ ->
   *   base + listOf("bin/custom/$arch/tool")
   * }
   * ```
   */
  fun executableFilePatterns(handler: (basePatterns: Sequence<String>, Boolean, JvmArchitecture, LibcImpl, BuildContext) -> Sequence<String>) {
    executableFilePatternsHandler = handler
  }

  /**
   * Builds the [LinuxDistributionCustomizer] with the configured settings.
   * Automatically prefixes relative paths with [projectHome].
   */
  fun build(): LinuxDistributionCustomizer = LinuxDistributionCustomizerImpl(builder = this, projectHome)

  private class LinuxDistributionCustomizerImpl(
    private val builder: LinuxCustomizerBuilder,
    private val projectHome: Path,
  ) : LinuxDistributionCustomizer() {
    init {
      @Suppress("DEPRECATION")
      builder.iconPngPath?.let { iconPngPath = projectHome.resolve(it) }
      @Suppress("DEPRECATION")
      builder.iconPngPathForEAP?.let { iconPngPathForEAP = projectHome.resolve(it) }
      extraExecutables = builder.extraExecutables
      buildArtifactWithoutRuntime = builder.buildArtifactWithoutRuntime
      snaps = builder.snaps
      templateFiles = builder.templateFiles
      launcherCopies = builder.launcherCopies
    }

    override fun copyAdditionalFiles(targetDir: Path, arch: JvmArchitecture, context: BuildContext) {
      super.copyAdditionalFiles(targetDir = targetDir, arch = arch, context = context)
      context.productProperties.copyAdditionalOsSpecificFiles(targetDir, OsFamily.LINUX, arch, context)
      builder.copyAdditionalFilesHandler?.invoke(targetDir, arch, context)
    }

    override fun getRootDirectoryName(appInfo: ApplicationInfoProperties, buildNumber: String): String {
      return builder.rootDirectoryNameHandler?.invoke(appInfo, buildNumber) ?: super.getRootDirectoryName(appInfo, buildNumber)
    }

    override fun generateExecutableFilesPatterns(
      includeRuntime: Boolean,
      arch: JvmArchitecture,
      targetLibcImpl: LibcImpl,
      context: BuildContext
    ): Sequence<String> {
      val basePatterns = super.generateExecutableFilesPatterns(includeRuntime, arch, targetLibcImpl, context)
      return builder.executableFilePatternsHandler?.invoke(basePatterns, includeRuntime, arch, targetLibcImpl, context)
        ?: basePatterns
    }
  }
}

open class LinuxDistributionCustomizer {
  /**
   * The text files of the distribution that templates of the checkout render, see [DistTemplateFile].
   * [copyAdditionalFiles] renders them, and a split distribution renders them from the same declarations.
   */
  var templateFiles: List<DistTemplateFile> = emptyList()

  /**
   * The copies of the native launcher under another name, see [DistLauncherCopy]. [copyAdditionalFiles] copies them, and a
   * split distribution places them from the same declarations.
   */
  var launcherCopies: List<DistLauncherCopy> = emptyList()

  /**
   * Path to a 128x128 .png product icon for the Linux distribution.
   * If omitted, only an SVG icon will be included.
   */
  @Deprecated("Use ProductProperties.imagesDirectoryPath instead")
  var iconPngPath: Path? = null

  /**
   * Path to a PNG product icon for EAP builds (if `null`, [iconPngPath] will be used).
   */
  @Deprecated("Use ProductProperties.imagesDirectoryPath instead")
  var iconPngPathForEAP: Path? = null

  /**
   * Relative paths to files in the Linux distribution which should have 'executable' permissions.
   */
  var extraExecutables: PersistentList<String> = persistentListOf()

  open fun generateExecutableFilesPatterns(includeRuntime: Boolean, arch: JvmArchitecture, targetLibcImpl: LibcImpl, context: BuildContext): Sequence<String> {
    val basePatterns = if (context.isLanguageServer) sequenceOf("bin/${context.productProperties.baseFileName}")
    else commonExecutableFilePatterns(OsFamily.LINUX).asSequence() + "bin/${context.productProperties.baseFileName}"

    val rtPatterns = if (includeRuntime) {
      val distribution =
        if (targetLibcImpl == LinuxLibcImpl.MUSL) JetBrainsRuntimeDistribution.VANILLA
        else context.productProperties.runtimeDistribution
      context.bundledRuntime.executableFilesPatterns(OsFamily.LINUX, distribution)
    }
    else {
      emptySequence()
    }

    return basePatterns +
           rtPatterns +
           RepairUtilityBuilder.executableFilesPatterns(context) +
           extraExecutables
  }

  /**
   * If `true`, a separate `*[org.jetbrains.intellij.build.impl.NO_RUNTIME_SUFFIX].tar.gz` artifact without a runtime will be produced.
   */
  var buildArtifactWithoutRuntime: Boolean = false

  @Deprecated(message = "IJI-2568", replaceWith = ReplaceWith("snaps += Snap(name = value, description = TODO())"))
  var snapName: String? = null

  @Deprecated(message = "IJI-2568", replaceWith = ReplaceWith("snaps += Snap(name = TODO(), description = value)"))
  var snapDescription: String? = null

  /**
   * Add an instance of [Snap] if a .snap package should be produced.
   */
  var snaps: PersistentList<Snap> = persistentListOf()

  /**
   * [name] is the name of the package (e.g., "intellij-idea" or "pycharm").
   * [description] is the plain text description of the package.
   */
  data class Snap(
    val name: String,
    val description: String,
  ) {
    init {
      require(name.isNotBlank()) { "Snap name cannot be blank" }
      require(description.isNotBlank()) { "$name Snap description cannot be blank" }
    }
  }

  /**
   * Name of the root directory inside the .tar.gz archive.
   */
  open fun getRootDirectoryName(appInfo: ApplicationInfoProperties, buildNumber: String): String {
    return "${appInfo.fullProductName}-${if (appInfo.isEAP) buildNumber else appInfo.fullVersion}"
  }

  /**
   * Override this method to copy additional files to the Linux distribution of the product.
   */
  open fun copyAdditionalFiles(targetDir: Path, arch: JvmArchitecture, context: BuildContext) {
    bundleRepairUtility(os = OsFamily.LINUX, arch = arch, distributionDir = targetDir, context = context)
    copyDeclaredDistFiles(templateFiles, launcherCopies, targetDir, OsFamily.LINUX, arch, context)
  }
}
