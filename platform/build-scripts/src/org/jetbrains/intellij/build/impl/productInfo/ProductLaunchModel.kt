// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.productInfo

import com.intellij.platform.ijent.community.buildConstants.isMultiRoutingFileSystemEnabledForProduct
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.ApplicationInfoProperties
import org.jetbrains.intellij.build.BuildPaths.Companion.COMMUNITY_ROOT
import org.jetbrains.intellij.build.DistTemplateFile
import org.jetbrains.intellij.build.DistTemplateValue
import org.jetbrains.intellij.build.LinuxDistributionCustomizer
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.defaultMacRootDirectoryName
import org.jetbrains.intellij.build.ModuleOutputProvider
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.PLATFORM_LOADER_JAR
import org.jetbrains.intellij.build.ProductProperties
import org.jetbrains.intellij.build.WindowsDistributionCustomizer
import org.jetbrains.intellij.build.dependencies.DependenciesProperties
import org.jetbrains.intellij.build.impl.BundledPluginModulesResolver
import org.jetbrains.intellij.build.impl.PlatformJarNames.PLATFORM_CORE_NIO_FS
import org.jetbrains.intellij.build.impl.SnapshotBuildNumber
import org.jetbrains.intellij.build.impl.copyDeclaredDistFiles
import org.jetbrains.intellij.build.impl.computeBundledPluginModulesForProduct
import org.jetbrains.intellij.build.impl.hasIcnsForFrontendMacApp
import org.jetbrains.intellij.build.impl.ideaPropertiesSettingsDir
import org.jetbrains.intellij.build.impl.macAppIcons
import org.jetbrains.intellij.build.impl.memoryVmOptions
import org.jetbrains.intellij.build.impl.multiRoutingFileSystemVmOptions
import org.jetbrains.intellij.build.impl.osVmOptions
import org.jetbrains.intellij.build.impl.stdioMcpRunner.STDIO_MCP_RUNNER_BOOT_CLASS_PATH_JAR_NAMES
import org.jetbrains.intellij.build.impl.stdioMcpRunner.STDIO_MCP_RUNNER_COMMAND
import org.jetbrains.intellij.build.impl.stdioMcpRunner.STDIO_MCP_RUNNER_MAIN_CLASS
import org.jetbrains.intellij.build.impl.stdioMcpRunner.stdioMcpRunnerVmOptionsFilePath
import org.jetbrains.intellij.build.loadDevDistributionApplicationInfo
import org.jetbrains.intellij.build.productLayout.COMPOSE_PLUGIN_MODULE
import org.jetbrains.intellij.build.productLayout.JNA_NATIVE_DIR
import org.jetbrains.intellij.build.productLayout.JNA_PLUGIN_MODULE
import org.jetbrains.intellij.build.productLayout.PTY4J_NATIVE_DIR
import org.jetbrains.intellij.build.productLayout.PTY4J_PLUGIN_MODULE
import org.jetbrains.intellij.build.productLayout.SKIKO_NATIVE_DIR
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import java.nio.file.Files
import java.nio.file.Path
import java.util.TreeMap
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.name

/**
 * The launch facts of one product: what `build.txt`, `bin/idea.properties`, the vmoptions file and
 * `product-info.json` of a distribution state, for every OS and architecture.
 *
 * It needs no build context. [computeProductLaunchModel] derives it. The distribution plan generator writes the
 * model of each split product as JSON, and the tool `product-files` renders the files of one OS and architecture from
 * it. A product with an embedded frontend has a fifth file, the vmoptions file of the frontend. The files must be the
 * files that the production writers write, byte for byte.
 *
 * The model states each product fact once. It states no value that the version, the suffix, the release date, the EAP flag
 * or the build number decide. It keeps the product code, the environment variable name and the data directory base name.
 * The tool appends the version to the base name, and it reads the vendor from the application info. The tool reads the
 * application info sources and `build.txt` for the names, the version, the suffix, the icon, the release date, the EAP
 * flag, the build number and the Linux window class. It reads the common vmoptions lines from `bin/common.vmoptions`.
 * It reads the core classpath of the distribution for the boot class path of a classic-loader launch, see
 * [ProductLaunchCommand.bootClassPathJarNames].
 */
