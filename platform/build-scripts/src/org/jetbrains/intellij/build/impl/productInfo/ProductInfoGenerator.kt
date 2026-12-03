// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:JvmName("ProductInfoGenerator")
package org.jetbrains.intellij.build.impl.productInfo

import com.intellij.platform.buildData.productInfo.CustomCommandLaunchData
import com.intellij.platform.buildData.productInfo.CustomProperty
import com.intellij.platform.buildData.productInfo.CustomPropertyNames
import com.intellij.platform.buildData.productInfo.ProductFlavorData
import com.intellij.platform.buildData.productInfo.ProductInfoData
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItem
import com.intellij.platform.buildData.productInfo.ProductInfoLayoutItemKind
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuiltinModulesFileData
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.Git
import org.jetbrains.intellij.build.impl.client.getAdditionalEmbeddedClientVmOptions
import org.jetbrains.jps.model.java.JpsJavaExtensionService
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit
import kotlin.io.path.exists

const val PRODUCT_INFO_FILE_NAME: String = "product-info.json"

@OptIn(ExperimentalSerializationApi::class)
internal val jsonEncoder: Json by lazy {
  Json {
    prettyPrint = true
    prettyPrintIndent = "  "
    encodeDefaults = false
    explicitNulls = false
  }
}

/**
 * Generates a `product-info.json` file describing product installation.
 */
internal fun generateProductInfoJson(
  relativePathToBin: String,
  builtinModules: BuiltinModulesFileData?,
  launch: List<ProductInfoLaunchData>,
  context: BuildContext,
): String {
  val appInfo = context.applicationInfo
  val jbrFlavors = if (launch.any { it.javaExecutablePath != null } && context.bundledRuntime.build.startsWith("17.")) {
    listOf(JBR17_FLAVOR_DATA)
  }
  else {
    emptyList()
  }
  val productProperties = context.productProperties
  val productFlavors = productProperties.getProductFlavors().map { ProductFlavorData(it) }
  val json = ProductInfoData.create(
    name = appInfo.fullProductName,
    version = appInfo.fullVersion,
    versionSuffix = appInfo.versionSuffix,
    buildNumber = context.buildNumber,
    productCode = appInfo.productCode,
    envVarBaseName = productProperties.getEnvironmentVariableBaseName(appInfo),
    dataDirectoryName = context.systemSelector,
    svgIconPath = if (appInfo.svgRelativePath == null) null else "${relativePathToBin}/${productProperties.baseFileName}.svg",
    productVendor = appInfo.shortCompanyName,
    majorVersionReleaseDate = LocalDate.parse(appInfo.majorReleaseDate, DateTimeFormatter.ofPattern("yyyyMMdd")),
    minRequiredJavaVersion = getProjectLanguageLevel(context),
    launch = launch,
    customProperties = listOfNotNull(generateGitRevisionProperty(context)) + productProperties.generateCustomPropertiesForProductInfo(),
    bundledPlugins = builtinModules?.plugins ?: emptyList(),
    fileExtensions = builtinModules?.fileExtensions ?: emptyList(),
    modules = builtinPluginAliases(builtinModules?.layout ?: emptyList()),
    layout = builtinModules?.layout ?: emptyList(),
    flavors = jbrFlavors + productFlavors,
  )
  return jsonEncoder.encodeToString<ProductInfoData>(json)
}

private fun getProjectLanguageLevel(context: BuildContext): Int? {
  val projectLanguageLevel = JpsJavaExtensionService.getInstance().getProjectExtension(context.project)?.languageLevel?.feature()
  if (projectLanguageLevel == null) {
    context.messages.logErrorAndThrow("Cannot find project language level for '${context.paths.projectHome}'")
  }
  return projectLanguageLevel
}

