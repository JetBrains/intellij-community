package com.intellij.tools.build.bazel.ijPluginPackager

import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.pluginSystem.parser.impl.elements.ContentModuleElement
import com.intellij.platform.pluginSystem.parser.impl.elements.ModuleLoadingRuleValue
import com.intellij.platform.pluginSystem.parser.impl.parseContentAndXIncludes
import io.opentelemetry.api.trace.Tracer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import org.jdom.Element
import org.jetbrains.bazel.jvm.WorkRequest
import org.jetbrains.bazel.jvm.WorkRequestExecutor
import org.jetbrains.bazel.jvm.WorkRequestReaderWithoutDigest
import org.jetbrains.bazel.jvm.processRequests
import org.jetbrains.intellij.build.io.readEntryFromZip
import java.io.Writer
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.pathString
import kotlin.io.path.readText

/**
 * Builds a plugin distribution from JARs of its modules.
 *
 * Runs as a Bazel persistent worker started by the `ij_plugin` rule (`ij_plugin.bzl`); the arguments of a work request are passed in
 * a params file specified as the only `--flagfile=path` argument. There is no standalone mode: without `--persistent_worker` the process
 * reports an error and exits, so it cannot be run via `bazel run`.
 *
 * The first argument is the path to the output directory where the distribution should be generated.
 * Other arguments are:
 * * `--descriptor_module module_name:path_to_jar[,path_to_jar...]` (mandatory): specifies the name of a JPS module containing the plugin descriptor and path to its JAR file;
 *   the first path contains the plugin descriptor, each additional path is a module-level library JAR, which is packed as a separate JAR in
 *   the `lib` directory;
 * * `--content_module module_name:path_to_jar[,path_to_jar...]`: includes a plugin content module in the distribution; the first path contains the module XML descriptor, if
 *   additional paths are specified, they are packed together with the content module;
 *   Specify each module only once.
 * * `--skip_unresolved_optional_modules` (takes no value): skips a content module with the `optional` or `on-demand` loading rule if no
 *   `--content_module` argument specifies it; the module is also removed from `plugin.xml`. Without this option, such a module causes an error;
 * * `--non_classpath_data relative_output_path:mode:input_path`: copies a file or directory to the relative path in the plugin distribution;
 *   `mode` is the octal mode of the copied file, or of each regular file of the copied directory, for example `0644`;
 * * `--non_classpath_archive relative_output_path:strip_components:input_path`: extracts the entries of a TAR archive to the relative path
 *   in the plugin distribution; `strip_components` is the number of leading path components to remove from each entry. The mode of
 *   each extracted file comes from its entry, see [extractNonClasspathArchives];
 * * `--renamed_library_entry module_name:source_path:target_path:path_to_jar[,path_to_jar...]`: gives the entry `source_path` of the
 *   specified library JARs of the module the path `target_path` in the output JAR; the `packed_deps_entry_renaming` attribute of
 *   `ij_plugin_module` gives these arguments. The packager reports an error if none of the JARs contains `source_path`;
 * * `--skipped_library_entry module_name:source_path:path_to_jar[,path_to_jar...]`: does not pack the entry `source_path` of the specified
 *   library JARs of the module. If `source_path` ends with `/`, the packager does not pack any entry under that directory. The packager
 *   reports an error if none of the JARs contains `source_path`, or an entry under it;
 * * `--packed_modules path`: enables generation of the `packed-modules.yaml` file, which names each jar in the distribution and the modules packed into it;
 * * `--file_attributes path`: enables generation of the `file-attributes.txt` file, which states each mode other than `0644`, see [FileAttributesWriter];
 * * `--build_number_file path`: provides a path to a file with the build number of the IDE, see [computeVersionAttributes];
 * * `--plugin_version version`: updates `<version>` tag in `plugin.xml` with the provided version. If not specified, the version
 *   comes from the build number;
 * * `--since_build build`: updates `since-build` attribute in `<idea-version>` tag in `plugin.xml` with the provided value;
 *   `$auto` computes the value from the build number;
 * * `--until_build build`: updates `until-build` attribute in `<idea-version>` tag in `plugin.xml` with the provided value;
 *   `$auto` computes the value from the build number, `$since_build` uses the value of `since-build`;
 * * `--ide_stability_level level`: the stability level of the IDE, for example `release`; it changes the computed `until-build`.
 *   It also sets the `eap` attribute of `<product-descriptor>` in `plugin.xml`: the attribute is removed for `release` and set to `true` for other levels;
 * * `--exact_build_compatibility` (takes no value): sets `until-build` to the value of `since-build`;
 * * `--target_platform os_arch`: builds the variant of a platform-specific plugin for an entry of `IJ_TARGET_PLATFORMS`, for example
 *   `linux_x64`. The version gets the `-<os>-<arch>` suffix in the Marketplace names, for example `-linux-x86_64`, and `<dependencies>` in
 *   `plugin.xml` gets the OS and architecture plugins, see [TargetPlatform];
 *
 * All paths are relative to the base directory of the request.
 */
