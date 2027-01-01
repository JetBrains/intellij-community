// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildData.productInfo.CustomProperty
import com.intellij.platform.buildScripts.licenses.COMMUNITY_LICENSES_LIST
import com.intellij.platform.buildScripts.licenses.LibraryLicense
import com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials
import com.intellij.platform.productMode.ProductMode
import com.jetbrains.plugin.structure.base.plugin.PluginCreationFail
import com.jetbrains.plugin.structure.base.plugin.PluginCreationResult
import com.jetbrains.plugin.structure.base.plugin.PluginCreationSuccess
import com.jetbrains.plugin.structure.base.problems.InvalidPluginIDProblem
import com.jetbrains.plugin.structure.base.problems.PluginProblem
import com.jetbrains.plugin.structure.base.problems.PropertyNotSpecified
import com.jetbrains.plugin.structure.intellij.plugin.IdePlugin
import kotlinx.collections.immutable.PersistentList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.impl.PlatformLayout
import org.jetbrains.intellij.build.impl.qodana.QodanaProductProperties
import org.jetbrains.intellij.build.productLayout.ProductModulesContentSpec
import org.jetbrains.intellij.build.productLayout.ProductModulesLayout
import org.jetbrains.jps.model.JpsProject
import org.jetbrains.jps.model.module.JpsModule
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.function.BiPredicate

/**
 * Describes distribution of an IntelliJ-based IDE. Override this class and build a distribution of your product.
 */
abstract class ProductProperties {
  /**
   * The base name (i.e., a name without the extension and architecture suffix)
   * of launcher files ('bin/xxx64.exe', 'bin/xxx.bat', 'bin/xxx.sh', 'Contents/MacOS/xxx'),
   * usually a short product name in lower case (`"idea"` for IntelliJ IDEA, `"webstorm"` for WebStorm, etc.).
   *
   * **Important**: please make sure that this property and the `//names@script` attribute in the product's `*ApplicationInfo.xml` file
   * have the same value.
   */
  abstract val baseFileName: String

  /**
   * Deprecated: specify product code in 'number' attribute in 'build' tag in the `*ApplicationInfo.xml` file instead (see its schema for details);
   * if you need to get the product code in the build scripts, use [ApplicationInfoProperties.productCode] instead;
   * if you need to override product code value from `*ApplicationInfo.xml` - [ProductProperties.customProductCode] can be used.
   */
  @Deprecated("see the doc")
  var productCode: String? = null

  /**
   * This value overrides specified product code in the 'number' attribute in the 'build' tag in the `*ApplicationInfo.xml` file.
   */
  open val customProductCode: String?
    get() = null

  /**
   * Value of the 'idea.platform.prefix' property. It's also used as a prefix for 'ApplicationInfo.xml' product descriptor.
   */
  var platformPrefix: String? = null

  /**
   * Name of the module containing ${platformPrefix}ApplicationInfo.xml product descriptor in 'idea' package.
   */
  lateinit var applicationInfoModule: String

  /**
   * The label of the `dist_eap_application_info` target of the product, or `null` when `*ApplicationInfo.xml` states whether the build is an EAP.
   *
   * A distribution that Bazel builds reads the output of this target instead of the source of the application info.
   */
  open val applicationInfoTarget: String?
    get() = null

  /**
   * Enables fast activation of a running IDE instance from the launcher
   * (at the moment, it is only implemented in the native Windows one).
   */
  var fastInstanceActivation: Boolean = true

  /**
   * An entry point into application's Java code, usually `com.intellij.idea.Main`.
   * Use [BuildContext.ideMainClassName] if you need to access this value in the build scripts.
   */
  var mainClassName: String = "com.intellij.idea.Main"

  /**
   * The name of a special argument that will trigger the launcher to capture its original stdout and provide it separately as a system property.
   */
  var stdioRedirectArg: String? = null