@ApiStatus.Internal
@Serializable
data class ProductLaunchModel(
  @JvmField val productCode: String,
  @JvmField val envVarBaseName: String,
  /**
   * The data directory name without the version: what [ideaPropertiesSettingsDir] returns for the system selector. The
   * tool appends `<majorVersion>.<minorVersionMainPart>` of the application info.
   */
  @JvmField val dataDirectoryBaseName: String,
  @JvmField val minRequiredJavaVersion: Int,
  @JvmField val customProperties: List<ProductLaunchProperty> = emptyList(),
  /** The flavors of the product. A launch that bundles a runtime lists `jbr17` before them when [jbr17] is set. */
  @JvmField val flavors: List<String> = emptyList(),
  @JvmField val jbr17: Boolean = false,
  @JvmField val baseFileName: String,
  /** A language server keeps `bin` at the root of the macOS distribution and adds no `64` to its file names. */
  @JvmField val languageServer: Boolean = false,
  @JvmField val launch: ProductLaunchCommand,
  /** The JVM arguments of the frontend that a custom command names by [JvmArgumentsRef.FRONTEND]. */
  @JvmField val frontendJvmArguments: ProductJvmArguments? = null,
  @JvmField val customCommands: List<ProductLaunchCustomCommand> = emptyList(),
  @JvmField val vmOptions: ProductVmOptions,
  /**
   * The vmoptions file of the embedded frontend, or `null` without one. The `thinClient` command names the file, see
   * [frontendVmOptionsFileName].
   *
   * It mirrors [org.jetbrains.intellij.build.impl.OsSpecificDistributionBuilder.writeEmbeddedFrontendVmOptions]. That
   * writer calls `generateVmOptions` over the context of the embedded frontend. The tool inserts the EAP line by the EAP
   * flag of the product. [computeProductLaunchModel] checks that the frontend has the same flag.
   */
  @JvmField val frontendVmOptions: ProductVmOptions? = null,
  @JvmField val ideaProperties: ProductLaunchIdeaProperties,
  /**
   * The facts of `Info.plist` and `InfoPlist.strings` of the macOS app, or `null` for a product without one. A product
   * without a [MacDistributionCustomizer] and a language server have no app.
   */
  @JvmField val macBundle: ProductMacBundle? = null,
  /** `ProductProperties.inspectCommandName`: the command of the inspection script of `bin`. */
  @JvmField val inspectCommandName: String = DEFAULT_INSPECT_COMMAND_NAME,
  /** `WindowsDistributionCustomizer.includeBatchLaunchers`: whether the Windows `bin` has the batch scripts. */
  @JvmField val windowsBatchLaunchers: Boolean = true,
  /** The template files that the distribution customizers declare for the product, see [DistTemplateFile]. */
  @JvmField val templateFiles: List<ProductTemplateFile> = emptyList(),
  /**
   * `ProductModulesLayout.prepareCustomPluginRepositoryForPublishedPlugins`. In an installer build the vmoptions file
   * names the plugin repository of the build, see `customPluginRepositoryOptions` of `VmOptionsGenerator.kt`.
   */
  @JvmField val customPluginRepository: Boolean = true,
  /**
   * The product code of the embedded frontend when its layout prepares the custom plugin repository, or `null`. In an
   * installer build the vmoptions file of the frontend names the repository of this code, as the frontend context does.
   */
  @JvmField val frontendPluginRepositoryProductCode: String? = null,
  /** Scalar Windows NSIS installer facts from [WindowsDistributionCustomizer], or `null` without a Windows installer. */
  @JvmField val windowsInstaller: ProductWindowsInstaller? = null,
)

/** Scalar Windows NSIS installer facts from [WindowsDistributionCustomizer]. */
@ApiStatus.Internal
@Serializable
data class ProductWindowsInstaller(
  @JvmField val fileAssociations: List<String> = emptyList(),
  @JvmField val associateIpr: Boolean = true,
  @JvmField val uninstallFeedbackUrl: String? = null,
  @JvmField val fullName: String? = null,
  @JvmField val alternativeFullName: String? = null,
  @JvmField val installDirName: String? = null,
  @JvmField val publishUninstaller: Boolean = true,
  @JvmField val useBigNsis: Boolean = false,
)

/**
 * One [DistTemplateFile] of the product. [template] is the path of the template relative to the root of its repository:
 * the community root for a community file, else the project root. [os] names each [OsFamily.osName] that the file serves.
 */
@ApiStatus.Internal
@Serializable
data class ProductTemplateFile(
  @JvmField val os: List<String>,
  @JvmField val template: String,
  @JvmField val path: String,
  @JvmField val marker: String,
  @JvmField val values: Map<String, DistTemplateValue>,
  @JvmField val lineSeparator: String,
  @JvmField val executable: Boolean = false,
)

/** The default of [ProductProperties.inspectCommandName]. */
private const val DEFAULT_INSPECT_COMMAND_NAME = "inspect"

/**
 * The [MacDistributionCustomizer] facts that `Info.plist` of the macOS app states.
 *
 * The tool fills the template of [org.jetbrains.intellij.build.impl.MAC_APP_TEMPLATE_PATH] with them, as
 * [org.jetbrains.intellij.build.impl.substituteMacAppPlaceholders] does. It reads the names, the version and the EAP flag
 * from the application info, and the year from the pinned build date.
 */
@ApiStatus.Internal
@Serializable
data class ProductMacBundle(
  @JvmField val bundleIdentifier: String,
  @JvmField val minOSXVersion: String,
  @JvmField val urlSchemes: List<String> = emptyList(),
  @JvmField val associateIpr: Boolean = false,
  @JvmField val fileAssociations: List<ProductMacFileAssociation> = emptyList(),
  @JvmField val additionalDocTypes: String = "",
  /** The `.app` root directory that [MacDistributionCustomizer.getRootDirectoryName] overrides, or `null` for the default. */
  @JvmField val rootDirectoryName: String? = null,
  /** The overridden root directory of an EAP build, or `null` when it is [rootDirectoryName]. */
  @JvmField val eapRootDirectoryName: String? = null,
)

/** One file association of the macOS app. [iconFileName] is `null` for an association that shows the icon of the app. */
@ApiStatus.Internal
@Serializable
data class ProductMacFileAssociation(@JvmField val extension: String, @JvmField val iconFileName: String? = null)

/**
 * The parts of the vmoptions file of a release build: [memory], the lines of `bin/common.vmoptions`, [product], then the
 * lines of the OS in [os].
 *
 * The tool inserts the line of an EAP build, see [org.jetbrains.intellij.build.impl.insertEapVmOptions]. For a language
 * server, it then applies the headless rule of [org.jetbrains.intellij.build.impl.generateVmOptions].
 */
@ApiStatus.Internal
@Serializable
data class ProductVmOptions(
  /** The memory lines, see [memoryVmOptions]. */
  @JvmField val memory: List<String>,
  /** The multi-routing file system lines, then the additional lines of the product. */
  @JvmField val product: List<String> = emptyList(),
  /** The lines of each OS, keyed by [OsFamily.osName]. An OS without an entry adds no line. */
  @JvmField val os: Map<String, List<String>> = emptyMap(),
)

@ApiStatus.Internal
@Serializable
data class ProductLaunchProperty(@JvmField val key: String, @JvmField val value: String)

