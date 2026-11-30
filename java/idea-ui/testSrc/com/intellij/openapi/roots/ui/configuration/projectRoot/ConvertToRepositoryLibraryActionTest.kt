// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.ui.configuration.projectRoot

import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.impl.jar.JarFileSystemImpl
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.io.generateInVirtualTempDir
import com.intellij.util.io.zipFile
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

@TestApplication
class ConvertToRepositoryLibraryActionTest {
  @Test
  fun `test detect single coordinates`() {
    val file = zipFile {
      dir("META-INF") {
        dir("maven") {
          dir("myGroupId") {
            dir("myArtifactId") {
              file("pom.properties", """
                  |version=1.0
                  |groupId=myGroupId
                  |artifactId=myArtifactId
                """.trimMargin())
            }
          }
        }
      }
    }.generateInVirtualTempDir()
    val jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(file)!!
    val coordinates = ConvertToRepositoryLibraryActionBase.detectMavenCoordinates(arrayOf(jarRoot)).single()
    assertEquals("myGroupId", coordinates.groupId)
    assertEquals("myArtifactId", coordinates.artifactId)
    assertEquals("1.0", coordinates.version)
  }

  @Test
  fun `test detect multiple coordinates`() {
    val file = zipFile {
      dir("META-INF") {
        dir("maven") {
          dir("myGroupId") {
            dir("myArtifactId1") {
              file("pom.properties", """
                  |version=1.0
                  |groupId=myGroupId
                  |artifactId=myArtifactId1
                """.trimMargin())
            }
            dir("myArtifactId2") {
              file("pom.properties", """
                  |version=1.0
                  |groupId=myGroupId
                  |artifactId=myArtifactId2
                """.trimMargin())
            }
          }
        }
      }
    }.generateInVirtualTempDir()
    val jarRoot = JarFileSystem.getInstance().getJarRootForLocalFile(file)!!
    val (coordinates1, coordinates2) = ConvertToRepositoryLibraryActionBase.detectMavenCoordinates(arrayOf(jarRoot)).sortedBy { it.artifactId }
    assertEquals("myGroupId", coordinates1.groupId)
    assertEquals("myArtifactId1", coordinates1.artifactId)
    assertEquals("1.0", coordinates1.version)
    assertEquals("myGroupId", coordinates2.groupId)
    assertEquals("myArtifactId2", coordinates2.artifactId)
    assertEquals("1.0", coordinates2.version)
  }

  @AfterEach
  fun tearDown() {
    JarFileSystemImpl.cleanupForNextTest()
  }
}