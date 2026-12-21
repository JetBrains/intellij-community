// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("LiftReturnOrAssignment", "ReplaceJavaStaticMethodWithKotlinAnalog")

package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader
import org.jetbrains.intellij.build.dev.ClassicDevRun
import org.jetbrains.intellij.build.dev.LayoutAsset
import org.jetbrains.intellij.build.dev.LayoutAssetMapping
import org.jetbrains.intellij.build.dev.LayoutAssetSource
import org.jetbrains.intellij.build.dev.LayoutAssetSpec
import org.jetbrains.intellij.build.dev.LayoutAssetTransform
import org.jetbrains.intellij.build.impl.BundledMavenDownloader
import org.jetbrains.intellij.build.impl.JcefNativeBundle
import org.jetbrains.intellij.build.impl.LibraryPackMode
import org.jetbrains.intellij.build.impl.ModuleItem
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.PluginLayout
import org.jetbrains.intellij.build.impl.PluginLayout.Companion.plugin
import org.jetbrains.intellij.build.impl.PluginLayout.Companion.pluginAuto
import org.jetbrains.intellij.build.impl.PluginLayout.Companion.pluginAutoWithCustomDirName
import org.jetbrains.intellij.build.impl.ProjectLibraryData
import org.jetbrains.intellij.build.impl.SUPPORTED_DISTRIBUTIONS
import org.jetbrains.intellij.build.impl.SupportedDistribution
import org.jetbrains.intellij.build.impl.copyNativeBinFileToDir
import org.jetbrains.intellij.build.impl.osArchPluginVersion
import org.jetbrains.intellij.build.impl.patchOsSpecificPluginXml
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.ProjectLibraryEntry
import org.jetbrains.intellij.build.io.copyDir
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.io.copyFileToDir
import org.jetbrains.intellij.build.kotlin.CommunityKotlinPluginBuilder
import org.jetbrains.intellij.build.productLayout.COMPOSE_PLUGIN_MODULE
import org.jetbrains.intellij.build.productLayout.JNA_PLUGIN_MODULE
import org.jetbrains.intellij.build.productLayout.PTY4J_PLUGIN_MODULE
import org.jetbrains.intellij.build.python.PythonCommunityPluginModules
import org.jetbrains.intellij.build.python.withBundledPydevdNativeDeps
import org.jetbrains.intellij.build.python.withBundledPyrefly
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import java.net.URI
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Specifies non-trivial layout for all plugins that sources are located in 'community' and 'contrib' repositories
 */
