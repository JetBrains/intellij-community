// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import com.intellij.openapi.util.io.NioFiles
import com.intellij.platform.buildData.productInfo.ProductInfoLaunchData
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.BuildContext
import org.jetbrains.intellij.build.BuildOptions
import org.jetbrains.intellij.build.JvmArchitecture
import org.jetbrains.intellij.build.LibcImpl
import org.jetbrains.intellij.build.LinuxDistributionCustomizer
import org.jetbrains.intellij.build.LinuxLibcImpl
import org.jetbrains.intellij.build.NativeBinaryDownloader
import org.jetbrains.intellij.build.OsFamily
import org.jetbrains.intellij.build.add64IfNeeded
import org.jetbrains.intellij.build.executeStep
import org.jetbrains.intellij.build.impl.OsSpecificDistributionBuilder.Companion.suffix
import org.jetbrains.intellij.build.impl.client.getAdditionalEmbeddedClientVmOptions
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.jetbrains.intellij.build.impl.productInfo.generateEmbeddedFrontendLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateIjLightLaunchData
import org.jetbrains.intellij.build.impl.productInfo.generateProductInfoJson
import org.jetbrains.intellij.build.impl.productInfo.resolveProductInfoJsonSibling
import org.jetbrains.intellij.build.impl.productInfo.decodeProductJson
import org.jetbrains.intellij.build.impl.productInfo.validateProductJson
import org.jetbrains.intellij.build.impl.productInfo.writeProductInfoJson
import org.jetbrains.intellij.build.impl.qodana.generateQodanaLaunchData
import org.jetbrains.intellij.build.impl.stdioMcpRunner.generateStdioMcpRunnerLaunchData
import org.jetbrains.intellij.build.impl.support.canBuildRepairUtilityBinaries
import org.jetbrains.intellij.build.impl.support.generateInstallationIntegrityManifest
import org.jetbrains.intellij.build.io.copyFile
import org.jetbrains.intellij.build.io.moveFileToDir
import org.jetbrains.intellij.build.io.runProcess
import org.jetbrains.intellij.build.io.substituteTemplatePlaceholders
import org.jetbrains.intellij.build.isLanguageServer
import org.jetbrains.intellij.build.isWindows
import org.jetbrains.intellij.build.telemetry.TraceManager.spanBuilder
import org.jetbrains.intellij.build.telemetry.use
import org.jetbrains.intellij.build.withPermit
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.concurrent.Semaphore
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.name
import kotlin.time.Duration.Companion.minutes

private const val EXECUTABLE_TEMPLATE_NAME = "executable-template.sh"
private const val NO_RUNTIME_SUFFIX = "-no-jbr"

private val BuildSnapSemaphore = Semaphore(Integer.getInteger("intellij.build.unix.snaps.concurrency", 1))

