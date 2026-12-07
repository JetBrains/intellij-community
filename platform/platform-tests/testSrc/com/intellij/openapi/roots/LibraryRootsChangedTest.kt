// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots

import com.intellij.openapi.Disposable
import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.ModuleRootEventTracker
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.io.createDirectories
import com.intellij.util.io.zipFile
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.io.path.invariantSeparatorsPathString

/**
 * Checks that proper [com.intellij.openapi.roots.ModuleRootListener.rootsChanged] are sent for changes in library roots. 
 */
@TestApplication
class LibraryRootsChangedTest {
  private val projectPathFixture = tempPathFixture()
  private val projectFixture = projectFixture(projectPathFixture, openAfterCreation = true)
  private val project get() = projectFixture.get()

  @TestDisposable
  lateinit var disposable: Disposable

  private lateinit var moduleRootListener: ModuleRootEventTracker
  private lateinit var module: Module

  @BeforeEach
  fun setUp() {
    moduleRootListener = ModuleRootEventTracker(project)
    project.messageBus.connect(disposable).subscribe(ModuleRootListener.TOPIC, moduleRootListener)
    module = project.createModule("main")
  }

  @Test
  fun `create library JAR`() {
    createLibraryJar("a.jar")
  }

  @Test
  fun `create library JAR in subdirectory`() {
    createLibraryJar("lib/a.jar")
  }

  private fun createLibraryJar(relativePath: String) {
    val jarPath = projectPathFixture.get().resolve(relativePath)
    val jarFile = jarPath.toFile()
    val url = VfsUtil.getUrlForLibraryRoot(jarFile)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(url, OrderRootType.CLASSES)
    }
    moduleRootListener.reset()

    zipFile {
      file("a.txt")
    }.generate(jarFile)

    val manager = VirtualFileManager.getInstance()
    manager.refreshAndFindFileByUrl(VfsUtilCore.pathToUrl(jarFile.path))
    val file = manager.refreshAndFindFileByUrl(url)
    assertThat(file).isNotNull
    moduleRootListener.assertEventsCountAndIncrementModificationCount(1, true, false)
  }

  @Test
  fun `create library directory with jar extension`() {
    createLibraryDirectory("dir.jar")
  }

  @Test
  fun `create library directory`() {
    createLibraryDirectory("dir")
  }

  @Test
  fun `create library directory in subdirectory`() {
    createLibraryDirectory("lib/dir")
  }

  private fun createLibraryDirectory(relativePath: String) {
    val path = projectPathFixture.get().resolve(relativePath)
    val url = VfsUtil.pathToUrl(path.invariantSeparatorsPathString)
    module.addModuleLevelLibrary("lib") {
      it.addRoot(url, OrderRootType.CLASSES)
    }
    moduleRootListener.reset()

    path.createDirectories()
    val file = VirtualFileManager.getInstance().refreshAndFindFileByUrl(url)
    assertThat(file).isNotNull
    moduleRootListener.assertEventsCountAndIncrementModificationCount(1, true, false)
  }
}