fun getCommunityRepositoryPlugins(): PersistentList<PluginLayout> {
  return persistentListOf(
    plugin("intellij.ant") { spec ->
      spec.withGeneratedResources(ANT_DISTRIBUTION_DEV_SPEC) { dir, buildContext ->
        copyAnt(mainModule = spec.mainModule, pluginDir = dir, context = buildContext)
      }
    },
    plugin("intellij.laf.macos") { spec ->
      spec.bundlingRestrictions.supportedOs = persistentListOf(OsFamily.MACOS)
    },
    *allWebpPlugins().toList().toTypedArray(),
    plugin("intellij.laf.win10") { spec ->
      spec.bundlingRestrictions.supportedOs = persistentListOf(OsFamily.WINDOWS)
    },
    CommunityKotlinPluginBuilder.kotlinPlugin(),
    CommunityKotlinPluginBuilder.kotlinScriptingPlugin(),
    CommunityKotlinPluginBuilder.kotlinBasicPlugin(),
    // The relative paths below (`lib/maven3`, `lib/intellij.maven.server3`, ...) are a runtime contract, not an
    // internal packaging detail: the Maven plugin reads them back at runtime through
    // `MavenClasspathBuilder.addMavenServerLibraries` and `MavenDistributionsCache.resolveEmbeddedMavenHome`.
    // This layout is produced identically for a release build and a dev build (its resource generators keep the
    // default run policy, so they run in both - only `BuildOptions.skipCustomResourceGenerators`, used by build tests,
    // suppresses them), which is why the runtime has no dev-build-specific branch. Renaming a path here breaks the
    // IDE, not just the distribution.
    plugin("intellij.maven.plugin") { spec ->
      spec.doNotCopyModuleLibrariesAutomatically(
        listOf(
          "intellij.maven.artifactResolver.common",
          "intellij.maven.artifactResolver.m31",
          "intellij.maven.server.m3.common",
          "intellij.maven.server.m3.impl",
          "intellij.maven.server.m36.impl",
          "intellij.maven.server.m40",
          "intellij.maven.server.indexer",
        )
      )

      spec.withGeneratedResources(mavenDistributionLayoutAssetSpec()) { targetDir, context ->
        val targetLib = targetDir.resolve("lib")

        val mavenDist = BundledMavenDownloader.downloadMavenDistribution(context.paths.communityHomeDirRoot, context.httpSession)
        copyDir(sourceDir = mavenDist, targetDir = targetLib.resolve("maven3"), overwrite = true)
      }

      with("intellij.maven.server3") {
        spec.withModule("intellij.maven.server.m3.common", "$this/maven3-server-common.jar")
        spec.withModule("intellij.maven.server.m3.impl", "$this/maven3-server.jar")
        spec.withModule("intellij.maven.server.telemetry", "$this/maven-server-telemetry.jar")


        spec.withGeneratedResources(maven3LibrariesLayoutAssetSpec()) { targetDir, context ->
          val targetLib = targetDir.resolve("lib")
          val maven3Libs = BundledMavenDownloader.resolveMaven3Libs(context.paths.communityHomeDirRoot, context.httpSession)
          copyMavenLibraries(maven3Libs, targetLib.resolve(this))
          val mavenTelemetryDependencies = BundledMavenDownloader.resolveMavenTelemetryDependencies(context.paths.communityHomeDirRoot, context.httpSession)
          copyMavenLibraries(mavenTelemetryDependencies, targetLib.resolve(this))
        }
      }

      with("intellij.maven.server36") {
        spec.withModule("intellij.maven.server.m36.impl", "$this/maven36-server.jar")
      }

      with("intellij.maven.server4") {
        spec.withModule("intellij.maven.server.m40", "$this/maven40-server.jar")
        spec.withModule("intellij.maven.server.telemetry", "$this/maven-server-telemetry.jar")


        spec.withGeneratedResources(maven4LibrariesLayoutAssetSpec()) { targetDir, context ->
          val targetLib = targetDir.resolve("lib")
          val maven4Libs = BundledMavenDownloader.resolveMaven4Libs(context.paths.communityHomeDirRoot, context.httpSession)
          copyMavenLibraries(maven4Libs, targetLib.resolve(this))
          val mavenTelemetryDependencies = BundledMavenDownloader.resolveMavenTelemetryDependencies(context.paths.communityHomeDirRoot, context.httpSession)
          copyMavenLibraries(mavenTelemetryDependencies, targetLib.resolve(this))
        }
      }

      with("intellij.maven.rt") {
        spec.withModule("intellij.maven.server.eventListener", relativeJarPath = "$this/maven-event-listener.jar")
      }

      with("intellij.maven.server.indexer") {
        spec.withModule("intellij.maven.server.indexer", "$this/maven-server-indexer.jar")
        spec.withModuleLibrary(
          libraryName = "apache.maven.core:3.8.3", moduleName = "intellij.maven.server.indexer",
          relativeOutputPath = this
        )
        spec.withModuleLibrary(
          libraryName = "apache.maven.wagon.provider.api:3.5.2", moduleName = "intellij.maven.server.indexer",
          relativeOutputPath = this
        )
        spec.withModuleLibrary(
          libraryName = "apache.maven.archetype.common-no-trans:3.2.1", moduleName = "intellij.maven.server.indexer",
          relativeOutputPath = this
        )
        spec.withModuleLibrary(
          libraryName = "apache.maven.archetype.catalog-no-trans:321", moduleName = "intellij.maven.server.indexer",
          relativeOutputPath = this
        )
      }

      spec.withModule("intellij.idea.community.build.dependencies")
      spec.withModule("intellij.maven.artifactResolver.m31", "artifact-resolver-m31.jar")
      spec.withModule("intellij.maven.artifactResolver.common", "artifact-resolver-m31.jar")
      spec.withModule("intellij.maven.server", relativeJarPath = "maven-server.jar")
    },
    pluginAuto("intellij.gradle.plugin") { spec ->
      spec.withProjectLibrary("Ant", "ant", LibraryPackMode.STANDALONE_SEPARATE)
    },
    pluginAuto(listOf("intellij.devkit")) { spec ->
      spec.bundlingRestrictions.includeInDistribution = PluginDistribution.NOT_FOR_PUBLIC_BUILDS
    },
    plugin("intellij.java.coverage") { spec ->
      // explicitly pack JaCoCo as a separate JAR
      spec.withModuleLibrary(libraryName = "JaCoCo", moduleName = "intellij.java.coverage", relativeOutputPath = "jacoco.jar")
    },
    pluginAuto("intellij.terminal") { spec ->
      spec.withResource("resources/shell-integrations", "shell-integrations")
      // bundle the libghostty-vt native library
      for (platform in SUPPORTED_DISTRIBUTIONS) {
        val (os, arch) = platform
        val dirName = os.osName.lowercase() + "-" + arch.archName.lowercase()
        // a declared generator also runs from a dev build, which loads libghostty-vt there
        spec.withGeneratedPlatformResources(platform, terminalLayoutAssetSpec(os, arch)) { targetDir, context ->
          copyFileToDir(NativeBinaryDownloader.getLibGhosttyVt(context, os, arch), targetDir.resolve("libghostty-vt/$dirName"))
        }
      }
    },
    pluginAuto("intellij.textmate.plugin") { spec ->
      spec.withResourceFromModule("intellij.textmate", "lib/bundles", "lib/bundles")
    },
    *PythonCommunityPluginModules.pythonCommunityPluginLayouts { spec ->
      spec.withBundledPyrefly()
      spec.withBundledPydevdNativeDeps()
    }.toTypedArray(),
    TomlPluginLayout.tomlBasicPlugin(),
    androidDesignPlugin(),
    pluginAuto("intellij.completionMlRankingModels") { spec ->
      spec.bundlingRestrictions.includeInDistribution = PluginDistribution.NOT_FOR_RELEASE
    },
    pluginAuto("intellij.statsCollector") { spec ->
      spec.bundlingRestrictions.includeInDistribution = PluginDistribution.NOT_FOR_RELEASE
    },
    pluginAuto("intellij.findUsagesMl") { spec ->
      spec.bundlingRestrictions.includeInDistribution = PluginDistribution.NOT_FOR_RELEASE
    },
  )
    .addingAll(createJnaPluginLayouts())
    .addingAll(createPty4jPluginLayouts())
    .addingAll(createVcsPluginLayouts())
    .addingAll(createComposePluginLayouts())
    .addingAll(allJcefPlugins().toList())
}

private fun androidDesignPlugin(mainModuleName: String = "intellij.android.design-plugin.descriptor"): PluginLayout {
  return pluginAutoWithCustomDirName(mainModuleName, "design-tools") { spec ->
    // modules:
    // design-tools.jar
    spec.withModule("intellij.android.compose-designer")
    if (mainModuleName != "intellij.android.design-plugin.descriptor") {
      spec.withModule("intellij.android.design-plugin.descriptor")
    }
    spec.withModule("intellij.android.designer")
    spec.withModule("intellij.android.designer.gradle")
    spec.withModule("intellij.android.glance-designer")
    spec.withModule("intellij.android.layoutlib")
    spec.withModule("intellij.android.nav.editor")
    spec.withModule("intellij.android.nav.editor.gradle")
    spec.withModule("intellij.android.preview-designer")
    spec.withModule("intellij.android.wear-designer")
    spec.withModule("intellij.android.visual-lint")

    // libs:
    // layoutlib comes from the intellij.libraries.layoutlib content module, declared in this plugin's descriptor

    // :libs

    //"resources": [
    //  "//prebuilts/studio/layoutlib:layoutlib",
    //  "//tools/adt/idea/compose-designer:kotlin-compiler-daemon-libs",
    //],
  }
}

fun getContribRepositoryPlugins(): List<PluginLayout> = java.util.List.of(
  pluginAuto("intellij.serial.monitor") { spec ->
    // jSerialComm java JAR - Remember to update the binary dependency when updating to a new version!
    spec.withProjectLibrary("jetbrains.intellij.deps.jSerialComm", LibraryPackMode.STANDALONE_SEPARATE)

    // jSerialComm native library. `contrib/serial-monitor/downloads.bzl` reads `JSERIALCOMM_NATIVE_HASH`.
    spec.withGeneratedResources(jSerialCommLayoutAssetSpec()) { targetDir, context ->
      val uri = URI.create(jSerialCommDownloadUrl())
      val downloaded = BuildDependenciesDownloader.downloadFileToCacheLocation(context.paths.communityHomeDirRoot, uri, context.httpSession)
      BuildDependenciesDownloader.extractFile(downloaded, targetDir.resolve("bin"), context.paths.communityHomeDirRoot)
    }
  },
)