/** The main launch of a product. */
@ApiStatus.Internal
@Serializable
data class ProductLaunchCommand(
  @JvmField val mainClass: String,
  /**
   * The boot class path of a modular-loader launch, which is [PLATFORM_LOADER_JAR] alone. `null` states a classic-loader
   * launch.
   *
   * The boot class path of a classic-loader launch is the core classpath of the distribution, as `generateCoreClassPath`
   * of `DistributionJARsBuilder.kt` derives it. The model does not copy that list. The tool reads the core classpath
   * of the distribution and applies [org.jetbrains.intellij.build.classPath.launchBootClassPathJarNames].
   */
  @JvmField val bootClassPathJarNames: List<String>? = null,
  @JvmField val jvmArguments: ProductJvmArguments,
  @JvmField val stdioRedirectArg: String? = null,
)

/**
 * One custom command of the launch, such as `thinClient`.
 *
 * Its JVM arguments are the block that [jvmArguments] names, rendered for the OS and architecture, then
 * [macJvmArguments] on macOS, then [extraJvmArguments]. The tool replaces [BUILD_NUMBER_TOKEN] and [BUILD_DATE_TOKEN]
 * in [extraJvmArguments] with the build number and the pinned build date. A command that states [envVarBaseName] also
 * states the data directory name of the product.
 */
@ApiStatus.Internal
@Serializable
data class ProductLaunchCustomCommand(
  @JvmField val commands: List<String>,
  /** The vmoptions file of the command, keyed by [OsFamily.osName]. A command with no entry names none. */
  @JvmField val vmOptionsFilePath: Map<String, String> = emptyMap(),
  /** The own boot class path of the command, such as the one of a frontend command. */
  @JvmField val bootClassPathJarNames: List<String> = emptyList(),
  /**
   * The jars that the command adds after the boot class path of [ProductLaunchModel.launch]. A command states this list
   * or [bootClassPathJarNames], not both.
   */
  @JvmField val additionalBootClassPathJarNames: List<String> = emptyList(),
  @JvmField val jvmArguments: JvmArgumentsRef? = null,
  /** Renders [jvmArguments] the way Qodana starts: without the multi-routing file system. */
  @JvmField val qodana: Boolean = false,
  @JvmField val macJvmArguments: List<String> = emptyList(),
  @JvmField val extraJvmArguments: List<String> = emptyList(),
  @JvmField val mainClass: String? = null,
  @JvmField val envVarBaseName: String? = null,
)

/** The block of JVM arguments that a custom command renders. */
@ApiStatus.Internal
@Serializable
enum class JvmArgumentsRef {
  /** [ProductLaunchCommand.jvmArguments] of [ProductLaunchModel.launch]. */
  @SerialName("launch")
  LAUNCH,

  /** [ProductLaunchModel.frontendJvmArguments]. */
  @SerialName("frontend")
  FRONTEND,
}

/**
 * The facts `BuildContext.getAdditionalJvmArguments` reads. [renderAdditionalJvmArguments] adds the vendor, the system
 * selector, the OS and the architecture, and the `--add-opens` lines of the OS.
 */
@ApiStatus.Internal
@Serializable
data class ProductJvmArguments(
  @JvmField val xBootClassPathJarNames: List<String> = emptyList(),
  /** Whether the multi-routing file system is on for the product, which puts [PLATFORM_CORE_NIO_FS] on the boot class path. */
  @JvmField val multiRoutingFileSystem: Boolean = true,
  /** The file name of the CDS archive, when the product enables CDS. */
  @JvmField val cdsArchiveFileName: String? = null,
  @JvmField val classLoader: String? = DEFAULT_CLASS_LOADER,
  /** The JNA native tree relative to the IDE home, when the product bundles the JNA plugin. See [JNA_NATIVE_DIR]. */
  @JvmField val jnaNativeDir: String? = null,
  /** The pty4j native tree relative to the IDE home, when the product bundles the pty4j plugin. See [PTY4J_NATIVE_DIR]. */
  @JvmField val pty4jNativeDir: String? = null,
  /** The Skiko native tree relative to the IDE home, when the product bundles the Skiko plugin. See [SKIKO_NATIVE_DIR]. */
  @JvmField val skikoNativeDir: String? = null,
  @JvmField val runtimeModuleRepository: Boolean = false,
  /** The root module of the modular loader, when the product starts through it. */
  @JvmField val rootModule: String? = null,
  @JvmField val productMode: String? = null,
  @JvmField val platformPrefix: String? = null,
  @JvmField val additional: List<String> = emptyList(),
  @JvmField val splash: Boolean = false,
  @JvmField val nativeAccess: Boolean = true,
)

/** The default of [ProductProperties.classLoader]. */
private const val DEFAULT_CLASS_LOADER = "com.intellij.util.lang.PathClassLoader"

/**
 * The parts of `bin/idea.properties`: the base file, then each of [additions] after a newline, with
 * `@@settings_dir@@` replaced by [ProductLaunchModel.dataDirectoryBaseName].
 */
@ApiStatus.Internal
@Serializable
data class ProductLaunchIdeaProperties(
  /** The base file is `language-server/build/idea.properties`, not `community/bin/idea.properties`. */
  @JvmField val languageServerBase: Boolean = false,
  @JvmField val additions: List<String> = emptyList(),
  /** When set, the tool appends `ideaPropertiesFatalErrorNotification(isEAP)` with the EAP flag of the application info. */
  @JvmField val fatalErrorNotification: Boolean = false,
  /** `MacDistributionCustomizer.getCustomIdeaProperties` as `<key>=<value>`, which macOS appends after its own lines, see `osIdeaProperties`. */
  @JvmField val macAdditions: List<String> = emptyList(),
)

