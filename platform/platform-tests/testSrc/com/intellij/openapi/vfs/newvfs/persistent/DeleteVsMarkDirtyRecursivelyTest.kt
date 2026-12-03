// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vfs.newvfs.persistent

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.ex.temp.TempFileSystem
import com.intellij.openapi.vfs.newvfs.FileDeletedException
import com.intellij.openapi.vfs.newvfs.FileNavigator
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A background reader (the same walks as the refresh scan or the path resolution do) must not fail while a deep directory
 * tree is deleted in a write action.
 *
 * The reader has no read lock, as in the real refresh. During the delete there was a time window: the file records of the
 * whole subtree are already marked deleted, or the files are already invalidated, but the `children` lists of the nested
 * directories still point to them. A reader that is inside this window gets [FileDeletedException].
 */
@TestApplication
class DeleteVsMarkDirtyRecursivelyTest {

  @Test
  fun `markDirtyRecursively in a background thread survives the delete of a deep tree`() {
    val failure = raceReaderWithDelete { treeRoot, _ ->
      (treeRoot as NewVirtualFile).markDirtyRecursively()
    }

    assertThat(failure)
      .withFailMessage { "markDirtyRecursively() has failed while the tree was deleted: $failure" }
      .isNull()
  }

  /**
   * [FileNavigator.navigate] retries the path resolution on [FileDeletedException] (IJPL-218716), and reports a retry that
   * has succeeded as an error. With the strict deletion order, the retry must not be needed: neither the exception nor
   * the report of a successful retry may appear.
   */
  @Test
  fun `FileNavigator navigate in a background thread needs no retry while a deep tree is deleted`() {
    // A navigation is very short => almost never meets the delete window
    // => use Thread.sleep() to model reader that is preempted (or paused by GC) in the middle of the resolution:
    val slowNavigator = object : FileNavigator<NewVirtualFile> {
      override fun parentOf(file: NewVirtualFile): NewVirtualFile? = FileNavigator.LEXICAL.parentOf(file)

      override fun childOf(parent: NewVirtualFile, childName: String): NewVirtualFile? {
        Thread.sleep(1)
        return FileNavigator.LEXICAL.childOf(parent, childName)
      }
    }
    val failure = raceReaderWithDelete { _, leafPath ->
      FileNavigator.navigate(TempFileSystem.getInstance(), leafPath, slowNavigator)
    }

    assertThat(failure)
      .withFailMessage { "FileNavigator.navigate() needed a retry or failed while the tree was deleted: $failure" }
      .isNull()
  }

  /**
   * Creates a deep tree, then deletes it in a write action, while a background thread calls [read] in a loop.
   * The retry of [FileNavigator.navigate] logs an error, which is not thrown: the error is collected here instead,
   * so a retry that has succeeded is also a failure.
   *
   * @return the first failure of the reader, or null
   */
  private fun raceReaderWithDelete(read: (treeRoot: VirtualFile, leafPath: String) -> Unit): Any? {
    val fs = TempFileSystem.getInstance()
    val tempRoot = WriteAction.computeAndWait<VirtualFile, Exception> {
      fs.findFileByPath("/")!!.createChildDirectory(this, "deleteVsMarkDirty")
    }

    val readerFailure = AtomicReference<Any>()
    val errorCollector = object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
        if (message.contains("exception(s) were thrown during previous attempt")) {
          readerFailure.compareAndSet(null, "navigate() has succeeded only after a retry: $message, caused by: $t")
          return Action.NONE
        }
        return super.processError(category, message, details, t)
      }
    }

    val token = LoggedErrorProcessor.executeWith(errorCollector)
    try {
      repeat(ATTEMPTS) { attempt ->
        // A big tree makes the window wide: deleting the records of all the nodes takes time
        val treeRoot = WriteAction.computeAndWait<VirtualFile, Exception> {
          createTree(tempRoot, "tree-$attempt", DEPTH, BRANCHING)
        }
        val leafPath = "${treeRoot.path}/" + "d0/".repeat(DEPTH - 1) + "file.txt"

        val stop = AtomicBoolean(false)
        val readerStarted = CountDownLatch(1)
        val reader = thread(name = "delete-race-reader-$attempt", isDaemon = true) {
          readerStarted.countDown()
          while (!stop.get() && readerFailure.get() == null) {
            try {
              read(treeRoot, leafPath)
            }
            catch (e: FileDeletedException) {
              // This is the bug: the reader has seen a child that is already deleted, but still listed in .children
              readerFailure.compareAndSet(null, e)
            }
          }
        }

        try {
          assertThat(readerStarted.await(5, TimeUnit.SECONDS)).isTrue
          // Let the reader make a few passes over the intact tree first, so it is "in the middle of a walk" at delete time
          Thread.sleep(1)
          WriteAction.runAndWait<Exception> { treeRoot.delete(this) }
        }
        finally {
          stop.set(true)
          reader.join(TimeUnit.SECONDS.toMillis(10))
        }
        assertThat(reader.isAlive).isFalse
        if (readerFailure.get() != null) return@repeat
      }
    }
    finally {
      token.finish()
      WriteAction.runAndWait<Exception> { tempRoot.delete(this) }
    }
    return readerFailure.get()
  }

  /** Creates dirs [depth] levels deep, [branching] dirs per level, and one file in each dir. All of them stay cached in memory. */
  private fun createTree(parent: VirtualFile, name: String, depth: Int, branching: Int): VirtualFile {
    val dir = parent.createChildDirectory(this, name)
    dir.createChildData(this, "file.txt")
    if (depth > 1) {
      for (i in 0 until branching) {
        createTree(dir, "d$i", depth - 1, branching)
      }
    }
    return dir
  }

  private companion object {
    const val ATTEMPTS = 200
    const val DEPTH = 5
    const val BRANCHING = 4
  }
}