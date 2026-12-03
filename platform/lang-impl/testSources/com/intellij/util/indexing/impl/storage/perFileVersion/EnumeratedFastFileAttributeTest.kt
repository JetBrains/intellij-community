// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.impl.storage.perFileVersion

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.openapi.vfs.newvfs.FileAttribute
import com.intellij.testFramework.VfsTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.util.indexing.impl.perFileVersion.EnumeratedFastFileAttribute
import com.intellij.util.io.KeyDescriptor
import com.intellij.util.io.PersistentEnumerator
import com.intellij.util.io.delete
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.DataInput
import java.io.DataOutput
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicInteger
import kotlin.io.path.exists
import kotlin.io.path.isDirectory
import kotlin.io.path.isRegularFile

private data class EnumeratedTestClass(val testIntField: Int)

private class EnumeratedTestClassDescriptor : KeyDescriptor<EnumeratedTestClass> {
  override fun isEqual(val1: EnumeratedTestClass?, val2: EnumeratedTestClass?): Boolean = val1 == val2

  override fun getHashCode(value: EnumeratedTestClass?): Int = value?.testIntField ?: 0

  override fun save(out: DataOutput, value: EnumeratedTestClass?) {
    if (value == null) {
      out.writeLong(Long.MIN_VALUE)
    }
    else {
      out.writeLong(value.testIntField.toLong())
    }
  }

  override fun read(inp: DataInput): EnumeratedTestClass? {
    val readLong = inp.readLong()
    return if (readLong == Long.MIN_VALUE) {
      null
    }
    else {
      EnumeratedTestClass(readLong.toInt())
    }
  }
}

@TestApplication
class EnumeratedFastFileAttributeTest {
  companion object {
    private val fileAttrCounter: AtomicInteger = AtomicInteger()
  }

  private val tempFixture = vfsDeletedTempPathFixture()
  private val temp: Path get() = tempFixture.get()
  private val virtualFileRoot: VirtualFile by lazy {
    checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByNioPath(temp)) { "Cannot find virtual file by $temp" }
  }

  private val toClose: MutableList<EnumeratedFastFileAttribute<*>> = arrayListOf()

  @AfterEach
  fun tearDown() {
    for (storage in toClose) {
      storage.closeAndUnsafelyUnmap()
    }
  }

  private fun createFileAttribute(version: Int = 0): FileAttribute {
    return FileAttribute("EnumeratedFastFileAttributeTest.${fileAttrCounter.getAndIncrement()}", version, true)
  }

  private fun createEnumeratedFastFileAttribute(dir: Path,
                                                vfsVersion: Long = 12345,
                                                fileAttributeVersion: Int = 0): EnumeratedFastFileAttribute<EnumeratedTestClass> =
    EnumeratedFastFileAttribute(dir, createFileAttribute(fileAttributeVersion), EnumeratedTestClassDescriptor(), vfsVersion) {
      PersistentEnumerator(it, EnumeratedTestClassDescriptor(), 32)
    }.also(toClose::add)

  @Test
  fun testDirCreatedAutomatically() {
    val dir = Files.createTempDirectory(temp, "dir").resolve("a/b")
    assertFalse(dir.exists())
    createEnumeratedFastFileAttribute(dir).use {
      assertTrue(dir.isDirectory())
    }
  }

  @Test
  fun testOpenWriteReadClose() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir).use { storage ->
      storage.writeEnumerated(f.id, w)
      val r = storage.readEnumerated(f.id)
      assertEquals(w, r)
    }
  }

  @Test
  fun testOpenWriteClose_OpenReadClose() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertEquals(w, r)
    }
  }

  @Test
  fun testOpenWriteClose_Delete_OpenReadClose() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    dir.delete(recursively = true)

    createEnumeratedFastFileAttribute(dir).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertNull(r)
    }
  }

  @Test
  fun testOpenWriteClose_VfsChange_OpenReadWriteClose_OpenReadClose() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir, vfsVersion = 1).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir, vfsVersion = 2).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertNull(r)
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir, vfsVersion = 2).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertEquals(w, r)
    }
  }

  @Test
  fun testOpenWriteClose_VfsChange_OpenReadWriteClose_VfsChangeBack_OpenReadClose() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir, vfsVersion = 1).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir, vfsVersion = 2).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertNull(r)
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir, vfsVersion = 1).use { storage ->
      val r = storage.readEnumerated(f.id)
      assertNull(r)
    }
  }

  @Test
  fun testStorageVersionChange() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir, fileAttributeVersion = 0).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    createEnumeratedFastFileAttribute(dir, fileAttributeVersion = 1).use { storage ->
      val read = storage.readEnumerated(f.id)
      assertNull(read)
    }
  }

  @Test // IDEA-337085, IDEA-337109
  fun testStorageRecreatedAfterCorruption() {
    val dir = Files.createTempDirectory(temp, "dir")
    val f = VfsTestUtil.createFile(virtualFileRoot, "test", "content".toByteArray()) as VirtualFileWithId
    val w = EnumeratedTestClass(1)

    createEnumeratedFastFileAttribute(dir).use { storage ->
      storage.writeEnumerated(f.id, w)
    }

    // corrupt enum file
    val enumFile = dir.resolve("enumerator")
    assertTrue(enumFile.isRegularFile())
    RandomAccessFile(enumFile.toFile(), "rw").use {
      val header = it.readInt()
      it.seek(0)
      it.writeInt(header + 1)
    }

    createEnumeratedFastFileAttribute(dir).use { storage ->
      val read = storage.readEnumerated(f.id)
      assertNull(read)
    }
  }
}