object IjPluginPackager {
  @JvmStatic
  fun main(args: Array<String>) {
    processRequests(
      startupArgs = args,
      serviceName = "ij-plugin-packager",
      reader = WorkRequestReaderWithoutDigest(System.`in`),
      executorFactory = { _, _ -> IjPluginPackagerExecutor },
    )
  }

  internal fun packPlugin(args: List<String>, baseDir: Path) {
    require(args.isNotEmpty()) { "Expected an output directory" }

    var descriptorModule: ModuleArgument? = null
    var packedModulesPath: Path? = null
    var fileAttributesPath: Path? = null
    val contentModuleArguments = HashMap<String, ModuleArgument>()
    val nonClasspathData = ArrayList<NonClasspathDataArgument>()
    val nonClasspathArchives = ArrayList<NonClasspathArchiveArgument>()
    val libraryEntryRenamings = HashMap<String, LibraryEntryRenaming>()
    var pluginVersion: String? = null
    var sinceBuild: String? = null
    var untilBuild: String? = null
    var buildNumberFile: Path? = null
    var ideStabilityLevel: String? = null
    var exactBuildCompatibility = false
    var targetPlatform: TargetPlatform? = null
    var skipUnresolvedOptionalModules = false
    var index = 1
    while (index < args.size) {
      if (args[index] == "--skip_unresolved_optional_modules") {
        skipUnresolvedOptionalModules = true
        index++
        continue
      }
      if (args[index] == "--exact_build_compatibility") {
        exactBuildCompatibility = true
        index++
        continue
      }
      require(index + 1 < args.size) { "Expected a value after ${args[index]}" }
      when (args[index]) {
        "--descriptor_module" -> {
          require(descriptorModule == null) { "--descriptor_module must be specified only once" }
          descriptorModule = parseModuleArgument(args[index + 1], baseDir)
        }
        "--content_module" -> {
          val module = parseModuleArgument(args[index + 1], baseDir)
          val oldValue = contentModuleArguments.put(module.name, module)
          if (oldValue != null) {
            throw IjPluginPackagingException("Two 'content_modules' arguments for the same module '${module.name}' in 'ij_plugin' rule")
          }
        }
        "--packed_modules" -> {
          require(packedModulesPath == null) { "--packed_modules must be specified only once" }
          packedModulesPath = baseDir.resolve(args[index + 1])
        }
        "--file_attributes" -> {
          require(fileAttributesPath == null) { "--file_attributes must be specified only once" }
          fileAttributesPath = baseDir.resolve(args[index + 1])
        }
        "--non_classpath_data" -> nonClasspathData.add(parseNonClasspathDataArgument(args[index + 1], baseDir))
        "--non_classpath_archive" -> nonClasspathArchives.add(parseNonClasspathArchiveArgument(args[index + 1], baseDir))
        "--renamed_library_entry" -> addRenamedLibraryEntryRule(args[index + 1], libraryEntryRenamings, baseDir)
        "--skipped_library_entry" -> addSkippedLibraryEntryRule(args[index + 1], libraryEntryRenamings, baseDir)
        "--plugin_version" -> {
          require(pluginVersion == null) { "--plugin_version must be specified only once" }
          pluginVersion = args[index + 1]
        }
        "--since_build" -> {
          require(sinceBuild == null) { "--since_build must be specified only once" }
          sinceBuild = args[index + 1]
        }
        "--until_build" -> {
          require(untilBuild == null) { "--until_build must be specified only once" }
          untilBuild = args[index + 1]
        }
        "--target_platform" -> {
          require(targetPlatform == null) { "--target_platform must be specified only once" }
          targetPlatform = TargetPlatform.parse(args[index + 1])
        }
        "--build_number_file" -> {
          require(buildNumberFile == null) { "--build_number_file must be specified only once" }
          buildNumberFile = baseDir.resolve(args[index + 1])
        }
        "--ide_stability_level" -> {
          require(ideStabilityLevel == null) { "--ide_stability_level must be specified only once" }
          ideStabilityLevel = args[index + 1]
        }
        else -> error("Unknown option: ${args[index]}")
      }
      index += 2
    }

    val outputDirectory = baseDir.resolve(args[0])
    val libDirectory = outputDirectory.resolve("lib")
    Files.createDirectories(libDirectory)
    val descriptorModuleArgument = requireNotNull(descriptorModule) { "--descriptor_module must be specified" }
    require(targetPlatform == null || pluginVersion != null || buildNumberFile != null) {
      "--target_platform requires --plugin_version or --build_number_file"
    }
    for (moduleName in libraryEntryRenamings.keys) {
      require(moduleName == descriptorModuleArgument.name || contentModuleArguments.containsKey(moduleName)) {
        "--renamed_library_entry or --skipped_library_entry specifies an unknown module '$moduleName'"
      }
    }
    val descriptorJar = descriptorModuleArgument.jars.first()
    val originalPluginXmlContent = readEntryFromZip(descriptorJar, PLUGIN_DESCRIPTOR_ENTRY_NAME)
                                   ?: throw IjPluginPackagingException("$PLUGIN_DESCRIPTOR_ENTRY_NAME is not found in $descriptorJar")
    val contentModuleElements = parseContentAndXIncludes(originalPluginXmlContent, descriptorJar.toString()).contentModules
    val packedModulesWriter = packedModulesPath?.let { PackedModulesWriter(it, outputDirectory) }

    val skippedContentModuleNames = if (skipUnresolvedOptionalModules) {
      contentModuleElements
        .filter { isOptionalLoadingRule(it.loadingRule) && !contentModuleArguments.containsKey(it.name) }
        .mapTo(HashSet()) { it.name }
    }
    else {
      emptySet()
    }
    val contentModules = readContentModuleDescriptors(
      contentModuleElements = contentModuleElements.filter { it.name !in skippedContentModuleNames },
      contentModuleArguments = contentModuleArguments,
    )
    val (contentModulesToMergeWithMainJar, contentModulesToPackSeparately) = contentModules.partition { it.shouldBeMergedToMainJar }
    packContentModuleJars(
      contentModules = contentModulesToPackSeparately,
      libDirectory = libDirectory,
      packedModulesWriter = packedModulesWriter,
      libraryEntryRenamings = libraryEntryRenamings,
    )

    val buildNumber = buildNumberFile?.let { file ->
      lazy {
        try {
          file.readText().trim()
        }
        catch (e: Exception) {
          error("Failed to read build number from file $file: $e")
        }
      }
    }
    val versionAttributes = computeVersionAttributes(
      buildNumber = buildNumber,
      explicitPluginVersion = pluginVersion,
      sinceBuild = sinceBuild,
      untilBuild = untilBuild,
      ideStabilityLevel = ideStabilityLevel,
      exactBuildCompatibility = exactBuildCompatibility,
    )

    val pluginDescriptorJarName = generateNameForPluginDescriptorJar(descriptorModuleArgument.name)
    val descriptorOutputJar = libDirectory.resolve(pluginDescriptorJarName)
    PluginJarPackager(descriptorOutputJar).use { packager ->
      val patchedPluginXmlContent = patchPluginDescriptor(
        originalContent = originalPluginXmlContent,
        pluginVersion = versionAttributes.pluginVersion?.let { it + (targetPlatform?.versionSuffix ?: "") },
        sinceBuild = versionAttributes.sinceBuild,
        untilBuild = versionAttributes.untilBuild,
        isEap = ideStabilityLevel?.let { it != "release" },
        contentModules = contentModules.associateBy { it.moduleElement.name },
        skippedContentModuleNames = skippedContentModuleNames,
        descriptorJar = descriptorJar,
        mainJarSources = listOf(descriptorJar) + contentModulesToMergeWithMainJar.flatMap { it.jars },
        targetPlatform = targetPlatform,
      )
      packager.addFile(PLUGIN_DESCRIPTOR_ENTRY_NAME, patchedPluginXmlContent, presentableOrigin = descriptorJar.pathString)
      packager.addEntriesFromJar(descriptorJar) { filePath, dataFetcher ->
        if (!isIncludedFromModuleOutput(filePath) || filePath == PLUGIN_DESCRIPTOR_ENTRY_NAME) {
          return@addEntriesFromJar null
        }
        moduleOutputEntry(packager, filePath, dataFetcher)
      }
      contentModulesToMergeWithMainJar.forEach { contentModule ->
        val jar = contentModule.jars.singleOrNull()
                  ?: error("Content module packed with the main JAR must have exactly one jar, but '${contentModule.moduleElement.name}' has ${contentModule.jars}")
        packager.addEntriesFromJar(jar) { filePath, dataFetcher ->
          if (!isIncludedFromModuleOutput(filePath)) {
            return@addEntriesFromJar null
          }
          moduleOutputEntry(packager, filePath, dataFetcher)
        }
      }
    }
    packedModulesWriter?.addModule(descriptorOutputJar, descriptorModuleArgument.name)
    contentModulesToMergeWithMainJar.forEach {
      packedModulesWriter?.addContentModule(descriptorOutputJar, it.moduleElement.name)
    }
    // an archive entry whose output file exists already is refused, so the two maps have no common key
    val fileModes = copyNonClasspathData(nonClasspathData, outputDirectory) +
                    extractNonClasspathArchives(nonClasspathArchives, outputDirectory)
    if (fileAttributesPath != null) {
      writeFileAttributes(fileAttributesPath, fileModes)
    }
    val additionalJars = descriptorModuleArgument.jars.asSequence().drop(1)
    packAdditionalJarsForDescriptorModule(
      jars = additionalJars,
      libDirectory = libDirectory,
      pluginDescriptorJarName = pluginDescriptorJarName,
      pluginDescriptorModuleName = descriptorModuleArgument.name,
      packedModulesWriter = packedModulesWriter,
      libraryEntryRenaming = libraryEntryRenamings.get(descriptorModuleArgument.name),
    )
    libraryEntryRenamings.values.forEach { it.checkAllRulesApplied() }
    packedModulesWriter?.write()
  }

