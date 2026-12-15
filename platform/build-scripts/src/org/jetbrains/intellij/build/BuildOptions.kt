// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.PersistentMap
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentMap
import org.jetbrains.annotations.ApiStatus.Experimental
import org.jetbrains.annotations.ApiStatus.Internal
import org.jetbrains.annotations.TestOnly
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.dependencies.DependenciesProperties
import org.jetbrains.intellij.build.dependencies.TeamCityHelper
import org.jetbrains.jps.api.GlobalOptions
import java.nio.file.Path
import java.time.DayOfWeek
import java.time.OffsetDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.GregorianCalendar
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

data class BuildOptions(
  @Internal @JvmField val jarCacheDir: Path? = null,
  @Internal val jarCacheMaxAccessAge: Duration =
    System.getProperty(JAR_CACHE_MAX_ACCESS_AGE_DAYS_PROPERTY)?.toLong()?.days ?: 3.days,
  @Internal @JvmField var compressZipFiles: Boolean = true,
  /** See [GlobalOptions.BUILD_DATE_IN_SECONDS]. */
  @JvmField val buildDateInSeconds: Long = computeBuildDateInSeconds(),
  @Internal @JvmField val printFreeSpace: Boolean = true,
  @Internal @JvmField val validateImplicitPlatformModule: Boolean = true,
  /**
   * If `true`, the plugin builder checks that the `intellij.java.guiForms.rt` output holds no GUI designer runtime class.
   * The IDE compile setting "Automatically copy form runtime classes" puts them there, so a dev build runs the check, and
   * a production build does not.
   */
  @JvmField var checkOutputOfPluginModules: Boolean = false,

  /**
   * If `true`, the build is running in the 'Development mode', i.e., its artifacts aren't supposed to be used in production.
   * In the development mode, build scripts won't fail if some non-mandatory dependencies are missing and will just show warnings.
   *
   * By default, the development mode is enabled if the build is not running on a continuous integration server (TeamCity or GitHub Actions).
   */
  @JvmField var isInDevelopmentMode: Boolean = getBooleanProperty("intellij.build.dev.mode", System.getenv("TEAMCITY_VERSION") == null && System.getenv("GITHUB_ACTIONS") == null),
  @JvmField var useCompiledClassesFromProjectOutput: Boolean = getBooleanProperty(USE_COMPILED_CLASSES_PROPERTY, isInDevelopmentMode),

  /**
   * If `true`, every non-scrambled content module's own descriptor is inlined into the product descriptor as CDATA
   * while the platform layout is built.
   *
   * The inlined result reaches the distribution through exactly two files, and one assembly owns both: the `META-INF`
   * descriptor patched into [ProductProperties.applicationInfoModule]'s jar, and the `plugin-classpath.txt` prefix.
   * Nothing else reads it - not the jar a module lands in, not its module set, not which fragment owns it - so a
   * fragment that produces neither used to resolve some four hundred descriptors and discard the result. That is not
   * merely wasted work: reading a descriptor out of a module's jar makes that jar an input of the fragment, which is
   * how a single content module's source change came to re-run every fragment of the distribution.
   *
   * Only a split assembly turns it off, and only for a fragment that owns neither file; `layoutPlatform` fails if such
   * a fragment turns out to pack the application-info module after all.
   */
  @JvmField var embedProductContentModuleDescriptors: Boolean = true,

  /**
   * In addition to production compilation sources, allow various functions to use and traverse test output.
   * It is necessary. e.g., to run tests in a dev-build-provided environment.
   */
  var useTestCompilationOutput: Boolean = getBooleanProperty(USE_TEST_COMPILATION_OUTPUT_PROPERTY, defaultValue = USE_TEST_COMPILATION_OUTPUT_DEFAULT_VALUE),
  @Internal @JvmField val testCompilationOutputModules: Set<String> = getSetProperty(USE_TEST_COMPILATION_OUTPUT_MODULES_PROPERTY),

  @JvmField val cleanOutDir: Boolean = getBooleanProperty(CLEAN_OUTPUT_DIRECTORY_PROPERTY, true),

  @JvmField var classOutDir: String? = System.getProperty(PROJECT_CLASSES_OUTPUT_DIRECTORY_PROPERTY),

  @JvmField var forceRebuild: Boolean = getBooleanProperty(FORCE_REBUILD_PROPERTY),
  /**
   * If `true` and [ProductProperties.embeddedFrontendRootModule] is not null, the JAR files in the distribution will be adjusted
   * to allow starting JetBrains Client directly from the IDE's distribution.
   */
  @Experimental @JvmField var enableEmbeddedFrontend: Boolean = getBooleanProperty("intellij.build.enable.embedded.jetbrains.client", true),

  /**
   * By default, the build process produces temporary and resulting files under `<projectHome>/out/<productName>` directory.
   * Use this property to change the output directory.
   */
  @JvmField var outRootDir: Path? = System.getProperty(INTELLIJ_BUILD_OUTPUT_ROOT)?.let { Path.of(it).toAbsolutePath().normalize() },

  /**
   * Pass comma-separated names of build steps (see below) to [BUILD_STEPS_TO_SKIP_PROPERTY] system property to skip them when building locally.
   */
  @JvmField var buildStepsToSkip: Set<String> = computeInitialBuiltStepsToSkip(isInDevelopmentMode),
  /**
   * If `true`, write all compilation messages into a separate file (`compilation.log`).
   */
  @JvmField var compilationLogEnabled: Boolean = getBooleanProperty("intellij.build.compilation.log.enabled", true),
  @JvmField val logDir: Path? = System.getProperty("intellij.build.log.root")?.let { Path.of(it) },

  /**
   * Path to a zip file containing 'production' and 'test' directories with compiled classes of the project modules inside.
   */
  @JvmField val pathToCompiledClassesArchive: Path? = System.getProperty(INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVE)?.let { Path.of(it) },

  /**
   * Path to a metadata file containing urls with compiled classes of the project modules inside.
   * Metadata is a [org.jetbrains.intellij.build.impl.compilation.CompilationPartsMetadata] serialized into JSON format.
   */
  @JvmField val pathToCompiledClassesArchivesMetadata: Path? = System.getProperty(INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_METADATA)?.let { Path.of(it) },

  /**
   * If `true` won't unpack downloaded jars with compiled classes from [pathToCompiledClassesArchivesMetadata].
   */
  @JvmField val unpackCompiledClassesArchives: Boolean = getBooleanProperty(INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_UNPACK, true),

  @JvmField internal val validateModuleStructure: Boolean = getBooleanProperty(VALIDATE_MODULES_STRUCTURE_PROPERTY),

  /**
   * If `true`, the assembled distribution is a disposable dev build that is only ever launched - from a run
   * configuration, from a test lane, from a Bazel output - and never shipped.
   *
   * Deliberately *not* [isInDevelopmentMode], which is merely "not on a CI server" and is true for a release-shaped
   * build on a developer machine. This one is set by [org.jetbrains.intellij.build.dev.copyWithDevBuildOverrides],
   * the single owner of the dev overrides, so both dev paths - the in-process assembly and the one nested in a real
   * build - agree on it.
   *
   * It decides two things. The build date stamped into `ApplicationInfo.xml`: such a build stamps none, so that
   * the IDE resolves its build time at startup and no EAP expiration period can run out on it. And the layout callbacks
   * of a plugin: such a build skips a callback whose `LayoutAssetSpec.runsInClassicDev` is false.
   */
  @JvmField internal val isDevDistribution: Boolean = false,

  /**
   * If `false`, [org.jetbrains.intellij.build.impl.satisfiesBundlingRequirements] ignores [PluginBundlingRestrictions.includeInDistribution].
   *
   * Two owners turn it off. A packaging-content test needs a report that the release cycle cannot move. A dev assembly has no audience to
   * protect, so [org.jetbrains.intellij.build.dev.copyWithDevBuildOverrides] turns it off for every one.
   */
  @set:TestOnly
  @Internal
  var useReleaseCycleRelatedBundlingRestrictions: Boolean = true,

  /**
   * If `true`, the build computes the layout and the content report of the distribution, but writes no jar, no native file
   * and no generated plugin resource.
   *
   * The packer computes the sources of each jar and checks them as a write does: the order, a duplicate source, the module
   * manifest and the presigned native files. It registers the [DistFile] of each native file and records each jar it
   * plans, see [BuildContext.hasDistributionFile]. The content report is the same as after a write, but a size and a hash
   * of a jar are zero. The runtime module repository and the small files that the layout copies are still written.
   *
   * A packaging content test sets it, because no check of such a test reads the bytes of a packed jar. The build refuses
   * the option when it must read a packed file: an OS-specific distribution, a plugin archive, the searchable options,
   * scrambling, a plugin that Bazel builds, or signing. A copy of the options keeps the value.
   */
  @set:TestOnly
  @Internal
  var planOnlyPackaging: Boolean = false,

  /**
   * If `true`, the project modules will be compiled incrementally.
   */
  var incrementalCompilation: Boolean = getBooleanProperty(INTELLIJ_BUILD_INCREMENTAL_COMPILATION),

  /**
   * Full rebuild will be triggered if this timeout is exceeded for incremental compilation.
   */
  val incrementalCompilationTimeout: Duration? = System.getProperty("intellij.build.incremental.compilation.timeoutMin")?.toLong()?.minutes,
) {
  companion object {
    /**
     * Use this property to change the project's compiled classes output directory.
     *
     * @see [org.jetbrains.intellij.build.impl.CompilationContextImpl.classesOutputDirectory]
     */
    const val PROJECT_CLASSES_OUTPUT_DIRECTORY_PROPERTY: String = "intellij.project.classes.output.directory"
    const val OS_LINUX: String = "linux"
    const val OS_WINDOWS: String = "windows"
    const val OS_MAC: String = "mac"
    const val OS_OHOS: String = "ohos"
    const val OS_ALL: String = "all"
    const val OS_CURRENT: String = "current"

    /**
     * If this value is set no distributions of the product will be produced,
     * only [non-bundled plugins][org.jetbrains.intellij.build.productLayout.ProductModulesLayout.pluginModulesToPublish] will be built.
     */
    const val OS_NONE: String = "none"

    /** Build the searchable options index of the `Settings` dialog. If the step is skipped, the distribution has no index. */
    const val SEARCHABLE_OPTIONS_INDEX_STEP: String = "search_index"
    const val BROKEN_PLUGINS_LIST_STEP: String = "broken_plugins_list"
    const val PROVIDED_MODULES_LIST_STEP: String = "provided_modules_list"
    const val SOURCES_ARCHIVE_STEP: String = "sources_archive"
    const val SCRAMBLING_STEP: String = "scramble"
    const val NON_BUNDLED_PLUGINS_STEP: String = "non_bundled_plugins"
    const val KEYMAP_PLUGINS_STEP: String = "keymap_plugins"
    const val LIBRARY_URL_CHECK_STEP: String = "lib_url_check"

    /** Build Maven artifacts for IDE modules. */
    const val MAVEN_ARTIFACTS_STEP: String = "maven_artifacts"

    /** Build macOS artifacts. */
    const val MAC_ARTIFACTS_STEP: String = "mac_artifacts"

    /** Build .dmg file for macOS. If skipped, only the .sit archive will be produced. */
    const val MAC_DMG_STEP: String = "mac_dmg"

    /**
     * Publish .sit file for macOS.
     * If skipped, only the .dmg archive will be produced.
     * If skipped together with [MAC_DMG_STEP], only the .zip archive will be produced.
     *
     * Note: .sit is required to build patches.
     */
    const val MAC_SIT_PUBLICATION_STEP: String = "mac_sit"

    /** Sign macOS distribution. */
    const val MAC_SIGN_STEP: String = "mac_sign"

    /** Notarize macOS distribution. */
    const val MAC_NOTARIZE_STEP: String = "mac_notarize"

    /** Build Linux artifacts. */
    const val LINUX_ARTIFACTS_STEP: String = "linux_artifacts"

    /** Build Linux tar.gz artifact without bundled Runtime. */
    const val LINUX_TAR_GZ_WITHOUT_BUNDLED_RUNTIME_STEP: String = "linux_tar_gz_without_jre"

    /** Build Windows artifacts: .zip archive and .exe installer. */
    const val WINDOWS_ARTIFACTS_STEP: String = "windows_artifacts"

    /** Build Windows .zip archive */
    const val WINDOWS_ZIP_STEP: String = "windows_zip_archive"

    /** Build *.exe installer for Windows distribution. If skipped, only the .zip archive will be produced. */
    const val WINDOWS_EXE_INSTALLER_STEP: String = "windows_exe_installer"

    /** Sign *.exe files in Windows distribution. */
    const val WIN_SIGN_STEP: String = "windows_sign"

    /** Build OHOS artifacts: the app directory from which a host application runs the IDE. */
    const val OHOS_ARTIFACTS_STEP: String = "ohos_artifacts"

    /** Build the .tar.gz archive of the OHOS app directory. */
    const val OHOS_TAR_GZ_STEP: String = "ohos_tar_gz"

    /**
     * Sign checksum files with GPG.
     * See [org.jetbrains.intellij.build.impl.OsSpecificDistributionBuilder.createChecksumAndGpgSignFiles]
     */
    const val CHECKSUM_SIGN_STEP: String = "checksum_sign"

    const val LOCALIZE_STEP: String = "localize"

    /** Copy product bin dir contents */
    const val PRODUCT_BIN_DIR_STEP: String = "product_bin_dir"

    @JvmField
    @Internal
    val WIN_SIGN_OPTIONS: PersistentMap<String, String> = System.getProperty("intellij.build.win.sign.options", "")
      .splitToSequence(';')
      .filter { !it.isBlank() }
      .associate {
        val item = it.split('=', limit = 2)
        require(item.size == 2) { "Could not split by '=': $it" }
        item[0] to item[1]
      }
      .toPersistentMap()

    /** Build Frankenstein artifacts. */
    const val CROSS_PLATFORM_DISTRIBUTION_STEP: String = "cross_platform_dist"

    /** Generate files containing lists of used third-party libraries  */
    const val THIRD_PARTY_LIBRARIES_LIST_STEP: String = "third_party_libraries"

    /** Build community distributives  */
    const val COMMUNITY_DIST_STEP: String = "community_dist"
    const val OS_SPECIFIC_DISTRIBUTIONS_STEP: String = "os_specific_distributions"
    const val PREBUILD_SHARED_INDEXES: String = "prebuild_shared_indexes"
    const val VERIFY_CLASS_FILE_VERSIONS: String = "verify_class_file_versions"

    const val ARCHIVE_PLUGINS: String = "archivePlugins"

    const val VALIDATE_PLUGINS_TO_BE_PUBLISHED: String = "validatePluginsToBePublished"

    /**
     * Publish artifacts to TeamCity storage while the build is still running, immediately after the artifacts are built.
     * Comprises many small publication steps.
     * Note: skipping this step won't affect the publication of 'Artifact paths' in TeamCity build settings and vice versa.
     */
    const val TEAMCITY_ARTIFACTS_PUBLICATION_STEP: String = "teamcity_artifacts_publication"

    /**
     * @see org.jetbrains.intellij.build.fus.createStatisticsRecorderBundledMetadataProviderTask
     */
    const val FUS_METADATA_BUNDLE_STEP: String = "fus_metadata_bundle_step"

    /**
     * @see org.jetbrains.intellij.build.impl.support.RepairUtilityBuilder
     */
    const val REPAIR_UTILITY_BUNDLE_STEP: String = "repair_utility_bundle_step"

    const val DOC_AUTHORING_ASSETS_STEP: String = "doc_authoring_assets"

    /**
     * By default, a build cleans up the output directory before compilation. Use this property to change the behavior.
     */
    const val CLEAN_OUTPUT_DIRECTORY_PROPERTY: String = "intellij.build.clean.output.root"

    /**
     * In addition to production compilation sources, allow various functions to use and traverse test output.
     * It is necessary. e.g., to run tests in a dev-build-provided environment.
     */
    const val USE_TEST_COMPILATION_OUTPUT_PROPERTY: String = "idea.build.pack.test.source.enabled"
    const val USE_TEST_COMPILATION_OUTPUT_MODULES_PROPERTY: String = "idea.build.pack.test.source.modules"
    const val USE_TEST_COMPILATION_OUTPUT_DEFAULT_VALUE: Boolean = false

    /**
     * If `false` build scripts compile project classes to a special output directory (to not interfere with the default project output if
     * invoked on a developer machine).
     * If `true` compilation step is skipped and compiled classes from the project output are used instead.
     * True if [BuildOptions.isInDevelopmentMode] is enabled.
     *
     * @see [org.jetbrains.intellij.build.impl.CompilationContextImpl.classesOutputDirectory]
     */
    const val USE_COMPILED_CLASSES_PROPERTY: String = "intellij.build.use.compiled.classes"

    /**
     * By default, if the incremental compilation fails, a clean rebuild is attempted.
     */
    const val INCREMENTAL_COMPILATION_FALLBACK_REBUILD_PROPERTY: String = "intellij.build.incremental.compilation.fallback.rebuild"

    /**
     * Maximum age in days after which unused entries in local jar cache are eligible for cleanup.
     */
    const val JAR_CACHE_MAX_ACCESS_AGE_DAYS_PROPERTY: String = "intellij.build.jar.cache.max.access.age.days"

    /**
     * If `true` then the compiled classes will be rebuilt from scratch
     */
    const val FORCE_REBUILD_PROPERTY: String = "intellij.jps.cache.rebuild.force"

    /**
     * Enables module structure validation, `false` by default.
     */
    const val VALIDATE_MODULES_STRUCTURE_PROPERTY: String = "intellij.build.module.structure"

    /**
     * Max number of dependency resolution retry attempts. `1` means no retries.
     *
     * @see [org.jetbrains.intellij.build.impl.JpsCompilationRunner.resolveProjectDependencies]
     */
    const val RESOLVE_DEPENDENCIES_MAX_ATTEMPTS_PROPERTY: String = "intellij.build.dependencies.resolution.retry.max.attempts"

    /**
     * Initial delay in milliseconds between dependency resolution retries on fault. Default is `1000`.
     *
     * @see [org.jetbrains.intellij.build.impl.JpsCompilationRunner.resolveProjectDependencies]
     */
    const val RESOLVE_DEPENDENCIES_DELAY_MS_PROPERTY: String = "intellij.build.dependencies.resolution.retry.delay.ms"
    const val TARGET_OS_PROPERTY: String = "intellij.build.target.os"

    /**
     * Use this system property to specify the target JVM architecture.
     * Possible values are `x64`, `aarch64` and `current` (which refers to the architecture on which the build scripts are executed).
     * If no value is provided, artifacts for all supported architectures will be built.
     */
    const val TARGET_ARCH_PROPERTY: String = "intellij.build.target.arch"
    private const val ARCH_CURRENT: String = "current"

    /**
     * If `true`, the project modules will be compiled incrementally.
     */
    const val INTELLIJ_BUILD_INCREMENTAL_COMPILATION: String = "intellij.build.incremental.compilation"

    /**
     * Allows to override [ApplicationInfoProperties.isEAP].
     */
    const val INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_IS_EAP: String = "intellij.build.override.application.version.is.eap"

    /**
     * Allows to override [ApplicationInfoProperties.versionSuffix].
     */
    const val INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_SUFFIX: String = "intellij.build.override.application.version.suffix"

    /**
     * Allows to override [ApplicationInfoProperties.majorReleaseDate].
     */
    const val INTELLIJ_BUILD_OVERRIDE_APPLICATION_VERSION_MAJOR_RELEASE_DATE: String = "intellij.build.override.application.version.majorReleaseDate"

    /**
     * Pass comma-separated names of build steps (see below) to this system property to skip them.
     */
    const val BUILD_STEPS_TO_SKIP_PROPERTY: String = "intellij.build.skip.build.steps"

    /**
     * By default, the build process produces temporary and resulting files under `<projectHome>/out/<productName>` directory.
     * Use this property to change the output directory.
     */
    const val INTELLIJ_BUILD_OUTPUT_ROOT: String = "intellij.build.output.root"

    /**
     * @see [pathToCompiledClassesArchive]
     */
    const val INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVE: String = "intellij.build.compiled.classes.archive"

    /**
     * @see [pathToCompiledClassesArchivesMetadata]
     */
    const val INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_METADATA: String = "intellij.build.compiled.classes.archives.metadata"

    /**
     * If `false` won't unpack downloaded jars with compiled classes from [INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_METADATA].
     */
    const val INTELLIJ_BUILD_COMPILER_CLASSES_ARCHIVES_UNPACK: String = "intellij.build.compiled.classes.archives.unpack"

    /**
     * By default, calculated based on the build number.
     */
    const val INTELLIJ_BUILD_IS_NIGHTLY: String = "intellij.build.is.nightly"

    /**
     * The branch used for the TeamCity build.
     */
    const val TEAMCITY_BUILD_BRANCH: String = "teamcity.build.branch"

    /**
     * Whether the branch used for the build is default or not.
     */
    const val TEAMCITY_BUILD_BRANCH_IS_DEFAULT: String = "teamcity.build.branch.is_default"

    /**
     * IJPL-176 Download pre-compiled IJent executables.
     */
    const val IJENT_EXECUTABLE_DOWNLOADING: String = "ijent.executable.downloading"
  }

  /**
   * Specifies for which operating systems distributions should be built.
   */
  var targetOs: PersistentList<OsFamily>

  /**
   * Specifies for which arch distributions should be built. `null` means all.
   */
  var targetArch: JvmArchitecture? = null

  fun setTargetOsAndArchToCurrent() {
    targetOs = persistentListOf(OsFamily.currentOs)
    targetArch = JvmArchitecture.currentJvmArch
  }

  /**
   * When `true`, attempts to locate a local debug build of cross-platform launcher.
   */
  var useLocalLauncher: Boolean = false

  /**
   * When set, `WinExeInstallerBuilder` will use the given local NSIS installation.
   */
  var useLocalNSIS: String? = null

  /**
   * When set, overrides [WindowsDistributionCustomizer.useBigNsisInstaller] for all products.
   */
  var useNsisBigInstaller: Boolean? = System.getProperty("intellij.build.nsis.big")?.toBooleanStrictOrNull()

  /**
   * When `true`, builds and uses a local version of `jetbraind`.
   */
  var useLocalJetbrainsDaemon: Boolean = getBooleanProperty("intellij.build.local.jetbrainsd", false)

  /**
   * When `true`, cross-platform distribution will be packed using zip64 in AlwaysWithCompatibility mode.
   */
  var useZip64ForCrossPlatformDistribution: Boolean = getBooleanProperty("intellij.build.cross.platform.dist.zip64", false)

  /**
   * Pass `true` to this system property to produce .snap packages. Requires Docker.
   */
  var buildUnixSnaps: Boolean = getBooleanProperty("intellij.build.unix.snaps", false)

  /**
   * Docker image for snap package creation.
   */
  var snapDockerImage: String = System.getProperty("intellij.build.snap.docker.image") ?: DEPENDENCIES_PROPERTIES["snapDockerImage"]
  var snapDockerBuildTimeoutMin: Long = System.getProperty("intellij.build.snap.timeoutMin")?.toLong() ?: 20

  /**
   * When `true`, `.resx` files are generated and bundled in the localization plugins. Requires Docker.
   */
  var bundleLocalizationPluginResources: Boolean = getBooleanProperty("intellij.build.localization.plugin.resources", false)

  /**
   * If `true`, and the incremental compilation fails, fallback to full rebuild.
   */
  var incrementalCompilationFallbackRebuild: Boolean = getBooleanProperty(INCREMENTAL_COMPILATION_FALLBACK_REBUILD_PROPERTY, true)

  /**
   * Use [BuildContext.buildNumber] to get the actual build number in build scripts.
   * @see BuildContext.reportDistributionBuildNumber
   */
  var buildNumber: String? = run {
    val buildNumber = System.getProperty("build.number")
    if (buildNumber?.toIntOrNull() != null && TeamCityHelper.isUnderTeamCity) {
      // a build counter supplied by default in TeamCity cannot be used as a build number, skipping
      null
    }
    else {
      buildNumber
    }
  }

  /**
   * If `true`, the build is running as a unit test.
   */
  var isTestBuild: Boolean = getBooleanProperty("intellij.build.test.mode", false)

  /**
   * If 'true', print system properties and environment variables to stdout. Useful for build scripts debugging.
   */
  var printEnvironmentInfo: Boolean = getBooleanProperty("intellij.print.environment", false)

  /**
   * Specifies a list of directory names for bundled plugins that should not be included in the product distribution.
   * This option can be used to speed up updating the IDE from sources.
   */
  var bundledPluginDirectoriesToSkip: Set<String> = getSetProperty("intellij.build.bundled.plugin.dirs.to.skip")

  /**
   * Specifies a list of directory names for non-bundled plugins (determined by [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.pluginModulesToPublish] and
   * [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.buildAllCompatiblePlugins]) which should be actually built. This option can be used to speed up updating
   * the IDE from sources. By default, all plugins determined by [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.pluginModulesToPublish] and
   * [org.jetbrains.intellij.build.productLayout.ProductModulesLayout.buildAllCompatiblePlugins] are built.
   * To skip building all non-bundled plugins, set the property to `none`.
   */
  val nonBundledPluginDirectoriesToInclude: Set<String> = getSetProperty("intellij.build.non.bundled.plugin.dirs.to.include")

  /**
   * If this option is set to `true` and [ProductProperties.rootModuleForModularLoader] is non-null, a file containing module descriptors
   * will be added to the distribution (IJPL-109), and launchers will use it to start the IDE (IJPL-128).
   */
  @Experimental
  var useModularLoader: Boolean = getBooleanProperty("intellij.build.use.modular.loader", true)

  /**
   * If this option is set to `false`, [runtime module repository][com.intellij.platform.runtime.repository.RuntimeModuleRepository] won't be included in the installation.
   * It's supposed to be used only for development to speed up the building process a bit.
   * Production builds must always include the module repository since tools like IntelliJ Platform Gradle Plugin and Plugin Verifier rely on it.
   * This option doesn't make sense if [modular loader][BuildContext.useModularLoader] is used
   * (in this case, the generation is always enabled).
   */
  @Experimental
  var generateRuntimeModuleRepository: Boolean = getBooleanProperty("intellij.build.generate.runtime.module.repository", true)

  /**
   * If the option is set to `true`, the build takes from Bazel each plugin that has a `distDirectory` in [pluginSetJsonFile].
   */
  @Internal
  var buildPluginsByBazel: Boolean = getBooleanProperty("intellij.build.build.plugins.by.bazel", false)

  /**
   * The rlocation path of the JSON file with the plugin distributions of an `ij_plugin_set` target.
   * The `plugin_set` attribute of the build target sets it.
   * This option is used only if [buildPluginsByBazel] is set to `true`.
   */
  @Internal
  var pluginSetJsonFile: String? = System.getProperty("intellij.build.plugin.set.json.file")

  /**
   * Specifies a prefix to use when looking for an artifact of a [org.jetbrains.intellij.build.JetBrainsRuntimeDistribution] to be bundled with distributions.
   * If `null`, `"jbr_jcef-"` will be used.
   */
  var bundledRuntimePrefix: String? = System.getProperty("intellij.build.bundled.jre.prefix")

  /**
   * Enables "fastdebug" runtime.
   */
  var runtimeDebug: Boolean = parseBooleanValue(System.getProperty("intellij.build.bundled.jre.debug", "false"))

  @Internal
  @JvmField
  var skipCustomResourceGenerators: Boolean = false

  var resolveDependenciesMaxAttempts: Int = System.getProperty(RESOLVE_DEPENDENCIES_MAX_ATTEMPTS_PROPERTY)?.toInt() ?: 2
  var resolveDependenciesDelayMs: Long = System.getProperty(RESOLVE_DEPENDENCIES_DELAY_MS_PROPERTY)?.toLong() ?: 1_000

  var randomSeedNumber: Long = System.getProperty("intellij.build.randomSeed")?.takeIf { it.isNotBlank() }?.toLong() ?: Random.nextLong()

  /**
   * Use [BuildContext.isNightlyBuild] to get the actual nightly flag in build scripts.
   */
  var isNightlyBuild: Boolean = getBooleanProperty(INTELLIJ_BUILD_IS_NIGHTLY, false)

  /**
   * By default, the current Git revision is stored as a custom property in the product-info.json file. Set this property to `false` to disable this.
   */
  var storeGitRevision: Boolean = getBooleanProperty("intellij.build.store.git.revision", true)

  /**
   * The additional main modules of the compatible plugins that the build must not build.
   *
   * @see org.jetbrains.intellij.build.productLayout.ProductModulesLayout.compatiblePluginsToIgnore
   */
  var compatiblePluginsToIgnore: Set<String> = getSetProperty("intellij.build.compatible.plugins.to.ignore")

  @set:TestOnly
  @Internal
  var buildStepListener: BuildStepListener = BuildStepListener()

  /**
  Option for [DownloadLibrariesBuildTarget]
   */
  @Internal
  var mavenLibrariesDownloadLocation: Path? = null

  init {
    val targetOsId = System.getProperty(TARGET_OS_PROPERTY, OS_ALL).lowercase()
    targetOs = when {
      targetOsId == OS_CURRENT -> persistentListOf(OsFamily.currentOs)
      targetOsId.isEmpty() || targetOsId == OS_ALL -> OsFamily.ALL
      targetOsId == OS_NONE -> persistentListOf()
      targetOsId == OsFamily.MACOS.osId -> persistentListOf(OsFamily.MACOS)
      targetOsId == OsFamily.WINDOWS.osId -> persistentListOf(OsFamily.WINDOWS)
      targetOsId == OsFamily.LINUX.osId -> persistentListOf(OsFamily.LINUX)
      targetOsId == OsFamily.OHOS.osId -> persistentListOf(OsFamily.OHOS)
      else -> throw IllegalStateException("Unknown target OS $targetOsId")
    }

    val targetArchProperty = System.getProperty(TARGET_ARCH_PROPERTY)?.takeIf { it.isNotBlank() }
    targetArch = if (targetArchProperty == ARCH_CURRENT) JvmArchitecture.currentJvmArch else targetArchProperty?.let(JvmArchitecture::valueOf)
  }
}

