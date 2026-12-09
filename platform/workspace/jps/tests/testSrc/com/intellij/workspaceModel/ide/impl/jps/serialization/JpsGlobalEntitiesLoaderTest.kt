// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.openapi.Disposable
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.eel.provider.LocalEelMachine
import com.intellij.platform.workspace.jps.JpsGlobalFileEntitySource
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.SdkEntity
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.GlobalLibraryTableBridgeImpl
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class JpsGlobalEntitiesLoaderTest {
  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var testDisposable: Disposable

  @Test
  fun `test global libraries loading`() {
    copyAndLoadGlobalEntities(originalFile = "libraries/loading", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable) { _, _ ->
      val librariesNames = listOf("aws.s3", "org.maven.common", "com.google.plugin", "org.microsoft")
      val libraryTable = LibraryTablesRegistrar.getInstance().libraryTable
      libraryTable as GlobalLibraryTableBridgeImpl
      val libraryBridges = libraryTable.libraries
      assertEquals(librariesNames.size, libraryBridges.size)
      assertThat(librariesNames).containsExactlyInAnyOrderElementsOf(libraryBridges.map { it.name })

      val workspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      val libraryEntities = workspaceModel.currentSnapshot.entities(LibraryEntity::class.java).toList()
      assertEquals(librariesNames.size, libraryEntities.size)
      assertThat(librariesNames).containsExactlyInAnyOrderElementsOf(libraryEntities.map { it.name })
      libraryEntities.forEach { libraryEntity ->
        assertEquals(JpsGlobalFileEntitySource::class, libraryEntity.entitySource::class)
        assertEquals(LibraryTableId.GlobalLibraryTableId(LibraryTablesRegistrar.APPLICATION_LEVEL), libraryEntity.tableId)

        assertEquals(1, libraryEntity.roots.size)
        val libraryRoot = libraryEntity.roots.single()
        assertEquals(LibraryRootTypeId.COMPILED, libraryRoot.type)
      }
    }
  }

  @Test
  fun `test sdks loading`() {
    copyAndLoadGlobalEntities(originalFile = "sdk/loading", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable) { _, _ ->
      data class SdkTestInfo(val name: String, val version: String, val type: String)

      val sdkInfos = listOf(SdkTestInfo("corretto-20", "Amazon Corretto version 20.0.2", "JavaSDK"),
                            SdkTestInfo("jbr-17", "java version \"17.0.7\"", "JavaSDK"))
      val sdkBridges = ProjectJdkTable.getInstance().allJdks
      assertEquals(sdkInfos.size, sdkBridges.size)
      assertThat(sdkInfos).containsExactlyInAnyOrderElementsOf(sdkBridges.map { SdkTestInfo(it.name, it.versionString!!, it.sdkType.name) })

      val workspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      val sdkEntities = workspaceModel.currentSnapshot.entities(SdkEntity::class.java).toList()
      assertEquals(sdkInfos.size, sdkEntities.size)
      assertThat(sdkInfos).containsExactlyInAnyOrderElementsOf(sdkEntities.map { SdkTestInfo(it.name, it.version!!, it.type) })
      sdkEntities.forEach { sdkEntity ->
        assertEquals(JpsGlobalFileEntitySource::class, sdkEntity.entitySource::class)

        val sdkRoots = sdkEntity.roots
        assertEquals(4, sdkRoots.size)
        assertEquals(1, sdkRoots.count { it.type.name == "sourcePath" })
        assertEquals(1, sdkRoots.count { it.type.name == "annotationsPath" })
        assertEquals(2, sdkRoots.count { it.type.name == "classPath" })
      }
    }
  }
}