class LinuxDistributionBuilder(
  private val customizer: LinuxDistributionCustomizer,
  private val ideaProperties: CharSequence?,
  override val targetLibcImpl: LinuxLibcImpl,
  private val context: BuildContext,
) : OsSpecificDistributionBuilder {
  private val iconPngPath = locateIconForLinuxLauncher(customizer, context)

  override val targetOs: OsFamily
    get() = OsFamily.LINUX

  override fun copyNativeBinFiles(binDir: Path, arch: JvmArchitecture): List<Path> {
    return nativeBinFiles(context.paths.communityHomeDir, OsFamily.LINUX, arch).map { copyNativeBinFileToDir(it, binDir) }
  }

  override fun copyFilesForOsDistribution(targetPath: Path, arch: JvmArchitecture) {
    spanBuilder("copy files for os distribution")
      .setAttribute("os", targetOs.osName)
      .setAttribute("arch", arch.name)
      .setAttribute("targetLibcImpl", targetLibcImpl.name).use {
      val distBinDir = targetPath.resolve("bin").createDirectories()
      writeVmOptions(distBinDir)

      context.executeStep(spanBuilder("copy product bin files"), BuildOptions.PRODUCT_BIN_DIR_STEP) {
        copyNativeBinFiles(distBinDir, arch)

        context.getEmbeddedFrontendProductContext()?.let { clientContext ->
          writeLinuxVmOptions(distBinDir, clientContext)
          generateLauncherScript(
            distBinDir, arch, getAdditionalEmbeddedClientVmOptions(OsFamily.LINUX, context), targetLibcImpl, clientContext
          )
        }
        generateScripts(distBinDir, arch, targetLibcImpl, context)
      }
      copyDeclaredOsSpecificFiles(targetPath, arch, context.distributionState().platformLayout, context)
      addNativeLauncher(distBinDir, targetPath, arch, context)
      generateBuildTxt(targetPath, context)
      copyDistFiles(targetPath, OsFamily.LINUX, arch, targetLibcImpl, context)

      //todo converting line separators to unix-style make sense only when building Linux distributions under Windows on a local machine;
      // for real installers we need to checkout all text files with 'lf' separators anyway
      Files.writeString(distBinDir.resolve(PROPERTIES_FILE_NAME), osIdeaProperties(OsFamily.LINUX, ideaProperties!!, context.isLanguageServer, emptyMap()))

      if (iconPngPath != null) {
        Files.copy(iconPngPath, distBinDir.resolve("${context.productProperties.baseFileName}.png"), StandardCopyOption.REPLACE_EXISTING)
      }
      generateReadme(targetPath)
      generateVersionMarker(targetPath, context)
      customizer.copyAdditionalFiles(targetPath, arch, context)
    }
  }

  override fun buildArtifacts(osAndArchSpecificDistPath: Path, arch: JvmArchitecture) {
    copyFilesForOsDistribution(osAndArchSpecificDistPath, arch)
    setLastModifiedTime(osAndArchSpecificDistPath, context)
    val targetLibcImpl = this.targetLibcImpl
    val executableFileMatchers = generateExecutableFilesMatchers(includeRuntime = true, arch, targetLibcImpl).keys
    updateExecutablePermissions(osAndArchSpecificDistPath, executableFileMatchers)
    context.executeStep(
      spanBuilder("Build Linux artifacts").setAttribute("arch", arch.name).setAttribute("targetLibcImpl", targetLibcImpl.name),
      BuildOptions.LINUX_ARTIFACTS_STEP
    ) {
      if (customizer.buildArtifactWithoutRuntime) {
        fork("Build Linux $arch .tar.gz without bundled Runtime") {
          context.executeStep(
            spanBuilder("Build Linux .tar.gz without bundled Runtime")
              .setAttribute("arch", arch.name)
              .setAttribute("targetLibcImpl", targetLibcImpl.name)
              .setAttribute("runtimeDir", ""),
            BuildOptions.LINUX_TAR_GZ_WITHOUT_BUNDLED_RUNTIME_STEP
          ) { span ->
            if (context.options.buildStepsToSkip.contains("${BuildOptions.LINUX_TAR_GZ_WITHOUT_BUNDLED_RUNTIME_STEP}_${arch.name}")) {
              span.addEvent("skip")
            }
            else {
              createChecksumAndGpgSignFiles(
                context = context,
                buildArtifact = {
                  buildTarGz(arch, runtimeDir = null, osAndArchSpecificDistPath, NO_RUNTIME_SUFFIX + suffix(arch, targetLibcImpl))
                })
            }
          }
        }
      }

      val runtimeDir = stageRuntimeWithoutExcludedPaths(
        runtimeDir = context.bundledRuntime.extract(OsFamily.LINUX, arch, targetLibcImpl),
        excludedRuntimePaths = context.productProperties.excludedRuntimePaths,
        tempDir = context.paths.tempDir,
      )
      updateExecutablePermissions(runtimeDir, executableFileMatchers)
      val tarGzPath: Path? = context.executeStep(
        spanBuilder("Build Linux .tar.gz with bundled Runtime")
          .setAttribute("arch", arch.name)
          .setAttribute("targetLibcImpl", targetLibcImpl.name)
          .setAttribute("runtimeDir", runtimeDir.toString()),
        "linux_tar_gz_${arch.name}"
      ) { _ ->
        val suffix = suffix(arch, targetLibcImpl)
        createChecksumAndGpgSignFiles(context) {
          buildTarGz(arch, runtimeDir, osAndArchSpecificDistPath, suffix)
        }
      }

      if (targetLibcImpl != LinuxLibcImpl.MUSL) {
        fork("build Snap package") {
          buildSnapPackage(tarGzPath, arch, targetLibcImpl)
        }
      }

      if (tarGzPath != null) {
        bundleRepairUtility(tarGzPath, arch)
      }
    }
  }

  /**
   * Publishes [archive], the `.tar.gz` of a Bazel installer export with the runtime, as the `.tar.gz` of [buildArtifacts]: under
   * the same name, with `product-info.json` of [export] beside it, the signed checksums, the snaps and the repair utility manifest.
   * [export] is the Bazel export home directory (no separate staged home is needed).
   *
   * Bazel writes the archive with the modes and the links of the export, see `ide_linux_archive` of `build/ide_installers.bzl`.
   * The validation action `dist check-linux-archive` of the rule checks the root directory, compares the archive with the export
   * and checks the paths of its `product-info.json`. The rule takes the root directory name from the generated plan, which
   * [rootDirectoryName] of the customizer states. This method checks `product-info.json` against its schema and its build
   * number against the build number of the build, so the root directory of the archive is [rootDirectoryName]. The archive keeps every runtime file, see [buildDistributionsFromBazelDist].
   */
  fun publishBazelArchive(archive: Path, export: Path, arch: JvmArchitecture) {
    check(!customizer.buildArtifactWithoutRuntime) { "A Bazel installer export gives no Linux .tar.gz without the runtime" }
    context.executeStep(
      spanBuilder("Build Linux artifacts").setAttribute("arch", arch.name).setAttribute("targetLibcImpl", targetLibcImpl.name),
      BuildOptions.LINUX_ARTIFACTS_STEP
    ) {
      val tarGzPath = context.executeStep(
        spanBuilder("publish the Linux .tar.gz of the Bazel export").setAttribute("arch", arch.name).setAttribute("archive", "$archive"),
        "linux_tar_gz_${arch.name}"
      ) { _ ->
        createChecksumAndGpgSignFiles(context) {
          val tarPath = context.paths.artifactDir.resolve(context.productProperties.getBaseArtifactName(context) + suffix(arch, targetLibcImpl) + ".tar.gz")
          Files.createDirectories(tarPath.parent)
          Files.copy(archive, tarPath, StandardCopyOption.REPLACE_EXISTING)
          val tarProductInfoJsonPath = tarPath.resolveProductInfoJsonSibling()
          copyFile(export.resolve(PRODUCT_INFO_FILE_NAME), tarProductInfoJsonPath)
          val exportBuildNumber = decodeProductJson(Files.readString(tarProductInfoJsonPath), context).buildNumber
          check(exportBuildNumber == context.buildNumber) {
            "The export of $archive has the build number $exportBuildNumber, and the build has ${context.buildNumber}. " +
            "Pass the same build number to the build scripts and to Bazel (--ide_build_number)."
          }
          context.notifyArtifactBuilt(tarProductInfoJsonPath)
          context.notifyArtifactBuilt(tarPath)
          tarPath
        }
      }

      if (targetLibcImpl != LinuxLibcImpl.MUSL) {
        fork("build Snap package") {
          buildSnapPackage(tarGzPath, arch, targetLibcImpl)
        }
      }

      if (tarGzPath != null) {
        bundleRepairUtilityFromExport(export, arch)
      }
    }
  }

  private fun bundleRepairUtility(tarGzPath: Path, arch: JvmArchitecture) {
    context.executeStep(spanBuilder("bundle repair utility"), BuildOptions.REPAIR_UTILITY_BUNDLE_STEP) {
      if (!canBuildRepairUtilityBinaries(context)) {
        return@executeStep
      }
      val tempTar = Files.createTempDirectory(context.paths.tempDir, "tar-")
      try {
        unTar(tarGzPath, tempTar)
        generateInstallationIntegrityManifest(unpackedDistribution = tempTar.resolve(rootDirectoryName), OsFamily.LINUX, arch, context)
      }
      finally {
        NioFiles.deleteRecursively(tempTar)
      }
    }
  }

  private fun bundleRepairUtilityFromExport(export: Path, arch: JvmArchitecture) {
    context.executeStep(spanBuilder("bundle repair utility"), BuildOptions.REPAIR_UTILITY_BUNDLE_STEP) {
      if (!canBuildRepairUtilityBinaries(context)) {
        return@executeStep
      }
      val tempDir = Files.createTempDirectory(context.paths.tempDir, "linux-export-manifest-")
      try {
        copyExportWithoutDevMetadata(export, tempDir)
        generateInstallationIntegrityManifest(unpackedDistribution = tempDir, OsFamily.LINUX, arch, context)
      }
      finally {
        NioFiles.deleteRecursively(tempDir)
      }
    }
  }

  private fun copyExportWithoutDevMetadata(export: Path, targetDir: Path) {
    val skippedRootFiles = setOf("core-classpath.txt", "fingerprint.txt")
    Files.walk(export).use { stream ->
      for (source in stream) {
        if (source == export) continue
        val relative = export.relativize(source)
        if (relative.nameCount == 1 && relative.toString() in skippedRootFiles) {
          continue
        }
        val destination = targetDir.resolve(relative)
        when {
          Files.isSymbolicLink(source) -> {
            Files.createDirectories(destination.parent)
            Files.createSymbolicLink(destination, Files.readSymbolicLink(source))
          }
          Files.isDirectory(source) -> {
            Files.createDirectories(destination)
          }
          else -> {
            Files.createDirectories(destination.parent)
            try {
              Files.createLink(destination, source)
            }
            catch (_: Exception) {
              Files.copy(source, destination, StandardCopyOption.COPY_ATTRIBUTES)
            }
          }
        }
      }
    }
  }

  override fun writeProductInfoFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean): Path {
    return writeProductJsonFile(targetDir, arch, withRuntime)
  }

  override fun writeVmOptions(distBinDir: Path): Path = writeLinuxVmOptions(distBinDir, context)

  override fun writeEmbeddedFrontendVmOptions(distBinDir: Path): Path? {
    return context.getEmbeddedFrontendProductContext()?.let { writeLinuxVmOptions(distBinDir, it) }
  }

  private fun generateReadme(unixDistPath: Path) {
    if (context.isLanguageServer) return
    val fullName = context.applicationInfo.fullProductName
    val sourceFile = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/linux/Install-Linux-tar.txt")
    val targetFile = unixDistPath.resolve("Install-Linux-tar.txt")
    substituteTemplatePlaceholders(
      inputFile = sourceFile,
      outputFile = targetFile,
      placeholder = "@@",
      values = listOf(
        "product_full" to fullName,
        "product" to context.productProperties.baseFileName,
        "product_vendor" to context.applicationInfo.shortCompanyName,
        "system_selector" to context.systemSelector
      ),
      convertToUnixLineEndings = true,
    )
  }

  override fun generateExecutableFilesPatterns(includeRuntime: Boolean, arch: JvmArchitecture, libc: LibcImpl): Sequence<String> {
    val base = customizer.generateExecutableFilesPatterns(includeRuntime, arch, libc, context)
    val pluginPatterns = collectPluginExecutablePatterns(context, OsFamily.LINUX, arch, libc)
    return base + pluginPatterns
  }

  private val rootDirectoryName: String
    get() = customizer.getRootDirectoryName(context.applicationInfo, context.buildNumber)

  private val launcherFileName: String
    get() = context.productProperties.baseFileName

  private fun buildTarGz(arch: JvmArchitecture, runtimeDir: Path?, unixDistPath: Path, suffix: String): Path {
    val tarRoot = rootDirectoryName
    val tarName = context.productProperties.getBaseArtifactName(context) + suffix + ".tar.gz"
    val tarPath = context.paths.artifactDir.resolve(tarName)
    val tarProductInfoJsonPath = tarPath.resolveProductInfoJsonSibling()
    val dirs = mutableListOf(context.paths.distAllDir, unixDistPath)

    if (runtimeDir != null) {
      dirs.add(runtimeDir)
      val javaExecutablePath = "jbr/bin/java"
      check(Files.exists(runtimeDir.resolve(javaExecutablePath))) { "$javaExecutablePath was not found under $runtimeDir" }
    }

    val productJsonDir = context.paths.tempDir.resolve("linux.dist.product-info.json${suffix}")
    val productJsonFile = writeProductJsonFile(productJsonDir, arch, withRuntime = runtimeDir != null)
    dirs.add(productJsonDir)

    spanBuilder("build Linux tar.gz")
      .setAttribute("runtimeDir", runtimeDir?.toString() ?: "")
      .setAttribute("targetLibcImpl", targetLibcImpl.name)
      .use {
        val executableFileMatchers = generateExecutableFilesMatchers(includeRuntime = runtimeDir != null, arch, targetLibcImpl).keys
        tar(tarPath, tarRoot, dirs, executableFileMatchers, context.options.buildDateInSeconds)
        validateProductJson(tarPath, tarRoot, context)
        copyFile(productJsonFile, tarProductInfoJsonPath)
        context.notifyArtifactBuilt(tarProductInfoJsonPath)
        context.notifyArtifactBuilt(tarPath)
        checkExecutablePermissions(distribution = tarPath, root = rootDirectoryName, includeRuntime = runtimeDir != null, arch, targetLibcImpl, context)
      }
    return tarPath
  }

  private val snapVersion: String by lazy {
    val appInfo = context.applicationInfo
    val versionSuffix = appInfo.versionSuffix?.replace(' ', '-') ?: ""
    "${appInfo.majorVersion}.${appInfo.minorVersion}${if (versionSuffix.isEmpty()) "" else "-${versionSuffix}"}"
  }

  private fun getSnapArtifactName(snapName: String, arch: JvmArchitecture): String = "${snapName}_${snapVersion}_${getSnapArchName(arch)}.snap"

  /**
   * Packs each snap of [customizer] from [tarGzPath], the Linux `.tar.gz` with the bundled runtime.
   *
   * The `.tar.gz` holds the executable bits of the patterns, so the snap does not read the disk modes of the distribution
   * directories.
   */
  private fun buildSnapPackage(tarGzPath: Path?, arch: JvmArchitecture, targetLibcImpl: LinuxLibcImpl) {
    if (!context.options.buildUnixSnaps || customizer.snaps.isEmpty()) {
      Span.current().addEvent("Linux .snap package build is disabled, or the product has no snap")
      return
    }
    checkNotNull(tarGzPath) {
      "A Linux .snap package is built from the .tar.gz with the bundled runtime, but the build skips the step 'linux_tar_gz_${arch.name}'"
    }
    customizer.snaps.forEach { (val name, val description) ->
      buildSnapPackage(name, description, tarGzPath, arch, targetLibcImpl)
    }
  }

  private fun buildSnapPackage(
    snapName: String,
    snapDescription: String,
    tarGzPath: Path,
    arch: JvmArchitecture,
    targetLibcImpl: LinuxLibcImpl,
  ) = BuildSnapSemaphore.withPermit {
    val architecture = getSnapArchName(arch)
    val snapDir = context.paths.buildOutputDir.resolve("dist.snap.$snapName.$architecture")
    val snapArtifactName = getSnapArtifactName(snapName, arch)
    spanBuilder("build Linux .snap package")
      .setAttribute("snapName", snapName)
      .setAttribute("arch", arch.name)
      .use { span ->
        check(!isWindows) {
          ".snap package cannot be built on Windows"
        }
        check(Docker.isAvailable) { "Docker is required to build .snap package" }
        requireNotNull(iconPngPath) { "'iconPngPath' not set" }

        span.addEvent("prepare files")
        val appInfo = context.applicationInfo
        val productName = appInfo.productNameWithEdition
        substituteTemplatePlaceholders(
          inputFile = context.paths.communityHomeDir.resolve("platform/platform-resources/src/entry.desktop"),
          outputFile = snapDir.resolve("$snapName.desktop"),
          placeholder = "$",
          values = listOf(
            "NAME" to productName,
            "ICON" to $$"${SNAP}/bin/$${context.productProperties.baseFileName}.png",
            "SCRIPT" to snapName,
            "COMMENT" to (appInfo.motto ?: ""),
            "WM_CLASS" to getLinuxFrameClass(context)
          )
        )
        copyFile(iconPngPath, snapDir.resolve("$snapName.png"))
        val snapcraftTemplate = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/linux/snap/snapcraft-template.yaml")
        val snapcraftConfig = snapDir.resolve("snapcraft.yaml")
        substituteTemplatePlaceholders(
          inputFile = snapcraftTemplate,
          outputFile = snapcraftConfig,
          placeholder = "$",
          values = listOf(
            "NAME" to snapName,
            "VERSION" to snapVersion,
            "SUMMARY" to productName,
            "DESCRIPTION" to snapDescription,
            "GRADE" to if (appInfo.isEAP) "devel" else "stable",
            "LAUNCHER" to "bin/${launcherFileName}"
          )
        )
        context.messages.info(
          """
          |# <${snapcraftConfig.name}>
          |${Files.readString(snapcraftConfig)}
          |# </${snapcraftConfig.name}>
        """.trimMargin()
        )
        val resultDir = snapDir.resolve("result")
        Files.createDirectories(resultDir)

        span.addEvent("build package")
        runProcess(
          args = listOf(
            "docker", "run", "--rm",
            "--volume=$snapcraftConfig:/build/snapcraft.yaml:ro",
            "--volume=$snapDir/$snapName.desktop:/build/snap/gui/$snapName.desktop:ro",
            "--volume=$snapDir/$snapName.png:/build/prime/meta/gui/icon.png:ro",
            "--volume=$snapDir/result:/build/result",
            "--volume=$tarGzPath:/build/dist.tar.gz:ro",
            "--workdir=/build",
            context.options.snapDockerImage,
            "snapcraft",
            "snap",
            "--build-for=$architecture",
            "-o", "result/$snapArtifactName"
          ),
          workingDir = snapDir,
          timeout = context.options.snapDockerBuildTimeoutMin.minutes,
        )

        val snapArtifactPath = moveFileToDir(resultDir.resolve(snapArtifactName), context.paths.artifactDir)
        context.notifyArtifactBuilt(snapArtifactPath)
        checkExecutablePermissions(distribution = snapArtifactPath, root = "", includeRuntime = true, arch, targetLibcImpl, context)

        createChecksumAndGpgSignFiles(context) {
          snapArtifactPath
        }

        val snapProductInfoJsonPath = snapArtifactPath.resolveProductInfoJsonSibling()
        copyFile(tarGzPath.resolveProductInfoJsonSibling(), snapProductInfoJsonPath)
        context.notifyArtifactBuilt(snapProductInfoJsonPath)
      }
  }

  override fun distributionFilesBuilt(arch: JvmArchitecture): List<Path> {
    val archSuffix = suffix(arch, targetLibcImpl)
    return sequenceOf("${archSuffix}.tar.gz", "${NO_RUNTIME_SUFFIX}${archSuffix}.tar.gz")
      .map { suffix -> context.productProperties.getBaseArtifactName(context) + suffix }
      .plus(customizer.snaps.asSequence().map { getSnapArtifactName(it.name, arch) })
      .map(context.paths.artifactDir::resolve)
      .filter { it.exists() }
      .toList()
  }

  override fun isRuntimeBundled(file: Path): Boolean = !file.name.contains(NO_RUNTIME_SUFFIX)

  private fun writeProductJsonFile(targetDir: Path, arch: JvmArchitecture, withRuntime: Boolean): Path {
    val json = generateProductInfoJson(
      relativePathToBin = "bin",
      builtinModules = context.builtinModules(),
      launch = listOf(
        ProductInfoLaunchData.create(
          OsFamily.LINUX.osName,
          arch.dirName,
          launcherPath = "bin/${launcherFileName}",
          javaExecutablePath = if (withRuntime) "jbr/bin/java" else null,
          vmOptionsFilePath = "bin/${context.add64IfNeeded(context.productProperties.baseFileName)}.vmoptions",
          bootClassPathJarNames = context.bootClassPathJarNames,
          additionalJvmArguments = context.getAdditionalJvmArguments(OsFamily.LINUX, arch),
          mainClass = context.ideMainClassName,
          stdioRedirectArg = context.productProperties.stdioRedirectArg,
          startupWmClass = getLinuxFrameClass(context),
          customCommands = run {
            if (context.productProperties.launcherCustomCommands) {
              val vmOptionsFilePath: (BuildContext) -> String = {
                "bin/${it.add64IfNeeded(it.productProperties.baseFileName)}.vmoptions"
              }
              listOfNotNull(
                generateEmbeddedFrontendLaunchData(arch, OsFamily.LINUX, context, vmOptionsFilePath),
                generateIjLightLaunchData(arch, OsFamily.LINUX, context, vmOptionsFilePath),
                generateQodanaLaunchData(context, arch, OsFamily.LINUX),
                generateStdioMcpRunnerLaunchData(context, OsFamily.LINUX)
              )
            }
            else emptyList()
          }
        )
      ),
      context
    )
    val file = targetDir.resolve(PRODUCT_INFO_FILE_NAME)
    writeProductInfoJson(file, json, context)
    return file
  }

  private fun generateVersionMarker(unixDistPath: Path, context: BuildContext) {
    val targetDir = unixDistPath.resolve("lib")
    Files.createDirectories(targetDir)
    Files.writeString(targetDir.resolve("build-marker-${context.fullBuildNumber}"), context.fullBuildNumber)
  }

  private fun generateScripts(distBinDir: Path, arch: JvmArchitecture, targetLibcImpl: LinuxLibcImpl, context: BuildContext) {
    Files.createDirectories(distBinDir)

    val sourceScriptDir = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/linux/scripts")
    Files.newDirectoryStream(sourceScriptDir).use {
      for (file in it) {
        val fileName = file.fileName.toString()
        if (fileName != EXECUTABLE_TEMPLATE_NAME) {
          copyScript(file, distBinDir.resolve(fileName), additionalTemplateValues = emptyList(), context)
        }
      }
    }

    copyInspectScript(context, distBinDir)

    generateLauncherScript(distBinDir, arch, nonCustomizableJvmArgs = emptyList(), targetLibcImpl, context)
  }

  private fun addNativeLauncher(distBinDir: Path, targetPath: Path, arch: JvmArchitecture, context: BuildContext) {
    val (execPath, licensePath) = NativeBinaryDownloader.getLauncher(context, OsFamily.LINUX, arch)
    copyFile(execPath, distBinDir.resolve(context.productProperties.baseFileName))
    copyFile(licensePath, targetPath.resolve("license/launcher-third-party-libraries.html"))
  }

  private fun generateLauncherScript(distBinDir: Path, arch: JvmArchitecture, nonCustomizableJvmArgs: List<String>, targetLibcImpl: LinuxLibcImpl, context: BuildContext) {
    val vmOptionsPath = distBinDir.resolve("${context.add64IfNeeded(context.productProperties.baseFileName)}.vmoptions")

    val defaultXmxParameter = try {
      Files.readAllLines(vmOptionsPath).firstOrNull { it.startsWith("-Xmx") }
      ?: throw IllegalStateException("-Xmx was not found in '$vmOptionsPath'")
    }
    catch (e: NoSuchFileException) {
      throw IllegalStateException("File '$vmOptionsPath' should be already generated at this point", e)
    }

    val classPathJars = context.bootClassPathJarNames
    var classPath = $$"CLASS_PATH=\"$IDE_HOME/lib/$${classPathJars[0]}\""
    for (i in 1 until classPathJars.size) {
      classPath += $$"\nCLASS_PATH=\"$CLASS_PATH:$IDE_HOME/lib/$${classPathJars[i]}\""
    }

    val additionalJvmArguments = mutableListOf<String>()
    // https://youtrack.jetbrains.com/issue/IDEA-304440
    // "-Djdk.lang.Process.launchMechanism=vfork"
    if (targetLibcImpl == LinuxLibcImpl.MUSL) {
      additionalJvmArguments.add("-Djdk.lang.Process.launchMechanism=vfork")
    }
    additionalJvmArguments.addAll(context.getAdditionalJvmArguments(OsFamily.LINUX, arch, isScript = true) + nonCustomizableJvmArgs)

    val additionalTemplateValues = listOf(
      Pair("vm_options", context.productProperties.baseFileName),
      Pair("system_selector", context.systemSelector),
      Pair("ide_jvm_args", additionalJvmArguments.joinToString(separator = " ")),
      Pair("ide_default_xmx", defaultXmxParameter.trim()),
      Pair("class_path", classPath),
      Pair("main_class_name", context.ideMainClassName),
    )

    val template = context.paths.communityHomeDir.resolve("platform/build-scripts/resources/linux/scripts/${EXECUTABLE_TEMPLATE_NAME}")
    val targetFile = distBinDir.resolve("${context.productProperties.baseFileName}.sh")
    copyScript(template, targetFile, additionalTemplateValues, context)
  }

  private fun copyScript(sourceFile: Path, targetFile: Path, additionalTemplateValues: List<Pair<String, String>>, context: BuildContext) {
    // Until CR (\r) will be removed from the repository checkout, we need to filter it out from Unix-style scripts
    // https://youtrack.jetbrains.com/issue/IJI-526/Force-git-to-use-LF-line-endings-in-working-copy-of-via-gitattri
    substituteTemplatePlaceholders(
      inputFile = sourceFile,
      outputFile = targetFile,
      placeholder = "__",
      values = listOf(
        Pair("product_full", context.applicationInfo.fullProductName),
        Pair("product_uc", context.productProperties.getEnvironmentVariableBaseName(context.applicationInfo)),
        Pair("product_vendor", context.applicationInfo.shortCompanyName),
        Pair("product_code", context.applicationInfo.productCode),
        Pair("script_name", "${context.productProperties.baseFileName}.sh"),
      ) + additionalTemplateValues,
      mustUseAllPlaceholders = false,
      convertToUnixLineEndings = true,
    )
  }

  private fun writeLinuxVmOptions(distBinDir: Path, context: BuildContext): Path {
    val vmOptionsFile = distBinDir.resolve("${context.add64IfNeeded(context.productProperties.baseFileName)}.vmoptions")
    val vmOptions = generateVmOptions(context, extra = osVmOptions(OsFamily.LINUX, context.productProperties.platformPrefix))
    writeVmOptions(vmOptionsFile, vmOptions, separator = "\n")
    return vmOptionsFile
  }

  private fun suffix(arch: JvmArchitecture, targetLibcImpl: LinuxLibcImpl): String = suffix(arch) + if (targetLibcImpl == LinuxLibcImpl.MUSL) "-musl" else ""

  private fun getSnapArchName(arch: JvmArchitecture) = when (arch) {
    JvmArchitecture.x64 -> "amd64"
    JvmArchitecture.aarch64 -> "arm64"
  }
}
