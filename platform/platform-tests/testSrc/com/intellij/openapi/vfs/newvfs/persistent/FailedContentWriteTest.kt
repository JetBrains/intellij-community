// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent

import com.intellij.openapi.application.writeAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

/**
 * A failed write of the file content to the disk must leave the VFS with the content that is still on the disk.
 * The fixture is a [TempFileSystem] whose output stream fails on demand, as the stream of a file that another process holds open.
 * The write fails when the stream opens or when it closes: the real file systems can fail at both points.
 */
@TestApplication
class FailedContentWriteTest {
  private val fs = FailingWriteTempFileSystem()

  private val oldContent = ByteArray(1000) { (it * 7 + 3).toByte() }

  @ParameterizedTest
  @EnumSource(FailurePoint::class)
  fun `a failed write of longer content leaves the old content in the VFS`(failurePoint: FailurePoint): Unit = timeoutRunBlocking {
    val file = createFileWithOldContent()
    val newContent = ByteArray(oldContent.size + 512) { (it * 11 + 5).toByte() }

    failedWrite(file, newContent, failurePoint)

    // a stale length with the new content would return the prefix of the new content
    assertThat(file.contentsToByteArray())
      .describedAs("the disk was not changed, so the VFS must return the old content, not a prefix of the new one")
      .isEqualTo(oldContent)
  }

  @ParameterizedTest
  @EnumSource(FailurePoint::class)
  fun `a failed write of shorter content leaves the old content in the VFS`(failurePoint: FailurePoint): Unit = timeoutRunBlocking {
    val file = createFileWithOldContent()
    val newContent = ByteArray(oldContent.size - 512) { (it * 11 + 5).toByte() }

    failedWrite(file, newContent, failurePoint)

    // a stale length with the new content would return the whole new content
    assertThat(file.contentsToByteArray())
      .describedAs("the disk was not changed, so the VFS must return the old content, not the new one")
      .isEqualTo(oldContent)
  }

  @ParameterizedTest
  @EnumSource(FailurePoint::class)
  fun `a failed write does not change the stream content in the VFS`(failurePoint: FailurePoint): Unit = timeoutRunBlocking {
    val file = createFileWithOldContent()

    failedWrite(file, ByteArray(oldContent.size + 512) { (it * 11 + 5).toByte() }, failurePoint)

    assertThat(file.inputStream.use { it.readAllBytes() })
      .describedAs("the stream and the byte array of the VFS must agree with the disk")
      .isEqualTo(oldContent)
  }

  private suspend fun createFileWithOldContent(): VirtualFile {
    val root = checkNotNull(ManagingFS.getInstance().findRoot("/", fs))
    val file = writeAction {
      root.createChildData(this, "a.bin").also { it.setBinaryContent(oldContent) }
    }
    // loads the old content into the VFS, as the reporter's plugin does before the write
    assertThat(file.contentsToByteArray()).isEqualTo(oldContent)
    return file
  }

  private suspend fun failedWrite(file: VirtualFile, newContent: ByteArray, failurePoint: FailurePoint) {
    fs.failurePoint = failurePoint
    assertThrows<IOException>("the file system fails the write") {
      writeAction { file.setBinaryContent(newContent) }
    }
    fs.failurePoint = null
    assertThat(fs.contentsToByteArray(file)).describedAs("precondition: the disk keeps the old content").isEqualTo(oldContent)
  }
}

/** The point of the write where [FailingWriteTempFileSystem] fails, before it changes anything */
enum class FailurePoint { OPEN, CLOSE }

/** Every write to a file fails at [failurePoint], if it is set */
private class FailingWriteTempFileSystem : TempFileSystem() {
  private val protocol = "failing-write-${System.identityHashCode(this)}"

  @Volatile
  var failurePoint: FailurePoint? = null

  override fun getProtocol(): String = protocol

  override fun getOutputStream(file: VirtualFile, requestor: Any?, modStamp: Long, timeStamp: Long): OutputStream {
    when (failurePoint) {
      FailurePoint.OPEN -> throw IOException(BUSY_MESSAGE)
      // the stream of a real file system writes the bytes to the disk on close, so the failure is reported there
      FailurePoint.CLOSE -> return object : ByteArrayOutputStream() {
        override fun close(): Unit = throw IOException(BUSY_MESSAGE)
      }
      null -> return super.getOutputStream(file, requestor, modStamp, timeStamp)
    }
  }

  private companion object {
    const val BUSY_MESSAGE = "The process cannot access the file because it is being used by another process"
  }
}