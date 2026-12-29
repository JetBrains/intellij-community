// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import io.opentelemetry.api.common.AttributeKey
import io.opentelemetry.api.common.Attributes
import io.opentelemetry.api.trace.Span
import org.jetbrains.intellij.build.impl.isNativeDistributionEntry
import org.jetbrains.intellij.build.impl.projectStructureMapping.DistributionFileEntry
import org.jetbrains.intellij.build.io.AddDirEntriesMode
import org.jetbrains.intellij.build.io.MANIFEST_ENTRY_NAME
import org.jetbrains.intellij.build.io.PackageIndexBuilder
import org.jetbrains.intellij.build.io.ZipArchiver
import org.jetbrains.intellij.build.io.ZipFileWriter
import org.jetbrains.intellij.build.io.archiveDir
import org.jetbrains.intellij.build.io.ZipEntryProcessorResult
import org.jetbrains.intellij.build.io.readZipFile
import org.jetbrains.intellij.build.io.zipWriter
import org.jetbrains.intellij.build.productLayout.LIB_MODULE_PREFIX
import java.io.ByteArrayInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.PathMatcher
import java.util.jar.Manifest
import java.util.zip.Deflater

private const val listOfEntitiesFileName = "META-INF/listOfEntities.txt"

/** Describes the distribution entry of a library jar once the asset that holds it is packed. */
fun interface DistributionFileEntryProducer {
  fun produce(): DistributionFileEntry
}

internal interface NativeFileHandler {
  val sourceToNativeFiles: MutableMap<ZipSource, List<String>>

  fun isNative(name: String): Boolean

  /**
   * Signs all unsigned macOS native entries of [sourceFile] in one batch and returns a map of entry name to signed bytes.
   */
  fun signLibraryEntries(sourceFile: Path): Map<String, ByteArray> = emptyMap()
}

internal class NativeLibraryOverlay(
  private val sourceFile: Path,
  private val nativeFileHandler: NativeFileHandler,
) {
  private var loaded = false
  private var signedEntries: Map<String, ByteArray> = emptyMap()

  fun signedContent(name: String): ByteArray? {
    if (!loaded && isMacNativeCandidate(name)) {
      loaded = true
      signedEntries = nativeFileHandler.signLibraryEntries(sourceFile)
    }
    return signedEntries.get(name)
  }
}

fun buildJar(targetFile: Path, sources: List<Source>, compress: Boolean = false, jarName: String = targetFile.fileName.toString()) {
  buildJar(targetFile = targetFile, sources = sources, nativeFileHandler = null, compress = compress, jarName = jarName)
}

/**
 * Writes the jar [targetFile] from [sources]. [jarName] is the file name the jar has in the distribution. It differs
 * from the name of [targetFile] when a jar cache writes the jar into a temporary sibling file first.
 */
internal fun buildJar(
  targetFile: Path,
  sources: Collection<Source>,
  nativeFileHandler: NativeFileHandler?,
  compress: Boolean = false,
  jarName: String = targetFile.fileName.toString(),
) {
  val packageIndexBuilder = if (compress) null else PackageIndexBuilder(AddDirEntriesMode.NONE)
  Files.createDirectories(targetFile.parent)
  ZipFileWriter(
    zipWriter(targetFile, packageIndexBuilder),
    deflater = if (compress) Deflater(Deflater.DEFAULT_COMPRESSION, true) else null,
  ).use { zipCreator ->
    val uniqueNames = HashMap<String, Path>()
    val moduleManifestCheck = ModuleManifestCheck(targetFile = targetFile, jarName = jarName)

    val filesToMerge = mutableListOf<CharSequence>()

    for (source in sources) {
      writeSource(
        source = source,
        zipCreator = zipCreator,
        uniqueNames = uniqueNames,
        moduleManifestCheck = moduleManifestCheck,
        packageIndexBuilder = packageIndexBuilder,
        targetFile = targetFile,
        sources = sources,
        nativeFileHandler = nativeFileHandler,
        compress = compress,
        filesToMerge = filesToMerge,
      )
    }

    if (filesToMerge.isNotEmpty()) {
      zipCreator.uncompressedData(nameString = listOfEntitiesFileName, data = filesToMerge.joinToString("\n") { it.trim() })
    }
  }
}

