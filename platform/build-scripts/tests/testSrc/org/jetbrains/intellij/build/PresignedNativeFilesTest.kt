// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build

import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.jetbrains.intellij.build.impl.isNativeDistributionEntry
import org.jetbrains.intellij.build.io.MANIFEST_ENTRY_NAME
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.createDirectories
import kotlin.io.path.outputStream

/**
 * The planned pack must find the presigned native files and the manifest problems that a written jar finds.
 * Each case writes the jar with [buildJar] and compares its result with [collectPresignedNativeFiles] and
 * [checkModuleManifests].
 */
class PresignedNativeFilesTest {
  @Test
  fun `natives of several platforms`(@TempDir tempDir: Path) {
    val jna = writeZip(
      tempDir.resolve("jna-5.13.0.jar"),
      "com/sun/jna/Native.class",
      "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib",
      "com/sun/jna/darwin-x86-64/libjnidispatch.jnilib",
      "com/sun/jna/linux-x86-64/libjnidispatch.so",
      "com/sun/jna/win32-x86-64/jnidispatch.dll",
      "com/sun/jna/win32-aarch64/jnidispatch.dll",
    )
    val jnaSource = candidate(jna)
    val sources = listOf(jnaSource)

    val written = writeJar(tempDir, sources)
    assertThat(written.getValue(jnaSource)).containsExactly(
      "com/sun/jna/darwin-aarch64/libjnidispatch.jnilib",
      "com/sun/jna/darwin-x86-64/libjnidispatch.jnilib",
      "com/sun/jna/linux-x86-64/libjnidispatch.so",
      "com/sun/jna/win32-x86-64/jnidispatch.dll",
      "com/sun/jna/win32-aarch64/jnidispatch.dll",
    )
    assertThat(collectPresignedNativeFiles(sources)).isEqualTo(written)
  }

  @Test
  fun `an earlier source shadows a native name`(@TempDir tempDir: Path) {
    val moduleDir = tempDir.resolve("module").createDirectories()
    Files.writeString(moduleDir.resolve("a.txt"), "a")
    moduleDir.resolve("native/mac").createDirectories()
    Files.writeString(moduleDir.resolve("native/mac/libfromdir.dylib"), "dir")
    val earlier = writeZip(tempDir.resolve("earlier-1.0.jar"), "native/mac/libshadowed.dylib", "native/win/plain.dll")
    val candidate = writeZip(
      tempDir.resolve("sqlite-3.0.jar"),
      "native/mac/libfromdir.dylib",
      "native/mac/libshadowed.dylib",
      "native/mac/libkept.dylib",
    )
    val earlierSource = zip(earlier)
    val candidateSource = candidate(candidate)
    val sources = listOf(DirSource(dir = moduleDir, moduleName = "test.module"), earlierSource, candidateSource)

    val written = writeJar(tempDir, sources)
    assertThat(written.getValue(candidateSource)).containsExactly("native/mac/libkept.dylib")
    assertThat(written).doesNotContainKey(earlierSource)
    assertThat(collectPresignedNativeFiles(sources)).isEqualTo(written)
  }

  @Test
  fun `a filtered entry is not a native file of the jar`(@TempDir tempDir: Path) {
    val candidate = writeZip(tempDir.resolve("pty4j-0.13.jar"), "resources/darwin/pty4j-unix-spawn-helper", "resources/win/x86-64/winpty.dll")
    val sources = listOf(
      ZipSource(
        file = candidate,
        isPreSignedAndExtractedCandidate = true,
        distributionFileEntryProducer = null,
        moduleName = null,
        filter = { !it.endsWith(".dll") },
      ),
    )

    val written = writeJar(tempDir, sources)
    assertThat(written.values.single()).containsExactly("resources/darwin/pty4j-unix-spawn-helper")
    assertThat(collectPresignedNativeFiles(sources)).isEqualTo(written)
  }

  @Test
  fun `a presigned jar without natives and a native of a jar that is not presigned`(@TempDir tempDir: Path) {
    val withoutNatives = writeZip(tempDir.resolve("jna-platform-5.13.0.jar"), "com/sun/jna/platform/Foo.class")
    val notPresigned = writeZip(tempDir.resolve("other-1.0.jar"), "native/mac/libother.dylib")
    val sources = listOf(zip(notPresigned), candidate(withoutNatives))

    val written = writeJar(tempDir, sources)
    assertThat(written).isEmpty()
    assertThat(collectPresignedNativeFiles(sources)).isEqualTo(written)
    assertThat(collectPresignedNativeFiles(listOf(zip(notPresigned)))).isEmpty()
  }