private fun allJcefPlugins(): Sequence<PluginLayout> {
  val supportedOsArch = listOf(
    SupportedDistribution(os = OsFamily.MACOS, arch = JvmArchitecture.x64, MacLibcImpl.DEFAULT),
    SupportedDistribution(os = OsFamily.MACOS, arch = JvmArchitecture.aarch64, MacLibcImpl.DEFAULT),
    SupportedDistribution(os = OsFamily.WINDOWS, arch = JvmArchitecture.x64, WindowsLibcImpl.DEFAULT),
    SupportedDistribution(os = OsFamily.WINDOWS, arch = JvmArchitecture.aarch64, WindowsLibcImpl.DEFAULT),
    SupportedDistribution(os = OsFamily.LINUX, arch = JvmArchitecture.x64, LinuxLibcImpl.GLIBC),
    SupportedDistribution(os = OsFamily.LINUX, arch = JvmArchitecture.aarch64, LinuxLibcImpl.GLIBC),
  )
  return supportedOsArch.asSequence().map { (os, arch, libc) -> jcefPlugin(os, arch, libc) } + jcefCrossPlatformEmpty()
}

private fun jcefCrossPlatformEmpty(): PluginLayout {
  return plugin("intellij.jcef.plugin") { // cross-platform distribution comes without JCEF binaries
    it.bundlingRestrictions.includeInDistribution = PluginDistribution.CROSS_PLATFORM_DIST_ONLY
  }
}

private fun allWebpPlugins(): Sequence<PluginLayout> {
  fun copyWebpNativeParts(context: BuildContext, os: OsFamily, arch: JvmArchitecture, targetDir: Path) {
    copyFileToDir(NativeBinaryDownloader.getLibWebp(context, os, arch), targetDir.resolve("lib/libwebp/${os.dirName}/${arch.dirName}"))
  }

  return SUPPORTED_DISTRIBUTIONS.asSequence().map { platform ->
    plugin("intellij.webp") { spec ->
      val (os, arch) = platform
      spec.withGeneratedPlatformResources(platform, webpLayoutAssetSpec(os, arch)) { targetDir, context ->
        copyWebpNativeParts(context, os, arch, targetDir)
      }
      spec.bundlingRestrictions.supportedOs = persistentListOf(os)
      spec.bundlingRestrictions.supportedArch = persistentListOf(arch)
      patchOsSpecificPluginXml(spec, os, arch)
      spec.withCustomVersion(osArchPluginVersion(os = os, arch = arch))
    }
  } + plugin("intellij.webp") { spec ->
    spec.bundlingRestrictions.includeInDistribution = PluginDistribution.CROSS_PLATFORM_DIST_ONLY
    spec.withGeneratedResources(allWebpLayoutAssetSpec()) { targetDir, context ->
      for ((os, arch, _) in SUPPORTED_DISTRIBUTIONS) {
        copyWebpNativeParts(context, os, arch, targetDir)
      }
    }
  } + plugin("intellij.webp") { spec ->
      spec.bundlingRestrictions.marketplace = true
      spec.withGeneratedResources(allWebpLayoutAssetSpec()) { targetDir, context ->
        for ((os, arch, _) in SUPPORTED_DISTRIBUTIONS) {
          copyWebpNativeParts(context, os, arch, targetDir)
        }
      }
    }
}

/**
 * Returns layouts of the JNA plugin for different operating systems and architectures.
 * JNA plugin has different distributions because it unpacks platform-dependent libraries from JNA library.
 */
fun createJnaPluginLayouts(): PersistentList<PluginLayout> {
  return createPlatformSpecificLayouts(JNA_PLUGIN_MODULE)
}

/**
 * Returns layouts of the PTY4J plugin for different operating systems and architectures.
 * PTY4J plugin has different distributions because it unpacks platform-dependent libraries from pty4j library.
 */
fun createPty4jPluginLayouts(): PersistentList<PluginLayout> {
  return createPlatformSpecificLayouts(PTY4J_PLUGIN_MODULE)
}

/**
 * Returns layouts of the VCS plugin for different operating systems and architectures.
 * VCS plugin has different distributions because it unpacks platform-dependent libraries from `intellij.libraries.sqlite.native` library.
 */
private fun createVcsPluginLayouts(): PersistentList<PluginLayout> {
  return createPlatformSpecificLayouts("intellij.platform.vcs.plugin")
}

/**
 * Returns layouts of the Compose plugin for different operating systems and architectures.
 * Compose plugin has different distributions because it unpacks platform-dependent libraries from `intellij.libraries.skiko` library.
 */
private fun createComposePluginLayouts(): PersistentList<PluginLayout> {
  return createPlatformSpecificLayouts(COMPOSE_PLUGIN_MODULE)
}

/**
 * Create default per-platform layouts for a plugin which `plugin.xml` is located in `mainModule`.
 * While the layouts themselves don't specify platform-specific customizations, this may be needed if platfrom-specific parts are extracted from libraries by the build scripts.
 */
private fun createPlatformSpecificLayouts(mainModule: String): PersistentList<PluginLayout> {
  val crossPlatformPlugin = plugin(mainModule) {
    it.bundlingRestrictions.includeInDistribution = PluginDistribution.CROSS_PLATFORM_DIST_ONLY
  }

  fun platformSpecificPlugin(os: OsFamily, arch: JvmArchitecture): PluginLayout {
    return plugin(mainModule) { spec ->
      spec.bundlingRestrictions.supportedOs = persistentListOf(os)
      spec.bundlingRestrictions.supportedArch = persistentListOf(arch)
      patchOsSpecificPluginXml(spec, os, arch)
      spec.withCustomVersion(osArchPluginVersion(os = os, arch = arch))
    }
  }
  return (SUPPORTED_DISTRIBUTIONS.map { (os, arch, _) -> platformSpecificPlugin(os, arch) } + crossPlatformPlugin).toPersistentList()
}

private fun jcefPlugin(os: OsFamily, arch: JvmArchitecture, libc: LibcImpl): PluginLayout {
  return plugin("intellij.jcef.plugin") { spec ->
    spec.bundlingRestrictions.supportedOs = persistentListOf(os)
    spec.bundlingRestrictions.supportedArch = persistentListOf(arch)

    patchOsSpecificPluginXml(spec, os, arch)

    // be careful, Marketplace expects linux/macos/windows for os and x86_64/x86/arm64/arm32 for arch
    spec.withCustomVersion(osArchPluginVersion(os = os, arch = arch))

    spec.withGeneratedResources(jcefLayoutAssetSpec(os, arch)) { targetDir, context ->
      val jcefOutputDir = JcefNativeBundle.extract(os, arch, libc, context)
      copyDir(sourceDir = jcefOutputDir, targetDir = targetDir.resolve("jcef"), overwrite = true)
    }

    spec.enableSymlinksAndExecutableResources()
  }
}

