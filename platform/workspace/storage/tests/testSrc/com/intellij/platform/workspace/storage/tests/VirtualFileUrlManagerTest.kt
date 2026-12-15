// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.workspace.storage.tests

import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlImpl
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.platform.workspace.storage.url.VirtualFileUrl
import com.intellij.util.containers.TreeNodeProcessingResult
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue


class VirtualFileUrlManagerTest {
  private lateinit var virtualFileManager: VirtualFileUrlManagerImpl

  @BeforeEach
  fun setUp() {
    virtualFileManager = VirtualFileUrlManagerImpl()
  }

  @Test
  fun `check base insert case`() {
    virtualFileManager.storeAndGet("/a/b/a.txt")
    virtualFileManager.storeAndGet("/a/b.txt")
    virtualFileManager.storeAndGet("/c")
    virtualFileManager.storeAndGet("/a/b/d.txt")

    // Every inserted path is retrievable and interned to the same (equal) node; a missing path is not.
    for (path in listOf("/a/b/a.txt", "/a/b.txt", "/c", "/a/b/d.txt")) {
      assertEquals(virtualFileManager.storeAndGet(path), virtualFileManager.get(path))
    }
    assertNull(virtualFileManager.get("/a/b/missing.txt"))

    // Prefix sharing: the subtree under "/a"
    assertEquals(
      setOf(
        virtualFileManager.storeAndGet("/a/b"),
        virtualFileManager.storeAndGet("/a/b/a.txt"),
        virtualFileManager.storeAndGet("/a/b/d.txt"),
        virtualFileManager.storeAndGet("/a/b.txt"),
      ),
      virtualFileManager.storeAndGet("/a").getSubTreeFileUrls().toSet(),
    )
  }

  @Test
  fun `repeated segment names share a single canonical string instance`() {
    val a = virtualFileManager.storeAndGet("/x/src/A.kt")
    val b = virtualFileManager.storeAndGet("/y/src/B.kt")

    // The "src" segment lives under two different parents but must be stored as one interned String
    assertSame(
      a.parent!!.fileName,
      b.parent!!.fileName,
      "the 'src' segment under different parents must be the same canonical String instance",
    )
    assertEquals("src", a.parent!!.fileName)
  }

  @Test
  fun `check insert with duplicates`() {
    val first = virtualFileManager.storeAndGet("/a/b/a.txt")
    repeat(3) {
      assertEquals(first, virtualFileManager.storeAndGet("/a/b/a.txt"))
    }
    // No duplicate nodes are created
    assertEquals(
      setOf(
        virtualFileManager.storeAndGet("/a/b"),
        virtualFileManager.storeAndGet("/a/b/a.txt"),
      ),
      virtualFileManager.storeAndGet("/a").getSubTreeFileUrls().toSet(),
    )
  }

  @Test
  fun `check roundTrip`() {
    for (url in ROUND_TRIP_URLS) {
      roundTrip(url)
    }
  }

  @Test
  fun `segments round trip without the url string`() {
    for (url in ROUND_TRIP_URLS) {
      val segments = url.split('/', '\\')
      val fromUrl = virtualFileManager.storeAndGet(url)
      assertSame(fromUrl, virtualFileManager.fromUrlSegments(segments), url)
      assertEquals(segments, (fromUrl as VirtualFileUrlImpl).getUrlSegments(), url)
    }
  }

  @Test
  fun `check file path`() {
    assertFilePath("/main/a.jar", "jar:///main/a.jar!/")
    assertFilePath("/main/a.jar", "jar:///main/a.jar!")
    assertFilePath("/main/a.jar", "jar:///main/a.jar")
    assertFilePath("/main/a.jar", "file:///main/a.jar")
    assertFilePath("/main/a.jar!/my/class.class", "jar:///main/a.jar!/my/class.class")
    assertFilePath("", "")
  }

  @Test
  fun `check from path`() {
    assertEquals("file://", virtualFileManager.storeAndGet(VfsUtilCore.pathToUrl("")).url)

    fun assertUrlFromPath(path: String) {
      assertEquals(VfsUtil.pathToUrl(path), virtualFileManager.storeAndGet(VfsUtilCore.pathToUrl(path)).url)
    }

    assertUrlFromPath("/main/a.jar")
    assertUrlFromPath("C:\\main\\a.jar")
    assertUrlFromPath("/main/a.jar!/")
    assertUrlFromPath("/main/a.jar!/a.class")
  }

  @Test
  fun `check normalize slashes`() {
    assertEquals("jar://C:/Users/X/a.txt", virtualFileManager.storeAndGet("jar://C:/Users\\X\\a.txt").url)
  }

  @Test
  fun `the overridable factory makes the empty url`() {
    val manager = FactoryTrackingVirtualFileUrlManager()

    val empty = manager.storeAndGet("")

    assertEquals("", empty.url)
    // storeAndGet gives the empty URL to callers. Therefore, the empty URL must have the same class as all other
    // nodes. IdeVirtualFileUrlManagerImpl needs this class to be a VirtualFilePointer.
    assertIs<FactoryTrackingVirtualFileUrl>(empty, "createVirtualFileUrl must make the empty URL")
    assertIs<FactoryTrackingVirtualFileUrl>(manager.storeAndGet("/a/b"))
    assertSame(empty, manager.storeAndGet(""), "the empty URL must be one shared instance")
  }