  private fun packAdditionalJarsForDescriptorModule(
    jars: Sequence<Path>,
    libDirectory: Path,
    pluginDescriptorJarName: String,
    pluginDescriptorModuleName: String,
    packedModulesWriter: PackedModulesWriter?,
    libraryEntryRenaming: LibraryEntryRenaming?,
  ) {
    val existingJarNames = HashMap<String, String>()
    existingJarNames[pluginDescriptorJarName] = "plugin descriptor module JAR"
    jars.forEach {  jar ->
      val targetJarName = removeVersionFromJar(jar.name).let {
        if (it == pluginDescriptorJarName) "${it.removeSuffix(".jar")}$LIBRARY_JAR_NAME_SUFFIX.jar" else it
      }
      val old = existingJarNames.put(targetJarName, jar.pathString)
      val targetJar = libDirectory.resolve(targetJarName)
      if (old != null) {
        throw IjPluginPackagingException("Duplicate JAR name: both $old and ${jar.pathString} are put to ${targetJar.pathString}")
      }
      PluginJarPackager(targetJar).use {
        it.addEntriesFromJar(jar, entryPath = libraryEntryPathFunction(libraryEntryRenaming, jar)) { filePath, dataFetcher ->
          if (isSkippedFromLibraries(filePath)) {
            return@addEntriesFromJar null
          }
          dataFetcher()
        }
      }
      packedModulesWriter?.addModuleLibrary(targetJar, pluginDescriptorModuleName, jar.name)
    }
  }