fun androidPlugin(
  additionalModulesToJars: Map<String, String> = emptyMap(),
  mainModuleName: String = "intellij.android.plugin.descriptor",
  addition: ((PluginLayout.PluginLayoutSpec) -> Unit)? = null,
): List<PluginLayout> {
  return SUPPORTED_DISTRIBUTIONS.asSequence().map { (os, arch, _) ->
    createAndroidPluginLayout(mainModuleName, additionalModulesToJars, os, arch, addition)
  }
    .plus(createAndroidPluginLayout(mainModuleName, additionalModulesToJars, null, null, addition))
    .toList()
}

private val supportedFfmpegPresets: PersistentList<SupportedDistribution> = persistentListOf(
  SupportedDistribution(os = OsFamily.MACOS, arch = JvmArchitecture.x64, MacLibcImpl.DEFAULT),
  SupportedDistribution(os = OsFamily.MACOS, arch = JvmArchitecture.aarch64, MacLibcImpl.DEFAULT),
  SupportedDistribution(os = OsFamily.WINDOWS, arch = JvmArchitecture.x64, WindowsLibcImpl.DEFAULT),
  SupportedDistribution(os = OsFamily.LINUX, arch = JvmArchitecture.x64, LinuxLibcImpl.GLIBC),
)

/**
 * Packs the ffmpeg and javacpp libraries of the `intellij.libraries.ffmpeg` wrapper module, keeping only the natives
 * that match this layout's [os] and [arch]. Pass `null` for both to get every platform, as the cross-platform
 * distribution does.
 *
 * The libraries live in that wrapper module, registered as private plugin content in
 * `android-plugin/descriptor/resources/META-INF/plugin.xml`. `ModuleLibraryData` and `PluginLayout.excludedModuleLibraries`
 * are keyed by `(moduleName, libraryName)`, so naming the wrapper here - and keeping every `relativeOutputPath` -
 * leaves the distribution byte-identical to when the libraries still sat on `intellij.android.streaming`.
 *
 * The `relativeOutputPath` arguments are load-bearing: without them the wrapper would merge all ten jars into one
 * archive, which loses the per-platform filtering below and changes the javacpp native-extraction cache path (it is
 * keyed on the containing jar's name). One wrapper holds all ten because per-platform content modules are impossible
 * - content registration is static XML - so the exclusion below is what does the filtering.
 *
 * Shared with Rider's Android plugin layout (`createRiderAndroidPluginLayout`): both distributions must agree, and
 * keeping this in one place is what stops them drifting apart.
 */
fun PluginLayout.PluginLayoutSpec.withFfmpegWrapper(os: OsFamily?, arch: JvmArchitecture?) {
  val ffmpegVersion = "6.0-1.5.9"
  val javacppVersion = "1.5.9"
  val wrapperModuleName = "intellij.libraries.ffmpeg"

  withModuleLibrary("ffmpeg", wrapperModuleName, "ffmpeg-$ffmpegVersion.jar")
  withModuleLibrary("ffmpeg-javacpp", wrapperModuleName, "javacpp-$javacppVersion.jar")

  // include only the platform-dependent binaries matching this layout's (os, arch);
  // exclude the rest so the wrapper module's other platform libraries don't leak in.
  for ((supportedOs, supportedArch, _) in supportedFfmpegPresets) {
    val osName = supportedOs.osName.lowercase(Locale.ROOT)
    val ffmpegLibraryName = "ffmpeg-$osName-$supportedArch"
    val javacppLibraryName = "javacpp-$osName-$supportedArch"

    if (supportedOs == os && supportedArch == arch || os == null && arch == null) {
      withModuleLibrary(ffmpegLibraryName, wrapperModuleName, "${ffmpegLibraryName}-$ffmpegVersion.jar")
      withModuleLibrary(javacppLibraryName, wrapperModuleName, "${javacppLibraryName}-$javacppVersion.jar")
    }
    else {
      excludeModuleLibrary(ffmpegLibraryName, wrapperModuleName)
      excludeModuleLibrary(javacppLibraryName, wrapperModuleName)
    }
  }
}

