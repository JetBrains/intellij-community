// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.intellij.build.impl.productInfo.PRODUCT_INFO_FILE_NAME
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText

private const val BUILD_DATE_IN_SECONDS = 1_700_000_000L
private const val ROOT_DIR = "unified-ide-271.1"

class HomeArtifactsTest {
  @Test
  fun `the stage without the runtime links each file of the home and holds a copy of the product-info json without the runtime`(@TempDir tempDir: Path) {
    val home = fakeLinuxHome(tempDir.resolve("home"))
    val productInfo = home.resolve(PRODUCT_INFO_FILE_NAME).readText()
    val productInfoWithoutRuntime = productInfoWithoutRuntime(tempDir)

    val stage = stageHomeWithoutRuntime(home, PRODUCT_INFO_FILE_NAME, productInfoWithoutRuntime, tempDir.resolve("stage"), BUILD_DATE_IN_SECONDS)

    assertThat(stage.resolve(HOME_RUNTIME_DIR_NAME)).doesNotExist()
    assertThat(stage.resolve("lib/app.jar")).hasContent("jar")
    assertThat(fileKey(stage.resolve("lib/app.jar"))).isEqualTo(fileKey(home.resolve("lib/app.jar")))
    assertThat(Files.isSymbolicLink(stage.resolve("bin/idea.link"))).isTrue()
    assertThat(Files.readSymbolicLink(stage.resolve("bin/idea.link"))).isEqualTo(Path.of("idea"))
    assertThat(stage.resolve(PRODUCT_INFO_FILE_NAME).readText()).isEqualTo(productInfoWithoutRuntime.readText())
    assertThat(Files.getLastModifiedTime(stage.resolve(PRODUCT_INFO_FILE_NAME)).toMillis()).isEqualTo(BUILD_DATE_IN_SECONDS * 1000)
    assertThat(home.resolve(PRODUCT_INFO_FILE_NAME).readText()).isEqualTo(productInfo)
    assertThat(fileKey(stage.resolve(PRODUCT_INFO_FILE_NAME))).isNotEqualTo(fileKey(home.resolve(PRODUCT_INFO_FILE_NAME)))
    assertThat(fileKey(stage.resolve(PRODUCT_INFO_FILE_NAME))).isNotEqualTo(fileKey(productInfoWithoutRuntime))
  }

  @Test
  fun `a second stage replaces the first one`(@TempDir tempDir: Path) {
    val home = fakeLinuxHome(tempDir.resolve("home"))
    val stageDir = tempDir.resolve("stage")
    stageDir.resolve("stale").createDirectories().resolve("file.txt").writeText("stale")

    stageHomeWithoutRuntime(home, PRODUCT_INFO_FILE_NAME, productInfoWithoutRuntime(tempDir), stageDir, BUILD_DATE_IN_SECONDS)

    assertThat(stageDir.resolve("stale")).doesNotExist()
    assertThat(stageDir.resolve("bin/idea")).exists()
  }

  @Test
  fun `a Linux tar of the home and of its stage keep the root directory, the modes and the runtime split`(@TempDir tempDir: Path) {
    val home = fakeLinuxHome(tempDir.resolve("home"))
    val stage = stageHomeWithoutRuntime(home, PRODUCT_INFO_FILE_NAME, productInfoWithoutRuntime(tempDir), tempDir.resolve("stage"), BUILD_DATE_IN_SECONDS)
    val matchers = listOf("bin/*.sh", "jbr/bin/*").map { FileSystems.getDefault().getPathMatcher("glob:$it") }
    val withRuntime = tempDir.resolve("with-runtime.tar.gz")
    val withoutRuntime = tempDir.resolve("without-runtime.tar.gz")

    tar(withRuntime, ROOT_DIR, listOf(home), matchers, BUILD_DATE_IN_SECONDS)
    tar(withoutRuntime, ROOT_DIR, listOf(stage), matchers, BUILD_DATE_IN_SECONDS)

    val entriesWithRuntime = readTar(withRuntime)
    val entriesWithoutRuntime = readTar(withoutRuntime)
    assertThat(entriesWithRuntime.keys + entriesWithoutRuntime.keys).allMatch { it == ROOT_DIR || it.startsWith("$ROOT_DIR/") }
    assertThat(entriesWithRuntime.keys).contains("$ROOT_DIR/jbr/bin/java", "$ROOT_DIR/bin/idea", "$ROOT_DIR/lib/app.jar")
    assertThat(entriesWithoutRuntime.keys).contains("$ROOT_DIR/bin/idea", "$ROOT_DIR/lib/app.jar")
    assertThat(entriesWithoutRuntime.keys).noneMatch { it.startsWith("$ROOT_DIR/jbr") }
    assertThat(entriesWithRuntime.keys - entriesWithoutRuntime.keys).allMatch { it.startsWith("$ROOT_DIR/jbr") }

    assertThat(entriesWithRuntime.getValue("$ROOT_DIR/jbr/bin/java").isExecutable).isTrue()
    assertThat(entriesWithRuntime.getValue("$ROOT_DIR/bin/run.sh").isExecutable).isTrue()
    assertThat(entriesWithRuntime.getValue("$ROOT_DIR/lib/app.jar").isExecutable).isFalse()
    if (supportsPosix(home)) {
      assertThat(entriesWithRuntime.getValue("$ROOT_DIR/bin/idea").isExecutable).isTrue()
      assertThat(entriesWithoutRuntime.getValue("$ROOT_DIR/bin/idea").isExecutable).isTrue()
    }
    assertThat(entriesWithRuntime.getValue("$ROOT_DIR/bin/idea.link").symlinkTarget).isEqualTo("idea")

    assertThat(entriesWithRuntime.getValue("$ROOT_DIR/$PRODUCT_INFO_FILE_NAME").content).contains("javaExecutablePath")
    assertThat(entriesWithoutRuntime.getValue("$ROOT_DIR/$PRODUCT_INFO_FILE_NAME").content).doesNotContain("javaExecutablePath")
  }
}

