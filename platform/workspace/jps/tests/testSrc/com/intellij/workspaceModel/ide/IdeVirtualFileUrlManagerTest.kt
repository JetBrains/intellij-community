// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.pointers.VirtualFilePointer
import com.intellij.platform.backend.workspace.impl.VirtualFileUrlWithVirtualFile
import com.intellij.platform.backend.workspace.storeAndGet
import com.intellij.platform.backend.workspace.virtualFile
import com.intellij.testFramework.LightVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.workspaceModel.ide.impl.IdeVirtualFileUrlManagerImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText

@TestApplication
internal class IdeVirtualFileUrlManagerTest {
  private val dirFixture = tempPathFixture()

  @Test
  fun `a file without an ID is not cached`() {
    val manager = IdeVirtualFileUrlManagerImpl()
    val file = LightVirtualFile("test.txt")

    val url = manager.storeAndGet(file) as VirtualFileUrlWithVirtualFile

    assertThat(url.getCachedVirtualFile()).isNull()
  }

  @Test
  fun `a file without an ID is not cached after URL lookup`() {
    val manager = IdeVirtualFileUrlManagerImpl()
    val url = manager.storeAndGet("http://example.invalid/test.txt")
    val pointer = url as VirtualFilePointer
    val cache = url as VirtualFileUrlWithVirtualFile

    assertThat(pointer.file).isNotNull().isNotInstanceOf(VirtualFileWithId::class.java)
    assertThat(cache.getCachedVirtualFile()).isNull()

    assertThat(pointer.isValid).isTrue()
    assertThat(cache.getCachedVirtualFile()).isNull()
  }

  @Test
  fun `a file with an ID is cached`() {
    val manager = IdeVirtualFileUrlManagerImpl()
    val file = object : LightVirtualFile("test.txt"), VirtualFileWithId {
      override fun getId(): Int = 1
    }

    val url = manager.storeAndGet(file) as VirtualFileUrlWithVirtualFile

    assertThat(url.getCachedVirtualFile()).isSameAs(file)
  }

  @Test
  fun `a found file stays cached after another file loads into VFS`() {
    val dir = dirFixture.get()
    val path = dir.resolve("found.txt").also { it.writeText("1") }
    val otherPath = dir.resolve("other").createDirectories().resolve("other.txt").also { it.writeText("2") }
    val url = IdeVirtualFileUrlManagerImpl().storeAndGet(path.toUrl())
    val file = url.virtualFile
    assertThat(file).isNotNull()

    val fileManager = VirtualFileManager.getInstance()
    val modificationCount = fileManager.modificationCount
    assertThat(fileManager.findFileByUrl(otherPath.toUrl())).isNotNull()
    assertThat(fileManager.modificationCount).isNotEqualTo(modificationCount)

    assertThat((url as VirtualFileUrlWithVirtualFile).getCachedVirtualFile()).isSameAs(file)
  }

  @Test
  fun `a found file leaves the cache after a rename`(): Unit = timeoutRunBlocking {
    val path = dirFixture.get().resolve("old.txt").also { it.writeText("1") }
    val url = IdeVirtualFileUrlManagerImpl().storeAndGet(path.toUrl())
    val file = url.virtualFile!!

    edtWriteAction { file.rename(this@IdeVirtualFileUrlManagerTest, "new.txt") }

    assertThat((url as VirtualFileUrlWithVirtualFile).getCachedVirtualFile()).isNull()
    assertThat(url.virtualFile).isNull()
  }

  @Test
  fun `a found file leaves the cache after a delete`(): Unit = timeoutRunBlocking {
    val path = dirFixture.get().resolve("deleted.txt").also { it.writeText("1") }
    val url = IdeVirtualFileUrlManagerImpl().storeAndGet(path.toUrl())
    val file = url.virtualFile!!

    edtWriteAction { file.delete(this@IdeVirtualFileUrlManagerTest) }

    assertThat((url as VirtualFileUrlWithVirtualFile).getCachedVirtualFile()).isNull()
    assertThat(url.virtualFile).isNull()
  }

  @Test
  fun `an absent file is found after VFS creates it`(): Unit = timeoutRunBlocking {
    val dir = dirFixture.get()
    val dirFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
    val url = IdeVirtualFileUrlManagerImpl().storeAndGet(dir.resolve("created.txt").toUrl())
    assertThat(url.virtualFile).isNull()

    val created: VirtualFile = edtWriteAction { dirFile.createChildData(this@IdeVirtualFileUrlManagerTest, "created.txt") }

    assertThat(url.virtualFile).isEqualTo(created)
  }

  private fun Path.toUrl(): String = "file://$invariantSeparatorsPathString"
}
