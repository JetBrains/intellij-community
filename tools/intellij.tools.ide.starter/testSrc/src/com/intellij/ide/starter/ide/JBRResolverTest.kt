package com.intellij.ide.starter.ide

import com.intellij.openapi.application.PathManager
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class JBRResolverTest {
  @Test
  fun `JBR archive names match the URLs in downloads_test`() {
    val communityHome = Path.of(PathManager.getCommunityHomePath())
    val downloadsTest = Files.readString(communityHome.resolve("build/downloads_test.bzl"))
    val dependencies = Files.readString(communityHome.resolve("build/dependencies/dependencies.properties"))

    val jdkBuildLine = dependencies.lineSequence().single { it.startsWith("jdkBuild=") }
    val jdkBuildMatch = checkNotNull(Regex("""^jdkBuild=(\d+(?:\.\d+)*)b(\d+(?:\.\d+)+)$""").matchEntire(jdkBuildLine)) {
      "Malformed jdkBuild property: $jdkBuildLine"
    }
    val (jdkVersion, jdkBuildNumber) = jdkBuildMatch.destructured

    val urlsStart = downloadsTest.indexOf("_JBR_URLS = {")
    check(urlsStart >= 0) { "_JBR_URLS was not found in downloads_test.bzl" }
    val blockStart = downloadsTest.indexOf('{', urlsStart) + 1
    val blockEnd = downloadsTest.indexOf("\n}", blockStart)
    check(blockEnd >= 0) { "_JBR_URLS block is not closed in downloads_test.bzl" }

    val entryPattern = Regex("""\s*"([^"]+)":\s*_JBR\s*\+\s*"/([^"]+)",?\s*""")
    val entries = downloadsTest.substring(blockStart, blockEnd)
      .lineSequence()
      .filter { it.isNotBlank() }
      .map { line ->
        val match = checkNotNull(entryPattern.matchEntire(line)) { "Malformed _JBR_URLS entry: $line" }
        match.groupValues[1] to match.groupValues[2]
      }
      .toList()
    entries.size shouldBe 6
    val urls = entries.toMap()
    urls.keys shouldBe setOf("darwin_aarch64", "darwin_x64", "linux_aarch64", "linux_x64", "windows_aarch64", "windows_x64")

    val archivePattern = Regex("""^jbrsdk-(.+)-(osx|linux|windows)-(aarch64|x64)-b(.+)\.tar\.gz$""")
    for ((platform, archiveName) in urls) {
      val match = checkNotNull(archivePattern.matchEntire(archiveName)) { "Malformed JBR archive name: $archiveName" }
      val os = match.groupValues[2]
      val arch = match.groupValues[3]
      val (platformOs, platformArch) = platform.split('_', limit = 2)
      (if (platformOs == "darwin") "osx" else platformOs) shouldBe os
      platformArch shouldBe arch

      val expectedArchive = archiveName
        .replaceRange(match.groups[4]!!.range, jdkBuildNumber)
        .replaceRange(match.groups[1]!!.range, jdkVersion)
      JBRResolver.jbrArchiveFileName(jdkVersion, jdkBuildNumber, os, arch) shouldBe expectedArchive
    }
  }
}