private fun computeInitialBuiltStepsToSkip(isInDevelopmentMode: Boolean): Set<String> {
  val result = LinkedHashSet<String>()
  System.getProperty(BuildOptions.BUILD_STEPS_TO_SKIP_PROPERTY)?.let { csv ->
    csv
      .splitToSequence(',')
      .filterTo(result) { !it.isBlank() }
  }

  // skip signing and notarization for local builds
  if (isInDevelopmentMode) {
    result.add(BuildOptions.MAC_SIGN_STEP)
    result.add(BuildOptions.MAC_NOTARIZE_STEP)
    result.add(BuildOptions.WIN_SIGN_STEP)
  }
  // repair utility is unbundled for all IDEs
  result.add(BuildOptions.REPAIR_UTILITY_BUNDLE_STEP)
  // IJI-1070
  result.add(BuildOptions.LIBRARY_URL_CHECK_STEP)
  // IJI-725
  result.add(BuildOptions.FUS_METADATA_BUNDLE_STEP)
  return result
}

private fun getSetProperty(name: String): Set<String> = System.getProperty(name)?.splitToSequence(',')?.filterTo(LinkedHashSet()) { it.isNotBlank() } ?: emptySet()

internal fun getBooleanProperty(key: String, defaultValue: Boolean = false): Boolean = System.getProperty(key)?.toBoolean() ?: defaultValue

