// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.maven.testFramework.fixtures

import com.intellij.openapi.application.PluginPathManager
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.testFramework.common.BazelTestUtil
import kotlinx.coroutines.delay
import org.jetbrains.idea.maven.utils.MavenLog
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

class MavenCustomRepositoryHelper(tempDir: Path, vararg subFolders: String) {
  private val myWorkingData: Path = tempDir.resolve("testData")

  init {
    Files.createDirectories(myWorkingData)
    for (each in subFolders) {
      addTestData(each)
    }
  }

  @Throws(IOException::class)
  fun addTestData(relativePath: String) {
    addTestData(relativePath, relativePath)
  }

  @Throws(IOException::class)
  fun addTestData(relativePathFrom: String, relativePathTo: String) {
    val to = myWorkingData.resolve(relativePathTo)
    val from = Paths.get(originalTestDataPath, relativePathFrom)
    Files.createDirectories(to.parent)
    Files.walkFileTree(from, object : SimpleFileVisitor<Path>() {
      @Throws(IOException::class)
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        val target = to.resolve(from.relativize(file))
        Files.createDirectories(target.parent)
        Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
        return FileVisitResult.CONTINUE
      }
    })
    RefreshQueue.getInstance().refreshPaths(false, false, null, mutableSetOf(to))
    RefreshQueue.getInstance().refreshPaths(false, false, null, mutableSetOf(to))
  }

  fun getTestData(relativePath: String): Path {
    return myWorkingData.resolve(relativePath)
  }

  fun delete(relativePath: String) {
    try {
      val path = getTestData(relativePath)
      MavenLog.LOG.warn("Deleting $path")
      if (Files.isDirectory(path)) {
        // delete directory content recursively
        Files.walkFileTree(path, object : SimpleFileVisitor<Path>() {
          @Throws(IOException::class)
          override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            Files.delete(file)
            return FileVisitResult.CONTINUE
          }

          @Throws(IOException::class)
          override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
            Files.delete(dir)
            return FileVisitResult.CONTINUE
          }
        })
      }
      else {
        Files.deleteIfExists(path)
      }
    }
    catch (e: IOException) {
      throw RuntimeException(e)
    }
  }

  @Throws(IOException::class)
  fun copy(fromRelativePath: String, toRelativePath: String) {
    val from = getTestData(fromRelativePath)
    val to = getTestData(toRelativePath)

    if (Files.isDirectory(from)) {
      Files.walkFileTree(from, object : SimpleFileVisitor<Path>() {
        @Throws(IOException::class)
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
          val target = to.resolve(from.relativize(file))
          Files.createDirectories(target.parent)
          Files.copy(file, target, StandardCopyOption.REPLACE_EXISTING)
          return FileVisitResult.CONTINUE
        }
      })
    }
    else {
      Files.copy(from, to, StandardCopyOption.REPLACE_EXISTING)
    }

    RefreshQueue.getInstance().refreshPaths(false, false, null, mutableSetOf(to))
  }

  // replace a file in repo; on Windows the file might be used by Maven process, hence multiple attempts
  suspend fun replaceFile(fromRelativePath: String, toRelativePath: String, nAttempts: Int = 5) {
    repeat(nAttempts) { attempt ->
      try {
        copy(fromRelativePath, toRelativePath)
        return
      }
      catch (e: Throwable) {
        if (attempt < nAttempts - 1) {
          delay(1000L)
        }
        else {
          throw e
        }
      }
    }
  }

  companion object {
    val originalTestDataPath: String
      get() {
        if (BazelTestUtil.isUnderBazelTest) {
          return FileUtilRt.toSystemIndependentName(BazelTestUtil.getFileFromBazelRuntime("@community//plugins/maven/src/test:data").toString())
        }
        val sourcesDir = System.getProperty("maven.sources.dir", PluginPathManager.getPluginHomePath("maven"))
        return FileUtilRt.toSystemIndependentName("$sourcesDir/src/test/data")
      }
  }
}