private fun createAndroidPluginLayout(
  mainModuleName: String,
  additionalModulesToJars: Map<String, String> = emptyMap(),
  os: OsFamily?,
  arch: JvmArchitecture?,
  addition: ((PluginLayout.PluginLayoutSpec) -> Unit)?,
): PluginLayout {
  return pluginAutoWithCustomDirName(mainModuleName, "android") { spec ->
    if (os != null && arch != null) {
      spec.bundlingRestrictions.supportedOs = persistentListOf(os)
      spec.bundlingRestrictions.supportedArch = persistentListOf(arch)

      patchOsSpecificPluginXml(spec, os, arch)

      spec.withCustomVersion(osArchPluginVersion(os = os, arch = arch))
    }
    else {
      spec.bundlingRestrictions.includeInDistribution = PluginDistribution.CROSS_PLATFORM_DIST_ONLY
    }

    // modules:
    // adt-ui.jar
    spec.withModule("intellij.android.adt.ui.compose", "adt-ui.jar")
    spec.withModule("intellij.android.adt.ui.model", "adt-ui.jar")
    spec.withModule("intellij.android.adt.ui", "adt-ui.jar")

    // android-common.jar
    spec.withModule("intellij.android.common", "android-common.jar")
    spec.withModule("intellij.android.concurrency", "android-common.jar")
    spec.withModule("intellij.android.jps.model", "android-common.jar")
    spec.withModule("intellij.android.studio-flags", "android-common.jar")

    //android-gradle-tooling.jar
    spec.withModule("intellij.android.gradle-tooling.api", "android-gradle.jar")
    spec.withModule("intellij.android.gradle-tooling.impl", "android-gradle.jar")
    spec.withModule("intellij.android.projectSystem.gradle.sync", "android-gradle.jar")

    // android-kotlin.jar
    spec.withModule("intellij.android.kotlin.idea", "android-kotlin.jar")
    spec.withModule("intellij.android.kotlin.idea.common", "android-kotlin.jar")
    spec.withModule("intellij.android.kotlin.idea.k2", "android-kotlin.jar")
    spec.withModule("intellij.android.kotlin.output.parser", "android-kotlin.jar")

    // android-profilers.jar
    spec.withModule("intellij.android.profilers.atrace", "android-profilers.jar")
    spec.withModule("intellij.android.profilers.ui", "android-profilers.jar")
    spec.withModule("intellij.android.profilers", "android-profilers.jar")
    spec.withModule("intellij.android.transportDatabase", "android-profilers.jar")

    // android-rt.jar
    //tools/adt/idea/rt:intellij.android.rt <= REMOVED

    // android-project-system-gradle-models.jar
    spec.withModule("intellij.android.projectSystem.gradle.models", "android-project-system-gradle-models.jar")

    // android.jar
    spec.withModule("intellij.android.analytics", "android.jar")
    spec.withModule("intellij.android.assistant", "android.jar")
    //tools/adt/idea/connection-assistant:connection-assistant <= REMOVED
    spec.withModule("intellij.android.adb", "android.jar")
    spec.withModule("intellij.android.adb.ui", "android.jar")
    spec.withModule("intellij.android.backup", "android.jar")
    spec.withModule("intellij.android.backup.api", "android.jar")
    spec.withModule("intellij.android.lint", "android.jar")
    spec.withModule("intellij.android.templates", "android.jar")
    spec.withModule("intellij.android.testartifacts", "android.jar")
    spec.withModule("intellij.android.apkanalyzer", "android.jar")
    spec.withModule("intellij.android.apkanalyzer.apk", "android.jar")
    spec.withModule("intellij.android.apkanalyzer.gradle", "android.jar")
    spec.withModule("intellij.android.app-inspection.api", "android.jar")
    spec.withModule("intellij.android.app-inspection.ide", "android.jar")
    spec.withModule("intellij.android.app-inspection.ide.gradle", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspector.api", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspector.ide", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.backgroundtask.ide", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.backgroundtask.model", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.backgroundtask.view", "android.jar")
    // Disabled sync it requires Google's APIs
    //spec.withModule("intellij.android.app-quality-insights.api", "android.jar")
    //spec.withModule("intellij.android.app-quality-insights.ide", "android.jar")
    //spec.withModule("intellij.android.app-quality-insights.ui", "android.jar")
    //spec.withModule("intellij.android.app-quality-insights.play-vitals.model", "android.jar")
    //spec.withModule("intellij.android.app-quality-insights.play-vitals.ide", "android.jar")
    //spec.withModule("intellij.android.app-quality-insights.play-vitals.view", "android.jar")
    spec.withModule("intellij.android.app-publishing", "android.jar")
    spec.withModule("intellij.android.build-attribution", "android.jar")
    spec.withModule("intellij.android.compose-common", "android.jar")
    spec.withModule("intellij.android.device", "android.jar")
    spec.withModule("intellij.android.core", "android.jar")
    spec.withModule("intellij.android.core.editing.documentation", "android.jar")
    spec.withModule("intellij.android.core.editing.metrics", "android.jar")
    spec.withModule("intellij.android.navigator", "android.jar")
    spec.withModule("intellij.android.dagger", "android.jar")
    spec.withModule("intellij.android.databinding", "android.jar")
    spec.withModule("intellij.android.databinding.gradle", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.database", "android.jar")
    spec.withModule("intellij.android.debuggers", "android.jar")
    spec.withModule("intellij.android.deploy", "android.jar")
    spec.withModule("intellij.android.device-explorer", "android.jar")
    spec.withModule("intellij.android.device-explorer-files", "android.jar")
    spec.withModule("intellij.android.device-explorer-monitor", "android.jar")
    spec.withModule("intellij.android.device-explorer-common", "android.jar")
    //spec.withModule("intellij.android.device-manager", "android.jar")
    spec.withModule("intellij.android.device-manager-v2", "android.jar")
    spec.withModule("intellij.android.gmaven", "android.jar")
    spec.withModule("intellij.android.ml-api", "android.jar")
    // Packaged as a gradle-dsl plugin
    //tools/adt/idea/gradle-dsl:intellij.android.gradle.dsl <= REMOVED
    //tools/adt/idea/gradle-dsl-kotlin:intellij.android.gradle.dsl.kotlin <= REMOVED
    //spec.withModule("intellij.android.gradle.dsl.declarative", "android.jar")
    //spec.withModule("intellij.android.gradle.dsl.toml", "android.jar")
    spec.withModule("intellij.android.lang-databinding", "android.jar")
    spec.withModule("intellij.android.lang", "android.jar")
    spec.withModule("intellij.android.layout-inspector", "android.jar")
    spec.withModule("intellij.android.layout-inspector.gradle", "android.jar")
    spec.withModule("intellij.android.layout-ui", "android.jar")
    spec.withModule("intellij.android.logcat", "android.jar")
    spec.withModule("intellij.android.logcat.gradle", "android.jar")
    spec.withModule("intellij.android.mlkit", "android.jar")
    spec.withModule("intellij.android.nav.safeargs", "android.jar")
    spec.withModule("intellij.android.nav.safeargs.common", "android.jar")
    spec.withModule("intellij.android.nav.safeargs.common.gradle", "android.jar")
    spec.withModule("intellij.android.nav.safeargs.k2", "android.jar")
    spec.withModule("intellij.android.android-material", "android.jar")
    spec.withModule("intellij.android.observable.ui", "android.jar")
    spec.withModule("intellij.android.observable", "android.jar")
    if (mainModuleName != "intellij.android.plugin.descriptor") {
      spec.withModule("intellij.android.plugin.descriptor", "android.jar")
    }
    spec.withModule("intellij.android.preview-elements", "android.jar")
    spec.withModule("intellij.android.play-publishing", "android.jar")
    spec.withModule("intellij.android.profilersAndroid", "android.jar")
    spec.withModule("intellij.android.profilersAndroid.gradle", "android.jar")
    spec.withModule("intellij.android.projectSystem.apk", "android.jar")
    spec.withModule("intellij.android.projectSystem.gradle.psd", "android.jar")
    spec.withModule("intellij.android.projectSystem.gradle.repositorySearch", "android.jar")
    spec.withModule("intellij.android.projectSystem.gradle.upgrade", "android.jar")
    spec.withModule("intellij.android.projectSystem.gradle", "android.jar")
    spec.withModule("intellij.android.projectSystem", "android.jar")
    spec.withModule("intellij.android.render-resources", "android.jar")
    spec.withModule("intellij.android.rendering", "android.jar")
    spec.withModule("intellij.android.layoutlib", "android.jar")
    spec.withModule("intellij.android.room", "android.jar")
    //spec.withModule("intellij.android.samples-browser", "android.jar") AS Koala Merge
    spec.withModule("intellij.android.screenshot-test", "android.jar")
    spec.withModule("intellij.android.screenshot-test.gradle", "android.jar")
    spec.withModule("intellij.android.sdkUpdates", "android.jar")
    spec.withModule("intellij.android.threading-checker", "android.jar")
    spec.withModule("intellij.android.tracer", "android.jar")
    spec.withModule("intellij.android.transport", "android.jar")
    spec.withModule("intellij.android.newProjectWizard", "android.jar")
    spec.withModule("intellij.android.wear-pairing", "android.jar")
    spec.withModule("intellij.android.wear-whs", "android.jar")
    spec.withModule("intellij.android.wear-dwf", "android.jar")
    spec.withModule("intellij.android.wizard.model", "android.jar")
    spec.withModule("intellij.android.wizard", "android.jar")
    spec.withModule("intellij.android.native-symbolizer", "android.jar")
    spec.withModule("intellij.android.native-symbolizer.gradle", "android.jar")
    //tools/adt/idea/whats-new-assistant:whats-new-assistant <= REMOVED
    spec.withModule("intellij.android.app-inspection.inspectors.network.ide", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.network.model", "android.jar")
    spec.withModuleLibrary("brotli-dec", "intellij.android.app-inspection.inspectors.network.model", "android.jar")
    spec.withModule("intellij.android.app-inspection.inspectors.network.view", "android.jar")
    spec.withModule("intellij.android.server-flags", "android.jar")
    spec.withModule("intellij.android.codenavigation", "android.jar")
    spec.withModule("intellij.android.execution.common", "android.jar")
    spec.withModule("intellij.android.avd", "android.jar")

    spec.withModule("intellij.android.preview-fast-compile", "android.jar")
    spec.withModule("intellij.android.completion", "android.jar")

    // artwork.jar
    spec.withModule("intellij.android.artwork", "artwork.jar")
    spec.withModule("intellij.android.artwork-compose", "artwork.jar")
    // build-common.jar
    spec.withModule("intellij.android.buildCommon", "build-common.jar")

    // inspectors-common.jar
    spec.withModule("intellij.android.inspectors-common.api", "inspectors-common.jar")
    spec.withModule("intellij.android.inspectors-common.api-ide", "inspectors-common.jar")
    spec.withModule("intellij.android.inspectors-common.ui", "inspectors-common.jar")

    // layoutlib-api.jar


    // layoutlib-loader.jar
    spec.withModule("intellij.android.layoutlib-loader", "layoutlib-loader.jar")

    // lint-ide.jar
    spec.withModule("intellij.android.lint.common", "lint-ide.jar")

    // manifest-merger.jar


    // memory-usage.jar
    spec.withModule("intellij.android.memory-usage", "memory-usage.jar")

    // utp.jar
    spec.withModule("intellij.android.utp", "utp.jar")

    // libs:
    //spec.withModuleLibrary("jb-r8", "intellij.android.kotlin.idea.common", "")
    //prebuilts/tools/common/m2:eclipse-layout-kernel <= not recognized


    // We do not bundle Google Login API
    //spec.withModuleLibrary("javax-servlet", "google-login-as", "")
    //spec.withModuleLibrary("jsr305-2.0.1", "google-login-as", "")
    //spec.withModuleLibrary("oauth2", "google-login-as", "")


    // Module is disabled intellij.android.adt.ui.compose since no modules use it
    //spec.withModuleLibrary("compose-desktop-animation", "intellij.android.adt.ui.compose", "")
    //spec.withModuleLibrary("compose-desktop-foundation", "intellij.android.adt.ui.compose", "")
    //spec.withModuleLibrary("compose-desktop-material", "intellij.android.adt.ui.compose", "")
    //spec.withModuleLibrary("compose-desktop-runtime", "intellij.android.adt.ui.compose", "")
    //spec.withModuleLibrary("compose-desktop-ui", "intellij.android.adt.ui.compose", "")
    //spec.withModuleLibrary("skiko", "intellij.android.adt.ui.compose", "")

    spec.withFfmpegWrapper(os = os, arch = arch)

    spec.withModule("intellij.android.streaming")

    // Library that aggregates all libraries and modules from `tools/base` directory
    spec.withProjectLibrary("studio-platform")

    // Used in intellij.android.app-quality-insights.api module which currently isn't bundled in IJ IDEA
    //spec.withProjectLibrary("gradle-shared-proto")
    //spec.withModuleLibrary("play_vitals_java_proto", "intellij.android.app-quality-insights.play-vitals.model", "")
    /**
     * TODO Check if needed since following modules reference it:
     * - intellij.android.app-inspection.inspectors.database
     * - intellij.android.app-inspection.inspectors.database.tests
     */
    //spec.withProjectLibrary("sqlite-inspector-proto")
    // We do not bundle Google API client in IJ
    //spec.withProjectLibrary("google-api-client")
    spec.withProjectLibrary("aapt-proto")
    spec.withProjectLibrary("google-baksmali")
    spec.withProjectLibrary("google-dexlib2")
    //spec.withProjectLibrary("gradle-shared-proto")
    spec.withProjectLibrary("javax-inject")
    //spec.withProjectLibrary("jetty")
    spec.withModuleLibrary("kotlinx-coroutines-guava", "intellij.libraries.kotlinx.coroutines.guava", "")
    //spec.withProjectLibrary("libadb-server-proto")
    //spec.withProjectLibrary("oauth2")
    //spec.withModuleLibrary("libandroid-core-proto", "intellij.android.projectSystem.gradle", "")
    //tools/adt/idea/android/lib:android-sdk-tools-jps <= this is jarutils.jar
    spec.withModuleLibrary("instantapps-api", "intellij.android.core", "")
    //spec.withModuleLibrary("play_vitals_java_proto", "intellij.android.app-quality-insights.play-vitals.model", "")
    //tools/adt/idea/compose-designer:ui-animation-tooling-internal <= not recognized
    //tools/vendor/google/game-tools/main:game-tools-protos <= not recognized
    // :libs


    //"resources": [
    // contents of "/plugins/android/lib/layoutlib/" will be downloaded by the AndroidPlugin on demand
    // Profiler downloader will download all the other profiler libraries: profilers-transform.jar, perfa_okhttp.dex, perfa, perfd, simpleperf
    // Profiler downloader will also download instant run installers: /resources/installer
    // Profiler downloader will also download instant run transport: /resources/transport

    //  "//tools/adt/idea/android/lib:sample-data-bundle",
    spec.withResourceFromModule("intellij.android.core", "lib/sampleData", "resources/sampleData")
    // "//tools/adt/idea/android/lib:apks-bundle",
    spec.withResourceFromModule("intellij.android.core", "lib/apks", "resources/apks")
    //  "//tools/adt/idea/artwork:device-art-resources-bundle",  # duplicated in android.jar
    spec.withResourceFromModule("intellij.android.artwork", "resources/device-art-resources", "resources/device-art-resources")
    //  "//tools/adt/idea/android/annotations:androidAnnotations",
    spec.withModule("intellij.android.externalAnnotations", "resources/androidAnnotations.jar")
    //  "//tools/adt/idea/emulator/native:native_lib",
    spec.withResourceFromModule("intellij.android.streaming", "native/linux", "resources/native/linux")
    spec.withResourceFromModule("intellij.android.streaming", "native/mac", "resources/native/mac")
    spec.withResourceFromModule("intellij.android.streaming", "native/mac_arm", "resources/native/mac_arm")
    spec.withResourceFromModule("intellij.android.streaming", "native/win", "resources/native/win")
    // "//tools/adt/idea/emulator/screen-sharing-agent:bundle", TODO-ank

    //  "//tools/base/app-inspection/inspectors/backgroundtask:bundle",
    //  "//tools/base/app-inspection/inspectors/network:bundle",
    //  "//tools/base/dynamic-layout-inspector/agent/appinspection:bundle",
    //  "tools/base/process-monitor/process-tracker-agent:bundle",
    //  "//tools/base/profiler/transform:profilers-transform",
    //  "//tools/base/profiler/app:perfa",
    //  "//tools/base/profiler/app:perfa_okhttp",
    //  "//tools/base/tracer:trace_agent.jar",  # TODO(b/149320690): remove in 4.1 final release.
    //"//tools/base/transport:transport-bundle",
    //"//prebuilts/tools:simpleperf-bundle",
    //"//prebuilts/tools/common/perfetto:perfetto-bundle",
    //"//prebuilts/tools/common/app-inspection/androidx/sqlite:sqlite-inspection-bundle",
    //"//tools/base/deploy/installer:android-installer-bundle",
    //"//tools/adt/idea/android:asset-studio-bundle",
    spec.withResourceFromModule("intellij.android.core", "resources/images/asset_studio", "resources/images/asset_studio")
    //"//prebuilts/tools/common/trace-processor-daemon:trace-processor-daemon-bundle",
    //],
    //
    // END OF BAZEL FILE

    // here go some differences from original Android Studio layout

    for ((key, value) in additionalModulesToJars) {
      spec.withModule(key, value)
    }

    addition?.invoke(spec)
  }
}

fun groovyPlugin(): PluginLayout {
  return pluginAuto("intellij.groovy") { spec ->
    spec.withResourceFromModule("intellij.groovy.psi", "standardDsls", "lib/standardDsls")
    spec.withResource("hotswap/gragent.jar", "lib/agent")
    spec.withResourceFromModule("intellij.groovy.psi", "resources/conf/console.groovy", "lib")
  }
}


private fun webpLayoutAssetSpec(os: OsFamily, arch: JvmArchitecture): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@libwebp_natives//:files", "libwebp.tar.gz")),
    assets = listOf(webpLayoutAsset(os, arch)),
  )
}

private fun allWebpLayoutAssetSpec(): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@libwebp_natives//:files", "libwebp.tar.gz")),
    assets = SUPPORTED_DISTRIBUTIONS.map { (os, arch, _) -> webpLayoutAsset(os, arch) },
  )
}

