// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.AnnotationOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.PersistentOrderRootType
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.platform.eel.provider.LocalEelMachine
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.SdkEntity
import com.intellij.platform.workspace.jps.entities.SdkRoot
import com.intellij.platform.workspace.jps.entities.SdkRootTypeId
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.workspaceModel.ide.impl.GlobalWorkspaceModel
import com.intellij.workspaceModel.ide.impl.legacyBridge.library.GlobalLibraryTableBridgeImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class JpsGlobalEntitiesSavingTest {
  @TempDir
  lateinit var tempDir: Path

  @TestDisposable
  lateinit var testDisposable: Disposable

  @BeforeEach
  fun ensureAnnotationAndJavadocOrderRootTypes() {
    ensureAnnotationAndJavadocOrderRootTypes(testDisposable)
  }

  @Test
  fun `test global libraries saving`() {
    copyAndLoadGlobalEntities(expectedFile = "libraries/saving", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable) { entitySource, _ ->
      val librariesNames = listOf("com.gradle", "org.maven")
      val libraryTable = LibraryTablesRegistrar.getInstance().libraryTable
      libraryTable as GlobalLibraryTableBridgeImpl
      assertEquals(0, libraryTable.libraries.size)

      val workspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      assertEquals(0, workspaceModel.currentSnapshot.entities(LibraryEntity::class.java).toList().size)

      val virtualFileManager = workspaceModel.getVirtualFileUrlManager()
      val globalLibraryTableId = LibraryTableId.GlobalLibraryTableId(LibraryTablesRegistrar.APPLICATION_LEVEL)
      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          workspaceModel.updateModel("Test update") { builder ->
            var libraryRoot = LibraryRoot(virtualFileManager.storeAndGet("/a/b/one.txt"), LibraryRootTypeId.COMPILED)
            val gradleLibraryEntity = LibraryEntity(librariesNames.get(0), globalLibraryTableId, listOf(libraryRoot), entitySource)
            builder.addEntity(gradleLibraryEntity)

            libraryRoot = LibraryRoot(virtualFileManager.storeAndGet("/a/c/test.jar"), LibraryRootTypeId.SOURCES)
            val mavenLibraryEntity = LibraryEntity(librariesNames.get(1), globalLibraryTableId, listOf(libraryRoot), entitySource)
            builder.addEntity(mavenLibraryEntity)
          }
        }
      }

      val libraryBridges = libraryTable.libraries
      assertEquals(librariesNames.size, libraryBridges.size)
      assertEquals(librariesNames, libraryBridges.map { it.name })
    }
  }

  @Test
  fun `test global sdk saving`() {
    copyAndLoadGlobalEntities(expectedFile = "sdk/saving", testDir = Files.createTempDirectory(tempDir, "").toFile(),
                              parentDisposable = testDisposable) { entitySource, _ ->
      val sdkNames = listOf("jbr-2048", "amazon.crevetto")
      val sdks = ProjectJdkTable.getInstance().allJdks
      assertEquals(0, sdks.size)

      val workspaceModel = GlobalWorkspaceModel.getInstance(LocalEelMachine)
      assertEquals(0, workspaceModel.currentSnapshot.entities(SdkEntity::class.java).toList().size)

      val virtualFileManager = workspaceModel.getVirtualFileUrlManager()
      ApplicationManager.getApplication().invokeAndWait {
        runWriteAction {
          workspaceModel.updateModel("Test update") { builder ->
            var sdkRoots = listOf(SdkRoot(virtualFileManager.storeAndGet("/Contents/Home!/java.compiler"), SdkRootTypeId(OrderRootType.CLASSES.customName)),
                                  SdkRoot(virtualFileManager.storeAndGet("/lib/src.zip!/java.se"), SdkRootTypeId(OrderRootType.SOURCES.customName)))
            val jbrSdkEntity = SdkEntity(sdkNames[0], "JavaSDK", sdkRoots, "", entitySource) {
              this.homePath = virtualFileManager.storeAndGet("/Library/Java/JavaVirtualMachines/jbr-2048/Contents/Home")
            }
            builder.addEntity(jbrSdkEntity)

            sdkRoots = listOf(SdkRoot(virtualFileManager.storeAndGet("/Contents/plugins/java/lib/resources/jdkAnnotations.jar"), SdkRootTypeId(AnnotationOrderRootType.getInstance().customName)))
            val amazonSdkEntity = SdkEntity(sdkNames[1], "JavaSDK", sdkRoots, "", entitySource) {
              this.homePath = virtualFileManager.storeAndGet("/Library/Java/JavaVirtualMachines/amazon.crevetto/Contents/Home")
            }
            builder.addEntity(amazonSdkEntity)
          }
        }
      }

      val sdkBridges = ProjectJdkTable.getInstance().allJdks
      assertEquals(sdkNames.size, sdkBridges.size)
      assertEquals(sdkNames, sdkBridges.map { it.name })
    }
  }

  private val OrderRootType.customName: String
    get() {
      if (this is PersistentOrderRootType) {
        // Only `NativeLibraryOrderRootType` don't have rootName all other elements with it
        return sdkRootName ?: name()
      }
      else {
        // It's only for `DocumentationRootType` this is the only class that doesn't extend `PersistentOrderRootType`
        return name()
      }
    }
}