/**
 * An IDE home of Linux: a launcher with the executable bit, a script without it, a symbolic link, a jar, the runtime and
 * `product-info.json`.
 */
private fun fakeLinuxHome(home: Path): Path {
  home.resolve("bin").createDirectories()
  home.resolve("bin/idea").writeText("launcher")
  setMode(home.resolve("bin/idea"), "rwxr-xr-x")
  home.resolve("bin/run.sh").writeText("#!/bin/sh\n")
  setMode(home.resolve("bin/run.sh"), "rw-r--r--")
  Files.createSymbolicLink(home.resolve("bin/idea.link"), Path.of("idea"))
  home.resolve("lib").createDirectories().resolve("app.jar").writeText("jar")
  home.resolve("jbr/bin").createDirectories().resolve("java").writeText("java")
  home.resolve("jbr/include").createDirectories().resolve("jni.h").writeText("header")
  home.resolve("jbr/lib").createDirectories().resolve("modules").writeText("modules")
  home.resolve(PRODUCT_INFO_FILE_NAME).writeText(
    """
    |{
    |  "name": "IDE",
    |  "launch": [
    |    {
    |      "os": "Linux",
    |      "arch": "amd64",
    |      "launcherPath": "bin/idea",
    |      "javaExecutablePath": "jbr/bin/java",
    |      "vmOptionsFilePath": "bin/idea64.vmoptions"
    |    }
    |  ]
    |}
    """.trimMargin()
  )
  return home
}

/** `product-info.json` of the home of [fakeLinuxHome] without the runtime, as the product files action of Bazel writes it. */
private fun productInfoWithoutRuntime(dir: Path): Path {
  val file = dir.resolve("product-info-without-runtime.json")
  file.writeText(
    """
    |{
    |  "name": "IDE",
    |  "launch": [
    |    {
    |      "os": "Linux",
    |      "arch": "amd64",
    |      "launcherPath": "bin/idea",
    |      "vmOptionsFilePath": "bin/idea64.vmoptions"
    |    }
    |  ]
    |}
    """.trimMargin()
  )
  return file
}

private class TarEntry(@JvmField val isExecutable: Boolean, @JvmField val symlinkTarget: String?, @JvmField val content: String)

private fun readTar(archive: Path): Map<String, TarEntry> {
  val result = LinkedHashMap<String, TarEntry>()
  TarArchiveInputStream(GzipCompressorInputStream(Files.newInputStream(archive).buffered())).use { stream ->
    while (true) {
      val entry = stream.nextEntry ?: break
      if (entry.isDirectory) {
        continue
      }
      val content = if (entry.isSymbolicLink) "" else stream.readAllBytes().decodeToString()
      result[entry.name] = TarEntry(
        isExecutable = entry.mode and 0b001_000_000 != 0,
        symlinkTarget = if (entry.isSymbolicLink) entry.linkName else null,
        content = content,
      )
    }
  }
  return result
}

private fun fileKey(file: Path): Any? = Files.readAttributes(file, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS).fileKey()

private fun supportsPosix(file: Path): Boolean = Files.getFileStore(file).supportsFileAttributeView("posix")

private fun setMode(file: Path, mode: String) {
  if (supportsPosix(file)) {
    Files.setPosixFilePermissions(file, PosixFilePermissions.fromString(mode))
  }
}