  @Test
  fun `the manifest check of a planned jar fails as the write fails`(@TempDir tempDir: Path) {
    val agentDir = writeManifestDir(tempDir.resolve("agent"), "Manifest-Version: 1.0\nBoot-Class-Path: agent.jar\n")
    val otherDir = writeManifestDir(tempDir.resolve("other"), "Manifest-Version: 1.0\nBoot-Class-Path: other.jar\n")
    val libraryDir = writeManifestDir(tempDir.resolve("library"), "Manifest-Version: 1.0\nBoot-Class-Path: library.jar\n")
    val moduleJar = writeZip(tempDir.resolve("module.jar"), MANIFEST_ENTRY_NAME, content = "Manifest-Version: 1.0\nBoot-Class-Path: other.jar\n")

    val valid = listOf(DirSource(libraryDir, moduleName = null), DirSource(agentDir, moduleName = "test.agent"))
    buildJar(tempDir.resolve("valid/agent.jar"), valid)
    checkModuleManifests(sources = valid, targetFile = tempDir.resolve("planned/agent.jar"), jarName = "agent.jar")

    val cases = listOf(
      listOf(DirSource(otherDir, moduleName = "test.other")),
      listOf(ZipSource(file = moduleJar, distributionFileEntryProducer = null, moduleName = "test.other", filter = { true })),
      listOf(DirSource(agentDir, moduleName = "test.agent"), DirSource(otherDir, moduleName = "test.other")),
    )
    for ((index, sources) in cases.withIndex()) {
      val targetFile = tempDir.resolve("case-$index/agent.jar")
      val writeFailure = runCatching { buildJar(targetFile, sources) }.exceptionOrNull()
      assertThat(writeFailure).describedAs("case $index").isNotNull()
      assertThatThrownBy { checkModuleManifests(sources = sources, targetFile = targetFile, jarName = "agent.jar") }
        .describedAs("case $index")
        .hasMessage(writeFailure!!.message)
    }

    // the module filter drops the manifest, so neither path reads it
    val filtered = listOf(ZipSource(file = moduleJar, distributionFileEntryProducer = null, moduleName = "test.other", filter = { it != MANIFEST_ENTRY_NAME }))
    buildJar(tempDir.resolve("filtered/agent.jar"), filtered)
    checkModuleManifests(sources = filtered, targetFile = tempDir.resolve("filtered-plan/agent.jar"), jarName = "agent.jar")
  }

  @Test
  fun `batch overlay signs library native entries once`(@TempDir tempDir: Path) {
    val library = writeZip(
      tempDir.resolve("native-lib-1.0.jar"),
      "native/mac/liba.dylib",
      "native/mac/libb.dylib",
      "native/win/a.dll",
    )
    var overlayCalls = 0
    val handler = object : NativeFileHandler {
      override val sourceToNativeFiles = HashMap<ZipSource, List<String>>()

      override fun isNative(name: String): Boolean = isNativeDistributionEntry(name)

      override fun signLibraryEntries(sourceFile: Path): Map<String, ByteArray> {
        overlayCalls++
        return mapOf("native/mac/liba.dylib" to "signed-a".toByteArray())
      }
    }
    val outJar = tempDir.resolve("out.jar")
    buildJar(targetFile = outJar, sources = listOf(zip(library)), nativeFileHandler = handler)

    assertThat(overlayCalls).isEqualTo(1)
    java.util.zip.ZipFile(outJar.toFile()).use { zf ->
      assertThat(zf.getInputStream(zf.getEntry("native/mac/liba.dylib")).readAllBytes()).isEqualTo("signed-a".toByteArray())
      assertThat(zf.getInputStream(zf.getEntry("native/mac/libb.dylib")).readAllBytes()).isEqualTo("data".toByteArray())
      assertThat(zf.getInputStream(zf.getEntry("native/win/a.dll")).readAllBytes()).isEqualTo("data".toByteArray())
    }

    val nonMacLibrary = writeZip(
      tempDir.resolve("non-mac-lib-1.0.jar"),
      "native/win/a.dll",
      "native/linux/libx.so",
    )
    buildJar(targetFile = tempDir.resolve("non-mac-out.jar"), sources = listOf(zip(nonMacLibrary)), nativeFileHandler = handler)
    assertThat(overlayCalls).isEqualTo(1)
  }
}

private fun candidate(file: Path): ZipSource {
  return ZipSource(file = file, isPreSignedAndExtractedCandidate = true, distributionFileEntryProducer = null, moduleName = null, filter = { true })
}

private fun zip(file: Path): ZipSource = ZipSource(file = file, distributionFileEntryProducer = null, moduleName = null, filter = { true })

/** Writes the jar of [sources] with the native file handler of a build without signing and returns what it collected. */
private fun writeJar(tempDir: Path, sources: List<Source>): Map<ZipSource, List<String>> {
  val handler = object : NativeFileHandler {
    override val sourceToNativeFiles = HashMap<ZipSource, List<String>>()

    override fun isNative(name: String): Boolean = isNativeDistributionEntry(name)
  }
  buildJar(targetFile = Files.createTempDirectory(tempDir, "written").resolve("out.jar"), sources = sources, nativeFileHandler = handler)
  return handler.sourceToNativeFiles
}

private fun writeZip(file: Path, vararg names: String, content: String = "data"): Path {
  ZipOutputStream(file.outputStream()).use { out ->
    for (name in names) {
      out.putNextEntry(ZipEntry(name))
      out.write(content.toByteArray())
      out.closeEntry()
    }
  }
  return file
}

private fun writeManifestDir(dir: Path, content: String): Path {
  dir.resolve("META-INF").createDirectories()
  Files.writeString(dir.resolve(MANIFEST_ENTRY_NAME), content)
  return dir
}