private fun generateGitRevisionProperty(context: BuildContext): CustomProperty? {
  if (!context.options.storeGitRevision) {
    return null
  }
  
  val gitRoot = findGitRoot(context)
  if (gitRoot == null) {
    if (!context.options.isInDevelopmentMode && !context.options.isTestBuild) {
      context.messages.logErrorAndThrow("Cannot find Git repository root for '${context.paths.projectHome}'")
    }
    return null
  }
  try {
    val revision = Git(gitRoot).currentCommitShortHash()
    return CustomProperty(CustomPropertyNames.GIT_REVISION, revision)
  }
  catch (e: Exception) {
    context.messages.logErrorAndThrow("Cannot determine Git revision to store in product-info.json: ${e.message}", e)
    return null
  }
}

private fun findGitRoot(context: BuildContext): Path? {
  var projectHome: Path? = context.paths.projectHome
  // we check only for the existence of .git, because in the case of an additional worktree (git worktree add) it's actually a reference, not a folder.
  while (projectHome != null && !projectHome.resolve(".git").exists()) {
    projectHome = projectHome.parent
  }
  return projectHome
}

/**
 * Converts [json], the `product-info.json` of an installation with the bundled runtime, into the file of the same installation
 * without a runtime. The result is the file that [generateProductInfoJson] writes for launches without `javaExecutablePath`.
 * Each launch loses its `javaExecutablePath`, and the flavor list loses the runtime flavor.
 */
internal fun productInfoJsonWithoutRuntime(json: String): String {
  val productInfo = jsonEncoder.parseToJsonElement(json).jsonObject
  val launch = productInfo.getValue("launch").jsonArray.map { item -> JsonObject(item.jsonObject - "javaExecutablePath") }
  val flavors = productInfo["flavors"]?.jsonArray?.filter { it != JBR17_FLAVOR }
  val result = LinkedHashMap<String, JsonElement>(productInfo.size)
  for ((key, value) in productInfo) {
    when (key) {
      "launch" -> result[key] = JsonArray(launch)
      // `encodeDefaults = false` of the generator writes no empty list
      "flavors" -> if (!flavors.isNullOrEmpty()) result[key] = JsonArray(flavors)
      else -> result[key] = value
    }
  }
  return jsonEncoder.encodeToString(JsonObject.serializer(), JsonObject(result))
}

/** The `modules` of `product-info.json`: the plugin aliases of the [layout] of the built-in modules. */
private fun builtinPluginAliases(layout: List<ProductInfoLayoutItem>): List<String> {
  return layout.asSequence().filter { it.kind == ProductInfoLayoutItemKind.pluginAlias }.map { it.name }.toList()
}

/** The keys of `product-info.json` that [generateProductInfoJson] takes from the built-in modules. */
private val BUILTIN_MODULE_KEYS: Set<String> = setOf("bundledPlugins", "modules", "fileExtensions", "layout")

/**
 * Sets the keys of [builtinModules] in [json], a `product-info.json`, as [generateProductInfoJson] writes them: `bundledPlugins`,
 * `modules`, `fileExtensions` and `layout`. The keys get the order of [ProductInfoData], an empty list is not written, and the
 * other keys keep their values. A key that [ProductInfoData] does not name stays at the end.
 */
internal fun productInfoJsonWithBuiltinModules(json: String, builtinModules: BuiltinModulesFileData): String {
  val productInfo = jsonEncoder.parseToJsonElement(json).jsonObject
  val builtinValues = mapOf(
    "bundledPlugins" to jsonEncoder.encodeToJsonElement(ListSerializer(String.serializer()), builtinModules.plugins),
    "modules" to jsonEncoder.encodeToJsonElement(ListSerializer(String.serializer()), builtinPluginAliases(builtinModules.layout)),
    "fileExtensions" to jsonEncoder.encodeToJsonElement(ListSerializer(String.serializer()), builtinModules.fileExtensions),
    "layout" to jsonEncoder.encodeToJsonElement(ListSerializer(ProductInfoLayoutItem.serializer()), builtinModules.layout),
  )
  val descriptor = ProductInfoData.serializer().descriptor
  val result = LinkedHashMap<String, JsonElement>(productInfo.size + builtinValues.size)
  for (index in 0 until descriptor.elementsCount) {
    val key = descriptor.getElementName(index)
    val value = if (key in BUILTIN_MODULE_KEYS) builtinValues.getValue(key).takeIf { (it as JsonArray).isNotEmpty() } else productInfo[key]
    if (value != null) {
      result[key] = value
    }
  }
  for ((key, value) in productInfo) {
    result.putIfAbsent(key, value)
  }
  return jsonEncoder.encodeToString(JsonObject.serializer(), JsonObject(result))
}