private fun webpLayoutAsset(os: OsFamily, arch: JvmArchitecture): LayoutAsset {
  return LayoutAsset(
    destination = "lib/libwebp/${os.dirName}/${arch.dirName}",
    sources = listOf(0),
    transform = LayoutAssetTransform.archiveTree(
      mappings = listOf(LayoutAssetMapping(
        pattern = "${os.osName}-${arch.archName}/${os.libraryName("webp_jni")}",
        stripComponents = 1,
      )),
    ),
  )
}

private fun terminalLayoutAssetSpec(os: OsFamily, arch: JvmArchitecture): LayoutAssetSpec {
  val platformDirectory = "${os.osName.lowercase()}-${arch.archName.lowercase()}"
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@libghostty_vt//:files", "libghostty-vt.zip.zst")),
    assets = listOf(LayoutAsset(
      destination = "libghostty-vt/$platformDirectory",
      sources = listOf(0),
      transform = LayoutAssetTransform.archiveTree(
        mappings = listOf(LayoutAssetMapping(
          pattern = "$platformDirectory/${os.libraryName("ghostty-vt")}",
          stripComponents = 1,
        )),
      ),
    )),
  )
}

private fun jcefLayoutAssetSpec(os: OsFamily, arch: JvmArchitecture): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@jcef_${devLaunchPlatform(os, arch)}//:files", "jcef.tar.gz")),
    assets = listOf(LayoutAsset(
      destination = "jcef",
      sources = listOf(0),
      transform = LayoutAssetTransform.archiveTree(
        stripComponents = 1,
        mappings = listOf(
          LayoutAssetMapping(pattern = "jcef/**", stripComponents = 1),
          LayoutAssetMapping(),
        ),
      ),
    )),
  )
}