/** One product as a build context sees it, which [computeProductLaunchModel] reads instead of the context. */
@ApiStatus.Internal
class ProductLaunchInputs(
  @JvmField val properties: ProductProperties,
  @JvmField val applicationInfo: ApplicationInfoProperties,
  @JvmField val buildNumber: String,
  @JvmField val bundledPluginModules: Collection<String>,
  /** `BuildContext.useModularLoader`. */
  @JvmField val useModularLoader: Boolean,
  /** `BuildContext.generateRuntimeModuleRepository`. */
  @JvmField val generateRuntimeModuleRepository: Boolean,
  /** Loads the application info of another product, for [ProductProperties.getAdditionalContextDependentIdeJvmArguments]. */
  @JvmField val applicationInfoOf: (ProductProperties) -> ApplicationInfoProperties,
) {
  val isLanguageServer: Boolean
    get() = properties.platformPrefix == LANGUAGE_SERVER_PLATFORM_PREFIX

  val systemSelector: String by lazy { properties.getSystemSelector(applicationInfo, buildNumber) }

  val mainClass: String
    get() = if (useModularLoader) MODULAR_LOADER_MAIN_CLASS else properties.mainClassName

  /**
   * The boot class path of a modular-loader launch, or `null` for a classic-loader launch. `generateCoreClassPath` of
   * `DistributionJARsBuilder.kt` has the same rule.
   */
  val modularLoaderBootClassPathJarNames: List<String>?
    get() = if (useModularLoader) listOf(PLATFORM_LOADER_JAR) else null
}

/** `BuildContext.isLanguageServer`. */
private const val LANGUAGE_SERVER_PLATFORM_PREFIX = "IntelliJServer"

/** `BuildContext.ideMainClassName` of a product that starts through the modular loader. */
private const val MODULAR_LOADER_MAIN_CLASS = "com.intellij.platform.runtime.loader.IntellijLoader"

private val EMBEDDED_FRONTEND_COMMANDS = listOf("thinClient", "thinClient-headless", "installFrontendPlugins")

private const val FRONTEND_ENV_VAR_BASE_NAME = "JETBRAINS_CLIENT"

/** The text in a custom command argument that the tool replaces with the build number of `build.txt`. */
private const val BUILD_NUMBER_TOKEN = "@@build_number@@"

/** The text in a custom command argument that the tool replaces with the pinned build date in UTC. */
private const val BUILD_DATE_TOKEN = "@@build_date@@"

private const val FRONTEND_MAC_ICON_JVM_ARGUMENT = $$"-Dapple.awt.application.icon=$APP_PACKAGE/Contents/Resources/frontend.icns"

/**
 * Derives the launch model of [product] from what a build context of it would read.
 *
 * [embeddedFrontend] is the frontend the product embeds, or `null`. [minRequiredJavaVersion] is the language level of
 * the project, and [bundledRuntimeBuild] the `runtimeBuild` of the dependencies. [pluginRepositoryVmOptions] and
 * [frontendPluginRepositoryVmOptions] are the custom plugin repository lines of the product and of the frontend.
 * [macCustomizer] is the macOS customizer of the product, or `null` without a macOS app.
 */