private fun parseBooleanValue(text: String): Boolean = when {
  text.toBoolean() -> true
  text.equals(false.toString(), ignoreCase = true) -> false
  else -> throw IllegalArgumentException("Could not parse as boolean, accepted values are only 'true' or 'false': $text")
}

private val DEPENDENCIES_PROPERTIES: DependenciesProperties by lazy {
  DependenciesProperties(COMMUNITY_ROOT)
}

private fun computeBuildDateInSeconds(): Long {
  val sourceDateEpoch = System.getenv(GlobalOptions.BUILD_DATE_IN_SECONDS)
  val minZipTime = GregorianCalendar(1980, 0, 1)
  val minZipTimeInSeconds = TimeUnit.MILLISECONDS.toSeconds(minZipTime.timeInMillis)
  val value = sourceDateEpoch?.toLong() ?: (System.currentTimeMillis() / 1000)
  require(value >= minZipTimeInSeconds) {
    ".zip archive cannot store timestamps older than ${minZipTime.time} " +
    "(see specification: https://pkware.cachefly.net/webdocs/casestudies/APPNOTE.TXT) " +
    "but ${GlobalOptions.BUILD_DATE_IN_SECONDS}=$sourceDateEpoch was supplied. " +
    "If timestamps aren't stored then .zip content files modification time will be set to extraction time " +
    "diverging from modification times specified in .manifest."
  }
  return value
}

fun getDevModeOrTestBuildDateInSeconds(): Long {
  val now = OffsetDateTime.now()
  // licence expired - 30 days
  return now
    .with(if (now.dayOfMonth >= 30) TemporalAdjusters.previous(DayOfWeek.MONDAY) else TemporalAdjusters.firstDayOfMonth())
    .truncatedTo(ChronoUnit.DAYS)
    .toEpochSecond()
}