private fun writeSource(
  source: Source,
  zipCreator: ZipFileWriter,
  uniqueNames: HashMap<String, Path>,
  moduleManifestCheck: ModuleManifestCheck,
  packageIndexBuilder: PackageIndexBuilder?,
  targetFile: Path,
  sources: Collection<Source>,
  nativeFileHandler: NativeFileHandler?,
  compress: Boolean,
  filesToMerge: MutableList<CharSequence>,
) {
  when (source) {
    is DirSource -> {
      val isModuleOutput = source.moduleName != null
      val includeManifest = isModuleOutput || sources.size == 1
      val archiver = ZipArchiver(fileAdded = { name, file ->
        if (name == listOfEntitiesFileName) {
          filesToMerge.add(Files.readString(file))
          false
        }
        else if (name == MANIFEST_ENTRY_NAME && !includeManifest) {
          false
        }
        else {
          if (name == MANIFEST_ENTRY_NAME && isModuleOutput) {
            moduleManifestCheck.check(source, ByteBuffer.wrap(Files.readAllBytes(file)))
          }
          if (uniqueNames.putIfAbsent(name, source.dir) == null) {
            packageIndexBuilder?.addFile(name)
            true
          }
          else {
            false
          }
        }
      })
      val normalizedDir = source.dir.toAbsolutePath().normalize()
      archiver.setRootDir(normalizedDir, source.prefix)
      archiveDir(
        startDir = normalizedDir,
        addFile = { archiver.addFile(it, zipCreator) },
        excludes = source.excludes.takeIf(List<PathMatcher>::isNotEmpty)
      )
    }

    is InMemoryContentSource -> {
      if (uniqueNames.putIfAbsent(source.relativePath, Path.of(source.relativePath)) != null) {
        throw IllegalStateException("in-memory source must always be first (targetFile=$targetFile, source=${source.relativePath}, sources=${sources.joinToString()})")
      }

      packageIndexBuilder?.addFile(source.relativePath)
      zipCreator.uncompressedData(path = source.relativePath, data = source.data)
    }

    is FileSource -> {
      if (uniqueNames.putIfAbsent(source.relativePath, Path.of(source.relativePath)) != null) {
        throw IllegalStateException("fileSource source must always be first (targetFile=$targetFile, source=${source.relativePath}, sources=${sources.joinToString()})")
      }

      packageIndexBuilder?.addFile(source.relativePath)
      zipCreator.file(file = source.file, nameString = source.relativePath)
    }

    is ZipSource -> {
      val sourceFile = source.file
      try {
        handleZipSource(
          source = source,
          sourceFile = sourceFile,
          nativeFileHandler = nativeFileHandler,
          uniqueNames = uniqueNames,
          moduleManifestCheck = moduleManifestCheck,
          sources = sources,
          packageIndexBuilder = packageIndexBuilder,
          zipCreator = zipCreator,
          compress = compress,
          targetFile = targetFile,
          filesToMerge = filesToMerge,
        )
      }
      catch (e: IOException) {
        if (e.message?.contains("No space left on device") == true) {
          throw NoDiskSpaceLeftException("No space left while including $sourceFile into $targetFile", e)
        }
        else {
          throw IOException("Failed to include $sourceFile to $targetFile", e)
        }
      }
    }

    is LazySource -> {
      for (subSource in source.getSources()) {
        require(subSource !== source)
        writeSource(
          source = subSource,
          zipCreator = zipCreator,
          uniqueNames = uniqueNames,
          moduleManifestCheck = moduleManifestCheck,
          packageIndexBuilder = packageIndexBuilder,
          targetFile = targetFile,
          sources = sources,
          nativeFileHandler = nativeFileHandler,
          compress = compress,
          filesToMerge = filesToMerge,
        )
      }
    }

    is UnpackedZipSource -> {
      throw UnsupportedOperationException("UnpackedZipSource is not supported")
    }

    is PlannedModuleSource -> {
      throw UnsupportedOperationException("$source belongs to a planned jar, which is not written")
    }

    is CustomAssetShimSource -> {
      throw UnsupportedOperationException("CustomAssetShimSource is not supported")
    }
  }
}