  @Test
  fun `process children recursively does not create virtual file urls 1`() {
    val manager = CountingVirtualFileUrlManager()
    val expectedUrls = listOf(
      "file:///a",
      "file:///a/b/c/d",
    ).map(manager::storeAndGet)
    val createCalls = manager.createdVirtualFileUrlCount
    val registeredUrls = manager.getCachedVirtualFileUrls().size
    assertEquals(expectedUrls.size, registeredUrls)
    
    val processedUrls = mutableListOf<VirtualFileUrl>()
    assertTrue(
      manager.processChildrenRecursively("file:///a") { url ->
        processedUrls.add(url)
        TreeNodeProcessingResult.CONTINUE
      },
    )
    assertEquals(1, processedUrls.size)
    assertEquals("file:///a/b/c/d", processedUrls.single().url)
    assertEquals(createCalls, manager.createdVirtualFileUrlCount)
    assertEquals(registeredUrls, manager.getCachedVirtualFileUrls().size)
    assertNull(manager.get("file:///a/b"))
    assertNull(manager.get("file:///a/b/c"))
  }

  @Test
  fun `process children recursively does not create virtual file urls 2`() {
    val manager = CountingVirtualFileUrlManager()
    val expectedUrls = listOf(
      "file:///a",
      "file:///a/b",
      "file:///a/b/c/d",
    ).map(manager::storeAndGet)
    val createCalls = manager.createdVirtualFileUrlCount
    val registeredUrls = manager.getCachedVirtualFileUrls().size
    assertEquals(expectedUrls.size, registeredUrls)

    val processedUrls = mutableListOf<VirtualFileUrl>()
    assertTrue(
      manager.processChildrenRecursively("file:///a") { url ->
        processedUrls.add(url)
        TreeNodeProcessingResult.CONTINUE
      },
    )
    assertEquals(2, processedUrls.size)
    val processedUrlsSet = processedUrls.map { it.url }.toSet()
    assertTrue("file:///a/b/c/d" in processedUrlsSet)
    assertTrue("file:///a/b" in processedUrlsSet)
    assertEquals(createCalls, manager.createdVirtualFileUrlCount)
    assertEquals(registeredUrls, manager.getCachedVirtualFileUrls().size)
    assertNull(manager.get("file:///a/b/c"))
  }

  @Test
  fun `different nodes can have the same url and must stay different`() {
    // The two empty segments of "/" both have the URL "/". Therefore, equality that uses only getUrl() is not correct.
    val slash = virtualFileManager.storeAndGet("/")
    val parent = slash.parent!!

    assertEquals("/", slash.url)
    assertEquals("/", parent.url)
    assertNotSame(slash, parent)
    assertEquals(2, hashSetOf(slash, parent).size, "nodes with the same URL must be two different entries")
  }

  private class FactoryTrackingVirtualFileUrlManager : VirtualFileUrlManagerImpl() {
    override fun createVirtualFileUrl(name: String, manager: VirtualFileUrlManagerImpl, parent: VirtualFileUrl?): VirtualFileUrl {
      return FactoryTrackingVirtualFileUrl(name, manager, parent as VirtualFileUrlImpl?)
    }
  }

  private class CountingVirtualFileUrlManager : VirtualFileUrlManagerImpl() {
    var createdVirtualFileUrlCount = 0
      private set

    override fun createVirtualFileUrl(name: String, manager: VirtualFileUrlManagerImpl, parent: VirtualFileUrl?): VirtualFileUrl {
      createdVirtualFileUrlCount++
      return super.createVirtualFileUrl(name, manager, parent)
    }
  }

  private class FactoryTrackingVirtualFileUrl(
    name: String,
    manager: VirtualFileUrlManagerImpl,
    parent: VirtualFileUrlImpl?,
  ) : VirtualFileUrlImpl(name, manager, parent)

  private fun assertFilePath(expectedResult: String?, url: String) {
    assertEquals(expectedResult, virtualFileManager.storeAndGet(url).presentableUrl)
  }

  private fun roundTrip(url: String) {
    assertEquals(url, virtualFileManager.storeAndGet(url).url)
  }
}

private val ROUND_TRIP_URLS = listOf(
  "",
  "/",
  "foobar",
  "file:///a",
  "file:///",
  "file://",
  "file:////",
  "file:///a/",
  "jar://C:/Users/X/.m2/repository/org/jetbrains/intellij/deps/jdom/2.0.6/jdom-2.0.6.jar",
  "jar://C:/Users/X/.m2/repository/org/jetbrains/intellij/deps/jdom/2.0.6/jdom-2.0.6.jar!/",
  "jar://C:/Users/X/.m2/repository/org/jetbrains/intellij/deps/jdom/2.0.6/jdom-2.0.6.jar!//",
  "file://C:/Users/user/Monorepo/intellij/community/java/jdkAnnotations",
  "//wsl.localhost/Ubuntu/home/test/.jdks/openjdk-20.0.1",
)