  private fun readContentModuleDescriptors(
    contentModuleElements: List<ContentModuleElement>,
    contentModuleArguments: Map<String, ModuleArgument>,
  ): List<ContentModuleData> {
    return contentModuleElements.map { contentModuleElement ->
      val contentModuleArgument = contentModuleArguments.get(contentModuleElement.name)
                                  ?: throw IjPluginPackagingException("No 'content_module' argument is specified in 'ij_plugin' rule for '${contentModuleElement.name}' registered in plugin.xml")
      val contentModuleDescriptorJar = contentModuleArgument.jars.first()
      val contentDescriptorName = "${contentModuleElement.name}.xml"
      val descriptorContent = readEntryFromZip(contentModuleDescriptorJar, contentDescriptorName)
      if (descriptorContent == null) {
        throw IjPluginPackagingException("Module descriptor '${contentDescriptorName}' is not found in '${contentModuleDescriptorJar.pathString}'")
      }
      val contentDescriptorRoot = try {
        JDOMUtil.load(descriptorContent)
      } catch (e: Exception) {
        throw IjPluginPackagingException("Failed to parse module descriptor '${contentDescriptorName}' in '${contentModuleDescriptorJar.pathString}': ${e.message}")
      }
      ContentModuleData(contentModuleElement, contentDescriptorRoot, contentModuleArgument.jars)
    }
  }