@ApiStatus.Internal
fun computeProductLaunchModel(
  product: ProductLaunchInputs,
  embeddedFrontend: ProductLaunchInputs?,
  minRequiredJavaVersion: Int,
  bundledRuntimeBuild: String,
  pluginRepositoryVmOptions: List<String> = emptyList(),
  frontendPluginRepositoryVmOptions: List<String> = emptyList(),
  macCustomizer: MacDistributionCustomizer? = null,
  windowsCustomizer: WindowsDistributionCustomizer? = null,
  templateFiles: List<ProductTemplateFile> = emptyList(),
  windowsBatchLaunchers: Boolean = windowsCustomizer?.includeBatchLaunchers ?: true,
): ProductLaunchModel {
  val properties = product.properties
  val applicationInfo = product.applicationInfo
  val bundledRuntimeVersion = bundledRuntimeBuild.takeWhile { it != '.' }.toInt()
  val jvmArguments = productJvmArguments(product, bundledRuntimeVersion)
  val dataDirectoryBaseName = ideaPropertiesSettingsDir(product.systemSelector)
  check(product.systemSelector == "$dataDirectoryBaseName${applicationInfo.majorVersion}.${applicationInfo.minorVersionMainPart}") {
    "The system selector ${product.systemSelector} of ${properties.platformPrefix} must be the data directory base name " +
    "$dataDirectoryBaseName, then the major version and the main part of the minor version, because the tool renders it so"
  }
  val frontendMacIcon = hasIcnsForFrontendMacApp(properties.imagesDirectoryPath, isEap = false)
  check(frontendMacIcon == hasIcnsForFrontendMacApp(properties.imagesDirectoryPath, isEap = true)) {
    "${properties.imagesDirectoryPath} must hold both product_frontend.icns and product_frontend_EAP.icns or neither, " +
    "because the launch model states no EAP flag"
  }

  fun frontendCommand(commands: List<String>, frontend: ProductLaunchInputs, extraJvmArguments: List<String>): ProductLaunchCustomCommand {
    val frontendBootClassPathJarNames = checkNotNull(frontend.modularLoaderBootClassPathJarNames) {
      "The frontend ${frontend.properties.platformPrefix} does not start through the modular loader. The model states the boot " +
      "class path of a frontend command, and only a modular-loader launch has a fixed one."
    }
    check(frontend.systemSelector == product.systemSelector) {
      "The frontend ${frontend.properties.platformPrefix} has the system selector ${frontend.systemSelector}, but the product " +
      "has ${product.systemSelector}. The tool renders the data directory name of the product for a frontend command."
    }
    check(frontend.applicationInfo.shortCompanyName == applicationInfo.shortCompanyName) {
      "The frontend ${frontend.properties.platformPrefix} has the vendor ${frontend.applicationInfo.shortCompanyName}, but the " +
      "product has ${applicationInfo.shortCompanyName}. The tool renders the vendor of the product for a frontend command."
    }
    return ProductLaunchCustomCommand(
      commands = commands,
      vmOptionsFilePath = OsFamily.ALL.associate { os ->
        os.osName to vmOptionsFilePath(os, frontend.properties.baseFileName, frontend.isLanguageServer, hostLanguageServer = product.isLanguageServer)
      },
      bootClassPathJarNames = frontendBootClassPathJarNames,
      jvmArguments = JvmArgumentsRef.FRONTEND,
      macJvmArguments = if (frontendMacIcon) listOf(FRONTEND_MAC_ICON_JVM_ARGUMENT) else emptyList(),
      extraJvmArguments = extraJvmArguments,
      mainClass = frontend.mainClass,
      envVarBaseName = FRONTEND_ENV_VAR_BASE_NAME,
    )
  }

  // The frontend of the `ijLight` command: the embedded frontend, else a client product itself.
  val unifiedIdeFrontend = if (properties.launcherCustomCommands) {
    embeddedFrontend ?: product.takeIf { properties.platformPrefix == "JetBrainsClient" }
  }
  else {
    null
  }
  val customCommands = if (!properties.launcherCustomCommands) emptyList() else buildList {
    if (embeddedFrontend != null) {
      add(frontendCommand(EMBEDDED_FRONTEND_COMMANDS, embeddedFrontend, extraJvmArguments = emptyList()))
    }
    if (unifiedIdeFrontend != null) {
      add(frontendCommand(listOf("ijLight"), unifiedIdeFrontend, extraJvmArguments = UNIFIED_IDE_JVM_ARGUMENTS))
    }
    properties.qodanaProductProperties?.let { qodana ->
      add(ProductLaunchCustomCommand(
        commands = listOf("qodana"),
        additionalBootClassPathJarNames = listOf(PLATFORM_CORE_NIO_FS),
        jvmArguments = JvmArgumentsRef.LAUNCH,
        qodana = true,
        extraJvmArguments = qodana.getAdditionalVmOptions(BUILD_NUMBER_TOKEN, BUILD_DATE_TOKEN),
      ))
    }
    add(ProductLaunchCustomCommand(
      commands = listOf(STDIO_MCP_RUNNER_COMMAND),
      vmOptionsFilePath = OsFamily.ALL.associate { it.osName to stdioMcpRunnerVmOptionsFilePath(it) },
      additionalBootClassPathJarNames = STDIO_MCP_RUNNER_BOOT_CLASS_PATH_JAR_NAMES,
      mainClass = STDIO_MCP_RUNNER_MAIN_CLASS,
    ))
  }

  // The host home holds the Linux script of the embedded frontend, `bin/<frontend base>.sh`. The tool renders it from the
  // thinClient command, with the full name and the vendor of the product, as the context of the frontend states them.
  if (embeddedFrontend != null) {
    val frontend = embeddedFrontend
    check(properties.launcherCustomCommands) {
      "The product ${properties.platformPrefix} embeds the frontend ${frontend.properties.platformPrefix}, but states no launcher " +
      "custom commands. The tool renders the Linux script of the frontend from the thinClient command."
    }
    check(frontend.applicationInfo.fullProductName == applicationInfo.fullProductName) {
      "The embedded frontend ${frontend.properties.platformPrefix} has the full name ${frontend.applicationInfo.fullProductName}, but " +
      "the product has ${applicationInfo.fullProductName}. The tool renders the full name of the product for the frontend script."
    }
    val frontendEnvVarBaseName = frontend.properties.getEnvironmentVariableBaseName(frontend.applicationInfo)
    check(frontendEnvVarBaseName == FRONTEND_ENV_VAR_BASE_NAME) {
      "The embedded frontend ${frontend.properties.platformPrefix} has the environment variable base name $frontendEnvVarBaseName, " +
      "but the tool renders $FRONTEND_ENV_VAR_BASE_NAME of the thinClient command for the frontend script."
    }
  }

  return ProductLaunchModel(
    productCode = applicationInfo.productCode,
    envVarBaseName = properties.getEnvironmentVariableBaseName(applicationInfo),
    dataDirectoryBaseName = dataDirectoryBaseName,
    minRequiredJavaVersion = minRequiredJavaVersion,
    customProperties = properties.generateCustomPropertiesForProductInfo().map { ProductLaunchProperty(it.key, it.value) },
    flavors = properties.getProductFlavors(),
    jbr17 = bundledRuntimeBuild.startsWith("17."),
    baseFileName = properties.baseFileName,
    languageServer = product.isLanguageServer,
    launch = ProductLaunchCommand(
      mainClass = product.mainClass,
      bootClassPathJarNames = product.modularLoaderBootClassPathJarNames,
      jvmArguments = jvmArguments,
      stdioRedirectArg = properties.stdioRedirectArg,
    ),
    frontendJvmArguments = unifiedIdeFrontend?.let { productJvmArguments(it, bundledRuntimeVersion) },
    customCommands = customCommands,
    vmOptions = productVmOptions(properties, pluginRepositoryVmOptions),
    frontendVmOptions = embeddedFrontend?.let { frontend ->
      check(!frontend.isLanguageServer) {
        "The embedded frontend ${frontend.properties.platformPrefix} is a language server. The tool applies the headless rule to " +
        "the vmoptions file of the product only."
      }
      check(frontend.applicationInfo.isEAP == applicationInfo.isEAP) {
        "The embedded frontend ${frontend.properties.platformPrefix} has the EAP flag ${frontend.applicationInfo.isEAP}, but the " +
        "product has ${applicationInfo.isEAP}. The tool inserts the EAP line of the frontend vmoptions file by the flag of the product."
      }
      productVmOptions(frontend.properties, frontendPluginRepositoryVmOptions)
    },
    ideaProperties = ProductLaunchIdeaProperties(
      languageServerBase = product.isLanguageServer,
      additions = properties.additionalIDEPropertiesFilePaths.map { Files.readString(it) },
      fatalErrorNotification = !product.isLanguageServer,
      macAdditions = macCustomizer?.getCustomIdeaProperties(applicationInfo).orEmpty().map { (key, value) -> "$key=$value" },
    ),
    // `MacDistributionBuilder.layoutMacCli` writes no `Info.plist` for a language server.
    macBundle = macCustomizer?.takeUnless { product.isLanguageServer }?.let { productMacBundle(it, applicationInfo) },
    inspectCommandName = properties.inspectCommandName,
    windowsBatchLaunchers = windowsBatchLaunchers,
    templateFiles = templateFiles,
    customPluginRepository = properties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins,
    frontendPluginRepositoryProductCode = embeddedFrontend
      ?.takeIf { it.properties.productLayout.prepareCustomPluginRepositoryForPublishedPlugins }
      ?.applicationInfo?.productCode,
    windowsInstaller = windowsCustomizer?.takeUnless { product.isLanguageServer }?.let { productWindowsInstaller(it, applicationInfo) },
  )
}

