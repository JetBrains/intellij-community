// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.impl

import com.intellij.openapi.Disposable
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.pointers.VirtualFilePointer
import com.intellij.openapi.vfs.pointers.VirtualFilePointerListener
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@TestApplication
internal class VirtualFilePointerContainerImplTest {
  @TestDisposable
  lateinit var disposable: Disposable

  @Test
  fun `getFiles returns the new file when the modification count changes during a cache build`() {
    val oldFile = LightVirtualFile("old.txt")
    val newFile = LightVirtualFile("new.txt")
    val pointer = FakePointer("temp:///a", oldFile)
    val manager = FakePointerManager(pointer)
    val container = VirtualFilePointerContainerImpl(manager, disposable, null)
    container.add(pointer.getUrl())

    val pause = pointer.pauseNextGetFile()
    val build = CompletableFuture.supplyAsync { container.files }
    assertThat(pause.entered.await(1, TimeUnit.MINUTES)).describedAs("the build reads the paused pointer").isTrue()
    pointer.target = newFile
    manager.incModificationCount()
    pause.release.countDown()
    assertThat(build.get()).containsExactly(oldFile)

    assertThat(container.files).containsExactly(newFile)
  }

  @Test
  fun `getFiles returns an added url when the add runs during a cache build`() {
    val fileA = LightVirtualFile("a.txt")
    val fileB = LightVirtualFile("b.txt")
    val pointerA = FakePointer("temp:///a", fileA)
    val pointerB = FakePointer("temp:///b", fileB)
    val manager = FakePointerManager(pointerA, pointerB)
    val container = VirtualFilePointerContainerImpl(manager, disposable, null)
    container.add(pointerA.getUrl())

    val pause = pointerA.pauseNextGetFile()
    val build = CompletableFuture.supplyAsync { container.files }
    assertThat(pause.entered.await(1, TimeUnit.MINUTES)).describedAs("the build reads the paused pointer").isTrue()
    container.add(pointerB.getUrl())
    pause.release.countDown()
    build.get()

    assertThat(container.files).containsExactly(fileA, fileB)
  }
}

private class Pause {
  val entered = CountDownLatch(1)
  val release = CountDownLatch(1)
}

private class FakePointer(private val url: String, @Volatile var target: VirtualFile?) : VirtualFilePointer {
  @Volatile
  private var pause: Pause? = null

  fun pauseNextGetFile(): Pause = Pause().also { pause = it }

  override fun getFile(): VirtualFile? {
    val file = target
    pause?.let {
      pause = null
      it.entered.countDown()
      check(it.release.await(1, TimeUnit.MINUTES)) { "the test did not release the build" }
    }
    return file
  }

  override fun getUrl(): String = url
  override fun getFileName(): String = url.substringAfterLast('/')
  override fun getPresentableUrl(): String = url
  override fun isValid(): Boolean = true
  override fun toString(): String = url
}

private class FakePointerManager(vararg pointers: FakePointer) : CoreVirtualFilePointerManager() {
  private val pointersByUrl = pointers.associateBy { it.getUrl() }

  override fun create(url: String, parent: Disposable, listener: VirtualFilePointerListener?): VirtualFilePointer =
    pointersByUrl.getValue(url)
}