  private fun packContentModuleJars(
    contentModules: List<ContentModuleData>,
    libDirectory: Path,
    packedModulesWriter: PackedModulesWriter?,
    libraryEntryRenamings: Map<String, LibraryEntryRenaming>,
  ) {
    for (contentModule in contentModules) {
      val contentModuleElement = contentModule.moduleElement
      val libraryEntryRenaming = libraryEntryRenamings.get(contentModuleElement.name)
      val destinationDirectory = if (contentModuleElement.loadingRule == ModuleLoadingRuleValue.EMBEDDED) libDirectory else libDirectory.resolve("modules")
      Files.createDirectories(destinationDirectory)
      val outputJar = destinationDirectory.resolve("${contentModuleElement.name}.jar")
      PluginJarPackager(outputJar).use {
        val containMultipleLibraries = contentModule.jars.size > 2
        for ((index, jar) in contentModule.jars.withIndex()) {
          val first = index == 0
          val entryPath = libraryEntryPathFunction(if (first) null else libraryEntryRenaming, jar)
          it.addEntriesFromJar(jar, entryPath) { filePath, dataFetcher ->
            if (!isIncludedFromModuleOutput(filePath)) {
              return@addEntriesFromJar null
            }
            if (first) {
              return@addEntriesFromJar moduleOutputEntry(it, filePath, dataFetcher)
            }
            if (containMultipleLibraries && isSkippedWhileMergingLibraries(filePath) || isSkippedFromLibraries(filePath)) {
              return@addEntriesFromJar null
            }
            if (filePath == MANIFEST_ENTRY_NAME && it.containsEntry(MANIFEST_ENTRY_NAME)) {
              // the module output kept its own manifest, and a JAR holds one manifest
              return@addEntriesFromJar null
            }
            dataFetcher()
          }
        }
      }
      if (packedModulesWriter != null) {
        packedModulesWriter.addContentModule(outputJar, contentModuleElement.name)
        contentModule.jars.asSequence().drop(1).forEach { jar ->
          packedModulesWriter.addModuleLibrary(outputJar, contentModuleElement.name, jar.name)
        }
      }
    }
  }

  private fun libraryEntryPathFunction(libraryEntryRenaming: LibraryEntryRenaming?, jar: Path): (String) -> String? {
    if (libraryEntryRenaming == null) {
      return { it }
    }
    return { libraryEntryRenaming.entryPath(jar, it) }
  }

  private fun addRenamedLibraryEntryRule(argument: String, libraryEntryRenamings: MutableMap<String, LibraryEntryRenaming>, baseDir: Path) {
    val (moduleName, sourcePath, targetPath, jars) = requireNotNull(RENAMED_LIBRARY_ENTRY_PATTERN.matchEntire(argument)) {
      "Expected a library entry argument in the form module_name:source_path:target_path:path_to_jar[,path_to_jar...]. Got: $argument"
    }.destructured
    libraryEntryRenamings.getOrPut(moduleName) { LibraryEntryRenaming(moduleName) }
      .addRule(sourcePath, targetPath, jars.split(',').map { baseDir.resolve(it) })
  }

