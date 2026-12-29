// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import com.dynatrace.hash4j.hashing.HashStream64
import com.dynatrace.hash4j.hashing.Hashing
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.EnumSet
import java.util.zip.ZipFile
import kotlin.io.path.invariantSeparatorsPathString

// `CREATE_NEW`: Ensure that we don't create a new file in a location if one already exists.
// This is important for the computation of distribution checksums,
// as we take the last modified time of the file into account.
private val TOUCH_OPTIONS = EnumSet.of(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
private const val UNMODIFIED_MARK_FILE_NAME: String = ".unmodified"

internal fun createSourceAndCacheStrategyList(sources: Collection<Source>, classesOutputDirectory: Path): List<SourceAndCacheStrategy> {
  val productionClassOutDir = getProductionClassesOutputDirectory(classesOutputDirectory)
  val testClassOutDir = getTestClassesOutputDirectory(classesOutputDirectory)
  return sources.map { source ->
    when (source) {
      is DirSource -> {
        val dir = source.dir
        if (dir.startsWith(productionClassOutDir)) {
          ModuleOutputSourceAndCacheStrategy(source = source, name = productionClassOutDir.relativize(dir).toString())
        }
        else if (dir.startsWith(testClassOutDir)) {
          ModuleOutputSourceAndCacheStrategy(source = source, name = testClassOutDir.relativize(dir).toString())
        }
        else {
          throw UnsupportedOperationException("$source is not supported")
        }
      }
      is InMemoryContentSource -> InMemorySourceAndCacheStrategy(source)
      is FileSource -> FileSourceCacheStrategy(source)
      is ZipSource -> {
        if (source.file.startsWith(MAVEN_REPO)) {
          MavenJarSourceAndCacheStrategy(source)
        }
        else {
          NonMavenJarSourceAndCacheStrategy(source)
        }
      }
      is LazySource -> LazySourceAndCacheStrategy(source)
      is UnpackedZipSource -> throw UnsupportedOperationException("UnpackedZipSource is expected to be wrapped into LazySourceAndCacheStrategy")
      is PlannedModuleSource -> throw UnsupportedOperationException("$source belongs to a planned jar, which is not written")
      is CustomAssetShimSource -> throw UnsupportedOperationException("CustomAssetShimSource is expected to be wrapped into LazySourceAndCacheStrategy")
    }
  }
}

internal sealed interface SourceAndCacheStrategy {
  val source: Source

  /**
   * The [updateAssetDigest] must be called before invoking this method.
   */
  fun getHash(): Long

  fun getSize(): Long

  fun updateAssetDigest(digest: HashStream64)
}

private fun putFilterCacheKey(stream: HashStream64, source: Source) {
  val filterCacheKey = source.filterCacheKey
  for (item in filterCacheKey) {
    stream.putString(item)
  }
  stream.putInt(filterCacheKey.size)
}

private abstract class BaseSourceAndCacheStrategy<T : Source>(
  final override val source: T,
) : SourceAndCacheStrategy {
  final override fun updateAssetDigest(digest: HashStream64) {
    updateSourceDigest(digest)
    putFilterCacheKey(digest, source)
  }

  protected abstract fun updateSourceDigest(digest: HashStream64)
}

private class MavenJarSourceAndCacheStrategy(source: ZipSource) : BaseSourceAndCacheStrategy<ZipSource>(source) {
  private var hash = 0L

  override fun getHash() = hash

  override fun getSize() = Files.size(source.file)

  override fun updateSourceDigest(digest: HashStream64) {
    val relativePath = MAVEN_REPO.relativize(source.file).invariantSeparatorsPathString
    hash = Hashing.xxh3_64().hashCharsToLong(relativePath)
    digest.putLong(hash).putInt(relativePath.length)
    digest.putInt(if (source.isPreSignedAndExtractedCandidate) 1 else 0)
  }
}

private class LazySourceAndCacheStrategy(source: LazySource) : BaseSourceAndCacheStrategy<LazySource>(source) {
  override fun getHash() = source.precomputedHash

  override fun getSize() = 0L

  override fun updateSourceDigest(digest: HashStream64) {
    digest.putString(source.name)
    digest.putLong(source.precomputedHash)
  }
}

private class NonMavenJarSourceAndCacheStrategy(source: ZipSource) : BaseSourceAndCacheStrategy<ZipSource>(source) {
  private var hash = 0L

  override fun getHash() = hash

  override fun getSize() = Files.size(source.file)

  override fun updateSourceDigest(digest: HashStream64) {
    val hasher = Hashing.xxh3_64().hashStream()
    ZipFile(source.file.toFile()).use { zip ->
      for (entry in zip.entries()) {
        hasher.putString(entry.name)
        if (entry.isDirectory) {
          continue
        }

        hasher.putLong(entry.crc)
        hasher.putLong(entry.size)
        hasher.putLong(entry.compressedSize)
        val extra = entry.extra
        if (extra == null) {
          hasher.putInt(-1)
        }
        else {
          hasher.putByteArray(extra)
        }
      }
      hasher.putInt(zip.size())
    }
    hash = hasher.asLong

    digest.putString(source.file.fileName.toString())
    digest.putLong(hash)
    digest.putInt(if (source.isPreSignedAndExtractedCandidate) 1 else 0)
  }
}

private class ModuleOutputSourceAndCacheStrategy(source: DirSource, private val name: String) : BaseSourceAndCacheStrategy<DirSource>(source) {
  private var hash = 0L

  override fun getHash() = hash

  override fun getSize() = 0L

  override fun updateSourceDigest(digest: HashStream64) {
    digest.putString(name)
    hash = computeHashForModuleOutput(source)
    digest.putLong(hash)
  }
}

private class InMemorySourceAndCacheStrategy(source: InMemoryContentSource) : BaseSourceAndCacheStrategy<InMemoryContentSource>(source) {
  private var hash = 0L

  override fun getHash() = hash

  override fun getSize() = source.data.size.toLong()

  override fun updateSourceDigest(digest: HashStream64) {
    digest.putString(source.relativePath)
    hash = Hashing.xxh3_64().hashBytesToLong(source.data)
    digest.putLong(hash).putInt(source.data.size)
  }
}

private class FileSourceCacheStrategy(source: FileSource) : BaseSourceAndCacheStrategy<FileSource>(source) {
  override fun getHash() = source.hash

  override fun getSize() = source.size.toLong()

  override fun updateSourceDigest(digest: HashStream64) {
    digest.putString(source.relativePath)
    digest.putLong(source.hash)
  }
}

private fun computeHashForModuleOutput(source: DirSource): Long {
  val markFile = source.dir.resolve(UNMODIFIED_MARK_FILE_NAME)
  try {
    return Files.getLastModifiedTime(markFile).toMillis()
  }
  catch (_: NoSuchFileException) {
    try {
      Files.newByteChannel(markFile, TOUCH_OPTIONS)
    }
    catch (_: FileAlreadyExistsException) {
    }
    return Files.getLastModifiedTime(markFile).toMillis()
  }
}