private fun handleZipSource(
  source: ZipSource,
  sourceFile: Path,
  nativeFileHandler: NativeFileHandler?,
  uniqueNames: MutableMap<String, Path>,
  moduleManifestCheck: ModuleManifestCheck,
  sources: Collection<Source>,
  packageIndexBuilder: PackageIndexBuilder?,
  zipCreator: ZipFileWriter,
  compress: Boolean,
  targetFile: Path,
  filesToMerge: MutableList<CharSequence>,
) {
  val nativeFiles = if (nativeFileHandler == null) {
    null
  }
  else {
    lazy(LazyThreadSafetyMode.NONE) {
      val list = mutableListOf<String>()
      check(nativeFileHandler.sourceToNativeFiles.put(source, list) == null)
      list
    }
  }

  val nativeOverlay = if (nativeFileHandler == null) null else NativeLibraryOverlay(sourceFile, nativeFileHandler)

  readZipFile(sourceFile) { name, dataSupplier ->
    if (name == listOfEntitiesFileName) {
      filesToMerge.add(Charsets.UTF_8.decode(dataSupplier()))
      return@readZipFile ZipEntryProcessorResult.CONTINUE
    }

    fun writeZipData(data: ByteBuffer) {
      if (compress) {
        zipCreator.compressedData(name, data)
      }
      else {
        zipCreator.uncompressedData(name, data)
      }
    }

    if (!isZipEntryIncluded(source = source, name = name, sources = sources)) {
      return@readZipFile ZipEntryProcessorResult.CONTINUE
    }

    if (name == MANIFEST_ENTRY_NAME && source.moduleName != null) {
      moduleManifestCheck.check(source, dataSupplier())
    }
    if (isDuplicated(uniqueNames = uniqueNames, name = name, sourceFile = sourceFile)) {
      return@readZipFile ZipEntryProcessorResult.CONTINUE
    }

    if (nativeFileHandler?.isNative(name) == true) {
      if (source.isPreSignedAndExtractedCandidate) {
        nativeFiles!!.value.add(name)
      }
      else {
        packageIndexBuilder?.addFile(name)
        val signedBytes = nativeOverlay!!.signedContent(name)
        writeZipData(if (signedBytes != null) ByteBuffer.wrap(signedBytes) else dataSupplier())
      }
    }
    else {
      packageIndexBuilder?.addFile(name)
      writeZipData(dataSupplier())
    }
    ZipEntryProcessorResult.CONTINUE
  }
}

private fun isMacNativeCandidate(name: String): Boolean {
  return !name.endsWith(".dll") &&
         !name.endsWith(".exe") &&
         !name.contains("/linux/") &&
         !name.contains("/linux-") &&
         !name.contains("icudtl.dat")
}

/**
 * Whether the jar of [sources] gets the entry [name] of the zip [source], if no earlier source gives the same name.
 * A manifest comes from a module output, or from the one source of the jar that is not a library module.
 */
private fun isZipEntryIncluded(source: ZipSource, name: String, sources: Collection<Source>): Boolean {
  if (name == listOfEntitiesFileName || !source.filter(name)) {
    return false
  }
  return name != MANIFEST_ENTRY_NAME || source.moduleName != null || sources.count { !isLibModuleSource(it) } == 1
}

/**
 * Returns the presigned native files of the jar of [sources], as [buildJar] collects them through a [NativeFileHandler].
 *
 * A name is a presigned native file of a [ZipSource] when the source is a presigned candidate, the jar gets the entry,
 * and the name is a native file that no earlier source of the jar gives. The function reads only the names: the central
 * directory of a zip and the file tree of a directory. It reads no source after the last candidate.
 */
internal fun collectPresignedNativeFiles(sources: Collection<Source>): Map<ZipSource, List<String>> {
  val lastCandidateIndex = sources.indexOfLast { it is ZipSource && it.isPreSignedAndExtractedCandidate }
  if (lastCandidateIndex == -1) {
    return emptyMap()
  }

  val nativeNames = HashSet<String>()
  val result = LinkedHashMap<ZipSource, MutableList<String>>()
  for ((index, source) in sources.withIndex()) {
    if (index > lastCandidateIndex) {
      break
    }
    collectNativeNames(source = source, sources = sources, nativeNames = nativeNames, result = result)
  }
  return result
}