private fun mavenDistributionLayoutAssetSpec(): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@bundled_maven//:files", "apache-maven-bin.zip")),
    assets = listOf(LayoutAsset(
      destination = "lib/maven3",
      sources = listOf(0),
      transform = LayoutAssetTransform.archiveTree(stripComponents = 1),
    )),
  )
}

private fun maven3LibrariesLayoutAssetSpec(): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(
      mavenLibrariesDirectory("@bundled_maven3_libraries//:files", "maven3-libraries"),
      mavenLibrariesDirectory("@bundled_maven_telemetry_libraries//:files", "maven-telemetry-libraries"),
    ),
    assets = listOf(0, 1).map { source ->
      LayoutAsset(destination = "lib/intellij.maven.server3", sources = listOf(source), mode = 420)
    },
  )
}

private fun maven4LibrariesLayoutAssetSpec(): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(mavenLibrariesDirectory("@bundled_maven_telemetry_libraries//:files", "maven-telemetry-libraries")),
    assets = listOf(LayoutAsset(destination = "lib/intellij.maven.server4", sources = listOf(0), mode = 420)),
  )
}

/** The jars of one `dev_launch_*` Maven repository, as a tree. The repository holds nothing else, so a layout names no versioned jar. */
private fun mavenLibrariesDirectory(label: String, fileName: String): LayoutAssetSource.BazelTarget {
  return LayoutAssetSource.BazelTarget(label = label, kind = "directory", fileName = fileName, prefix = "")
}

private fun downloadArchive(label: String, fileName: String): LayoutAssetSource.BazelTarget {
  return LayoutAssetSource.BazelTarget(label = label, kind = "archive", fileName = fileName)
}