private val JBR17_FLAVOR_DATA: ProductFlavorData = ProductFlavorData("jbr17")

private val JBR17_FLAVOR: JsonElement = jsonEncoder.encodeToJsonElement(ProductFlavorData.serializer(), JBR17_FLAVOR_DATA)

internal fun writeProductInfoJson(targetFile: Path, json: String, context: BuildContext) {
  Files.createDirectories(targetFile.parent)
  Files.writeString(targetFile, json)
  Files.setLastModifiedTime(targetFile, FileTime.from(context.options.buildDateInSeconds, TimeUnit.SECONDS))
}

internal fun generateEmbeddedFrontendLaunchData(
  arch: JvmArchitecture,
  os: OsFamily,
  ideContext: BuildContext,
  vmOptionsFilePath: (BuildContext) -> String
): CustomCommandLaunchData? = ideContext.getEmbeddedFrontendProductContext()?.let { clientContext ->
  CustomCommandLaunchData(
    commands = listOf("thinClient", "thinClient-headless", "installFrontendPlugins"),
    vmOptionsFilePath = vmOptionsFilePath(clientContext),
    bootClassPathJarNames = clientContext.bootClassPathJarNames,
    additionalJvmArguments = clientContext.getAdditionalJvmArguments(os, arch) + getAdditionalEmbeddedClientVmOptions(os, ideContext),
    mainClass = clientContext.ideMainClassName,
    envVarBaseName = "JETBRAINS_CLIENT",
    dataDirectoryName = clientContext.systemSelector,
  )
}

/** The JVM arguments the `ijLight` command adds to those of the frontend it starts. */
internal val IJ_LIGHT_JVM_ARGUMENTS: List<String> = listOf(
  "-Dintellij.platform.product.mode=light_remote",
  "-Dintellij.platform.use.proxies.for.open.services=true",
  "-Didea.vfs.max-file-length-to-cache=0",
  "-Dcom.intellij.openapi.fileTypes.impl.FileTypeDetectionService.allowDetectionByContent=false",
  "-Ddisable.implicit.soft.compatibility.dependencies=true",
)

internal fun generateIjLightLaunchData(
  arch: JvmArchitecture,
  os: OsFamily,
  ideContext: BuildContext,
  vmOptionsFilePath: (BuildContext) -> String,
): CustomCommandLaunchData? {
  val clientContext = ideContext.getEmbeddedFrontendProductContext()
                      ?: ideContext.takeIf { it.productProperties.platformPrefix == "JetBrainsClient" }
                      ?: return null

  return CustomCommandLaunchData(
    commands = listOf("ijLight"),
    vmOptionsFilePath = vmOptionsFilePath(clientContext),
    bootClassPathJarNames = clientContext.bootClassPathJarNames,
    additionalJvmArguments = buildList {
      addAll(clientContext.getAdditionalJvmArguments(os, arch))
      addAll(getAdditionalEmbeddedClientVmOptions(os, ideContext))
      addAll(IJ_LIGHT_JVM_ARGUMENTS)
    },
    mainClass = clientContext.ideMainClassName,
    envVarBaseName = "JETBRAINS_CLIENT",
    dataDirectoryName = clientContext.systemSelector,
  )
}

/**
 * See 'IJI-2228 Publish product-info.json next to installers'.
 *
 * E.g., if [this] is `installer.tag.gz`, returned Path will be `installer.tag.gz.product-info.json`.
 */
internal fun Path.resolveProductInfoJsonSibling(): Path = resolveSibling("${this.fileName}.$PRODUCT_INFO_FILE_NAME")