  /**
   * Path to a directory containing images which will be used in the product's distribution. This property should be used instead of providing paths to individual files in
   * [WindowsCustomizerBuilder], [MacCustomizerBuilder] and [LinuxCustomizerBuilder].
   *
   * The directory should contain the following files:
   * * `linux/product_128.png`: a 128x128 PNG file which will be used for the product launcher in Linux distribution (replaces [LinuxCustomizerBuilder.iconPngPath]);
   * * `linux/product_128_EAP.png`: a 128x128 PNG file which will be used for the product launcher in Linux distribution for EAP builds (replaces [LinuxCustomizerBuilder.iconPngPath]).
   * * `mac/dmg_background.tiff`: a TIFF file which will be used as a background image in a DMG file for macOS distribution (replaces [MacCustomizerBuilder.dmgImagePath]);
   * * `mac/dmg_background_EAP.tiff`: a TIFF file which will be used as a background image in a DMG file for macOS distribution (replaces [MacCustomizerBuilder.dmgImagePathForEAP]);
   * * `mac/product.icns`: an icns file which will be used for the product bundle in macOS distribution (replaces [MacCustomizerBuilder.icnsPath]);
   * * `mac/product_EAP.icns`: an icns file which will be used for the product bundle in macOS distribution for EAP builds (replaces [MacCustomizerBuilder.icnsPathForEAP]);
   * * `win/headerlogo.bmp`: a 150x57 BMP image which will be shown at the header of the Windows installer window (replaces [WindowsCustomizerBuilder.installerImagesPath]);
   * * `win/install.ico`: a 16x16 icon file for the Windows installer (replaces [WindowsCustomizerBuilder.installerImagesPath]);
   * * `win/logo.bmp`: a 164x314 BMP image which will be shown on the left side of the Windows installer window (replaces [WindowsCustomizerBuilder.installerImagesPath]);
   * * `win/product.ico`: a 16x16 ico file which will be used for the product launcher in Windows distribution (replaces [WindowsCustomizerBuilder.icoPath]);
   * * `win/product_EAP.ico`: a 16x16 ico file which will be used for the product launcher in Windows distribution for EAP builds (replaces [WindowsCustomizerBuilder.icoPathForEAP]);
   * * `win/uninstall.ico`: a 16x16 icon file for the Windows uninstaller (replaces [WindowsCustomizerBuilder.installerImagesPath]);
   *
   * Files with `_EAP` suffix are optional, if they are absent, the variant without `_EAP` will be used.
   *
   * Files without `_EAP` suffix must be present to produce an installation for the corresponding OS.
   */
  var imagesDirectoryPath: Path? = null

  /**
   * Paths to directories containing images specified by 'logo/@url' and 'icon/@ico' attributes in ApplicationInfo.xml file.
   * <br>
   * todo get rid of this and make sure that these resources are located in [applicationInfoModule] instead
   */
  var brandingResourcePaths: List<Path> = emptyList()

  /**
   * Name of the command that runs IDE in 'offline inspections' mode
   * (as returned by `com.intellij.openapi.application.ApplicationStarter.getCommandName`).
   * This property will be also used to name .sh/.bat scripts which execute the command.
   */
  var inspectCommandName: String = "inspect"

  /**
   * Whether to use splash for application start-up.
   */
  var useSplash: Boolean = false

  /**
   * Class-loader that a product application should use by default.
   * <p/>
   * `com.intellij.util.lang.PathClassLoader` is used by default as it unifies class-loading logic of an application
   * and allows to avoid double-loading of bootstrap classes.
   */
  var classLoader: String? = "com.intellij.util.lang.PathClassLoader"

  /**
   * If `true`, the Class Data Sharing (CDS) feature will be enabled for the JVM and `system.class.loader` won't be set.
   *
   * When enabled, the JVM will generate a shared archive file for the application's classes on the first startup,
   * which can be reused in further launches.
   *
   * The location of the cds file is `$SYSTEM/$shortProductName$Version.jsa`
   */
  var enableCds: Boolean = false

  /**
   * Additional options to add to a `*.vmoptions` file for all operating systems.
   * A user might override these options.
   *
   * See also [additionalIdeJvmArguments].
   */
  var additionalVmOptions: PersistentList<String> = persistentListOf()

