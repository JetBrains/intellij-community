// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.libraryEditor

import com.intellij.ide.highlighter.ArchiveFileType
import com.intellij.openapi.fileTypes.FileTypeRegistry
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.roots.JavadocOrderRootType
import com.intellij.openapi.roots.NativeLibraryOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.libraries.ui.impl.LibraryRootsDetectorImpl
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.impl.jar.JarFileSystemImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.DirectoryContentBuilder
import com.intellij.util.io.directoryContent
import com.intellij.util.io.generateInVirtualTempDir
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class JavaLibraryRootsDetectionTest {
  @Test
  fun `test JAR with classes`() {
    assertRootType(OrderRootType.CLASSES, false) {
      zip("classes.jar") {
        file("A.class")
      }
    }
  }

  @Test
  fun `test directory with classes`() {
    assertRootType(OrderRootType.CLASSES, false) {
      dir("classes") {
        file("A.class")
      }
    }
  }

  @Test
  fun `test directory with sources`() {
    assertRootType(OrderRootType.SOURCES, false) {
      dir("src") {
        file("A.java", "class A {}")
      }
    }
  }

  @Test
  fun `test JAR directory`() {
    assertRootType(OrderRootType.CLASSES, true) {
      dir("lib") {
        zip("a.jar") {
          file("A.class")
        }
      }
    }
  }

  @Test
  fun `test sources zip directory`() {
    assertRootType(OrderRootType.SOURCES, true) {
      dir("lib") {
        zip("src.zip") {
          file("A.java", "class A {}")
        }
      }
    }
  }

  @Test
  fun `test native library`() {
    assertRootType(NativeLibraryOrderRootType.getInstance(), false) {
      dir("lib") {
        file("a.dll")
      }
    }
  }

  @Test
  fun `test native library in JAR`() {
    assertRootType(OrderRootType.CLASSES, false) {
      zip("a.jar") {
        file("a.dll")
      }
    }
  }
  
  @Test
  fun `test javadoc in JAR`() {
    assertRootType(JavadocOrderRootType.getInstance(), false) {
      zip("javadoc.jar") {
        file("allclasses-frame.html")
        file("allclasses-noframe.html")
      }
    }
  }
  
  @Test
  fun `test javadoc in JAR 2`() {
      assertRootType(JavadocOrderRootType.getInstance(), false) {
        zip("javadoc.jar") {
          file("allclasses-index.html")
          file("allpackages-index.html")
        }
      }
    }

  private fun assertRootType(expectedType: OrderRootType, jarDirectory: Boolean, content: DirectoryContentBuilder.() -> Unit) {
    val dir = directoryContent(content).generateInVirtualTempDir()
    val detector = LibraryRootsDetectorImpl(DefaultLibraryRootsComponentDescriptor().rootDetectors)
    val root = dir.children.flatMap { file ->
      val rootFile = if (FileTypeRegistry.getInstance().isFileOfType(file, ArchiveFileType.INSTANCE)) JarFileSystem.getInstance().getJarRootForLocalFile(file)!! else file
      detector.detectRoots(rootFile, EmptyProgressIndicator())
    }.single()
    val type = root.types.single()
    assertEquals(expectedType, type.type)
    assertEquals(jarDirectory, type.isJarDirectory)
  }

  @AfterEach
  fun tearDown() {
    JarFileSystemImpl.cleanupForNextTest()
  }
}