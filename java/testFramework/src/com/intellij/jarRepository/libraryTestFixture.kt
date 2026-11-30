// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.jarRepository

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.PathMacros
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.components.PathMacroManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.libraries.LibraryEx
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.replaceService
import com.intellij.util.ui.EDT
import org.jetbrains.annotations.TestOnly
import org.jetbrains.concurrency.Promise
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Gives a test a fake remote Maven repository and a fake local Maven cache, as [LibraryTest] does.
 *
 * The fixture sets the path macro `MAVEN_REPOSITORY` to [mavenLocalCache] and makes the [PathMacroManager] of [project]
 * expand [JarRepositoryManager.MAVEN_REPOSITORY_MACRO] to it. It restores both after the test.
 * Fill the directories with [MavenRepoFixture].
 */
@TestOnly
interface LibraryTestFixture {
  val project: Project

  /** The local Maven cache of the test. A new directory for each test. */
  val mavenLocalCache: File

  /** The remote Maven repository of the test. A new directory for each test. */
  val mavenRepo: File

  /** The description of [mavenRepo]. */
  val mavenRepoDescription: RemoteRepositoryDescription

  /** A disposable that the fixture disposes after the test. */
  val testDisposable: Disposable

  /** Creates a library in the application library table. The fixture removes it after the test. */
  fun createLibrary(): LibraryEx

  /** Waits for [promise] and returns its result. Fails when the promise fails or does not complete in time. */
  fun <T> getResult(promise: Promise<T>): T?
}

/**
 * Creates a [LibraryTestFixture] over the project of [projectFixture].
 * The JUnit 6 replacement of [LibraryTest].
 */
@TestOnly
@JvmOverloads
fun libraryTestFixture(
  projectFixture: TestFixture<Project>,
  tempDirFixture: TestFixture<Path> = tempPathFixture(),
): TestFixture<LibraryTestFixture> = testFixture("library") {
  val project = projectFixture.init()
  val tempDir = tempDirFixture.init()
  val fixture = LibraryTestFixtureImpl(project, tempDir)
  fixture.setUp()
  initialized(fixture) {
    fixture.tearDown()
  }
}

// the maximum wait time of PlatformTestUtil.assertPromiseSucceeds
private const val PROMISE_TIMEOUT_MINUTES = 10

private class LibraryTestFixtureImpl(override val project: Project, tempDir: Path) : LibraryTestFixture {
  override val mavenRepo: File = Files.createDirectory(tempDir.resolve("maven-repo")).toFile()
  override val mavenLocalCache: File = Files.createDirectory(tempDir.resolve("maven-cache")).toFile()
  override val mavenRepoDescription: RemoteRepositoryDescription = RemoteRepositoryDescription("id", "name", mavenRepo.toURI().toURL().toString())
  override val testDisposable: Disposable = Disposer.newDisposable("LibraryTestFixture")

  private var oldTestRepo: String? = null

  fun setUp() {
    oldTestRepo = PathMacros.getInstance().getValue("MAVEN_REPOSITORY")
    PathMacros.getInstance().setMacro("MAVEN_REPOSITORY", mavenLocalCache.absolutePath)
    val oldService = PathMacroManager.getInstance(project)
    project.replaceService(PathMacroManager::class.java, object : PathMacroManager(null) {
      override fun expandPath(text: String?): String? {
        if (text == JarRepositoryManager.MAVEN_REPOSITORY_MACRO) return mavenLocalCache.absolutePath
        return oldService.expandPath(text)
      }
    }, testDisposable)
  }

  fun tearDown() {
    runAll(
      { PathMacros.getInstance().setMacro("MAVEN_REPOSITORY", oldTestRepo) },
      { Disposer.dispose(testDisposable) },
    )
  }

  override fun createLibrary(): LibraryEx {
    val libraryTable = LibraryTablesRegistrar.getInstance().libraryTable
    val library = runWriteActionAndWait { libraryTable.createLibrary("NewLibrary") }
    Disposer.register(testDisposable, Disposable {
      runWriteActionAndWait { libraryTable.removeLibrary(library) }
    })
    return library as LibraryEx
  }

  override fun <T> getResult(promise: Promise<T>): T? {
    if (EDT.isCurrentThreadEdt()) {
      return PlatformTestUtil.assertPromiseSucceeds(promise)
    }
    try {
      return promise.blockingGet(PROMISE_TIMEOUT_MINUTES, TimeUnit.MINUTES)
    }
    catch (e: TimeoutException) {
      throw AssertionError("The promise did not complete in $PROMISE_TIMEOUT_MINUTES minutes", e)
    }
    catch (e: Exception) {
      throw AssertionError(e)
    }
  }
}