  /**
   * Additional options to append to the JVM command line by IDE launchers for all operating systems.
   * These options have the highest precedence and cannot be overridden by a user.
   *
   * See also [additionalVmOptions].
   */
  var additionalIdeJvmArguments: MutableList<String> = mutableListOf()

  /**
   * The specified options will be used instead of/in addition to the default JVM memory options for all operating systems.
   */
  var customJvmMemoryOptions: Map<String, String> = persistentMapOf()

  /**
   * An identifier that will be used to form names for directories where configuration and caches will be stored, usually a product name
   * without spaces with an added version ('IntelliJIdea2016.1' for IntelliJ IDEA 2016.1).
   */
  open fun getSystemSelector(appInfo: ApplicationInfoProperties, buildNumber: String): String =
    "${appInfo.fullProductName}${appInfo.majorVersion}.${appInfo.minorVersionMainPart}"

  /**
   * Now a file containing information about third-party libraries is bundled and shown inside the IDE.
   * If `true`, HTML & JSON files of third-party libraries will be placed alongside built artifacts.
   */
  var generateLibraryLicensesTable: Boolean = true

  /**
   * List of licenses information about all libraries that can be used in the product modules.
   */
  var allLibraryLicenses: List<LibraryLicense> = COMMUNITY_LICENSES_LIST

  /**
   * If `true`, the product's main JAR file will be scrambled using [ProprietaryBuildTools.scrambleTool].
   */
  var scrambleMainJar: Boolean = false

  /**
   * List of content modules from the core plugin that should be scrambled using [ProprietaryBuildTools.scrambleTool].
   * Modules are mentioned here should be put to separate JARs (i.e., they aren't registered as 'embedded' and don't have the 'package' attribute).
   * If some modules are listed here, it's required [scrambleMainJar] to be set to `true`.
   */
  var contentModulesToScramble: Set<String> = emptySet()

  /**
   * The list of classes to check for scrambling.
   */
  var requiredScrambledClasses: List<String> = emptyList()

  /**
   * Path to an alternative scramble script which will should be used for a product.
   */
  var alternativeScrambleStubPath: Path? = null

  /**
   * Extra ZKM script directives merged into this product's main scramble run at the
   * `__SCRAMBLE-INCLUDE__` placeholder, independently of any bundled plugin's co-scramble include.
   */
  var additionalScrambleZkmScriptInclude: String? = null

  /**
   * Describes which modules should be included in the product's platform and which plugins should be bundled with the product.
   */
  val productLayout: ProductModulesLayout = ProductModulesLayout()

  /**
   * Base part of URL (ending with `/`) where additional product resources are located.
   * For example, for IntelliJ IDEA it's `https://download.jetbrains.com/idea/`.
   * Note that it can be used only for published builds; there will be no resources for snapshot or nightly builds.
   * Build scripts use it to specify distribution URLs in
   * [com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials] files.
   */
  var baseDownloadUrl: String? = null

  /**
   * See [com.intellij.platform.buildScripts.licenses.SoftwareBillOfMaterials]
   */
  val sbomOptions: SoftwareBillOfMaterials.Options = SoftwareBillOfMaterials.Options()

  /**
   * If `true`, a cross-platform ZIP archive containing binaries for all OSes will be built.
   * The archive will be generated in [BuildPaths.artifactDir] directory and have ".portable" suffix by default
   * (override [getCrossPlatformZipFileName] to change the file name).
   * Cross-platform distribution is required for [plugins development](https://github.com/JetBrains/gradle-intellij-plugin).
   */
  var buildCrossPlatformDistribution: Boolean = false

  /**
   * Specifies the main module of a frontend variant (JetBrains Client) which distribution should be embedded into the IDE's distribution.
   */
  @ApiStatus.Experimental
  var embeddedFrontendRootModule: String? = null

  /**
   * Specifies whether the product distribution should include an embedded frontend variant (JetBrains Client).
   * Use this property instead of [embeddedFrontendRootModule] to automatically include in the embedded frontend all plugins bundled with the full variant that can be loaded in the
   * frontend mode.
   */
  @ApiStatus.Experimental
  var includeEmbeddedFrontend: Boolean = false