  private fun addSkippedLibraryEntryRule(argument: String, libraryEntryRenamings: MutableMap<String, LibraryEntryRenaming>, baseDir: Path) {
    val (moduleName, sourcePath, jars) = requireNotNull(SKIPPED_LIBRARY_ENTRY_PATTERN.matchEntire(argument)) {
      "Expected a library entry argument in the form module_name:source_path:path_to_jar[,path_to_jar...]. Got: $argument"
    }.destructured
    libraryEntryRenamings.getOrPut(moduleName) { LibraryEntryRenaming(moduleName) }
      .addRule(sourcePath, targetPath = null, jars = jars.split(',').map { baseDir.resolve(it) })
  }

  private fun isOptionalLoadingRule(loadingRule: ModuleLoadingRuleValue): Boolean {
    return when (loadingRule) {
      ModuleLoadingRuleValue.OPTIONAL, ModuleLoadingRuleValue.ON_DEMAND -> true
      ModuleLoadingRuleValue.REQUIRED, ModuleLoadingRuleValue.EMBEDDED -> false
    }
  }

  private fun isIncludedFromModuleOutput(filePath: String): Boolean {
    return filePath != "icon-robots.txt" && !filePath.endsWith("/icon-robots.txt")
  }

  /**
   * Returns the content of an entry of a module output JAR to be included in [packager], or `null` if the entry should be skipped.
   * The manifest loses the attributes a jar tool wrote for the build (see [patchModuleOutputManifest]), and a manifest yields to one that
   * an earlier JAR already put into [packager].
   */
  private fun moduleOutputEntry(packager: PluginJarPackager, filePath: String, dataFetcher: () -> ByteBuffer): ByteBuffer? {
    if (filePath != MANIFEST_ENTRY_NAME) {
      return dataFetcher()
    }
    if (packager.containsEntry(MANIFEST_ENTRY_NAME)) {
      return null
    }
    return patchModuleOutputManifest(dataFetcher())
  }

  /**
   * Returns `true` if the given file path should be skipped while merging multiple libraries in a single JAR.
   */
  private fun isSkippedWhileMergingLibraries(filePath: String): Boolean {
    // this function intentionally doesn't include all patterns from librarySourcesFilter.kt because exclusion of files may break library's logic
    return filePath == "META-INF/MANIFEST.MF"
           || filePath == "module-info.class" // IJ platform doesn't use JPMS, so it's ok to skip these entries
  }

  /**
   * Returns `true` if files with the given relative path inside JAR coming from a library should be skipped.
   */
  private fun isSkippedFromLibraries(filePath: String): Boolean {
    return filePath == "META-INF/INDEX.LIST" // the included list will become incorrect, and JAR Index isn't supported since JVM 21 (JDK-8302819)
  }

  private fun parseModuleArgument(argument: String, baseDir: Path): ModuleArgument {
    val separatorIndex = argument.indexOf(':')
    require(separatorIndex > 0 && separatorIndex < argument.lastIndex) {
      "Expected a module argument in the form module_name:path_to_jar[,path_to_jar...]. Got: $argument"
    }
    val paths = argument.substring(separatorIndex + 1).split(',')
    require(paths.all { it.isNotEmpty() }) {
      "Expected a module argument in the form module_name:path_to_jar[,path_to_jar...]. Got: $argument"
    }
    return ModuleArgument(
      name = argument.substring(0, separatorIndex),
      jars = paths.map { baseDir.resolve(it) },
    )
  }

