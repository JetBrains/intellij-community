// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.text.StringUtilRt
import org.jetbrains.annotations.ApiStatus
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.DistLauncherCopy
import org.jetbrains.intellij.build.DistTemplateFile
import org.jetbrains.intellij.build.DistTemplateValue
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.MacDistributionCustomizer
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.impl.macOS.MachOUuid
import org.jetbrains.intellij.build.impl.productInfo.vmOptionsFileName
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.isLanguageServer
import java.nio.file.Files
import java.nio.file.Path

/**
 * Renders each of [templateFiles] and copies each of [launcherCopies] that serves the product of [context] into [targetDir],
 * the distribution of [os] and [arch]. [macCustomizer] patches the UUID of a macOS launcher copy.
 *
 * The product files action of a split distribution renders and places the same files from the same declarations.
 */
@ApiStatus.Internal
fun copyDeclaredDistFiles(
  templateFiles: List<DistTemplateFile>,
  launcherCopies: List<DistLauncherCopy>,
  targetDir: Path,
  os: OsFamily,
  arch: JvmArchitecture,
  context: BuildContext,
  macCustomizer: MacDistributionCustomizer? = null,
) {
  val bundledModules = context.getBundledPluginModules()
  for (file in templateFiles) {
    if (file.bundledModule == null || file.bundledModule in bundledModules) {
      renderDistTemplateFile(file, targetDir, os, context)
    }
  }
  val copies = launcherCopies.filter { it.bundledModule == null || it.bundledModule in bundledModules }
  if (copies.isEmpty()) {
    return
  }
  val (guiLauncher, license, consoleLauncher) = NativeBinaryDownloader.getLauncher(context, os, arch)
  val launcher = if (os == OsFamily.WINDOWS && consoleLauncher != null) consoleLauncher else guiLauncher
  for (copy in copies) {
    val target = targetDir.resolve(os.binaryName(copy.relativePath))
    copyFile(launcher, target)
    if (os == OsFamily.MACOS && macCustomizer != null) {
      MachOUuid(target, macCustomizer, context).patch()
    }
    copyFile(license, targetDir.resolve(copy.licenseRelativePath))
  }
}

private fun renderDistTemplateFile(file: DistTemplateFile, targetDir: Path, os: OsFamily, context: BuildContext) {
  val text = substituteDistTemplate(
    template = Files.readString(file.template),
    file = file,
    value = { distTemplateValue(it, targetDir, os, context) },
  )
  val target = targetDir.resolve(file.relativePath)
  Files.createDirectories(target.parent)
  Files.writeString(target, text)
}

/**
 * Replaces each placeholder of [file] in [template] with its value, then converts the line ends. A placeholder that the
 * template lacks fails, and so does a placeholder that stays after the replacement.
 */
internal fun substituteDistTemplate(template: String, file: DistTemplateFile, value: (DistTemplateValue) -> String): String {
  var result = template
  for ((name, fact) in file.values) {
    val placeholder = "${file.marker}$name${file.marker}"
    check(result.contains(placeholder)) { "The template ${file.template} has no placeholder $placeholder" }
    result = result.replace(placeholder, value(fact))
  }
  val unsubstituted = Regex("${Regex.escape(file.marker)}.+${Regex.escape(file.marker)}")
  result.splitToSequence('\n').withIndex().firstOrNull { unsubstituted.containsMatchIn(it.value) }?.let { (index, line) ->
    error("The template ${file.template} keeps a placeholder in line ${index + 1}: $line")
  }
  return StringUtilRt.convertLineSeparators(result, file.lineSeparator)
}

private fun distTemplateValue(value: DistTemplateValue, targetDir: Path, os: OsFamily, context: BuildContext): String {
  val properties = context.productProperties
  return when (value) {
    DistTemplateValue.FULL_PRODUCT_NAME -> context.applicationInfo.fullProductName
    DistTemplateValue.BASE_FILE_NAME -> properties.baseFileName
    DistTemplateValue.LAUNCHER_SCRIPT_NAME -> "${properties.baseFileName}.sh"
    DistTemplateValue.SYSTEM_SELECTOR -> context.systemSelector
    DistTemplateValue.PRODUCT_CODE -> context.applicationInfo.productCode
    DistTemplateValue.ENV_VAR_BASE_NAME -> properties.getEnvironmentVariableBaseName(context.applicationInfo)
    DistTemplateValue.DEFAULT_XMX -> {
      val vmOptions = targetDir.resolve("bin").resolve(vmOptionsFileName(os, properties.baseFileName, context.isLanguageServer))
      check(Files.isRegularFile(vmOptions)) { "The vmoptions file $vmOptions must be written before the template files" }
      checkNotNull(Files.readAllLines(vmOptions).firstOrNull { it.startsWith("-Xmx") }) { "-Xmx was not found in $vmOptions" }.trim()
    }
  }
}