  /**
   * Specifies a factory function which will be used to generate launchers for the embedded frontend variant (JetBrains Client).
   */
  @ApiStatus.Experimental
  var embeddedFrontendProperties: (() -> ProductProperties)? = null

  /**
   * Set to the root product module (the one containing the "product-modules.xml" file) to enable using a module-based loader for the product.
   * [BuildOptions.useModularLoader] will be used to determine whether the produced distribution will actually use this way.
   */
  @ApiStatus.Experimental
  var rootModuleForModularLoader: String? = null

  /**
   * Specifies the mode of this product which will be used to determine which plugin modules should be loaded at runtime by
   * [the modular loader][com.intellij.platform.bootstrap.ModuleBasedProductLoadingStrategy].
   * This property makes sense only if [rootModuleForModularLoader] is set to a non-null value.
   */
  @Suppress("KDocUnresolvedReference")
  @ApiStatus.Experimental
  var productMode: ProductMode = ProductMode.MONOLITH

  /**
   * A temporary property for the gradual migration from the module-based loader to the path class loader (IJPL-258583).
   * Set to `true` to make the module-based loader load every bundled plugin of the distribution, as the path-based loader does.
   * The build then takes the bundled plugins from [ProductModulesLayout.bundledPluginModules], not from the `product-modules.xml` file,
   * and the launcher gets `-Dintellij.platform.load.all.bundled.plugins=true`.
   * The build drops each plugin from this list that [productMode] cannot load. A plugin goes when its main descriptor, or the descriptor
   * of a `required` or `embedded` content module, depends on a module that [productMode] does not load or on a dropped plugin.
   * If this property is set to `true`, [rootModuleForModularLoader] should be set to `null`.
   */
  @ApiStatus.Experimental
  var loadAllBundledPluginsWithModularLoader: Boolean = false

  /**
   * Specifies name of cross-platform ZIP archive if `[buildCrossPlatformDistribution]` is set to `true`.
   */
  open fun getCrossPlatformZipFileName(applicationInfo: ApplicationInfoProperties, buildNumber: String): String {
    return getBaseArtifactName(applicationInfo, buildNumber) + ".portable.zip"
  }

  /**
   * The rule files of the class file check of the distribution, read in order by `dist-installer check-class-files`
   * through [org.jetbrains.intellij.build.impl.checkClassFiles]. The check skips a product without rule files.
   * The Bazel validation of the distribution of the product reads the same files.
   */
  var classFileRules: List<Path> = emptyList()

  /**
   * Paths to files, the content of which should be appended to the 'idea.properties' file.
   */
  var additionalIDEPropertiesFilePaths: List<Path> = emptyList()

  /**
   * Paths to directories, the content of which should be added to the 'license' directory of IDE distribution.
   */
  var additionalDirectoriesWithLicenses: List<Path> = emptyList()

  /**
   * Whether the launch entry of `product-info.json` lists the custom commands: the embedded frontend, IJ Light, Qodana
   * and the stdio MCP runner. A product that starts none of them sets it to `false`.
   */
  var launcherCustomCommands: Boolean = true

  /**
   * Maps each native library name (as extracted by `getLibNameBySourceFile`) to its output folder name under `lib/`.
   * The build extracts the native files of a library listed here to a folder instead of the jar.
   * For a plugin jar, the folder is `plugins/<plugin directory>/lib/<folderName>/`, next to the jar.
   * For a platform jar, the folder is `lib/<folderName>/` of the distribution root.
   * Use the same string for key and value when no renaming is needed.
   */
  var presignedNativeLibs: Map<String, String> = emptyMap()

  /**
   * Base file name (without an extension) for product archives and installers (*.exe, *.tar.gz, *.dmg).
   */
  abstract fun getBaseArtifactName(appInfo: ApplicationInfoProperties, buildNumber: String): String

  /**
   * The end of [getBaseArtifactName] that only a build with assertions has, or `null` when no build has one.
   *
   * The distribution generator writes it into the plan of the product, and a Bazel build with
   * `--@community//build:installer_checked=false` leaves it out.
   */
  @get:ApiStatus.Internal
  open val checkedArtifactNameSuffix: String?
    get() = null