/** The content hash of the jSerialComm native zip. Keep in lockstep with `jserialcomm_url` in the launch deps. */
private const val JSERIALCOMM_NATIVE_HASH: String = "9a7813435b79aa2e23c7f2a78f1b66b48c0504c4"

/** The URL of the jSerialComm native zip the serial-monitor plugin unpacks into `bin/`. */
private fun jSerialCommDownloadUrl(): String =
  "https://cache-redirector.jetbrains.com/files/ij/intellij-build-dependencies/jSerialComm/$JSERIALCOMM_NATIVE_HASH/jSerialComm.zip"

/** The native jSerialComm archive unpacked into the serial-monitor plugin's `bin/`. */
private fun jSerialCommLayoutAssetSpec(): LayoutAssetSpec {
  return LayoutAssetSpec(
    sources = listOf(downloadArchive("@jserialcomm_natives//:files", "jSerialComm.zip")),
    assets = listOf(LayoutAsset(
      destination = "bin",
      sources = listOf(0),
      transform = LayoutAssetTransform.archiveTree(),
    )),
  )
}

/**
 * Declares the restart helper at `bin/restarter` for every target platform. The Bazel engine packs it out of the `restarter` archive;
 * production and a complete dev build copy it beside the other `bin` files,
 * where the cross-platform zip leaves it out and the macOS signing pass covers it.
 */
fun PlatformLayout.withRestarter() {
  for (os in OsFamily.ALL) {
    for (arch in JvmArchitecture.entries) {
      withOsSpecificFiles(os, arch, restarterLayoutAssetSpec(os, arch)) { distributionDir, context ->
        listOf(copyNativeBinFileToDir(NativeBinaryDownloader.getRestarter(context, os, arch), distributionDir.resolve("bin")))
      }
    }
  }
}

private fun restarterLayoutAssetSpec(os: OsFamily, arch: JvmArchitecture): LayoutAssetSpec = LayoutAssetSpec(
  sources = listOf(downloadArchive("@restarter//:files", "restarter.tar.gz")),
  assets = listOf(LayoutAsset(
    destination = "bin",
    sources = listOf(0),
    transform = LayoutAssetTransform.archiveTree(
      mappings = listOf(LayoutAssetMapping(pattern = NativeBinaryDownloader.restarterArchivePath(os, arch), stripComponents = 1)),
    ),
    mode = 0b111_101_101, // octal 755, an executable
  )),
)

/** Declares the native file watcher at `bin/[lib]fsnotifier.[dll|dylib|so]`. */
fun PlatformLayout.withFileWatcher() {
  for (os in OsFamily.ALL) {
    for (arch in JvmArchitecture.entries) {
      withOsSpecificFiles(os, arch, fileWatcherLayoutAssetSpec(os, arch)) { distributionDir, context ->
        listOf(copyNativeBinFileToDir(NativeBinaryDownloader.getFileWatcher(context, os, arch), distributionDir.resolve("bin")))
      }
    }
  }
}

private fun fileWatcherLayoutAssetSpec(os: OsFamily, arch: JvmArchitecture): LayoutAssetSpec = LayoutAssetSpec(
  sources = listOf(downloadArchive("@fsnotifier//:files", "fsnotifier.tar.gz")),
  assets = listOf(LayoutAsset(
    destination = "bin",
    sources = listOf(0),
    transform = LayoutAssetTransform.archiveTree(
      mappings = listOf(LayoutAssetMapping(pattern = NativeBinaryDownloader.fileWatcherArchivePath(os, arch), stripComponents = 1)),
    ),
    mode = 0b110_100_100, // octal 644, a regular file
  )),
)

private fun devLaunchPlatform(os: OsFamily, arch: JvmArchitecture): String {
  val osName = if (os == OsFamily.MACOS) "darwin" else os.osId
  return "${osName}_${arch.name}"
}

private fun copyMavenLibraries(libraries: List<BundledMavenDownloader.MavenLibraryFile>, targetDir: Path) {
  for ((fileName, source) in libraries) {
    copyFile(file = source, target = targetDir.resolve(fileName), overwrite = true)
  }
}

/**
 * The Ant distribution in `dist/` of the Ant plugin, matching [copyAnt] and the `ant_distribution` target in
 * `community/plugins/ant/BUILD.bazel`. The classic dev build skips it because the Ant plugin reads
 * `community/lib/ant` directly when running from sources.
 */
private val ANT_DISTRIBUTION_DEV_SPEC: LayoutAssetSpec = LayoutAssetSpec(
  sources = listOf(
    LayoutAssetSource.BazelTarget(
      label = "@lib//:ant_distribution_files",
      kind = "directory",
      fileName = "ant",
      prefix = "ant",
    ),
  ),
  assets = listOf(
    LayoutAsset(destination = "dist", sources = listOf(0)),
  ),
  classicDev = ClassicDevRun.SKIP,
)

/**
 * Copies the Ant distribution to the `dist` directory of the Ant plugin. The jars keep their names, and the `BUILD.bazel` file is
 * left out. The `ant_distribution` target in `community/plugins/ant/BUILD.bazel` defines the same layout for the `ij_plugin` rule.
 */
private fun copyAnt(mainModule: String, pluginDir: Path, context: BuildContext): List<DistributionFileEntry> {
  val antDir = pluginDir.resolve("dist")
  return spanBuilder("copy Ant lib").setAttribute("antDir", antDir.toString()).use {
    val antHome = context.paths.communityHomeDir.resolve("lib/ant")
    val jars = ArrayList<Path>()
    copyDir(
      sourceDir = antHome,
      targetDir = antDir,
      fileFilter = { file ->
        val fileName = file.fileName.toString()
        if (fileName.endsWith(".jar")) {
          jars.add(file)
        }
        fileName != "BUILD.bazel"
      },
    )
    jars.sort()

    val antModuleItem = ModuleItem(mainModule, relativeOutputFile = "ant.jar", reason = "ant")
    val libraryData = ProjectLibraryData(libraryName = "Ant", packMode = LibraryPackMode.STANDALONE_SEPARATE, reason = "ant", owner = antModuleItem)
    jars.map { jar ->
      val relativePath = antHome.relativize(jar).invariantSeparatorsPathString
      ProjectLibraryEntry(
        path = antDir.resolve(relativePath),
        data = libraryData,
        libraryFile = jar,
        canonicalLibraryPath = context.paths.communityHomeDir.relativize(jar).invariantSeparatorsPathString,
        hash = 0,
        size = 0,
        relativeOutputFile = "dist/$relativePath",
      )
    }
  }
}
