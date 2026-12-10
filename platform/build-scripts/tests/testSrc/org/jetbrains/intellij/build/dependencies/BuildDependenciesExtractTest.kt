// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.dependencies

import com.intellij.openapi.util.SystemInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.intellij.build.BuildPaths
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.archivers.tar.TarConstants
import org.apache.commons.compress.archivers.zip.UnixStat
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorOutputStream
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Assumptions
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedClass
import org.junit.jupiter.params.provider.EnumSource
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission
import kotlin.io.path.readText

@ParameterizedClass
@EnumSource(TestArchiveType::class)
internal class BuildDependenciesExtractTest(private val archiveType: TestArchiveType) {
  companion object {
    private val isWindows = System.getProperty("os.name").lowercase().startsWith("windows")
  }

  @TempDir
  lateinit var temp: Path

  @Test
  fun `extractFileToCacheLocation - different options`() {
    val testArchive = createTestFile(archiveType, listOf(TestFile("top-level/test.txt")))

    val root1 = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)
    Assertions.assertEquals("top-level/test.txt", Files.readString(root1.resolve("top-level/test.txt")))

    val root2 = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive,
      BuildDependenciesExtractOptions.STRIP_ROOT)
    Assertions.assertEquals("top-level/test.txt", Files.readString(root2.resolve("test.txt")))

    Assertions.assertNotEquals(root1.toString(), root2.toString())

    assertUpToDate {
      val root1_copy = BuildDependenciesDownloader.extractFileToCacheLocation(
        BuildPaths.COMMUNITY_ROOT, testArchive)
      Assertions.assertEquals(root1.toString(), root1_copy.toString())
    }

    assertUpToDate {
      val root2_copy = BuildDependenciesDownloader.extractFileToCacheLocation(
        BuildPaths.COMMUNITY_ROOT, testArchive, BuildDependenciesExtractOptions.STRIP_ROOT)
      Assertions.assertEquals(root2.toString(), root2_copy.toString())
    }
  }

  @Test
  fun `extractFileToCacheLocation - symlinks`() {
    val testArchive = createTestFile(archiveType, listOf(
      TestFile("top-level/test.txt"),
      TestFile("top-level/dir/test.symlink", symlinkTarget = "../test.txt"),
    ))

    val root = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)

    val symlinkFile = root.resolve("top-level/dir/test.symlink")
    if (SystemInfo.isWindows) {
      Assertions.assertTrue(Files.isRegularFile(symlinkFile, LinkOption.NOFOLLOW_LINKS))
      Assertions.assertEquals("top-level/test.txt", symlinkFile.readText())
    }
    else {
      val target = Files.readSymbolicLink(symlinkFile)
      Assertions.assertEquals("../test.txt", target.toString())
    }
  }

  @Test
  fun `extractFileToCacheLocation - symlinks missing target`() {
    val testArchive = createTestFile(archiveType, listOf(
      TestFile("top-level/dir/test.symlink", symlinkTarget = "test.txt"),
    ))

    val root = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)

    val symlinkFile = root.resolve("top-level/dir/test.symlink")
    if (SystemInfo.isWindows) {
      Assertions.assertFalse(Files.exists(symlinkFile, LinkOption.NOFOLLOW_LINKS))
    }
    else {
      val target = Files.readSymbolicLink(symlinkFile)
      Assertions.assertEquals("test.txt", target.toString())
    }
  }

  @Test
  fun `extractFileToCacheLocation - executable bit`() {
    Assumptions.assumeFalse(isWindows)

    val testArchive = createTestFile(archiveType, listOf(
      TestFile("exec", executable = true),
      TestFile("no-exec", executable = false),
    ))

    val root = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)

    Assertions.assertTrue(Files.getPosixFilePermissions(root.resolve("exec")).contains(PosixFilePermission.OWNER_EXECUTE))
    Assertions.assertFalse(Files.getPosixFilePermissions(root.resolve("no-exec")).contains(PosixFilePermission.OWNER_EXECUTE))
  }

  @Test
  fun `extractFileToCacheLocation - symlink pointing to outside location`(): Unit = runBlocking {
    val testArchive = createTestFile(archiveType, listOf(
      TestFile("dir/test.symlink", symlinkTarget = "../dir/.///../../test.txt"),
      TestFile("dir/test.symlink2"),
    ))

    val root = extractFileToCacheLocation(testArchive, BuildPaths.COMMUNITY_ROOT)

    // will be skipped
    assertThat(root.resolve("dir/test.symlink")).doesNotExist()
    assertThat(root.resolve("dir/test.symlink2")).exists()
  }

  @Test
  fun `extractFileToCacheLocation - symlink pointing to directory`() {
    val testArchive = createTestFile(archiveType, listOf(
      TestFile("dir/test.symlink", symlinkTarget = "sub"),
      TestFile("dir/sub/test.file"),
    ))

    val root = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)

    val target = root.resolve("dir/test.symlink/test.file")

    if (isWindows) {
      // On Windows directory symlinks are not supported
      assertThat(target).doesNotExist()
    }
    else {
      assertThat(target).exists()
    }
  }

  @Test
  fun `extractFileToCacheLocation - strip root with different leading components`() {
    val testArchive = createTestFile(archiveType, listOf(TestFile("top-level1/test1.txt"), TestFile("top-level2/test2.txt")))

    BuildDependenciesDownloader.extractFileToCacheLocation(BuildPaths.COMMUNITY_ROOT, testArchive)

    assertThatThrownBy {
      BuildDependenciesDownloader.extractFileToCacheLocation(
        BuildPaths.COMMUNITY_ROOT, testArchive,
        BuildDependenciesExtractOptions.STRIP_ROOT)
    }.hasMessageContaining("should start with previously found prefix")
  }

  @Test
  fun `extractFileToCacheLocation - up-to-date`() {
    val testArchive = createTestFile(archiveType, listOf(TestFile("a")))

    val root = BuildDependenciesDownloader.extractFileToCacheLocation(
      BuildPaths.COMMUNITY_ROOT, testArchive)
    Assertions.assertEquals("a", Files.readString(root.resolve("a")))

    assertUpToDate {
      val root2 = BuildDependenciesDownloader.extractFileToCacheLocation(
        BuildPaths.COMMUNITY_ROOT, testArchive)
      Assertions.assertEquals(root.toString(), root2.toString())
    }

    BuildDependenciesUtil.cleanDirectory(root)

    assertSomethingWasExtracted {
      val root3 = BuildDependenciesDownloader.extractFileToCacheLocation(
        BuildPaths.COMMUNITY_ROOT, testArchive)
      Assertions.assertEquals(root.toString(), root3.toString())
    }
  }

  @Test
  fun `extractFileToCacheLocation - suspend helper from default dispatcher`(): Unit = runBlocking(Dispatchers.Default) {
    val testArchive = createTestFile(archiveType, listOf(TestFile("a")))

    val root = extractFileToCacheLocation(testArchive, BuildPaths.COMMUNITY_ROOT)
    Assertions.assertEquals("a", Files.readString(root.resolve("a")))

    val oldValue = BuildDependenciesDownloader.getExtractCount()
    val root2 = extractFileToCacheLocation(testArchive, BuildPaths.COMMUNITY_ROOT)
    Assertions.assertEquals(root.toString(), root2.toString())
    Assertions.assertEquals(oldValue, BuildDependenciesDownloader.getExtractCount())
  }

  @Test
  fun `extractFile - extract again on deleting top level file`(): Unit = runBlocking {
    val testArchive = createTestFile(archiveType, listOf(TestFile("a"), TestFile("b")))
    val extractRoot = Files.createTempDirectory(temp, "")

    BuildDependenciesDownloader.extractFile(testArchive, extractRoot, BuildPaths.COMMUNITY_ROOT)
    Assertions.assertEquals("a", Files.readString(extractRoot.resolve("a")))
    Assertions.assertEquals("b", Files.readString(extractRoot.resolve("b")))

    assertUpToDate {
      BuildDependenciesDownloader.extractFile(testArchive, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }

    Files.delete(extractRoot.resolve("a"))

    assertSomethingWasExtracted {
      BuildDependenciesDownloader.extractFile(testArchive, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }
  }

  @Test
  fun `extractFile - normalize path`(): Unit = runBlocking {
    val testArchive = createTestFile(archiveType, listOf(TestFile("a"), TestFile("b")))
    val extractRoot = Files.createTempDirectory(temp, "")

    BuildDependenciesDownloader.extractFile(testArchive, extractRoot, BuildPaths.COMMUNITY_ROOT)
    Assertions.assertEquals("a", Files.readString(extractRoot.resolve("a")))
    Assertions.assertEquals("b", Files.readString(extractRoot.resolve("b")))

    assertUpToDate {
      val otherPresentation = testArchive.parent.resolve(".").resolve(testArchive.fileName)
      Assertions.assertNotEquals(testArchive, otherPresentation)
      BuildDependenciesDownloader.extractFile(otherPresentation, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }

    assertUpToDate {
      val otherPresentation2 = testArchive.resolve("..").resolve("..").resolve(testArchive.parent.fileName).resolve(testArchive.fileName)
      Assertions.assertNotEquals(testArchive, otherPresentation2)
      BuildDependenciesDownloader.extractFile(otherPresentation2, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }
  }

  @Test
  fun `extractFile - extract again on adding top level file`(): Unit = runBlocking {
    val testArchive = createTestFile(archiveType, emptyList())
    val extractRoot = Files.createTempDirectory(temp, "")

    BuildDependenciesDownloader.extractFile(testArchive, extractRoot, BuildPaths.COMMUNITY_ROOT)
    assertUpToDate {
      BuildDependenciesDownloader.extractFile(testArchive, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }

    Files.writeString(extractRoot.resolve("new"), "xx")

    assertSomethingWasExtracted {
      BuildDependenciesDownloader.extractFile(testArchive, extractRoot,
                                              BuildPaths.COMMUNITY_ROOT)
    }
  }

  private inline fun assertUpToDate(block: () -> Unit) {
    val oldValue = BuildDependenciesDownloader.getExtractCount()
    block()
    val newValue = BuildDependenciesDownloader.getExtractCount()
    if (oldValue != newValue) {
      Assertions.fail<Unit>("It was expected that archive extraction will be UP-TO-DATE (noop)")
    }
  }

  private inline fun assertSomethingWasExtracted(block: () -> Unit) {
    val oldValue = BuildDependenciesDownloader.getExtractCount()
    block()
    val newValue = BuildDependenciesDownloader.getExtractCount()
    if (oldValue == newValue) {
      Assertions.fail<Unit>("It was expected that archive extraction will take place")
    }
  }

  private fun createTestFile(type: TestArchiveType, files: List<TestFile>): Path {
    val archiveFile = Files.createTempFile(temp, "", null).also { Files.delete(it) }

    when (type) {
      TestArchiveType.TAR_GZ -> TarArchiveOutputStream(GzipCompressorOutputStream(Files.newOutputStream(archiveFile))).use { tarStream ->
        val createdDirs = mutableSetOf<Path>()

        for (file in files) {
          val path = Path.of(file.path)
          val parent = path.parent

          if (parent != null && createdDirs.add(parent)) {
            val dirEntry = TarArchiveEntry("$parent/")
            tarStream.putArchiveEntry(dirEntry)
            tarStream.closeArchiveEntry()
          }

          if (file.symlinkTarget != null) {
            val entry = TarArchiveEntry(file.path, TarConstants.LF_SYMLINK)
            entry.linkName = file.symlinkTarget
            tarStream.putArchiveEntry(entry)
            tarStream.closeArchiveEntry()
          }
          else {
            val bytes = file.path.toByteArray()

            val entry = TarArchiveEntry(file.path)
            entry.mode = if (file.executable) "755".toInt(radix = 8) else "644".toInt(radix = 8)
            entry.size = bytes.size.toLong()
            tarStream.putArchiveEntry(entry)
            tarStream.write(bytes)
            tarStream.closeArchiveEntry()
          }
        }
      }

      TestArchiveType.ZIP -> ZipArchiveOutputStream(archiveFile).use { zipStream ->
        val createdDirs = mutableSetOf<Path>()

        for (file in files) {
          val path = Path.of(file.path)
          val parent = path.parent

          if (parent != null && createdDirs.add(parent)) {
            val dirEntry = ZipArchiveEntry("$parent/")
            zipStream.putArchiveEntry(dirEntry)
            zipStream.closeArchiveEntry()
          }

          if (file.symlinkTarget != null) {
            val bytes = file.symlinkTarget.toByteArray()

            val entry = ZipArchiveEntry(file.path)
            entry.unixMode = UnixStat.LINK_FLAG
            entry.size = bytes.size.toLong()
            zipStream.putArchiveEntry(entry)
            zipStream.write(bytes)
            zipStream.closeArchiveEntry()
          }
          else {
            val bytes = file.path.toByteArray()

            val entry = ZipArchiveEntry(file.path)
            val unixMode = if (file.executable) "755".toInt(radix = 8) else "644".toInt(radix = 8)
            entry.unixMode = unixMode
            entry.size = bytes.size.toLong()
            zipStream.putArchiveEntry(entry)
            zipStream.write(bytes)
            zipStream.closeArchiveEntry()
          }
        }
      }
    }.let {  } // exhaustive when

    return archiveFile
  }
}

internal enum class TestArchiveType {
  ZIP,
  TAR_GZ,
}

private data class TestFile(
  @JvmField val path: String,
  @JvmField val symlinkTarget: String? = null,
  @JvmField val executable: Boolean = false,
)