  /**
   * `<productName>-<buildNumber>` for any (nightly, EAP, or release) build, e.g., 'ideaIC-232.9999'
   *
   * See [getBaseArtifactName].
   */
  fun getBaseArtifactName(context: BuildContext): String = getBaseArtifactName(context.applicationInfo, context.buildNumber)

  /**
   * @return an instance of the class containing properties specific for Windows distribution,
   * or `null` if the product doesn't have Windows distribution.
   */
  abstract fun createWindowsCustomizer(projectHome: Path): WindowsDistributionCustomizer?

  /**
   * @return an instance of the class containing properties specific for Linux distribution,
   * or `null` if the product doesn't have Linux distribution.
   */
  abstract fun createLinuxCustomizer(projectHome: Path): LinuxDistributionCustomizer?

  /**
   * @return an instance of the class containing properties specific for macOS distribution,
   * or `null` if the product doesn't have macOS distribution.
   */
  abstract fun createMacCustomizer(projectHome: Path): MacDistributionCustomizer?

  /**
   * @return an instance of the class containing properties specific for OHOS distribution,
   * or `null` if the product doesn't have OHOS distribution.
   */
  open fun createOhosCustomizer(projectHome: Path): OhosDistributionCustomizer? = null

  /**
   * If `true`, a .zip archive containing sources of modules included in the product will be produced.
   * A product whose distributions Bazel builds sets `sources_archive_attrs` of its `ide_installer_targets` instead.
   * See also [includeIntoSourcesArchiveFilter].
   */
  var buildSourcesArchive: Boolean = false

  /**
   * Determines sources of which modules should be included in the source archive when [buildSourcesArchive] is `true`.
   */
  var includeIntoSourcesArchiveFilter: BiPredicate<JpsModule, BuildContext> = BiPredicate { _, _ -> true }

  /**
   * Specifies how Maven artifacts for IDE modules should be generated; by default, no artifacts are generated.
   */
  val mavenArtifacts: MavenArtifactsProperties = MavenArtifactsProperties()

  /**
   * Specified modules which tests need to be compiled when product is built.
   * todo get rid of this
   */
  var modulesToCompileTests: PersistentList<String> = persistentListOf()

  var runtimeDistribution: JetBrainsRuntimeDistribution = JetBrainsRuntimeDistribution.VANILLA

  /**
   * Files of the bundled runtime, relative to the runtime home, to exclude from the distributions of all operating systems.
   * An entry that is absent in one OS runtime has no effect there.
   * A Bazel distribution leaves the files out also in a run from the sources. The shared runtime extract stays intact.
   */
  var excludedRuntimePaths: List<String> = emptyList()

  /**
   * A prefix for names of environment variables used by product distributions
   * to allow users to customize location of the product runtime (`<PRODUCT>_JDK` variable),
   * *.vmoptions file (`<PRODUCT>_VM_OPTIONS`), `idea.properties` file (`<PRODUCT>_PROPERTIES`).
   */
  open fun getEnvironmentVariableBaseName(appInfo: ApplicationInfoProperties): String = appInfo.launcherName.uppercase().replace('-', '_')

  /**
   * Override this method to copy additional files to distributions of all operating systems.
   */
  open fun copyAdditionalFiles(targetDir: Path, context: BuildContext) { }

  /**
   * Registers product-specific runtime files for complete dev builds and production packaging.
   *
   * The files a downloaded dependency contributes are not registered here. They are declared on the platform layout with
   * [PlatformLayout.withDistFiles], so that the distribution packs them from the same declaration.
   * Source-only derivation and split fragments do not call this hook.
   */
  open fun registerDistFiles(context: BuildContext) { }

  /** Writes the [sharedDistFiles] and the [sharedDistArchiveTrees] below [targetDir]. */
  internal fun writeSharedDistFiles(targetDir: Path, context: BuildContext) {
    val isDev = context.options.isDevDistribution
    for (file in sharedDistFiles().filter { it.classicDev || !isDev }) {
      val target = targetDir.resolve(file.relativePath)
      Files.createDirectories(target.parent)
      file.write(target, context)
    }
    for (tree in sharedDistArchiveTrees().filter { it.classicDev || !isDev }) {
      tree.write(Files.createDirectories(targetDir.resolve(tree.relativePath)), context)
    }
  }

