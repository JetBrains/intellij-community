// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.editorTabGrouping.impl

import com.intellij.openapi.application.EDT
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.Timeout

@TestApplication
@Timeout(30)
class TabGroupingControllerTest {
  private val project = projectFixture()

  private class Request(val files: List<TabFile>) {
    val result = CompletableDeferred<Map<TabFile, TabMembership>>()
  }

  private class Resolver(private val ignoreCancellation: Boolean = false) : DirectoryGroupResolver() {
    val requests = Channel<Request>(Channel.UNLIMITED)
    override suspend fun resolve(files: List<TabFile>, frame: TabFrameSnapshot?): Map<TabFile, TabMembership> {
      val request = Request(files)
      requests.send(request)
      return if (ignoreCancellation) withContext(NonCancellable) { request.result.await() } else request.result.await()
    }
  }

  @Test
  fun `disabled grouping never calls the resolver`(): Unit = timeoutRunBlocking {
    val resolver = Resolver()
    val scope = this
    withContext(Dispatchers.EDT) {
      val controller = TabGroupingController(scope, resolver) {}
      controller.refresh(setOf(TabFile(LightVirtualFile("a"), project.get())), false)
      assertEquals(0, controller.retainedFileCount)
    }
    assertFalse(resolver.requests.tryReceive().isSuccess)
  }