/**
 * The [ProductTemplateFile] entries of the template files that [customizers] declare, keyed by OS, for a product that
 * bundles [bundledPluginModules]. One template of several OSes is one entry. [communityRoot] is the root of the community
 * repository, and its parent is the project root.
 */
@ApiStatus.Internal
fun productTemplateFiles(
  customizers: Map<OsFamily, List<DistTemplateFile>>,
  bundledPluginModules: Collection<String>,
  communityRoot: Path,
): List<ProductTemplateFile> {
  val result = LinkedHashMap<ProductTemplateFile, MutableList<String>>()
  for ((os, files) in customizers) {
    for (file in files) {
      if (file.bundledModule != null && file.bundledModule !in bundledPluginModules) {
        continue
      }
      val template = file.template.toAbsolutePath().normalize()
      val root = if (template.startsWith(communityRoot)) communityRoot else communityRoot.parent
      val entry = ProductTemplateFile(
        os = emptyList(),
        template = root.relativize(template).invariantSeparatorsPathString,
        path = file.relativePath,
        marker = file.marker,
        values = file.values,
        lineSeparator = file.lineSeparator,
        executable = file.executable,
      )
      result.computeIfAbsent(entry) { ArrayList() }.add(os.osName)
    }
  }
  return result.map { (entry, os) -> entry.copy(os = os) }
}

/** The facts of `Info.plist` and bundle naming that [customizer] states. */
private fun productMacBundle(customizer: MacDistributionCustomizer, applicationInfo: ApplicationInfoProperties): ProductMacBundle {
  val releaseInfo = probeApplicationInfo(applicationInfo, isEAP = false)
  val eapInfo = probeApplicationInfo(applicationInfo, isEAP = true)
  val releaseRoot = customizer.getRootDirectoryName(releaseInfo, "@BUILD_NUMBER@")
  val eapRoot = customizer.getRootDirectoryName(eapInfo, "@BUILD_NUMBER@")
  val isOverridden = releaseRoot != defaultMacRootDirectoryName(releaseInfo) || eapRoot != defaultMacRootDirectoryName(eapInfo)
  check(!isOverridden || listOf(releaseRoot, eapRoot).none { it.isEmpty() || it.contains("@BUILD_NUMBER@") || it.contains(applicationInfo.majorVersion) }) {
    "The macOS root directory names '$releaseRoot' and '$eapRoot' must not depend on the version or the build number"
  }
  return ProductMacBundle(
    bundleIdentifier = customizer.bundleIdentifier,
    minOSXVersion = customizer.minOSXVersion,
    urlSchemes = customizer.urlSchemes,
    associateIpr = customizer.associateIpr,
    fileAssociations = customizer.fileAssociations.map {
      val iconFileName = if (it.iconPath.isEmpty()) null else Path.of(it.iconPath).name
      ProductMacFileAssociation(extension = it.extension, iconFileName = iconFileName)
    },
    additionalDocTypes = customizer.additionalDocTypes,
    rootDirectoryName = releaseRoot.takeIf { isOverridden },
    eapRootDirectoryName = eapRoot.takeIf { isOverridden && it != releaseRoot },
  )
}

/** The scalar Windows NSIS installer facts that [customizer] states. */
private fun productWindowsInstaller(
  customizer: WindowsDistributionCustomizer,
  applicationInfo: ApplicationInfoProperties,
): ProductWindowsInstaller {
  val feedbackUrlProbe = probeApplicationInfo(
    base = applicationInfo,
    isEAP = false,
    productCode = "{productCode}",
    majorVersion = "{majorVersion}",
    minorVersion = "{minorVersion}",
  )
  return ProductWindowsInstaller(
    fileAssociations = customizer.fileAssociations.map { it.removePrefix(".") },
    associateIpr = customizer.associateIpr,
    uninstallFeedbackUrl = customizer.getUninstallFeedbackPageUrl(feedbackUrlProbe),
    fullName = customizer.getFullNameIncludingEdition(applicationInfo).takeIf { it != applicationInfo.fullProductName },
    alternativeFullName = customizer.getAlternativeFullNameIncludingEdition(applicationInfo),
    installDirName = customizer.customInstallDirName,
    publishUninstaller = customizer.publishUninstaller,
    useBigNsis = customizer.useBigNsisInstaller,
  )
}

private fun probeApplicationInfo(
  base: ApplicationInfoProperties,
  isEAP: Boolean = base.isEAP,
  productCode: String = base.productCode,
  majorVersion: String = base.majorVersion,
  minorVersion: String = base.minorVersion,
): ApplicationInfoProperties = object : ApplicationInfoProperties by base {
  override val isEAP: Boolean = isEAP
  override val productCode: String = productCode
  override val majorVersion: String = majorVersion
  override val minorVersion: String = minorVersion
  override val minorVersionMainPart: String = minorVersion.takeWhile { it != '.' }
}

/**
 * The parts of the vmoptions file that `generateVmOptions` writes for [properties] on each OS, with
 * [pluginRepositoryVmOptions] after the additional lines of the product.
 */
private fun productVmOptions(properties: ProductProperties, pluginRepositoryVmOptions: List<String>): ProductVmOptions {
  return ProductVmOptions(
    memory = memoryVmOptions(properties.customJvmMemoryOptions),
    product = buildList {
      addAll(multiRoutingFileSystemVmOptions(properties.platformPrefix))
      addAll(properties.additionalVmOptions)
      addAll(pluginRepositoryVmOptions)
    },
    os = OsFamily.ALL.associate { it.osName to osVmOptions(it, properties.platformPrefix) }.filterValues { it.isNotEmpty() },
  )
}