  /**
   * The files of the distributions of every OS and architecture, as data.
   *
   * The build scripts write each file into the directory that all distributions share, after [copyAdditionalFiles].
   * A split distribution places the same files by their labels, so a product declares such a file here instead of
   * writing it in [copyAdditionalFiles].
   */
  open fun sharedDistFiles(): List<SharedDistFile> = emptyList()

  /**
   * The extracted archive trees of the distributions of every OS and architecture, as data.
   *
   * The build scripts write each tree into the directory that all distributions share, after [sharedDistFiles].
   * A split distribution places the same trees from their `extracted_download_repo` repositories.
   */
  open fun sharedDistArchiveTrees(): List<DistArchiveTree> = emptyList()

  /**
   * The additional OS- and arch-specific files of the product, as data.
   *
   * [copyAdditionalOsSpecificFiles] copies them. A split distribution places the same files without build code,
   * so a product declares its files here instead of copying them.
   */
  open fun additionalOsSpecificFiles(os: OsFamily, arch: JvmArchitecture): List<OsSpecificDistFile> = emptyList()

  /**
   * The additional OS- and arch-specific archive trees of the product, as data. The counterpart of
   * [additionalOsSpecificFiles] for an extracted archive.
   */
  open fun additionalOsSpecificArchiveTrees(os: OsFamily, arch: JvmArchitecture): List<DistArchiveTree> = emptyList()

  /**
   * Copies the [additionalOsSpecificFiles] and the [additionalOsSpecificArchiveTrees] into [runDir].
   *
   * A split distribution does not call this method, so the distribution plan generator refuses a product that
   * overrides it.
   */
  open fun copyAdditionalOsSpecificFiles(runDir: Path, os: OsFamily, arch: JvmArchitecture, context: BuildContext) {
    for (file in additionalOsSpecificFiles(os, arch)) {
      val target = runDir.resolve(file.relativePath)
      Files.createDirectories(target.parent)
      Files.copy(file.resolve(), target, StandardCopyOption.REPLACE_EXISTING)
      // a plain copy carries over the read-only mode of a Bazel output, which breaks a later cleanup or overwrite
      NioFiles.setReadOnly(target, false)
    }
    for (tree in additionalOsSpecificArchiveTrees(os, arch).filter { it.classicDev || !context.options.isDevDistribution }) {
      tree.write(Files.createDirectories(runDir.resolve(tree.relativePath)), context)
    }
  }

  /**
   * Override this method if the product has several editions to ensure that their artifacts won't be mixed up.
   * @return the name of a subdirectory under `projectHome/out` where build artifacts will be placed,
   * must be unique among all products built from the same sources.
   */
  open fun getOutputDirectoryName(appInfo: ApplicationInfoProperties): String = appInfo.fullProductName.lowercase(Locale.ROOT)

  /**
   * Paths to externally built plugins to be included in the IDE.
   * They will be copied into the build, as well as included in the IDE classpath when launching it to build search index, .jar order, etc.
   */
  open fun getAdditionalPluginPaths(context: BuildContext): List<Path> = emptyList()

  /**
   * Override this function to provide additional JVM command line arguments which will be added to launchers along with
   * [additionalIdeJvmArguments]. [applicationInfoOf] loads the application info of another product, for arguments
   * that name it.
   */
  open fun getAdditionalContextDependentIdeJvmArguments(applicationInfoOf: (ProductProperties) -> ApplicationInfoProperties): List<String> = emptyList()

