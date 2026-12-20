// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.testFramework.junit5.projectStructure.fixture

import com.intellij.openapi.application.readAction
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.rootManager
import com.intellij.openapi.projectRoots.impl.UnknownSdkType
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import kotlin.io.path.Path

@TestApplication
internal class MultiverseFixtureTest {
  companion object {
    val projectFixture = multiverseProjectFixture {
      module("a") {
        contentRoot("root") {
          sourceRoot("src", "shared") {
            file("A.java", "class A {}")
            dir("empty") {}
          }
        }
      }
      module("b") {
        sharedSourceRoot("shared")
      }
    }
  }

  @Test
  fun `assert project structure`(): Unit = timeoutRunBlocking {
    readAction {
      val project = projectFixture.get()
      val moduleManager = ModuleManager.getInstance(project)
      val modules = moduleManager.modules
      val sourceRoots = modules.map { module ->
        module.rootManager.sourceRoots.single()
      }.distinct()

      assertEquals(1, sourceRoots.size) { sourceRoots.toString() }
    }
  }

  @Test
  fun `VFS caches a written file and directory without a refresh`() {
    val project = projectFixture.get()
    val sourceRoot = assertInstanceOf(NewVirtualFile::class.java, LocalFileSystem.getInstance().findFileByNioFile(Path(project.basePath!!, "a/root/src")))
    assertNotNull(sourceRoot.findChildIfCached("A.java")) { "the VFS does not know A.java, and a later refresh can start a dumb mode" }
    assertNotNull(sourceRoot.findChildIfCached("empty")) { "the VFS does not know the directory 'empty', and a later refresh can start a dumb mode" }
  }
}

@TestApplication
internal class SdkMultiverseFixtureTest {
  companion object {
    val projectFixture = multiverseProjectFixture {
      sdk("sdk", UnknownSdkType.getInstance("my-sdk")) {}
      module("a") {
        dependencies {
          useSdk("sdk")
        }
      }
    }
  }

  @Test
  fun `assert project structure`() = timeoutRunBlocking {
    readAction {
      val project = projectFixture.get()
      val moduleManager = ModuleManager.getInstance(project)
      val modules = moduleManager.modules
      val module = modules[0]
      val sdk = requireNotNull(ModuleRootManager.getInstance(module).sdk)
      assertEquals("sdk", sdk.name)
    }
  }
}