  private fun parseNonClasspathDataArgument(argument: String, baseDir: Path): NonClasspathDataArgument {
    val match = requireNotNull(NON_CLASSPATH_DATA_ARGUMENT_PATTERN.matchEntire(argument)) {
      "Expected a non-classpath data argument in the form relative_output_path:mode:input_path. Got: $argument"
    }
    val (outputPath, modeText, inputPath) = match.destructured
    val relativeOutputPath = Path.of(outputPath)
    if (relativeOutputPath.isAbsolute) {
      throw IjPluginPackagingException("Non-classpath data output path must be relative: $outputPath")
    }
    val mode = modeText.toIntOrNull(8)?.takeIf { it in 0..MAX_FILE_MODE }
               ?: throw IjPluginPackagingException("Non-classpath data mode must be an octal value from 0000 to 0777: $modeText")
    return NonClasspathDataArgument(
      relativeOutputPath = relativeOutputPath,
      mode = mode,
      source = baseDir.resolve(inputPath),
    )
  }

  private fun parseNonClasspathArchiveArgument(argument: String, baseDir: Path): NonClasspathArchiveArgument {
    val match = requireNotNull(NON_CLASSPATH_DATA_ARGUMENT_PATTERN.matchEntire(argument)) {
      "Expected a non-classpath archive argument in the form relative_output_path:strip_components:input_path. Got: $argument"
    }
    val (outputPath, stripComponentsText, inputPath) = match.destructured
    val relativeOutputPath = Path.of(outputPath)
    if (relativeOutputPath.isAbsolute) {
      throw IjPluginPackagingException("$ARCHIVE_DATA_RULE: `destination` must be a relative path, but it is '$outputPath'")
    }
    val stripComponents = stripComponentsText.toIntOrNull()?.takeIf { it >= 0 }
                          ?: throw IjPluginPackagingException(
                            "$ARCHIVE_DATA_RULE: `strip_components` must be a non-negative integer, but it is '$stripComponentsText'"
                          )
    return NonClasspathArchiveArgument(
      relativeOutputPath = relativeOutputPath,
      stripComponents = stripComponents,
      archive = baseDir.resolve(inputPath),
    )
  }

  private data class ModuleArgument(
    @JvmField val name: String,
    @JvmField val jars: List<Path>,
  )
}

internal class ContentModuleData(
  val moduleElement: ContentModuleElement,
  val moduleDescriptorRoot: Element,
  val jars: List<Path>,
) {
  val shouldBeMergedToMainJar: Boolean
    // `package` attribute is deprecated but still used in many plugins in the monorepo (IJPL-216355)
    get() = moduleElement.loadingRule != ModuleLoadingRuleValue.EMBEDDED && moduleDescriptorRoot.getAttributeValue("package") != null && jars.size == 1
}

internal data class VersionAttributes(
  @JvmField val pluginVersion: String?,
  @JvmField val sinceBuild: String?,
  @JvmField val untilBuild: String?,
)

/**
 * Computes the `<version>` tag and the `since-build` and `until-build` attributes of `plugin.xml`.
 * A `null` result value leaves the tag or attribute in `plugin.xml` as it is.
 *
 * [buildNumber] gives the build number of the IDE, for example `263.12345` or `263.SNAPSHOT`. It is `null` if the build number is not known.
 * The function calls [buildNumber] only if a result value needs it.
 *
 * * The plugin version is [explicitPluginVersion], else the build number. The function replaces `SNAPSHOT` with `99999999`,
 *   and adds `.0` to a build number with two components, so the version follows the SemVer format.
 * * The range is exact if [exactBuildCompatibility] is `true`, or if [untilBuild] is `$since_build`.
 * * `$auto` in [sinceBuild] gives the build number for an exact range, a build number with two components, or a build number
 *   with `SNAPSHOT`. Else it gives the build number without its last component.
 * * `until-build` is the `since-build` value for an exact range. Else `$auto` in [untilBuild] gives the build number if it
 *   contains `SNAPSHOT`, `<first component>.*` if [ideStabilityLevel] is `release`, and the build number without its last
 *   component plus `.*` for other levels.
 *
 * Update the plugin version rule together with `SNAPSHOT_VERSION_SEGMENT` in
 * community/platform/build-scripts/src/org/jetbrains/intellij/build/impl/SnapshotBuildNumber.kt.
 */