  /**
   * Override this method to programmatically specify content modules for the product plugin.xml.
   *
   * This provides a way to define content modules in Kotlin code instead of using XML xi:include directives.
   * The modules specified here will be automatically injected into the product's plugin.xml during build
   * via `layout.withPatch` mechanism in `processAndGetProductPluginContentModules`.
   *
   * You can:
   * - Reference named module sets (e.g., "essential", "vcs", "xml") which are resolved from
   *   [org.jetbrains.intellij.build.productLayout.CommunityModuleSets] and UltimateModuleSets registries
   * - Add individual modules via `additionalModules`
   * - Exclude specific modules via `excludedModules`
   * - Override loading modes via `moduleLoadingOverrides`
   *
   * The programmatic modules are merged with XML-based xi:includes (both are supported during transition).
   *
   * Example:
   * ```
   * override fun getProductContentModules() = ProductModulesContentSpec().apply {
   *   moduleSets = listOf(
   *     ModuleSet("essential", CommunityModuleSets.essential()),
   *     ModuleSet("vcs", CommunityModuleSets.vcs())
   *   )
   *   additionalModules = listOf(ContentModule("my.custom.module"))
   *   excludedModules = setOf("intellij.unwanted.module")
   * }
   * ```
   *
   * @return specification of programmatic content modules, or null to use only XML-based includes
   * @see org.jetbrains.intellij.build.productLayout.ProductModulesContentSpec
   */
  abstract fun getProductContentDescriptor(): ProductModulesContentSpec?

  /**
   * @return custom properties for [com.intellij.platform.buildData.productInfo.ProductInfoData].
   */
  open fun generateCustomPropertiesForProductInfo(): List<CustomProperty> = emptyList()

  /**
   * If `true`, a distribution contains libraries and launcher script for running IDE in Remote Development mode.
   */
  @ApiStatus.Internal
  open fun addRemoteDevelopmentLibraries(context: BuildContext): Boolean = context.getBundledPluginModules().contains("intellij.remoteDevServer")

  /** Checks the complete platform layout before source derivation or packaging uses it. */
  @ApiStatus.Internal
  open fun validateLayout(platformLayout: PlatformLayout) {}

  /**
   * Copies additional localization resources to the plugin-generated localization resources directory.
   */
  @ApiStatus.Internal
  open fun copyAdditionalLocalizationResourcesToPlugin(lang: String, targetDir: Path, context: BuildContext) {}

  /**
   * Build steps which are always skipped for this product.
   * Can be extended via [org.jetbrains.intellij.build.BuildOptions.buildStepsToSkip], but not overridden.
   */
  var incompatibleBuildSteps: List<String> = emptyList()

  /**
   * Names of JARs inside IDE_HOME/lib directory that need to be added to the Xbootclasspath to start the IDE
   */
  var xBootClassPathJarNames: List<String> = emptyList()

  /**
   * Allows customizing `PRODUCT_CODE-builtinModules.json` file, which contains information about product modules,
   * bundled plugins, and file extensions. The file is used to populate marketplace settings of the product.
   * <p>
   * It's particularly useful when you want to limit modules used to calculate compatible plugins on the marketplace.
   */
  open fun customizeBuiltinModules(context: BuildContext, builtinModulesFile: Path) {}

  /**
   * When set to true, invokes keymap and inspection description generators during the build.
   * These generators produce artifacts used by documentation-authoring tools and builds.
   */
  var buildDocAuthoringAssets: Boolean = false

  /**
   * Allows to override product name in ApplicationInfo.xml
   * todo: remove me when platform is ready
   */
  @Deprecated("Do not use it. Needed only for JetBrains Client per-ide customisation + it's temporary")
  @Suppress("DEPRECATION")
  open fun applicationInfoOverride(project: JpsProject): ApplicationInfoOverrides? = null

  /**
   * Extra application info XML substitutions (besides basic BUILD, etc.)
   */
  var appInfoXmlReplacements: Map<String, String>? = null

  /**
   * For a standalone frontend distribution, specifies the platform prefix of its base IDE. In other cases returns `null`.
   */
  @get:ApiStatus.Internal
  open val baseIdePlatformPrefixForFrontend: String?
    get() = null

