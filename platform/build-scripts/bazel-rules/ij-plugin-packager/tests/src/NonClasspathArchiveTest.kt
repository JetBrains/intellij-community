package com.intellij.tools.build.bazel.ijPluginPackager

import com.intellij.util.io.directoryContent
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlin.io.path.isSymbolicLink

internal class NonClasspathArchiveTest {
  @Test
  fun extractsEntriesWithTheirModes(@TempDir tempDirectory: Path) {
    writeArchive(tempDirectory.resolve("input/data.tar.gz")) {
      directory("root/")
      directory("root/jcef/")
      file("root/jcef/helper", "helper", mode = 0b111_101_101) // 0755
      file("root/jcef/group-executable", "group", mode = 0b111_001_000) // 0710
      file("root/jcef/library.so", "library", mode = 0b110_100_100) // 0644
      file("root/jcef/nested/data.txt", "data", mode = 0b110_110_100) // 0664
      file("root/jcef/setuid", "setuid", mode = 0b100_111_101_101) // 4755
      file("root/outside.txt", "outside", mode = 0b111_101_101)
    }

    packPlugin(tempDirectory, "--non_classpath_archive", "jcef:2:input/data.tar.gz")

    assertEquals("helper", Files.readString(tempDirectory.resolve("output/plugin/jcef/helper")))
    assertEquals("data", Files.readString(tempDirectory.resolve("output/plugin/jcef/nested/data.txt")))
    assertFalse(Files.exists(tempDirectory.resolve("output/plugin/outside.txt")))
    assertFalse(Files.exists(tempDirectory.resolve("output/plugin/jcef/outside.txt")))
    assertEquals(
      """
        jcef/group-executable:0710
        jcef/helper:0755
        jcef/nested/data.txt:0664
        jcef/setuid:0755

      """.trimIndent(),
      Files.readString(tempDirectory.resolve("output/file-attributes.txt")),
    )
  }

  @Test
  fun extractsUncompressedArchiveToPluginRoot(@TempDir tempDirectory: Path) {
    writeArchive(tempDirectory.resolve("input/data.tar"), compress = false) {
      file("./bin/tool", "tool", mode = 0b111_101_101)
      file("README.md", "readme", mode = 0b110_100_100)
    }

    packPlugin(tempDirectory, "--non_classpath_archive", ".:0:input/data.tar")

    assertEquals("readme", Files.readString(tempDirectory.resolve("output/plugin/README.md")))
    assertEquals("bin/tool:0755\n", Files.readString(tempDirectory.resolve("output/file-attributes.txt")))
  }

  @Test
  fun preservesSymlinkToDirectoryOfArchive(@TempDir tempDirectory: Path) {
    assumeTrue(OS.current() != OS.WINDOWS)
    writeArchive(tempDirectory.resolve("input/data.tar.gz")) {
      // the link comes before its target, as in the macOS JCEF archive
      symlink("root/jcef/Frameworks/Framework.framework", "./app/Contents/Framework.framework")
      file("root/jcef/Frameworks/app/Contents/Framework.framework/library", "library", mode = 0b111_101_101)
    }

    packPlugin(tempDirectory, "--non_classpath_archive", "jcef:1:input/data.tar.gz")

    val link = tempDirectory.resolve("output/plugin/jcef/jcef/Frameworks/Framework.framework")
    assertTrue(link.isSymbolicLink())
    assertEquals(Path.of("./app/Contents/Framework.framework"), Files.readSymbolicLink(link))
    assertEquals("library", Files.readString(link.resolve("library")))
    assertEquals(
      "jcef/jcef/Frameworks/app/Contents/Framework.framework/library:0755\n",
      Files.readString(tempDirectory.resolve("output/file-attributes.txt")),
    )
  }

  @Test
  fun reportsErrorIfSymlinkPointsOutsideExtractedEntries(@TempDir tempDirectory: Path) {
    for ((index, linkTarget) in listOf("../../outside.txt", "/etc/passwd").withIndex()) {
      val baseDirectory = tempDirectory.resolve("case$index")
      val archive = writeArchive(baseDirectory.resolve("input/data.tar.gz")) {
        symlink("root/jcef/link", linkTarget)
      }

      val error = assertThrows(IjPluginPackagingException::class.java) {
        packPlugin(baseDirectory, "--non_classpath_archive", "jcef:1:input/data.tar.gz")
      }

      assertEquals(
        "ij_plugin_archive_data: the entry 'root/jcef/link' of `archive` $archive " +
        "is a symbolic link to '$linkTarget', which is outside `destination`",
        error.message,
      )
      assertFalse(Files.exists(baseDirectory.resolve("output/plugin/jcef/jcef/link"), LinkOption.NOFOLLOW_LINKS))
    }
  }