  @Test
  fun `a new source of one tab does not stop the request of another tab`(): Unit = timeoutRunBlocking {
    val project = project.get()
    val first = TabFile(LocalTestFile("/a/First.kt"), project)
    val second = TabFile(LocalTestFile("/a/Second.kt"), project)
    val resolver = Resolver()
    val published = Channel<Unit>(Channel.UNLIMITED)
    val scope = this
    val controller = withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.also {
        it.frameChanged(frameOf("/a" to project))
        it.refresh(listOf(first, second), true, groupByProject = true)
      }
    }
    val both = resolver.requests.receive()
    assertEquals(listOf(first, second), both.files)
    val changed = second.copy(source = TabSource.Known())
    withContext(Dispatchers.EDT) { controller.sourcesChanged(listOf(first, changed)) }
    val one = resolver.requests.receive()
    assertEquals(listOf(changed), one.files)
    both.result.complete(mapOf(first to TabGroup("A", "a"), second to TabGroup("Old", "old")))
    published.receive()
    withContext(Dispatchers.EDT) {
      assertEquals("a", controller.group(first)?.key)
      assertNull(controller.group(changed))
      assertFalse(controller.isResolved(changed))
    }
    one.result.complete(mapOf(changed to TabGroup("New", "new")))
    published.receive()
    withContext(Dispatchers.EDT) { assertEquals("new", controller.group(changed)?.key) }
  }

  @Test
  fun `a loading source clears the group at once and needs no request`(): Unit = timeoutRunBlocking {
    val project = project.get()
    val tab = TabFile(LocalTestFile("/a/File.kt"), project)
    var publications = 0
    val controller = TabGroupingController(this, DirectoryGroupResolver()) { publications++ }
    withContext(Dispatchers.EDT) {
      controller.frameChanged(frameOf("/a" to project))
      controller.refresh(listOf(tab), true, groupByProject = true)
    }
    controller.awaitResolution()
    withContext(Dispatchers.EDT) {
      assertEquals(EditorTabGroupingProvider.projectGroup(project), controller.group(tab))
      assertEquals(1, publications)
      val loading = tab.copy(source = TabSource.Loading)
      controller.sourcesChanged(listOf(loading))
      assertNull(controller.group(loading))
      assertTrue(controller.isResolved(loading), "A long load must not hold the collapse of the other groups")
      assertEquals(2, publications)
      controller.frameChanged(frameOf("/a" to project, "/b" to project))
      assertEquals(2, publications, "The same answer needs no publication")
    }
  }

  @Test
  fun `the tabs wait for the folders of the frame and lose their groups with them`(): Unit = timeoutRunBlocking {
    val project = project.get()
    val tab = TabFile(LocalTestFile("/a/File.kt"), project)
    var publications = 0
    val gate = CompletableDeferred<Unit>()
    val controller = TabGroupingController(this, TestGroupResolver().also { it.gate = gate }) { publications++ }
    withContext(Dispatchers.EDT) {
      val loading = TabFile(LocalTestFile("/a/Loading.kt"), project, source = TabSource.Loading)
      controller.refresh(listOf(tab, loading), true, groupByProject = true)
      assertFalse(controller.isResolved(tab))
      assertFalse(controller.isResolved(loading))
      controller.frameChanged(frameOf("/a" to project))
      assertFalse(controller.isResolved(tab))
      assertTrue(controller.isResolved(loading))
      assertEquals(1, publications, "The tab that loads has its answer")
    }
    gate.complete(Unit)
    controller.awaitResolution()
    withContext(Dispatchers.EDT) {
      assertEquals(project.name, controller.group(tab)?.name)
      controller.frameChanged(null)
      assertNull(controller.group(tab))
      controller.refresh(emptyList(), true, groupByProject = true)
      assertEquals(0, controller.retainedFileCount)
      assertEquals(0, controller.observedPathCount)
    }
  }

  @Test
  fun `closed files are removed from the cache`(): Unit = timeoutRunBlocking {
    val file = TabFile(LightVirtualFile("a"), project.get())
    val resolver = Resolver()
    val published = Channel<Unit>(Channel.UNLIMITED)
    val scope = this
    val controller = withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.also { it.refresh(setOf(file), true) }
    }
    resolver.requests.receive().result.complete(mapOf(file to TabGroup("A", "A")))
    published.receive()
    withContext(Dispatchers.EDT) {
      assertEquals(1, controller.retainedFileCount)
      controller.refresh(emptySet(), true)
      assertEquals(0, controller.retainedFileCount)
      assertNull(controller.group(file))
    }
  }

  @Test
  fun `stale resolution cannot replace newer membership`(): Unit = timeoutRunBlocking {
    val file = TabFile(LightVirtualFile("a"), project.get())
    val resolver = Resolver(ignoreCancellation = true)
    val published = Channel<Unit>(Channel.UNLIMITED)
    val scope = this
    val controller = withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.also { it.refresh(setOf(file), true) }
    }
    val old = resolver.requests.receive()
    withContext(Dispatchers.EDT) { controller.invalidate() }
    published.receive()
    val current = resolver.requests.receive()
    current.result.complete(mapOf(file to TabGroup("New", "new")))
    published.receive()
    old.result.complete(mapOf(file to TabGroup("Old", "old")))
    withContext(Dispatchers.EDT) { assertEquals("new", controller.group(file)?.key) }
  }

  @Test
  fun `disabling cancels pending resolution`(): Unit = timeoutRunBlocking {
    val file = TabFile(LightVirtualFile("a"), project.get())
    val resolver = Resolver()
    val scope = this
    val published = Channel<Unit>(Channel.UNLIMITED)
    val controller = withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.also { it.refresh(setOf(file), true) }
    }
    val pending = resolver.requests.receive()
    withContext(Dispatchers.EDT) { controller.refresh(setOf(file), false) }
    pending.result.complete(mapOf(file to TabGroup("A", "A")))
    withContext(Dispatchers.EDT) {
      assertNull(controller.group(file))
      assertEquals(0, controller.retainedFileCount)
    }
    assertFalse(published.tryReceive().isSuccess)
  }

  @Test
  fun `resolution publication waits for drag and preview completion`(): Unit = timeoutRunBlocking {
    val file = TabFile(LightVirtualFile("a"), project.get())
    val resolver = Resolver()
    val scope = this
    val published = Channel<Unit>(Channel.UNLIMITED)
    val controller = withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.also {
        it.dragStateChanged(true)
        it.previewStateChanged(true)
        it.refresh(setOf(file), true)
      }
    }
    resolver.requests.receive().result.complete(mapOf(file to TabGroup("A", "A")))
    withContext(Dispatchers.EDT) { controller.dragStateChanged(false) }
    assertFalse(published.tryReceive().isSuccess)
    withContext(Dispatchers.EDT) { controller.previewStateChanged(false) }
    published.receive()
    withContext(Dispatchers.EDT) { assertEquals("A", controller.group(file)?.key) }
  }

  @Test
  fun `disposal prevents late publication`(): Unit = timeoutRunBlocking {
    val owner = SupervisorJob(coroutineContext[kotlinx.coroutines.Job])
    val scope = CoroutineScope(coroutineContext + owner)
    val resolver = Resolver()
    val published = Channel<Unit>(Channel.UNLIMITED)
    withContext(Dispatchers.EDT) {
      TabGroupingController(scope, resolver) { published.trySend(Unit) }.refresh(setOf(TabFile(LightVirtualFile("a"), project.get())), true)
    }
    val request = resolver.requests.receive()
    owner.cancelAndJoin()
    request.result.complete(emptyMap())
    assertFalse(published.tryReceive().isSuccess)
  }
}
