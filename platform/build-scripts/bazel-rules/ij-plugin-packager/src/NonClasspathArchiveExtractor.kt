package com.intellij.tools.build.bazel.ijPluginPackager

import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString

/** The name of the Bazel rule that gives a [NonClasspathArchiveArgument]. The error messages name it and its attributes. */
internal const val ARCHIVE_DATA_RULE: String = "ij_plugin_archive_data"

internal data class NonClasspathArchiveArgument(
  @JvmField val relativeOutputPath: Path,
  /** The number of leading path components that the packager removes from each entry. */
  @JvmField val stripComponents: Int,
  /** A TAR archive, optionally compressed with a format that `CompressorStreamFactory` detects, for example gzip. */
  @JvmField val archive: Path,
)

/**
 * Extracts each archive of [archives] into its relative path in [outputDirectory], and returns the mode of each extracted regular file.
 *
 * The key is the path relative to [outputDirectory] with `/` as the separator. A symbolic link gets no entry.
 * The mode of a regular file is the mode of its entry without the setuid, setgid and sticky bits, see [MAX_FILE_MODE].
 *
 * The extraction removes the first [NonClasspathArchiveArgument.stripComponents] path components of each entry,
 * and skips an entry with fewer components, as `bsdtar --strip-components` does.
 * It refuses an entry with a `..` component, an absolute symbolic link, a symbolic link to a path outside the relative path of the archive,
 * a hard link, an entry of another type, and an entry whose output file exists already.
 *
 * It creates the symbolic links of an archive after the other entries of that archive, because a link can come before its target.
 * Windows sets the type of a symbolic link at its creation, and a link to a directory that does not exist yet becomes a file link there.
 */
internal fun extractNonClasspathArchives(archives: List<NonClasspathArchiveArgument>, outputDirectory: Path): Map<String, Int> {
  val normalizedOutputDirectory = outputDirectory.normalize()
  val fileModes = HashMap<String, Int>()
  for (archive in archives) {
    val destination = normalizedOutputDirectory.resolve(archive.relativeOutputPath).normalize()
    if (!destination.startsWith(normalizedOutputDirectory)) {
      throw IjPluginPackagingException(
        "$ARCHIVE_DATA_RULE: `destination` must be inside the plugin distribution, but it is '${archive.relativeOutputPath}'"
      )
    }
    Files.createDirectories(destination)
    val symbolicLinks = ArrayList<ArchiveSymbolicLink>()
    openTarArchive(archive.archive).use { input ->
      while (true) {
        val entry = input.nextEntry ?: break
        val outputFile = extractEntry(input, entry, archive, destination, symbolicLinks) ?: continue
        fileModes[normalizedOutputDirectory.relativize(outputFile).invariantSeparatorsPathString] = entry.mode and MAX_FILE_MODE
      }
    }
    for (link in symbolicLinks) {
      createParentAndCheckAbsence(link.outputPath, archive, link.entry)
      Files.createSymbolicLink(link.outputPath, link.target)
    }
  }
  return fileModes
}

private fun openTarArchive(archive: Path): TarArchiveInputStream {
  val input = BufferedInputStream(Files.newInputStream(archive))
  try {
    return TarArchiveInputStream(decompress(input))
  }
  catch (e: Throwable) {
    input.close()
    throw e
  }
}

/** Returns the decompressed stream, or [input] itself for an archive without compression. */
private fun decompress(input: BufferedInputStream): InputStream {
  try {
    return CompressorStreamFactory().createCompressorInputStream(input)
  }
  catch (e: CompressorException) {
    val cause = e.cause
    if (cause is IOException) {
      throw cause
    }
    return input
  }
}

/** A symbolic link entry of an archive that passed the checks. [target] is the link target as the entry states it. */
private class ArchiveSymbolicLink(@JvmField val outputPath: Path, @JvmField val target: Path, @JvmField val entry: TarArchiveEntry)

/**
 * Writes [entry] below [destination], and returns the output file of a regular entry, or `null` for any other entry.
 * It does not create a symbolic link: it adds the link to [symbolicLinks].
 */
private fun extractEntry(
  input: TarArchiveInputStream,
  entry: TarArchiveEntry,
  archive: NonClasspathArchiveArgument,
  destination: Path,
  symbolicLinks: MutableList<ArchiveSymbolicLink>,
): Path? {
  val components = entry.name.split('/').filter { it.isNotEmpty() && it != "." }
  if (components.contains("..")) {
    throw archiveEntryProblem(archive, entry, "has a '..' component")
  }
  if (components.size <= archive.stripComponents) {
    return null
  }
  val outputPath = destination.resolve(components.drop(archive.stripComponents).joinToString(separator = "/"))
  when {
    entry.isDirectory -> {
      Files.createDirectories(outputPath)
      return null
    }
    entry.isSymbolicLink -> {
      val linkTarget = Path.of(entry.linkName)
      val resolvedTarget = outputPath.parent.resolve(linkTarget).normalize()
      if (linkTarget.isAbsolute || !resolvedTarget.startsWith(destination)) {
        throw archiveEntryProblem(archive, entry, "is a symbolic link to '${entry.linkName}', which is outside `destination`")
      }
      symbolicLinks.add(ArchiveSymbolicLink(outputPath, linkTarget, entry))
      return null
    }
    entry.isLink -> {
      throw archiveEntryProblem(archive, entry, "is a hard link, which is not supported")
    }
    // `isFile` is also true for a device and a FIFO, so they are refused first
    entry.isCharacterDevice || entry.isBlockDevice || entry.isFIFO -> {
      throw archiveEntryProblem(archive, entry, "has an unsupported type")
    }
    entry.isFile -> {
      createParentAndCheckAbsence(outputPath, archive, entry)
      Files.copy(input, outputPath)
      return outputPath
    }
    else -> {
      throw archiveEntryProblem(archive, entry, "has an unsupported type")
    }
  }
}

private fun createParentAndCheckAbsence(outputPath: Path, archive: NonClasspathArchiveArgument, entry: TarArchiveEntry) {
  Files.createDirectories(outputPath.parent)
  if (Files.exists(outputPath, LinkOption.NOFOLLOW_LINKS)) {
    throw archiveEntryProblem(
      archive,
      entry,
      "goes to $outputPath, which exists already. Another item of `non_classpath_data` or an earlier entry of the archive gives that file",
    )
  }
}

private fun archiveEntryProblem(archive: NonClasspathArchiveArgument, entry: TarArchiveEntry, problem: String): IjPluginPackagingException {
  return IjPluginPackagingException("$ARCHIVE_DATA_RULE: the entry '${entry.name}' of `archive` ${archive.archive} $problem")
}