  @Test
  fun reportsErrorIfEntryHasParentComponent(@TempDir tempDirectory: Path) {
    val archive = writeArchive(tempDirectory.resolve("input/data.tar.gz")) {
      file("root/../outside.txt", "outside", mode = 0b110_100_100)
    }

    val error = assertThrows(IjPluginPackagingException::class.java) {
      packPlugin(tempDirectory, "--non_classpath_archive", "jcef:1:input/data.tar.gz")
    }

    assertEquals("ij_plugin_archive_data: the entry 'root/../outside.txt' of `archive` $archive has a '..' component", error.message)
  }

  @Test
  fun reportsErrorForHardLink(@TempDir tempDirectory: Path) {
    val archive = writeArchive(tempDirectory.resolve("input/data.tar.gz")) {
      file("root/target.txt", "target", mode = 0b110_100_100)
      entry(TarArchiveEntry("root/link.txt", TarConstants.LF_LINK).apply { linkName = "root/target.txt" })
    }

    val error = assertThrows(IjPluginPackagingException::class.java) {
      packPlugin(tempDirectory, "--non_classpath_archive", "data:1:input/data.tar.gz")
    }

    assertEquals(
      "ij_plugin_archive_data: the entry 'root/link.txt' of `archive` $archive is a hard link, which is not supported",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfArchiveEntryOverwritesCopiedFile(@TempDir tempDirectory: Path) {
    Files.createDirectories(tempDirectory.resolve("input"))
    Files.writeString(tempDirectory.resolve("input/data.txt"), "copied")
    val archive = writeArchive(tempDirectory.resolve("input/data.tar.gz")) {
      file("root/data.txt", "extracted", mode = 0b110_100_100)
    }

    val error = assertThrows(IjPluginPackagingException::class.java) {
      packPlugin(
        tempDirectory,
        "--non_classpath_data", "data/data.txt:0644:input/data.txt",
        "--non_classpath_archive", "data:1:input/data.tar.gz",
      )
    }

    assertEquals(
      "ij_plugin_archive_data: the entry 'root/data.txt' of `archive` $archive " +
      "goes to ${tempDirectory.resolve("output/plugin/data/data.txt")}, " +
      "which exists already. Another item of `non_classpath_data` or an earlier entry of the archive gives that file",
      error.message,
    )
  }

  @Test
  fun reportsErrorIfStripComponentsIsInvalid(@TempDir tempDirectory: Path) {
    writeArchive(tempDirectory.resolve("input/data.tar.gz")) {}

    for (stripComponents in listOf("-1", "x")) {
      val error = assertThrows(IjPluginPackagingException::class.java) {
        packPlugin(tempDirectory, "--non_classpath_archive", "data:$stripComponents:input/data.tar.gz")
      }
      assertEquals("ij_plugin_archive_data: `strip_components` must be a non-negative integer, but it is '$stripComponents'", error.message)
    }
  }

  private fun packPlugin(tempDirectory: Path, vararg dataArguments: String) {
    createDescriptorJar(tempDirectory.resolve("input"))
    IjPluginPackager.packPlugin(
      args = listOf(
        "output/plugin",
        "--file_attributes",
        "output/file-attributes.txt",
        "--descriptor_module",
        "descriptor:input/descriptor.jar",
      ) + dataArguments,
      baseDir = tempDirectory,
    )
  }

  private fun createDescriptorJar(inputDirectory: Path) {
    directoryContent {
      zip("descriptor.jar") {
        dir("META-INF") {
          file("plugin.xml", "<idea-plugin><id>my.plugin</id></idea-plugin>")
        }
      }
    }.generate(inputDirectory)
  }

  private fun writeArchive(archive: Path, compress: Boolean = true, content: ArchiveWriter.() -> Unit): Path {
    Files.createDirectories(archive.parent)
    val fileOutput = Files.newOutputStream(archive)
    val output: OutputStream = if (compress) GzipCompressorOutputStream(fileOutput) else fileOutput
    TarArchiveOutputStream(output).use { tar ->
      tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
      ArchiveWriter(tar).content()
    }
    return archive
  }

  private class ArchiveWriter(private val output: TarArchiveOutputStream) {
    fun directory(name: String) {
      entry(TarArchiveEntry(name))
    }

    fun file(name: String, content: String, mode: Int) {
      val bytes = content.toByteArray()
      val entry = TarArchiveEntry(name)
      entry.mode = mode
      entry.size = bytes.size.toLong()
      output.putArchiveEntry(entry)
      output.write(bytes)
      output.closeArchiveEntry()
    }

    fun symlink(name: String, target: String) {
      entry(TarArchiveEntry(name, TarConstants.LF_SYMLINK).apply { linkName = target })
    }

    fun entry(entry: TarArchiveEntry) {
      output.putArchiveEntry(entry)
      output.closeArchiveEntry()
    }
  }
}