/** The JVM argument facts of [product]. The build context renders its launch arguments from them too. */
internal fun productJvmArguments(product: ProductLaunchInputs, bundledRuntimeVersion: Int): ProductJvmArguments {
  val properties = product.properties
  val bundledPluginModules = product.bundledPluginModules
  return ProductJvmArguments(
    xBootClassPathJarNames = properties.xBootClassPathJarNames,
    multiRoutingFileSystem = isMultiRoutingFileSystemEnabledForProduct(properties.platformPrefix),
    cdsArchiveFileName = if (properties.enableCds) "${properties.baseFileName}${product.buildNumber}.jsa" else null,
    classLoader = if (properties.enableCds) null else properties.classLoader,
    jnaNativeDir = JNA_NATIVE_DIR.takeIf { bundledPluginModules.contains(JNA_PLUGIN_MODULE) },
    pty4jNativeDir = PTY4J_NATIVE_DIR.takeIf { bundledPluginModules.contains(PTY4J_PLUGIN_MODULE) },
    skikoNativeDir = SKIKO_NATIVE_DIR.takeIf { bundledPluginModules.contains(COMPOSE_PLUGIN_MODULE) },
    runtimeModuleRepository = product.useModularLoader || product.generateRuntimeModuleRepository,
    rootModule = if (product.useModularLoader) properties.rootModuleForModularLoader else null,
    productMode = if (product.useModularLoader) properties.productMode.id else null,
    platformPrefix = properties.platformPrefix,
    additional = buildList {
      addAll(properties.additionalIdeJvmArguments)
      if (properties.loadAllBundledPluginsWithModularLoader) {
        add("-Dintellij.platform.load.all.bundled.plugins=true")
      }
      addAll(properties.getAdditionalContextDependentIdeJvmArguments(product.applicationInfoOf))
    },
    splash = properties.useSplash,
    nativeAccess = bundledRuntimeVersion >= 25,
  )
}

/**
 * The launch model of [properties] as the split distribution lays it out, with no build context.
 *
 * It reads what the `platform_resources` fragment of that distribution reads: the development build options, a
 * build number from `build.txt`, and an embedded frontend whose context generates the runtime module repository.
 * [macCustomizer] is `ProductProperties.createMacCustomizer` of the product.
 */
@ApiStatus.Internal
fun computeDevProductLaunchModel(
  properties: ProductProperties,
  outputProvider: ModuleOutputProvider,
  bundledPluginModulesResolver: BundledPluginModulesResolver,
  buildDateInSeconds: Long,
  macCustomizer: MacDistributionCustomizer?,
  linuxCustomizer: LinuxDistributionCustomizer? = null,
  windowsCustomizer: WindowsDistributionCustomizer? = null,
): ProductLaunchModel {
  val project = outputProvider.findRequiredModule(properties.applicationInfoModule).project
  val buildNumber = SnapshotBuildNumber.VALUE
  val applicationInfoOf = { productProperties: ProductProperties -> loadDevDistributionApplicationInfo(project, productProperties, buildDateInSeconds) }

  fun inputs(productProperties: ProductProperties, generateRuntimeModuleRepository: Boolean): ProductLaunchInputs {
    return ProductLaunchInputs(
      properties = productProperties,
      applicationInfo = applicationInfoOf(productProperties),
      buildNumber = buildNumber,
      bundledPluginModules = bundledPluginModulesResolver.getBundledPluginModules(productProperties),
      useModularLoader = productProperties.rootModuleForModularLoader != null || productProperties.loadAllBundledPluginsWithModularLoader,
      generateRuntimeModuleRepository = generateRuntimeModuleRepository,
      applicationInfoOf = applicationInfoOf,
    )
  }

  // The fragment generates no runtime module repository. The embedded frontend context copies the build options, and
  // the copy takes the default, which generates one.
  val languageLevel = checkNotNull(JpsJavaExtensionService.getInstance().getProjectExtension(project)?.languageLevel) {
    "Cannot find the project language level"
  }
  val product = inputs(properties, generateRuntimeModuleRepository = false)
  val templateFiles = productTemplateFiles(
    customizers = mapOf(
      OsFamily.MACOS to macCustomizer?.templateFiles.orEmpty(),
      OsFamily.LINUX to linuxCustomizer?.templateFiles.orEmpty(),
      OsFamily.WINDOWS to windowsCustomizer?.templateFiles.orEmpty(),
    ),
    bundledPluginModules = product.bundledPluginModules,
    communityRoot = COMMUNITY_ROOT.communityRoot.toAbsolutePath().normalize(),
  )
  return computeProductLaunchModel(
    product = product,
    embeddedFrontend = properties.embeddedFrontendProperties?.invoke()?.let { inputs(it, generateRuntimeModuleRepository = true) },
    minRequiredJavaVersion = languageLevel.feature(),
    bundledRuntimeBuild = DependenciesProperties(COMMUNITY_ROOT).property("runtimeBuild"),
    // A product whose app icons are not files of the checkout gets no app, because the bundle would show no icon. A
    // product with no icon path and no images directory has none. The ultimate half creates `AndroidStudioProperties`
    // with the ultimate root, where its images directory does not exist.
    macCustomizer = macCustomizer?.takeIf { hasMacAppIcons(it, properties) },
    windowsCustomizer = windowsCustomizer,
    templateFiles = templateFiles,
    windowsBatchLaunchers = windowsCustomizer?.includeBatchLaunchers ?: true,
  )
}

/**
 * Whether [properties] states the icon of its macOS app and each icon of [devMacAppIcons] is a file, for both EAP flags.
 * The model states no value that the EAP flag decides, so both flags must give the same answer.
 */
@Suppress("DEPRECATION")
private fun hasMacAppIcons(customizer: MacDistributionCustomizer, properties: ProductProperties): Boolean {
  if (customizer.icnsPath == null && properties.imagesDirectoryPath == null) {
    return false
  }
  return listOf(false, true).all { isEap -> devMacAppIcons(customizer, properties, isEap).values.all(Files::isRegularFile) }
}