private fun collectNativeNames(
  source: Source,
  sources: Collection<Source>,
  nativeNames: MutableSet<String>,
  result: MutableMap<ZipSource, MutableList<String>>,
) {
  when (source) {
    is DirSource -> {
      // a native file is neither the manifest nor the list of entities, which a directory source can leave out
      forEachDirSourceEntryName(source) { name ->
        if (isNativeDistributionEntry(name)) {
          nativeNames.add(name)
        }
      }
    }

    is InMemoryContentSource -> {
      if (isNativeDistributionEntry(source.relativePath)) {
        nativeNames.add(source.relativePath)
      }
    }

    is FileSource -> {
      if (isNativeDistributionEntry(source.relativePath)) {
        nativeNames.add(source.relativePath)
      }
    }

    is ZipSource -> {
      readZipFile(source.file) { name, _ ->
        if (isZipEntryIncluded(source = source, name = name, sources = sources) && isNativeDistributionEntry(name) && nativeNames.add(name) &&
            source.isPreSignedAndExtractedCandidate) {
          result.computeIfAbsent(source) { ArrayList() }.add(name)
        }
        ZipEntryProcessorResult.CONTINUE
      }
    }

    is PlannedModuleSource -> {
      readZipFile(source.resources ?: return) { name, _ ->
        if (source.filter(name) && isNativeDistributionEntry(name)) {
          nativeNames.add(name)
        }
        ZipEntryProcessorResult.CONTINUE
      }
    }

    is LazySource -> {
      for (subSource in source.getSources()) {
        require(subSource !== source)
        collectNativeNames(source = subSource, sources = sources, nativeNames = nativeNames, result = result)
      }
    }

    is UnpackedZipSource -> throw UnsupportedOperationException("UnpackedZipSource is not supported")

    is CustomAssetShimSource -> throw UnsupportedOperationException("CustomAssetShimSource is not supported")
  }
}

/**
 * Checks the module manifests of the jar of [sources], as [buildJar] does, but writes no jar.
 *
 * It reads the manifest of each module output: a file of a directory, one entry of a zip, or the source file of a planned
 * module. A [LazySource] is expanded, because [buildJar] expands it too.
 */
internal fun checkModuleManifests(sources: Collection<Source>, targetFile: Path, jarName: String) {
  val moduleManifestCheck = ModuleManifestCheck(targetFile = targetFile, jarName = jarName)
  for (source in sources) {
    checkModuleManifest(source = source, sources = sources, moduleManifestCheck = moduleManifestCheck)
  }
}

private fun checkModuleManifest(source: Source, sources: Collection<Source>, moduleManifestCheck: ModuleManifestCheck) {
  when (source) {
    is DirSource -> {
      if (source.moduleName == null) {
        return
      }
      val relativePath = dirSourceRelativePath(source, MANIFEST_ENTRY_NAME) ?: return
      val normalizedDir = source.dir.toAbsolutePath().normalize()
      val file = normalizedDir.resolve(relativePath)
      if (!Files.isRegularFile(file) || isExcludedFromDirSource(source, normalizedDir, file)) {
        return
      }
      moduleManifestCheck.check(source, ByteBuffer.wrap(Files.readAllBytes(file)))
    }

    is ZipSource -> {
      if (source.moduleName == null) {
        return
      }
      readZipFile(source.file) { name, dataSupplier ->
        if (name != MANIFEST_ENTRY_NAME) {
          return@readZipFile ZipEntryProcessorResult.CONTINUE
        }
        if (isZipEntryIncluded(source = source, name = name, sources = sources)) {
          moduleManifestCheck.check(source, dataSupplier())
        }
        ZipEntryProcessorResult.STOP
      }
    }

    is PlannedModuleSource -> {
      if (source.manifest != null && source.filter(MANIFEST_ENTRY_NAME)) {
        moduleManifestCheck.check(source, ByteBuffer.wrap(Files.readAllBytes(source.manifest)))
      }
    }

    is LazySource -> {
      for (subSource in source.getSources()) {
        require(subSource !== source)
        checkModuleManifest(source = subSource, sources = sources, moduleManifestCheck = moduleManifestCheck)
      }
    }

    is InMemoryContentSource, is FileSource, is UnpackedZipSource, is CustomAssetShimSource -> {}
  }
}