internal fun computeVersionAttributes(
  buildNumber: Lazy<String>?,
  explicitPluginVersion: String?,
  sinceBuild: String?,
  untilBuild: String?,
  ideStabilityLevel: String?,
  exactBuildCompatibility: Boolean,
): VersionAttributes {
  fun requireBuildNumber(): String {
    return requireNotNull(buildNumber) { "--build_number_file must be specified to compute the plugin version, since-build or until-build" }.value
  }

  val pluginVersion = explicitPluginVersion ?: buildNumber?.let {
    val version = it.value.replace(SNAPSHOT_COMPONENT, SNAPSHOT_VERSION_COMPONENT)
    if (version.count { char -> char == '.' } == 1) "$version.0" else version
  }
  val exactRange = exactBuildCompatibility || untilBuild == SINCE_BUILD_PLACEHOLDER
  val computedSinceBuild = if (sinceBuild == AUTO_PLACEHOLDER) {
    val number = requireBuildNumber()
    val components = number.split('.')
    if (exactRange || components.size <= 2 || number.contains(SNAPSHOT_COMPONENT)) number else components.dropLast(1).joinToString(".")
  }
  else {
    sinceBuild
  }
  val computedUntilBuild = when {
    exactRange -> computedSinceBuild
    untilBuild != AUTO_PLACEHOLDER -> untilBuild
    else -> {
      val number = requireBuildNumber()
      val components = number.split('.')
      when {
        number.contains(SNAPSHOT_COMPONENT) -> number
        ideStabilityLevel == "release" -> "${components.first()}.*"
        else -> components.dropLast(1).joinToString(".") + ".*"
      }
    }
  }
  return VersionAttributes(pluginVersion = pluginVersion, sinceBuild = computedSinceBuild, untilBuild = computedUntilBuild)
}

private const val AUTO_PLACEHOLDER = $$"$auto"

private const val SINCE_BUILD_PLACEHOLDER = $$"$since_build"

private const val SNAPSHOT_COMPONENT = "SNAPSHOT"

private const val SNAPSHOT_VERSION_COMPONENT = "99999999"

private val JAR_NAME_WITH_VERSION_PATTERN = Regex("(.*)-\\d+(?:\\.\\d+)*\\.jar")

private val NON_CLASSPATH_DATA_ARGUMENT_PATTERN = Regex("([^:]+):([^:]+):(.+)")

private val RENAMED_LIBRARY_ENTRY_PATTERN = Regex("([^:]+):([^:]+):([^:]+):([^:,]+(?:,[^:,]+)*)")

private val SKIPPED_LIBRARY_ENTRY_PATTERN = Regex("([^:]+):([^:]+):([^:,]+(?:,[^:,]+)*)")

private fun removeVersionFromJar(fileName: String): String {
  val matcher = JAR_NAME_WITH_VERSION_PATTERN.matchEntire(fileName)
  return if (matcher != null) "${matcher.groupValues[1]}.jar" else fileName
}

internal object IjPluginPackagerExecutor : WorkRequestExecutor {
  override suspend fun execute(request: WorkRequest, writer: Writer, baseDir: Path, tracer: Tracer): Int {
    val paramsFile = request.arguments.singleOrNull()?.takeIf { it.startsWith(FLAG_FILE_PREFIX) }
    if (paramsFile == null) {
      writer.appendLine(
        "ERROR: the arguments must be passed in a params file specified as the only `$FLAG_FILE_PREFIX` argument, " +
        "got '${request.arguments.joinToString(" ")}'"
      )
      return 3
    }

    try {
      runInterruptible(Dispatchers.IO) {
        val args = Files.readAllLines(baseDir.resolve(paramsFile.removePrefix(FLAG_FILE_PREFIX)))
        IjPluginPackager.packPlugin(args = args, baseDir = baseDir)
      }
    }
    catch (e: IjPluginPackagingException) {
      writer.appendLine("ERROR: ${e.message}")
      return 1
    }
    return 0
  }
}

/**
 * The suffix that the packager adds to the name of a library JAR when the name is the same as the name of the plugin descriptor JAR.
 */
private const val LIBRARY_JAR_NAME_SUFFIX = "-lib"

private fun generateNameForPluginDescriptorJar(moduleName: String): String = moduleName.removePrefix("intellij.").replace('.', '-') + ".jar"

internal const val PLUGIN_DESCRIPTOR_ENTRY_NAME = "META-INF/plugin.xml"

private const val FLAG_FILE_PREFIX = "--flagfile="