/**
 * The icons of the macOS app of [properties] in a split distribution, keyed by file name, see [macAppIcons].
 *
 * [isEap] picks the EAP variant of an icon. The embedded frontend follows the default build options, which enable it.
 */
@ApiStatus.Internal
fun devMacAppIcons(customizer: MacDistributionCustomizer, properties: ProductProperties, isEap: Boolean): Map<String, Path> {
  return macAppIcons(customizer, properties, isEap, embeddedFrontendEnabled = properties.embeddedFrontendRootModule != null || properties.includeEmbeddedFrontend)
}

private val launchModelJson = Json {
  prettyPrint = true
  prettyPrintIndent = "  "
  encodeDefaults = false
}

/** The JSON the plan generator writes and the `product-files` renderer reads. */
@ApiStatus.Internal
fun encodeProductLaunchModel(model: ProductLaunchModel): String = launchModelJson.encodeToString(ProductLaunchModel.serializer(), model) + "\n"

/** The vmoptions file of a launch, as `product-info.json` names it relative to the file. */
internal fun vmOptionsFilePath(os: OsFamily, baseFileName: String, languageServer: Boolean, hostLanguageServer: Boolean = languageServer): String {
  return when (os) {
    OsFamily.MACOS -> "${if (hostLanguageServer) "" else "../"}bin/$baseFileName.vmoptions"
    OsFamily.LINUX -> "bin/${add64IfNeeded(baseFileName, languageServer)}.vmoptions"
    OsFamily.WINDOWS -> "bin/${add64IfNeeded(baseFileName, languageServer)}.exe.vmoptions"
    OsFamily.OHOS -> "bin/${add64IfNeeded(baseFileName, languageServer)}.vmoptions"
  }
}

/** The name of the vmoptions file in `bin` of the distribution of [os]. */
@ApiStatus.Internal
fun ProductLaunchModel.vmOptionsFileName(os: OsFamily): String = vmOptionsFileName(os, baseFileName, languageServer)

/**
 * The name of the vmoptions file of the embedded frontend in `bin` of the distribution of [os], or `null` when the
 * model states no [ProductLaunchModel.frontendVmOptions].
 *
 * The `thinClient` command states the path of the file relative to `product-info.json`. The name is the last part of
 * that path. The function fails when the path does not lead to `bin`.
 */
@ApiStatus.Internal
fun ProductLaunchModel.frontendVmOptionsFileName(os: OsFamily): String? {
  if (frontendVmOptions == null) {
    return null
  }
  val command = EMBEDDED_FRONTEND_COMMANDS.first()
  val path = checkNotNull(customCommands.singleOrNull { command in it.commands }?.vmOptionsFilePath?.get(os.osName)) {
    "The model states frontendVmOptions, but no $command command names a vmoptions file for ${os.osName}"
  }
  val name = path.substringAfterLast('/')
  check(path == "bin/$name" || path == "../bin/$name") {
    "The $command command names the vmoptions file $path for ${os.osName}, which is not a file of bin"
  }
  return name
}

/**
 * The vmoptions file of a launch, as the distribution holds it. `vm_options_file_name` of `dist_product_files.bzl`
 * derives the same name, and `VmOptionsFileNameTest` pins the cases of both.
 */
@ApiStatus.Internal
fun vmOptionsFileName(os: OsFamily, baseFileName: String, languageServer: Boolean): String {
  return when (os) {
    OsFamily.MACOS -> "$baseFileName.vmoptions"
    OsFamily.LINUX -> "${add64IfNeeded(baseFileName, languageServer)}.vmoptions"
    OsFamily.WINDOWS -> "${add64IfNeeded(baseFileName, languageServer)}.exe.vmoptions"
    OsFamily.OHOS -> "${add64IfNeeded(baseFileName, languageServer)}.vmoptions"
  }
}

/** The scripts of `bin` that start the launcher with a command, before [ProductLaunchModel.inspectCommandName] renames one. */
private val COMMAND_SCRIPT_NAMES = listOf("format", "inspect", "ltedit")

/**
 * The text files of the home of [os] that the tool renders from templates, each with its executable bit: the scripts of
 * `bin`, the readme of the Linux archive and the [ProductLaunchModel.templateFiles] of the OS. The OS builders write the
 * same files: `generateScripts` and `generateReadme` of `LinuxDistributionBuilder`, `generateScripts` of
 * `MacDistributionBuilder` and `WindowsDistributionBuilder`, and [copyDeclaredDistFiles].
 */
@ApiStatus.Internal
fun ProductLaunchModel.homeFiles(os: OsFamily): Map<String, Boolean> {
  val result = TreeMap<String, Boolean>()
  val scripts = COMMAND_SCRIPT_NAMES.map { if (it == DEFAULT_INSPECT_COMMAND_NAME) inspectCommandName else it }
  when (os) {
    OsFamily.LINUX -> {
      scripts.associateTo(result) { "bin/$it.sh" to true }
      result.put("bin/$baseFileName.sh", true)
      if (!languageServer) {
        result.put("Install-Linux-tar.txt", false)
      }
    }
    OsFamily.MACOS -> scripts.associateTo(result) { "bin/$it.sh" to true }
    OsFamily.WINDOWS -> if (windowsBatchLaunchers) {
      scripts.associateTo(result) { "bin/$it.bat" to false }
      result.put("bin/$baseFileName.bat", false)
    }
    OsFamily.OHOS -> {}
  }
  for (file in templateFiles) {
    if (os.osName in file.os) {
      check(result.put(file.path, file.executable) == null) { "Two files of the home of ${os.osName} go to ${file.path}" }
    }
  }
  return result
}

/** `BuildContext.add64IfNeeded`. */
internal fun add64IfNeeded(name: String, languageServer: Boolean): String = if (languageServer) name else "${name}64"