/** Calls [consumer] with the jar entry name of each file of [source], as [ZipArchiver] names it for [buildJar]. */
private inline fun forEachDirSourceEntryName(source: DirSource, consumer: (name: String) -> Unit) {
  val normalizedDir = source.dir.toAbsolutePath().normalize()
  val archivePrefix = dirSourceArchivePrefix(source)
  val localPrefixLength = normalizedDir.toString().length + 1
  archiveDir(
    startDir = normalizedDir,
    addFile = { file ->
      @Suppress("IO_FILE_USAGE")
      consumer(archivePrefix + file.toString().substring(localPrefixLength).replace(java.io.File.separatorChar, '/'))
    },
    excludes = source.excludes.takeIf(List<PathMatcher>::isNotEmpty),
  )
}

/** The prefix of the jar entry names of [source], as [ZipArchiver.setRootDir] computes it. */
private fun dirSourceArchivePrefix(source: DirSource): String {
  val prefix = source.prefix
  return when {
    prefix.isNotEmpty() && !prefix.endsWith('/') -> "$prefix/"
    prefix == "/" -> ""
    else -> prefix
  }
}

/** The path relative to the directory of [source] of the file that gets the jar entry [name], or `null` for none. */
private fun dirSourceRelativePath(source: DirSource, name: String): String? {
  val archivePrefix = dirSourceArchivePrefix(source)
  return if (name.startsWith(archivePrefix)) name.substring(archivePrefix.length) else null
}

/** Whether `archiveDir` skips [file], because an exclude of [source] matches the file or one of its parent directories. */
private fun isExcludedFromDirSource(source: DirSource, normalizedDir: Path, file: Path): Boolean {
  if (source.excludes.isEmpty()) {
    return false
  }
  var relative: Path? = normalizedDir.relativize(file)
  while (relative != null) {
    val current = relative
    if (source.excludes.any { it.matches(current) }) {
      return true
    }
    relative = relative.parent
  }
  return false
}

private fun isLibModuleSource(source: Source): Boolean {
  val moduleName = when (source) {
    is DirSource -> source.moduleName
    is ZipSource -> source.moduleName
    is PlannedModuleSource -> source.moduleName
    else -> null
  }
  return moduleName != null && moduleName.startsWith(LIB_MODULE_PREFIX)
}

/**
 * Checks the manifests of the module outputs in one jar.
 *
 * The jar keeps at most one module manifest.
 * If that manifest has the `Boot-Class-Path` main attribute, the value must be [jarName], the name of the jar in the
 * distribution. [targetFile] names the jar in a message only, because a jar cache can write a temporary sibling file.
 */
private class ModuleManifestCheck(private val targetFile: Path, private val jarName: String) {
  private var manifestSource: Source? = null

  fun check(source: Source, data: ByteBuffer) {
    val firstSource = manifestSource
    if (firstSource != null) {
      error("$targetFile gets a module manifest from two sources: $firstSource and $source")
    }
    manifestSource = source

    val bytes = ByteArray(data.remaining())
    data.duplicate().get(bytes)
    val manifest = try {
      Manifest(ByteArrayInputStream(bytes))
    }
    catch (e: IOException) {
      throw IllegalStateException("$targetFile gets a module manifest from $source that is not a valid manifest: ${e.message}", e)
    }
    val bootClassPath = manifest.mainAttributes.getValue("Boot-Class-Path") ?: return
    if (bootClassPath != jarName) {
      error("$targetFile gets a module manifest from $source with Boot-Class-Path '$bootClassPath'. The value must be '$jarName'.")
    }
  }
}

private fun isDuplicated(uniqueNames: MutableMap<String, Path>, name: String, sourceFile: Path): Boolean {
  val old = uniqueNames.putIfAbsent(name, sourceFile) ?: return false
  Span.current().addEvent(
    "$name is duplicated and ignored", Attributes.of(
    AttributeKey.stringKey("firstSource"), old.toString(),
    AttributeKey.stringKey("secondSource"), sourceFile.toString(),
  )
  )
  return true
}