  @Deprecated("Do not use it. Needed only for JetBrains Client per-ide customisation + it's temporary")
  data class ApplicationInfoOverrides(
    val fullProductName: String,
    val editionName: String?,
    val motto: String?,
    val eap: String?,
    val majorVersion: String?,
    val minorVersion: String?,
    val microVersion: String?,
    val patchVersion: String?,
    val fullVersionFormat: String?,
    val versionSuffix: String?,
    val majorReleaseDate: String?,
    /** The `reassignAltClickToMultipleCarets` attribute of the `keymap` element. `null` removes the element. */
    val reassignAltClickToMultipleCarets: String? = null,
  )

  /**
   * Returns IDs of flavors which the current product has. They will be added to the product-info.json file.
   */
  open fun getProductFlavors(): List<String> = emptyList()

  /**
   * Properties required for running Qodana application with this product.
   * Should be not null if running Qodana is possible, null otherwise.
   */
  var qodanaProductProperties: QodanaProductProperties? = null

  /**
   * Custom compatible build range for all plugins build together with a product distribution
   */
  var customCompatibleBuildRange: CompatibleBuildRange? = null

  /**
   * Additional validation can be performed here for [BuildOptions.VALIDATE_PLUGINS_TO_BE_PUBLISHED] step.
   * Please do not ignore validation failures here, they will fail CI builds anyway.
   * @param pluginId may be null if missing or a plugin descriptor is malformed
   * @return list of plugin validation errors.
   */
  open fun validatePlugin(pluginId: String?, result: PluginCreationResult<IdePlugin>): List<PluginProblem> = findPluginProblems(result)
}

/** The rules of [ProductProperties.validatePlugin] for the plugins of every product. */
internal fun findPluginProblems(result: PluginCreationResult<IdePlugin>): List<PluginProblem> {
  return when (result) {
    is PluginCreationSuccess -> buildList {
      addAll(result.unacceptableWarnings)
      if (result.plugin.pluginVersion == null) {
        add(PropertyNotSpecified("version"))
      }
      val id = result.plugin.pluginId
      if (id == null) {
        add(PropertyNotSpecified("id"))
      }
      else if (!PLUGIN_ID_REGEX.matches(id)) {
        add(InvalidPluginIDProblem(id))
      }

      if (result.plugin.pluginVersion != null) {
        val (os, arch) = result.plugin.pluginVersion
                           ?.let(OS_ARCH_SUFFIX::find)
                           ?.groupValues?.let { it[1] to it[2] }
                         ?: (null to null)

        if (os != null) {
          val osModule = when (os) {
            "linux" -> "com.intellij.modules.os.linux"
            "mac", "macos" -> "com.intellij.modules.os.mac"
            "windows" -> "com.intellij.modules.os.windows"
            else -> error("Unsupported os classifier: $os")
          }
          if (result.plugin.pluginMainModuleDependencies.none { it.pluginId == osModule }) {
            add(
              MissingDependencyError(
                "${result.plugin.pluginId}:${result.plugin.pluginVersion} " +
                "contains OS classifier but missing non-optional dependency on a OS module '${osModule}'"
              )
            )
          }
        }
        if (arch != null) {
          val archModule = when (arch) {
            "arm64" -> "com.intellij.modules.arch.arm64"
            "x86_64" -> "com.intellij.modules.arch.x86_64"
            else -> error("Unsupported arch classifier: $arch")
          }
          if (result.plugin.pluginMainModuleDependencies.none { it.pluginId == archModule }) {
            add(
              MissingDependencyError(
                "${result.plugin.pluginId}:${result.plugin.pluginVersion} " +
                "contains Arch classifier but missing non-optional dependency on a Arch module '${archModule}'"
              )
            )
          }
        }
      }
    }
    is PluginCreationFail -> result.errorsAndWarnings
  }
}

private val OS_ARCH_SUFFIX = Regex("(windows|linux|macos|mac)-(x86_64|arm64)")

private class MissingDependencyError(override val message: String) : PluginProblem() {
  override val level = Level.ERROR
}

/**
 * From https://plugins.jetbrains.com/docs/intellij/plugin-configuration-file.html#idea-plugin__id:
 * > Please use characters, numbers, and '.'/'-'/'_' symbols only and keep it reasonably short.
 */
private val PLUGIN_ID_REGEX: Regex = "^[\\w.-]+$".toRegex()
