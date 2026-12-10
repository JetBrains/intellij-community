// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.intellij.build.dependencies

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.jetbrains.intellij.build.BuildPaths
import org.jetbrains.intellij.build.downloadFileToCacheLocation
import org.jetbrains.intellij.build.resolveAndExtractToCacheLocation
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE
import java.nio.file.attribute.PosixFilePermission.OWNER_READ
import java.nio.file.attribute.PosixFilePermission.OWNER_WRITE
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BuildDependenciesDownloaderTest {
  @Test
  fun getUriForMavenArtifact() {
    val uri = BuildDependenciesDownloader.getUriForMavenArtifact(
      "https://my-host/path",
      "org.groupId",
      "artifactId",
      "1.1",
      "zip"
    )
    Assertions.assertEquals("https://my-host/path/org/groupId/artifactId/1.1/artifactId-1.1.zip", uri.toString())
  }

  @Test
  fun getUriForMavenArtifact_classifier() {
    val uri = BuildDependenciesDownloader.getUriForMavenArtifact(
      "https://my-host/path",
      "org.groupId",
      "artifactId",
      "1.1",
      "bin",
      "zip"
    )
    Assertions.assertEquals("https://my-host/path/org/groupId/artifactId/1.1/artifactId-1.1-bin.zip", uri.toString())
  }

  @Test
  fun `downloadFileToCacheLocation - cached on second call from default dispatcher`(): Unit = runBlocking(Dispatchers.Default) {
    val requestCount = AtomicInteger()
    val content = "downloaded-${System.nanoTime()}"
    val path = "/test-${System.nanoTime()}.txt"
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    var serverStopped = false
    server.createContext(path) { exchange ->
      requestCount.incrementAndGet()
      val response = content.toByteArray()
      exchange.sendResponseHeaders(200, response.size.toLong())
      exchange.responseBody.use { output ->
        output.write(response)
      }
    }
    server.start()
    try {
      val url = "http://127.0.0.1:${server.address.port}$path"
      val firstDownload = downloadFileToCacheLocation(url, BuildPaths.COMMUNITY_ROOT)
      Assertions.assertEquals(content, Files.readString(firstDownload))

      server.stop(0)
      serverStopped = true

      val cachedDownload = downloadFileToCacheLocation(url, BuildPaths.COMMUNITY_ROOT)
      Assertions.assertEquals(firstDownload, cachedDownload)
      Assertions.assertEquals(content, Files.readString(cachedDownload))
      Assertions.assertEquals(1, requestCount.get())
    }
    finally {
      if (!serverStopped) {
        server.stop(0)
      }
    }
  }

  @Test
  fun `preloaded manifest supplies cache and SHA changes its identity`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, cache, manifestRoot ->
      val url = "https://example.invalid/artifact.bin"
      val source = manifestRoot.resolve("artifact.bin")
      Files.writeString(source, "first")
      writeManifest(manifestRoot, "artifact.bin", "1".repeat(64), url)

      val first = downloadFileToCacheLocation(url, communityRoot)
      Assertions.assertTrue(first.startsWith(cache))
      Assertions.assertEquals("first", Files.readString(first))
      Assertions.assertEquals(first, downloadFileToCacheLocation(url, communityRoot))

      Files.writeString(source, "second")
      writeManifest(manifestRoot, "artifact.bin", "2".repeat(64), url)
      val repinned = downloadFileToCacheLocation(url, communityRoot)
      Assertions.assertNotEquals(first, repinned)
      Assertions.assertEquals("second", Files.readString(repinned))
    }
  }

  @Test
  fun `preloaded-only rejects an undeclared URL before network or cache lookup`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot(preloadedOnly = true) { communityRoot, _, manifestRoot ->
      Files.writeString(manifestRoot.resolve("declared.bin"), "declared")
      writeManifest(manifestRoot, "declared.bin", "3".repeat(64), "https://example.invalid/declared.bin")

      val error = Assertions.assertThrows(IllegalStateException::class.java) {
        runBlocking {
          downloadFileToCacheLocation("http://127.0.0.1:9/not-declared.bin", communityRoot)
        }
      }
      Assertions.assertTrue(error.message!!.contains(BuildDependenciesConstants.PRELOADED_DOWNLOADS_ONLY_PROPERTY), error.message)
    }
  }

  @Test
  fun `a manifest supplies what it declares and leaves the rest to the network`(): Unit = runBlocking(Dispatchers.Default) {
    // a dev-mode launch of any product reaches for archives no shared set enumerates - a Go debugger, a
    // .NET SDK, notebook front-end resources - so an undeclared URL is a download, not a failure
    withPreloadedTestRoot { communityRoot, cache, manifestRoot ->
      Files.writeString(manifestRoot.resolve("declared.bin"), "declared")
      writeManifest(manifestRoot, "declared.bin", "3".repeat(64), "https://example.invalid/declared.bin")

      val content = "served-${System.nanoTime()}"
      val path = "/undeclared-${System.nanoTime()}.bin"
      val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
      server.createContext(path) { exchange ->
        val response = content.toByteArray()
        exchange.sendResponseHeaders(200, response.size.toLong())
        exchange.responseBody.use { it.write(response) }
      }
      server.start()
      try {
        val declared = downloadFileToCacheLocation("https://example.invalid/declared.bin", communityRoot)
        Assertions.assertEquals("declared", Files.readString(declared))

        val downloaded = downloadFileToCacheLocation("http://127.0.0.1:${server.address.port}$path", communityRoot)
        Assertions.assertTrue(downloaded.startsWith(cache), "$downloaded must be under $cache")
        Assertions.assertEquals(content, Files.readString(downloaded))
      }
      finally {
        server.stop(0)
      }
    }
  }

  @Test
  fun `preloaded manifest rejects malformed metadata and missing runfiles`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, _, manifestRoot ->
      val manifest = manifestRoot.resolve("preloaded-downloads-v1.tsv")
      Files.writeString(manifest, "wrong-header\n")
      val malformed = Assertions.assertThrows(IllegalStateException::class.java) {
        runBlocking { downloadFileToCacheLocation("https://example.invalid/missing.bin", communityRoot) }
      }
      Assertions.assertTrue(malformed.message!!.contains("must start with"), malformed.message)

      writeManifest(manifestRoot, "missing.bin", "4".repeat(64), "https://example.invalid/missing.bin")
      val missing = Assertions.assertThrows(IllegalStateException::class.java) {
        runBlocking { downloadFileToCacheLocation("https://example.invalid/missing.bin", communityRoot) }
      }
      Assertions.assertTrue(missing.message!!.contains("missing runfile"), missing.message)
    }
  }

  @Test
  fun `several manifests are one inventory, each resolved against its own directory`(): Unit = runBlocking(Dispatchers.Default) {
    // one manifest per Bazel repository: a dependency set is split so that bumping one pinned version
    // refetches only its own artifact
    withPreloadedTestRoot(preloadedOnly = true) { communityRoot, cache, manifestRoot ->
      val first = manifestRoot.resolve("first")
      val second = manifestRoot.resolve("second")
      Files.createDirectories(first)
      Files.createDirectories(second)
      Files.writeString(first.resolve("one.bin"), "one")
      Files.writeString(second.resolve("two.bin"), "two")
      writeManifest(first, "one.bin", "7".repeat(64), "https://example.invalid/one.bin")
      writeManifest(second, "two.bin", "8".repeat(64), "https://example.invalid/two.bin")
      System.setProperty(
        BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY,
        "${first.resolve("preloaded-downloads-v1.tsv")},${second.resolve("preloaded-downloads-v1.tsv")}",
      )

      val one = downloadFileToCacheLocation("https://example.invalid/one.bin", communityRoot)
      val two = downloadFileToCacheLocation("https://example.invalid/two.bin", communityRoot)
      Assertions.assertTrue(one.startsWith(cache))
      Assertions.assertEquals("one", Files.readString(one))
      Assertions.assertEquals("two", Files.readString(two))

      // an undeclared URL is still an error, and the merged inventory is the thing it is measured against
      val undeclared = Assertions.assertThrows(IllegalStateException::class.java) {
        runBlocking { downloadFileToCacheLocation("http://127.0.0.1:9/three.bin", communityRoot) }
      }
      Assertions.assertTrue(undeclared.message!!.contains(BuildDependenciesConstants.PRELOADED_DOWNLOADS_ONLY_PROPERTY), undeclared.message)

      // two repositories claiming one URL would make the winner depend on flag order
      writeManifest(second, "two.bin", "8".repeat(64), "https://example.invalid/one.bin")
      val conflict = Assertions.assertThrows(IllegalStateException::class.java) {
        runBlocking { downloadFileToCacheLocation("https://example.invalid/one.bin", communityRoot) }
      }
      Assertions.assertTrue(conflict.message!!.contains("redeclares URL"), conflict.message)
    }
  }

  @Test
  fun `extraction reads a preloaded archive without writing anywhere near it`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, cache, manifestRoot ->
      val url = "https://example.invalid/preloaded.zip"
      val archive = manifestRoot.resolve("preloaded.zip")
      writeZip(archive, "hello.txt", "hello")
      writeManifest(manifestRoot, "preloaded.zip", "5".repeat(64), url)

      // the runfiles tree can be a read-only share; extraction must not need to write into it
      val readOnly = setOf(OWNER_READ, OWNER_EXECUTE)
      Files.setPosixFilePermissions(manifestRoot, readOnly)
      try {
        val extracted = resolveAndExtractToCacheLocation(url, communityRoot)
        Assertions.assertTrue(extracted.startsWith(cache), "$extracted must be under $cache")
        Assertions.assertEquals("hello", Files.readString(extracted.resolve("hello.txt")))
        Assertions.assertEquals(extracted, resolveAndExtractToCacheLocation(url, communityRoot))
      }
      finally {
        Files.setPosixFilePermissions(manifestRoot, setOf(OWNER_READ, OWNER_WRITE, OWNER_EXECUTE))
      }
    }
  }

  @Test
  fun `extraction of the same content from two paths lands in one cache directory`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, _, manifestRoot ->
      val url = "https://example.invalid/moving.zip"
      val sha256 = "6".repeat(64)
      val first = manifestRoot.resolve("a/moving.zip")
      Files.createDirectories(first.parent)
      writeZip(first, "payload.txt", "payload")
      Files.writeString(manifestRoot.resolve("preloaded-downloads-v1.tsv"), "intellij-build-downloads\t1\na/moving.zip\t$sha256\t$url\n")
      val fromFirstPath = resolveAndExtractToCacheLocation(url, communityRoot)

      // the same declared content, reached through the path a different test target or sandbox would give it
      val second = manifestRoot.resolve("b/moving.zip")
      Files.createDirectories(second.parent)
      writeZip(second, "payload.txt", "payload")
      Files.writeString(manifestRoot.resolve("preloaded-downloads-v1.tsv"), "intellij-build-downloads\t1\nb/moving.zip\t$sha256\t$url\n")
      val fromSecondPath = resolveAndExtractToCacheLocation(url, communityRoot)

      Assertions.assertEquals(fromFirstPath, fromSecondPath)
      Assertions.assertEquals("payload", Files.readString(fromSecondPath.resolve("payload.txt")))
    }
  }

  @Test
  fun `extraction keyed by path treats two presentations of one archive as one entry`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, _, manifestRoot ->
      val archive = manifestRoot.resolve("local.zip")
      writeZip(archive, "payload.txt", "payload")
      writeManifest(manifestRoot, "local.zip", "7".repeat(64), "https://example.invalid/local.zip")

      val direct = extractFileToCacheLocation(archive, communityRoot)
      val dotted = extractFileToCacheLocation(archive.parent.resolve(".").resolve(archive.fileName), communityRoot)
      val roundTripped = extractFileToCacheLocation(
        archive.parent.resolve("..").resolve(manifestRoot.fileName).resolve(archive.fileName),
        communityRoot,
      )

      Assertions.assertEquals(direct, dotted)
      Assertions.assertEquals(direct, roundTripped)
      Assertions.assertEquals("payload", Files.readString(direct.resolve("payload.txt")))
    }
  }

  @Test
  fun `the blocking extract entry point shares its cache entry with the suspending one`(): Unit = runBlocking(Dispatchers.Default) {
    withPreloadedTestRoot { communityRoot, cache, manifestRoot ->
      val archive = manifestRoot.resolve("blocking.zip")
      writeZip(archive, "payload.txt", "payload")
      writeManifest(manifestRoot, "blocking.zip", "8".repeat(64), "https://example.invalid/blocking.zip")

      // a Java caller reaches extraction through here, from whatever thread it happens to be on
      val blocking = withContext(Dispatchers.IO) {
        BuildDependenciesDownloader.extractFileToCacheLocation(communityRoot, archive)
      }
      Assertions.assertTrue(blocking.startsWith(cache), "$blocking must be under $cache")
      Assertions.assertEquals("payload", Files.readString(blocking.resolve("payload.txt")))

      // and the suspending one must land on that very directory, and find it up to date
      val extractCount = BuildDependenciesDownloader.getExtractCount()
      Assertions.assertEquals(blocking, extractFileToCacheLocation(archive, communityRoot))
      Assertions.assertEquals(extractCount, BuildDependenciesDownloader.getExtractCount())
    }
  }

  private fun writeZip(target: Path, entryName: String, content: String) {
    ZipOutputStream(Files.newOutputStream(target)).use { zip ->
      zip.putNextEntry(ZipEntry(entryName))
      zip.write(content.toByteArray())
      zip.closeEntry()
    }
  }

  private suspend fun withPreloadedTestRoot(
    preloadedOnly: Boolean = false,
    action: suspend (BuildDependenciesCommunityRoot, Path, Path) -> Unit,
  ) {
    val root = Files.createTempDirectory("preloaded-downloads-test")
    val community = root.resolve("community")
    val cache = root.resolve("cache")
    val manifestRoot = root.resolve("runfiles")
    Files.createDirectories(community)
    Files.createDirectories(manifestRoot)
    Files.createFile(community.resolve("intellij.idea.community.main.iml"))
    val manifest = manifestRoot.resolve("preloaded-downloads-v1.tsv")
    val oldCache = System.getProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY)
    val oldManifest = System.getProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY)
    val oldPreloadedOnly = System.getProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_ONLY_PROPERTY)
    System.setProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY, cache.toString())
    System.setProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, manifest.toString())
    restoreProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_ONLY_PROPERTY, if (preloadedOnly) "true" else null)
    try {
      action(BuildDependenciesCommunityRoot(community), cache, manifestRoot)
    }
    finally {
      restoreProperty(BuildDependenciesConstants.DOWNLOAD_CACHE_DIR_PROPERTY, oldCache)
      restoreProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_MANIFEST_PROPERTY, oldManifest)
      restoreProperty(BuildDependenciesConstants.PRELOADED_DOWNLOADS_ONLY_PROPERTY, oldPreloadedOnly)
      BuildDependenciesUtil.deleteFileOrFolder(root)
    }
  }

  private fun writeManifest(root: Path, name: String, sha256: String, url: String) {
    Files.writeString(root.resolve("preloaded-downloads-v1.tsv"), "intellij-build-downloads\t1\n$name\t$sha256\t$url\n")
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
