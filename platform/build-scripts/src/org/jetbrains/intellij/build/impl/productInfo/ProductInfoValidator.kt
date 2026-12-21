// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl.productInfo

import com.intellij.platform.buildData.productInfo.ProductInfoData
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildMessages
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.checkArchiveWithDistInstaller
import org.jetbrains.intellij.build.isLanguageServer
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

/**
 * Checks that 'product-info.json' file located in [archiveFile] archive in [pathInArchive] subdirectory is correct.
 */
internal fun validateProductJson(archiveFile: Path, pathInArchive: String, context: BuildContext) {
  val report = checkArchiveWithDistInstaller(
    tool = NativeBinaryDownloader.getDistTool(context, "dist-installer"),
    archive = archiveFile,
    root = pathInArchive,
    productInfoPath = PRODUCT_INFO_FILE_NAME,
    isLanguageServer = context.isLanguageServer,
  )
  val productInfoJson = checkNotNull(report.productInfoJson) {
    "Failed to validate product-info.json: dist-installer check-archive returned no productInfoJson for $archiveFile"
  }
  decodeProductJson(productInfoJson, context)
}

/**
 * Checks that the 'product-info.json' file is correct.
 *
 * @param installationDirectories directories which will be included in the product installation
 */
internal fun validateProductJson(jsonText: String, installationDirectories: List<Path>, context: BuildContext) {
  val productJson = decodeProductJson(jsonText, context)
  val installation = Installation(installationDirectories)
  if (!context.isLanguageServer) {
    installation.checkFileExists(productJson.svgIconPath, description = "svg icon")
  }
  for (item in productJson.launch) {
    val os = item.os
    check(OsFamily.entries.any { it.osName == os }) {
      "Incorrect OS name '${os}' in ${PRODUCT_INFO_FILE_NAME}"
    }
    installation.checkFileExists(item.launcherPath, description = "${os} launcher")
    installation.checkFileExists(item.javaExecutablePath, description = "${os} java executable")
    installation.checkFileExists(item.vmOptionsFilePath, description = "${os} VM options file")
    for (directory in nativeDirectoriesOfLaunch(item, context.isLanguageServer)) {
      installation.checkDirectoryExists(directory, description = "${os} native library directory")
    }
  }
}

/**
 * Checks [jsonText] against the schema of `product-info.json`, and decodes it. The function checks no path of the file.
 */
internal fun decodeProductJson(jsonText: String, context: BuildContext): ProductInfoData {
  val schemaPath = context.paths.communityHomeDir.resolve("platform/buildData/resources/product-info.schema.json")
  verifyJsonBySchema(jsonText, schemaPath, context.messages)
  return jsonEncoder.decodeFromString<ProductInfoData>(jsonText)
}

/**
 * The JVM arguments whose value is a directory of native files. The library reads the directory at run time and has
 * no other copy of the files, so the installation must hold it. See `renderAdditionalJvmArguments`.
 */
private val NATIVE_DIRECTORY_ARGUMENTS = listOf("jna.boot.library.path", "pty4j.preferred.native.folder", "skiko.library.path")

/**
 * Maps the home macro of a JVM argument to the installation directory relative to the directory of `product-info.json`.
 * On macOS, the launcher replaces `$APP_PACKAGE/Contents` with the IDE home.
 * An IDE keeps `product-info.json` in `Contents/Resources/`, so the IDE home is its parent directory.
 * A language server keeps `product-info.json` in the IDE home.
 */
private fun homeMacros(isLanguageServer: Boolean): List<Pair<String, String>> = listOf(
  $$"$APP_PACKAGE/Contents/" to if (isLanguageServer) "" else "../",
  $$"$APP_PACKAGE/" to "",
  $$"$IDE_HOME/" to "",
  "%IDE_HOME%/" to "",
)

/**
 * Returns the directories that the native-library JVM arguments of [launch] and its custom commands name, relative to
 * the directory of `product-info.json`. Fails on an argument without a known home macro.
 */
@ApiStatus.Internal
fun nativeDirectoriesOfLaunch(launch: ProductInfoLaunchData, isLanguageServer: Boolean = false): List<String> {
  val homeMacros = homeMacros(isLanguageServer)
  val arguments = launch.additionalJvmArguments.asSequence() + launch.customCommands.asSequence().flatMap { it.additionalJvmArguments }
  return arguments.mapNotNull { nativeDirectoryOfArgument(it, homeMacros) }.distinct().toList()
}

private fun nativeDirectoryOfArgument(argument: String, homeMacros: List<Pair<String, String>>): String? {
  val prefix = NATIVE_DIRECTORY_ARGUMENTS.map { "-D$it=" }.firstOrNull { argument.startsWith(it) } ?: return null
  val value = argument.substring(prefix.length)
  val (macro, home) = homeMacros.firstOrNull { value.startsWith(it.first) }
                      ?: throw RuntimeException("The JVM argument '$argument' in $PRODUCT_INFO_FILE_NAME has no home macro, so the directory cannot be checked")
  return home + value.substring(macro.length)
}

/** The unpacked directories of a product installation. */
private class Installation(private val directories: List<Path>) {
  fun checkFileExists(path: String?, description: String) {
    if (path == null) {
      return
    }
    if (directories.none { Files.exists(it.resolve(path)) }) {
      fail(path, description)
    }
  }

  fun checkDirectoryExists(path: String, description: String) {
    if (directories.none { Files.isDirectory(it.resolve(path)) }) {
      fail(path, description)
    }
  }

  private fun fail(path: String, description: String): Nothing {
    throw RuntimeException(
      "Incorrect path to ${description} '${path}' in product-info.json:" +
      " the specified file doesn't exist in directories ${directories}"
    )
  }
}

private val jsonSchemaRegistry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7)

/** Compiled once per schema file. `SchemaRegistry.validate` would parse the schema again on every call. */
private val jsonSchemas = ConcurrentHashMap<Path, Schema>()

private fun verifyJsonBySchema(jsonData: String, jsonSchemaFile: Path, messages: BuildMessages) {
  val schema = jsonSchemas.computeIfAbsent(jsonSchemaFile) { jsonSchemaRegistry.getSchema(Files.readString(it)) }
  val errors = schema.validate(jsonData, InputFormat.JSON)
  if (!errors.isEmpty()) {
    messages.logErrorAndThrow("Unable to validate JSON against ${jsonSchemaFile}:\n${errors.joinToString("\n")}\nfile content:\n${jsonData}")
  }
}
