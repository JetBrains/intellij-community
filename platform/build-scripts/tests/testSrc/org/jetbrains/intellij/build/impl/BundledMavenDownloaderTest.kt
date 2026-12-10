// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.impl

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.jetbrains.intellij.build.dependencies.BuildDependenciesCommunityRoot
import org.jetbrains.intellij.build.dependencies.BuildDependenciesConstants
import org.jetbrains.intellij.build.dependencies.BuildDependenciesDownloader
import org.jetbrains.intellij.build.dependencies.BuildDependenciesUtil
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BundledMavenDownloaderTest {
  @Test
  fun `all Maven inputs materialize in the download cache`(): Unit = runBlocking(Dispatchers.Default) {
    val root = Files.createTempDirectory("bundled-maven-cache-test")
    val community = root.resolve("community")
    val cache = root.resolve("cache")
    val runfiles = root.resolve("runfiles")
    Files.createDirectories(community.resolve("build/dependencies"))
    Files.createDirectories(runfiles)
    Files.createFile(community.resolve("intellij.idea.community.main.iml"))
    Files.writeString(
      community.resolve("build/dependencies/dependencies.properties"),
      """
        bundledMaven3Libraries=org.example:one:1,org.example:two:2
        bundledMavenTelemetryLibraries=org.example:telemetry:3
        bundledMavenVersion=1.0
      """.trimIndent()
    )

    val distributionUrl = BuildDependenciesDownloader.getUriForMavenArtifact(
      BuildDependenciesConstants.MAVEN_CENTRAL_URL,
      "org.apache.maven",
      "apache-maven",
      "1.0",
      "bin",
      "zip",
    ).toString()
    val urls = listOf(
      distributionUrl,
      BuildDependenciesDownloader.getUriForMavenArtifact(
        BuildDependenciesConstants.MAVEN_CENTRAL_URL, "org.example", "one", "1", "jar"
      ).toString(),
      BuildDependenciesDownloader.getUriForMavenArtifact(
        BuildDependenciesConstants.MAVEN_CENTRAL_URL, "org.example", "two", "2", "jar"
      ).toString(),
      BuildDependenciesDownloader.getUriForMavenArtifact(
        BuildDependenciesConstants.MAVEN_CENTRAL_URL, "org.example", "telemetry", "3", "jar"
      ).toString(),
    )
    val rows = ArrayList<String>()
    for ((index, url) in urls.withIndex()) {
      val name = url.substringAfterLast('/')
      val source = runfiles.resolve(name)
      if (url == distributionUrl) {
        createMavenZip(source)
      }
      else {
        Files.writeString(source, "content-$index")
      }
      rows.add("$name\t${(index + 1).toString(16).padStart(64, '0')}\t$url")
    }
    val manifest = runfiles.resolve("preloaded-downloads-v1.tsv")
    Files.writeString(manifest, "intellij-build-downloads\t1\n${rows.joinToString("\n")}\n")

    val oldCache = System.getProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY)
    val oldManifest = System.getProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY)
    System.setProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY, cache.toString())
    System.setProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, manifest.toString())
    try {
      val communityRoot = BuildDependenciesCommunityRoot(community)
      val resolvedMaven3 = BundledMavenDownloader.resolveMaven3Libs(communityRoot)
      val resolvedTelemetry = BundledMavenDownloader.resolveMavenTelemetryDependencies(communityRoot)
      val resolvedMaven4 = BundledMavenDownloader.resolveMaven4Libs(communityRoot)

      Assertions.assertEquals(setOf("one-1.jar", "two-2.jar"), resolvedMaven3.map { it.fileName }.toSet())
      Assertions.assertTrue(resolvedMaven3.all { it.source.startsWith(runfiles) })
      Assertions.assertEquals(listOf("telemetry-3.jar"), resolvedTelemetry.map { it.fileName })
      Assertions.assertTrue(resolvedTelemetry.single().source.startsWith(runfiles))
      Assertions.assertTrue(resolvedMaven4.isEmpty())
      Assertions.assertFalse(Files.exists(cache), "Resolving preloaded inputs must not create $cache")

      val distribution = BundledMavenDownloader.downloadMavenDistribution(communityRoot, useProjectLocalCache = true)
      val sharedDistribution = BundledMavenDownloader.downloadMavenDistribution(communityRoot)
      val maven3 = BundledMavenDownloader.downloadMaven3Libs(communityRoot)
      val telemetry = BundledMavenDownloader.downloadMavenTelemetryDependencies(communityRoot)
      val maven4 = BundledMavenDownloader.downloadMaven4Libs(communityRoot)

      for (path in listOf(distribution, sharedDistribution, maven3, telemetry, maven4)) {
        Assertions.assertTrue(path.startsWith(cache), "$path must be under $cache")
      }
      // the from-sources embedded Maven home: named after the version, in the project-local cache, because a unit
      // test reads it through the VFS and `VfsRootAccess` allows only what lives under the IDE home
      Assertions.assertEquals(cache.resolve("apache-maven-1.0"), distribution)
      Assertions.assertTrue(Files.isRegularFile(distribution.resolve("lib/maven-core-1.0.jar")))
      Assertions.assertNotEquals(distribution, sharedDistribution)
      Assertions.assertEquals(cache, sharedDistribution.parent)
      Assertions.assertTrue(sharedDistribution.fileName.toString().startsWith("apache-maven-1.0-bin.zip."))
      Assertions.assertTrue(sharedDistribution.fileName.toString().endsWith(".d"))
      Assertions.assertTrue(Files.isRegularFile(sharedDistribution.resolve("lib/maven-core-1.0.jar")))
      Assertions.assertEquals(setOf("one-1.jar", "two-2.jar"), Files.list(maven3).use { it.map { file -> file.fileName.toString() }.toList().toSet() })
      Assertions.assertEquals(setOf("telemetry-3.jar"), Files.list(telemetry).use { it.map { file -> file.fileName.toString() }.toList().toSet() })
      Assertions.assertTrue(Files.list(maven4).use { it.findAny().isEmpty })
      Assertions.assertEquals(cache, maven3.parent)
      val inventoryPrefix = "maven-libraries-maven3-server-common-"
      Assertions.assertTrue(maven3.fileName.toString().startsWith(inventoryPrefix))
      // the id stays short on purpose - a download cache lives under the community root, on Windows too
      Assertions.assertEquals(inventoryPrefix.length + 16, maven3.fileName.toString().length)
      Assertions.assertFalse(Files.exists(cache.resolve("maven-libraries")))
      Assertions.assertFalse(Files.exists(community.resolve("plugins/maven/maven36-server-impl/lib/maven3")))
      Assertions.assertFalse(Files.exists(community.resolve("plugins/maven/maven3-server-common/lib")))

      Assertions.assertEquals(distribution, BundledMavenDownloader.downloadMavenDistribution(communityRoot, useProjectLocalCache = true))
      Assertions.assertEquals(sharedDistribution, BundledMavenDownloader.downloadMavenDistribution(communityRoot))
      Assertions.assertEquals(maven3, BundledMavenDownloader.downloadMaven3Libs(communityRoot))

      // a preloaded input sits at a different runfiles path per test target and per sandbox, and the manifest
      // declares its digest - so the same archive arriving from elsewhere neither moves nor re-extracts the home
      val movedRunfiles = root.resolve("moved-runfiles")
      Files.createDirectories(movedRunfiles)
      for (url in urls) {
        val name = url.substringAfterLast('/')
        Files.copy(runfiles.resolve(name), movedRunfiles.resolve(name))
      }
      Files.copy(manifest, movedRunfiles.resolve(manifest.fileName))
      System.setProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, movedRunfiles.resolve(manifest.fileName).toString())
      val extractCountBeforeMove = BuildDependenciesDownloader.getExtractCount()
      Assertions.assertEquals(distribution, BundledMavenDownloader.downloadMavenDistribution(communityRoot, useProjectLocalCache = true))
      Assertions.assertEquals(sharedDistribution, BundledMavenDownloader.downloadMavenDistribution(communityRoot))
      Assertions.assertEquals(extractCountBeforeMove, BuildDependenciesDownloader.getExtractCount())
      System.setProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, manifest.toString())

      val concurrentMaven3 = List(4) {
        async { BundledMavenDownloader.downloadMaven3Libs(communityRoot) }
      }.awaitAll()
      Assertions.assertEquals(setOf(maven3), concurrentMaven3.toSet())

      // a warm call re-copies nothing: the directory name already states which content belongs here,
      // so a jar of the right size is taken as the right jar - a digest comparison would have read it back
      Files.writeString(maven3.resolve("two-2.jar"), "CONTENT-2")
      Assertions.assertEquals(maven3, BundledMavenDownloader.downloadMaven3Libs(communityRoot))
      Assertions.assertEquals("CONTENT-2", Files.readString(maven3.resolve("two-2.jar")))

      // a jar that did not land whole is still copied again
      Files.writeString(maven3.resolve("two-2.jar"), "trunc")
      Assertions.assertEquals(maven3, BundledMavenDownloader.downloadMaven3Libs(communityRoot))
      Assertions.assertEquals("content-2", Files.readString(maven3.resolve("two-2.jar")))

      // the manifest is authoritative, so re-pinning it - not the bytes behind it - is what re-identifies the inventory
      Assertions.assertEquals("content-1", Files.readString(maven3.resolve("one-1.jar")))
      Files.writeString(runfiles.resolve("one-1.jar"), "changed-content")
      Assertions.assertEquals(maven3, BundledMavenDownloader.downloadMaven3Libs(communityRoot))

      rows[1] = "one-1.jar\t${"f".repeat(64)}\t${urls[1]}"
      Files.writeString(manifest, "intellij-build-downloads\t1\n${rows.joinToString("\n")}\n")
      val changedMaven3 = BundledMavenDownloader.downloadMaven3Libs(communityRoot)
      Assertions.assertNotEquals(maven3, changedMaven3)
      Assertions.assertEquals("changed-content", Files.readString(changedMaven3.resolve("one-1.jar")))
      Assertions.assertFalse(
        Files.walk(cache).use { files -> files.anyMatch { file -> file.fileName.toString().endsWith(".tmp") } }
      )
    }
    finally {
      restoreProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY, oldCache)
      restoreProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, oldManifest)
      BuildDependenciesUtil.deleteFileOrFolder(root)
    }
  }

  private fun createMavenZip(target: Path) {
    ZipOutputStream(Files.newOutputStream(target)).use { zip ->
      zip.putNextEntry(ZipEntry("apache-maven-1.0/lib/maven-core-1.0.jar"))
      zip.write("maven".toByteArray())
      zip.closeEntry()
    }
  }

  private fun restoreProperty(name: String, value: String?) {
    if (value == null) {
      System.clearProperty(name)
    }
    else {
      System.setProperty(name, value)
    }
  }
}
