// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts.workspaceModel

import com.intellij.compiler.artifacts.MockArtifactProperties
import com.intellij.compiler.artifacts.MockArtifactPropertiesProvider
import com.intellij.compiler.artifacts.TestPackagingElementBuilder
import com.intellij.compiler.artifacts.artifactsTestFixture
import com.intellij.compiler.artifacts.propertybased.MyCompositeWorkspacePackagingElement
import com.intellij.compiler.artifacts.propertybased.MyCompositeWorkspacePackagingElementType
import com.intellij.compiler.artifacts.propertybased.MyWorkspacePackagingElement
import com.intellij.compiler.artifacts.propertybased.MyWorkspacePackagingElementType
import com.intellij.compiler.artifacts.propertybased.artifact
import com.intellij.compiler.artifacts.propertybased.artifactEntity
import com.intellij.compiler.artifacts.propertybased.assertTreesEquals
import com.intellij.concurrency.JobSchedulerImpl
import com.intellij.java.workspace.entities.ArchivePackagingElementEntity
import com.intellij.java.workspace.entities.ArtifactEntity
import com.intellij.java.workspace.entities.ArtifactId
import com.intellij.java.workspace.entities.ArtifactPropertiesEntity
import com.intellij.java.workspace.entities.ArtifactRootElementEntity
import com.intellij.java.workspace.entities.CustomPackagingElementEntity
import com.intellij.java.workspace.entities.DirectoryPackagingElementEntity
import com.intellij.java.workspace.entities.ExtractedDirectoryPackagingElementEntity
import com.intellij.java.workspace.entities.FileCopyPackagingElementEntity
import com.intellij.java.workspace.entities.LibraryFilesPackagingElementEntity
import com.intellij.java.workspace.entities.modifyArchivePackagingElementEntity
import com.intellij.java.workspace.entities.modifyArtifactEntity
import com.intellij.java.workspace.entities.modifyLibraryFilesPackagingElementEntity
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.invokeAndWaitIfNeeded
import com.intellij.openapi.application.runReadAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.impl.ProjectLoadingErrorsHeadlessNotifier
import com.intellij.openapi.roots.libraries.LibraryTablesRegistrar
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.systemIndependentPath
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.packaging.artifacts.ArtifactManager
import com.intellij.packaging.artifacts.ArtifactPropertiesProvider
import com.intellij.packaging.elements.CompositePackagingElement
import com.intellij.packaging.elements.PackagingElementType
import com.intellij.packaging.impl.artifacts.InvalidArtifact
import com.intellij.packaging.impl.artifacts.PlainArtifactType
import com.intellij.packaging.impl.artifacts.workspacemodel.ArtifactBridge
import com.intellij.packaging.impl.artifacts.workspacemodel.ArtifactManagerBridge.Companion.artifactsMap
import com.intellij.packaging.impl.artifacts.workspacemodel.ArtifactsTestingState
import com.intellij.packaging.impl.artifacts.workspacemodel.forThisAndFullTree
import com.intellij.packaging.impl.artifacts.workspacemodel.toElement
import com.intellij.packaging.impl.elements.ArchivePackagingElement
import com.intellij.packaging.impl.elements.ArtifactRootElementImpl
import com.intellij.packaging.impl.elements.DirectoryPackagingElement
import com.intellij.packaging.impl.elements.ExtractedDirectoryPackagingElement
import com.intellij.packaging.impl.elements.FileCopyPackagingElement
import com.intellij.packaging.impl.elements.LibraryPackagingElement
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.impl.VersionedEntityStorageOnBuilder
import com.intellij.testFramework.LeakHunter
import com.intellij.testFramework.common.runAll
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.workspaceModel.updateProjectModel
import com.intellij.util.ConcurrencyUtil
import com.intellij.util.concurrency.AppExecutorUtil
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.Callable
import kotlin.io.path.createFile
import kotlin.time.Duration.Companion.seconds

@TestApplication
class ArtifactTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val fixture by artifactsTestFixture(projectFixture)
  private val tempDir by tempPathFixture()
  private val project get() = fixture.project
  private val artifactManager get() = fixture.artifactManager

  @AfterEach
  fun tearDown() {
    runAll(
      { ArtifactsTestingState.reset() },
      {
        runWriteActionAndWait {
          WorkspaceModel.getInstance(project).updateProjectModel {
            it.replaceBySource({ source -> source == MySource }, MutableEntityStorage.create())
          }
        }
      },
    )
  }

  @Test
  fun `test rename artifact via model`(): Unit = runWriteActionAndWait {
    fixture.addArtifact("art")

    val anotherName = "anotherName"

    WorkspaceModel.getInstance(project).updateProjectModel {
      val artifactEntity = it.entities(ArtifactEntity::class.java).single()
      it.modifyArtifactEntity(artifactEntity) {
        name = anotherName
      }
    }

    val artifactObject = artifactManager.artifacts.single()
    assertEquals(anotherName, artifactObject.name)
  }

  @Test
  fun `test add artifact via model 2`(): Unit = runWriteActionAndWait {
    fixture.addArtifact("A")
    fixture.addArtifact("A2")

    val artifactsCount = artifactManager.artifacts.size
    assertEquals(2, artifactsCount)
  }

  @Test
  fun `test add artifact mix bridge and model`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)

    // Add via model
    workspaceModel.updateProjectModel {
      it addEntity ArtifactEntity("MyName", PlainArtifactType.ID, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }

    // Add via bridge
    fixture.addArtifact("AnotherName")

    fixture.rename(artifactManager.findArtifact("MyName")!!, "NameThree")

    val artifacts = artifactManager.artifacts
    assertEquals(2, artifacts.size)
    assertTrue(artifacts.any { it.name == "AnotherName" })
    assertTrue(artifacts.any { it.name == "NameThree" })
  }

  @Test
  fun `test add artifact mix bridge and model rename via model`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)

    // Add via model
    workspaceModel.updateProjectModel {
      it addEntity ArtifactEntity("MyName", PlainArtifactType.ID, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }

    // Add via bridge
    fixture.addArtifact("AnotherName")

    workspaceModel.updateProjectModel {
      val artifactEntity = it.resolve(ArtifactId("MyName"))!!
      it.modifyArtifactEntity(artifactEntity) {
        name = "NameThree"
      }
    }

    val artifacts = artifactManager.artifacts
    assertEquals(2, artifacts.size)
    assertTrue(artifacts.any { it.name == "AnotherName" })
    assertTrue(artifacts.any { it.name == "NameThree" })
  }

  @Test
  fun `test edit file copy path via model`() {
    val file1 = createTempFile("file1.txt")
    val file2 = createTempFile("file2.txt")
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).file(file1.systemIndependentPath).build())
    runWriteActionAndWait {
      val workspaceModel = WorkspaceModel.getInstance(project)
      workspaceModel.updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as FileCopyPackagingElementEntity
        builder.modifyEntity(FileCopyPackagingElementEntity.Builder::class.java, elementEntity) {
          filePath = workspaceModel.getVirtualFileUrlManager().storeAndGet(VfsUtilCore.pathToUrl(file2.systemIndependentPath))
        }
      }
    }
    
    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as FileCopyPackagingElement
    assertEquals(file2.systemIndependentPath, element.filePath)
  }

  @Test
  fun `test edit file renamed output name via model`() {
    val file1 = createTempFile("file1.txt")
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).file(file1.systemIndependentPath).build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as FileCopyPackagingElementEntity
        builder.modifyEntity(FileCopyPackagingElementEntity.Builder::class.java, elementEntity) {
          renamedOutputFileName = "AnotherName"
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as FileCopyPackagingElement
    assertEquals("AnotherName", element.renamedOutputFileName)
  }

  @Test
  fun `test edit directory name via model`() {
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).dir("MyDirectory").build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as DirectoryPackagingElementEntity
        builder.modifyEntity(DirectoryPackagingElementEntity.Builder::class.java, elementEntity) {
          this.directoryName = "AnotherName"
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as DirectoryPackagingElement
    assertEquals("AnotherName", element.directoryName)
  }

  @Test
  fun `test edit archive name via model`() {
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).archive("MyArchive").build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as ArchivePackagingElementEntity
        builder.modifyArchivePackagingElementEntity(elementEntity) {
          this.fileName = "AnotherName"
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as ArchivePackagingElement
    assertEquals("AnotherName", element.archiveFileName)
  }

  @Test
  fun `test edit change library via model`() {
    val library = runWriteActionAndWait {
      LibraryTablesRegistrar.getInstance().getLibraryTable(project).createLibrary("test edit change library via model")
    }

    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).lib(library).build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as LibraryFilesPackagingElementEntity
        builder.modifyLibraryFilesPackagingElementEntity(elementEntity) {
          this.library = LibraryId("123", LibraryTableId.ModuleLibraryTableId(ModuleId("MyModule")))
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as LibraryPackagingElement
    assertEquals("module", element.level)
    assertEquals("123", element.libraryName)
    assertEquals("MyModule", element.moduleName)
  }

  @Test
  fun `test edit extracted directory via model`() {
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).extractedDir("/test/test", "/path/in/jar").build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as ExtractedDirectoryPackagingElementEntity
        builder.modifyEntity(ExtractedDirectoryPackagingElementEntity.Builder::class.java, elementEntity) {
          this.pathInArchive = "/another/test"
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as ExtractedDirectoryPackagingElement
    assertEquals("/another/test", element.pathInJar)
  }

  @Test
  fun `test edit file copy via model`() {
    fixture.addArtifact("a", TestPackagingElementBuilder.root(project).file("/test/test").build())
    runWriteActionAndWait {
      WorkspaceModel.getInstance(project).updateProjectModel { builder ->
        val artifactEntity = builder.entities(ArtifactEntity::class.java).single()
        val elementEntity = artifactEntity.rootElement!!.children.single() as FileCopyPackagingElementEntity
        builder.modifyEntity(FileCopyPackagingElementEntity.Builder::class.java, elementEntity) {
          this.renamedOutputFileName = "output"
        }
      }
    }

    val artifact = runReadActionBlocking { artifactManager.artifacts.single() }
    val element = artifact.rootElement.children.single() as FileCopyPackagingElement
    assertEquals("output", element.renamedOutputFileName)
  }

  @Test
  fun `test add artifact mix bridge and model rename via model same name`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)

    // Add via model
    workspaceModel.updateProjectModel {
      it addEntity ArtifactEntity("MyName", PlainArtifactType.ID, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }

    // Add via bridge
    fixture.addArtifact("MyName")

    workspaceModel.updateProjectModel {
      val artifactEntity = it.resolve(ArtifactId("MyName"))!!
      it.modifyArtifactEntity(artifactEntity) {
        name = "NameThree"
      }
    }

    val artifacts = artifactManager.artifacts
    assertEquals(2, artifacts.size)
    assertTrue(artifacts.any { it.name == "MyName2" })
    assertTrue(artifacts.any { it.name == "NameThree" })
  }

  @Test
  fun `test dispose modifiable model`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)

    // Add via model
    workspaceModel.updateProjectModel {
      it addEntity ArtifactEntity("MyName", PlainArtifactType.ID, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }

    val manager = ArtifactManager.getInstance(project)
    val artifact = manager.artifacts.single()
    val modifiableModel = manager.createModifiableModel()
    val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(artifact)

    // Just call this method. It initializes some internal structures
    modifiableArtifact.rootElement

    modifiableModel.dispose()
  }

  @Test
  fun `test project does not keep bridges of disposed modifiable model`() {
    val artifact = fixture.addArtifact("MyName")
    val bridges = runWriteActionAndWait {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(artifact)
      val addedArtifact = modifiableModel.addArtifact("Added", PlainArtifactType.getInstance())
      modifiableModel.dispose()
      listOf(modifiableArtifact, addedArtifact)
    }
    LeakHunter.checkLeak(project, ArtifactBridge::class.java) { bridge -> bridges.any { it === bridge } }
  }

  @Test
  fun `test commit of one model keeps bridges of another model`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)
    // Add via model, so the artifact has no bridge yet
    workspaceModel.updateProjectModel {
      it addEntity ArtifactEntity("X", PlainArtifactType.ID, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }

    val manager = ArtifactManager.getInstance(project)
    val modelB = manager.createModifiableModel()
    val bridgeB = modelB.findArtifact("X") as ArtifactBridge

    val modelA = manager.createModifiableModel()
    modelA.addArtifact("Y", PlainArtifactType.getInstance())
    modelA.commit()
    assertTrue(bridgeB.entityStorage is VersionedEntityStorageOnBuilder)

    modelB.commit()
    assertSame((workspaceModel as WorkspaceModelInternal).entityStorage, bridgeB.entityStorage)
    assertSame(bridgeB, manager.findArtifact("X"))
  }

  @Test
  fun `test project does not keep bridge of removed artifact`() {
    val artifact = fixture.addArtifact("MyName")
    fixture.deleteArtifact(artifact)
    // The workspace model replays its last event, and the storage before the removal maps the bridge
    fixture.addArtifact("Other")
    val workspaceModel = WorkspaceModel.getInstance(project)
    runBlocking {
      withTimeout(10.seconds) {
        workspaceModel.eventLog.first { it.storageAfter === workspaceModel.currentSnapshot }
      }
    }
    LeakHunter.checkLeak(project, ArtifactBridge::class.java) { it === artifact }
  }

  @Test
  fun `test dir with same name`(): Unit = runWriteActionAndWait {
    val element_0 = DirectoryPackagingElement("Name-15")
    val element_1 = DirectoryPackagingElement("Name-15")
    element_0.addFirstChild(element_1)
    invokeAndWaitIfNeeded {
      runWriteActionAndWait {
        ArtifactManager.getInstance(project).addArtifact("Artifact-0", PlainArtifactType.getInstance(), element_0)
      }
    }
    val chosenArtifactEntity = WorkspaceModel.getInstance(project).currentSnapshot.entities(ArtifactEntity::class.java).toList()[0]
    val chosenArtifact = WorkspaceModel.getInstance(project).currentSnapshot.artifactsMap.getDataByEntity(chosenArtifactEntity)!!
    val happyResult_2 = run {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(chosenArtifact)
      val rootElement = modifiableArtifact.rootElement
      val chosenChild = rootElement.children[0]
      rootElement.removeAllChildren()
      val rootElement_2 = modifiableArtifact.rootElement
      modifiableModel.commit()
      return@run Triple(rootElement_2, chosenChild, rootElement)
    }
    val manager = ArtifactManager.getInstance(project)
    val foundArtifact = manager.findArtifact(chosenArtifact.name)!!
    foundArtifact.rootElement.forThisAndFullTree {
      if (it.isEqualTo(happyResult_2.third)) {
        assertTrue((it as CompositePackagingElement<*>).children.none { it.isEqualTo(happyResult_2.second) })
      }
    }
  }

  @Test
  fun `test another remove`(): Unit = runWriteActionAndWait {
    val element_0 = DirectoryPackagingElement("Name-19")
    val element_1 = DirectoryPackagingElement("Name-11")
    val element_2 = FileCopyPackagingElement("/Name-20", "Name-7")
    element_1.addFirstChild(element_2)
    element_0.addFirstChild(element_1)
    val element_1_2 = DirectoryPackagingElement("Name-1")
    val element_2_2 = DirectoryPackagingElement("Name-18")
    element_1_2.addFirstChild(element_2_2)
    element_0.addFirstChild(element_1_2)
    val element_1_3 = DirectoryPackagingElement("Name-7")
    val element_2_3 = DirectoryPackagingElement("Name-12")
    val element_3 = DirectoryPackagingElement("Name-18")
    val element_4 = DirectoryPackagingElement("Name-9")
    element_3.addFirstChild(element_4)
    element_2_3.addFirstChild(element_3)
    element_1_3.addFirstChild(element_2_3)
    element_0.addFirstChild(element_1_3)
    val element_1_4 = DirectoryPackagingElement("Name-19")
    val element_2_4 = FileCopyPackagingElement("/Name-8", "Name-13")
    element_1_4.addFirstChild(element_2_4)
    val element_2_5 = DirectoryPackagingElement("Name-9")
    val element_3_2 = DirectoryPackagingElement("Name-20")
    val element_4_2 = DirectoryPackagingElement("Name-19")
    element_3_2.addFirstChild(element_4_2)
    element_2_5.addFirstChild(element_3_2)
    val element_3_3 = FileCopyPackagingElement("/Name-18", "Name-18")
    element_2_5.addFirstChild(element_3_3)
    element_1_4.addFirstChild(element_2_5)
    val element_2_6 = DirectoryPackagingElement("Name-18")
    val element_3_4 = DirectoryPackagingElement("Name-9")
    element_2_6.addFirstChild(element_3_4)
    element_1_4.addFirstChild(element_2_6)
    element_0.addFirstChild(element_1_4)
    run {
      ArtifactManager.getInstance(project).addArtifact("Artifact-0", PlainArtifactType.getInstance(), element_0)
      return@run null
    }
    val chosenArtifactEntity = WorkspaceModel.getInstance(project).currentSnapshot.entities(ArtifactEntity::class.java).toList()[0]
    val chosenArtifact = WorkspaceModel.getInstance(project).currentSnapshot.artifactsMap.getDataByEntity(chosenArtifactEntity)!!
    val happyResult_2 = run {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(chosenArtifact)
      val rootElement = modifiableArtifact.rootElement
      val chosenParent = (rootElement.children[0] as CompositePackagingElement<*>).children[0] as CompositePackagingElement<*>
      val chosenChild = ((rootElement.children[0] as CompositePackagingElement<*>).children[0] as CompositePackagingElement<*>).children[0]
      chosenParent.removeAllChildren()
      val rootElement_2 = modifiableArtifact.rootElement
      modifiableModel.commit()
      return@run Triple(rootElement_2, chosenChild, chosenParent)
    }
    val manager = ArtifactManager.getInstance(project)
    val foundArtifact = manager.findArtifact(chosenArtifact.name)!!
    foundArtifact.rootElement.forThisAndFullTree {
      if (it === happyResult_2.third) {
        assertTrue(it.children.none { it.isEqualTo(happyResult_2.second) })
      }
    }
  }

  @Test
  fun `test custom element`(): Unit = runWriteActionAndWait {
    PackagingElementType.EP_NAME.point.registerExtension(MyWorkspacePackagingElementType, fixture.testRootDisposable)

    val workspaceModel = WorkspaceModel.getInstance(project)
    workspaceModel.updateProjectModel {
      val customElement = CustomPackagingElementEntity("Custom-element", "<CustomPackagingElementState>\n" +
                                                                         "  <option name=\"data\" value=\"Name-2\" />\n" +
                                                                         "</CustomPackagingElementState>", MySource)
      it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.ID, false, MySource) {
        this@ArtifactEntity.rootElement = ArtifactRootElementEntity(MySource) {
          children = listOf(customElement)
        }
      }
    }

    val newArtifact = ArtifactManager.getInstance(project).artifacts.single()
    val packagingElement = newArtifact.rootElement.children.single() as MyWorkspacePackagingElement
    assertEquals("Name-2", packagingElement.state.data)
  }

  @Test
  fun `test unknown custom element`(): Unit = runWriteActionAndWait {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(fixture.testRootDisposable, {})
    val workspaceModel = WorkspaceModel.getInstance(project)
    workspaceModel.updateProjectModel {
      val customElement = CustomPackagingElementEntity("Custom-element", "<CustomPackagingElementState>\n" +
                                                                                      "  <option name=\"data\" value=\"Name-2\" />\n" +
                                                                                      "</CustomPackagingElementState>", MySource)
      val rootElement = ArtifactRootElementEntity(MySource) {
        children = listOf(customElement)
      }
      it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.ID, false, MySource) {
        this@ArtifactEntity.rootElement = rootElement
      }
    }

    val newArtifact = ArtifactManager.getInstance(project).allArtifactsIncludingInvalid.single()
    assertTrue(newArtifact is InvalidArtifact)
  }

  @Test
  fun `test add root via model and get via bridge`(): Unit = runWriteActionAndWait {
    val workspaceModel = WorkspaceModel.getInstance(project)
    workspaceModel.updateProjectModel {
      val rootElement = ArtifactRootElementEntity(MySource) {
        children = listOf()
      }
      it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.ID, false, MySource) {
        this@ArtifactEntity.rootElement = rootElement
      }
    }

    val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
    val modifiableArtifact = modifiableModel.artifacts.single()
    val element = modifiableArtifact.rootElement
    assertEquals(0, element.children.size)
    modifiableModel.commit()
  }

  @Test
  fun `test custom composite package element`(): Unit = runWriteActionAndWait {
    PackagingElementType.EP_NAME.point.registerExtension(MyCompositeWorkspacePackagingElementType, fixture.testRootDisposable)

    val artifactRoot = ArtifactRootElementImpl()
    val element_0 = MyCompositeWorkspacePackagingElement("Name-14", "Name-13")
    val element_1 = DirectoryPackagingElement("Name-17")
    val element_2 = DirectoryPackagingElement("Name-10")
    element_1.addFirstChild(element_2)
    val element_2_2 = DirectoryPackagingElement("Name-1")
    element_1.addFirstChild(element_2_2)
    element_0.addFirstChild(element_1)
    artifactRoot.addFirstChild(element_0)
    invokeAndWaitIfNeeded {
      runWriteActionAndWait {
        ArtifactManager.getInstance(project).addArtifact("Artifact-0", PlainArtifactType.getInstance(), artifactRoot)
      }
    }

    val artifact = ArtifactManager.getInstance(project).artifacts.single()
    val rootChildren = artifact.rootElement.children
    assertEquals(1, rootChildren.size)
    val customElement = rootChildren.single() as MyCompositeWorkspacePackagingElement
    assertEquals("Name-14", customElement.state.data)
    assertEquals("Name-13", customElement.state.name)

    val directoryElement = customElement.children.single() as DirectoryPackagingElement
    assertEquals("Name-17", directoryElement.directoryName)
  }

  @Test
  fun `test custom composite package element with adding new child`(): Unit = runWriteActionAndWait {
    PackagingElementType.EP_NAME.point.registerExtension(MyCompositeWorkspacePackagingElementType, fixture.testRootDisposable)

    val artifactRoot = ArtifactRootElementImpl()
    val element_0 = MyCompositeWorkspacePackagingElement("Name-14", "Name-13")
    artifactRoot.addFirstChild(element_0)
    invokeAndWaitIfNeeded {
      runWriteActionAndWait {
        ArtifactManager.getInstance(project).addArtifact("Artifact-0", PlainArtifactType.getInstance(), artifactRoot)
      }
    }

    invokeAndWaitIfNeeded {
      runWriteActionAndWait {
        val artifactManager = ArtifactManager.getInstance(project)
        val artifact = artifactManager.artifacts.single()
        val modifiableModel = artifactManager.createModifiableModel()
        val modifiableArtifact = modifiableModel.getOrCreateModifiableArtifact(artifact)
        val element_2_2 = DirectoryPackagingElement("Name-1")
        (modifiableArtifact.rootElement.children.single() as CompositePackagingElement<*>).addFirstChild(element_2_2)
        modifiableModel.commit()
      }
    }

    val artifact = ArtifactManager.getInstance(project).artifacts.single()
    val rootChildren = artifact.rootElement.children
    assertEquals(1, rootChildren.size)
    val customElement = rootChildren.single() as MyCompositeWorkspacePackagingElement
    assertEquals("Name-14", customElement.state.data)
    assertEquals("Name-13", customElement.state.name)

    val directoryElement = customElement.children.single() as DirectoryPackagingElement
    assertEquals("Name-1", directoryElement.directoryName)
  }

  @Test
  fun `test complicated packaging elements structure`(): Unit = runWriteActionAndWait {
    PackagingElementType.EP_NAME.point.registerExtension(MyCompositeWorkspacePackagingElementType, fixture.testRootDisposable)

    val artifactRoot = ArtifactRootElementImpl()
    val element_0 = MyCompositeWorkspacePackagingElement("Name-3", "Name-11")
    val element_1 = DirectoryPackagingElement("Name-13")
    element_0.addFirstChild(element_1)
    val element_1_2 = MyCompositeWorkspacePackagingElement("Name-10", "Name-16")
    element_0.addFirstChild(element_1_2)
    val element_1_3 = DirectoryPackagingElement("Name-7")
    element_0.addFirstChild(element_1_3)
    val element_1_4 = DirectoryPackagingElement("Name-12")
    element_0.addFirstChild(element_1_4)
    artifactRoot.addFirstChild(element_0)
    invokeAndWaitIfNeeded {
      runWriteActionAndWait {
        ArtifactManager.getInstance(project).addArtifact("Artifact-0", PlainArtifactType.getInstance(), artifactRoot)
      }
    }
    val bridgeArtifact = artifact(project, "Artifact-0")
    (bridgeArtifact.rootElement.children.single() as MyCompositeWorkspacePackagingElement).children
    val artifactEntity = artifactEntity(project, "Artifact-0")
    assertTreesEquals(project, bridgeArtifact.rootElement, artifactEntity.rootElement!!)
  }

  @Test
  fun `test async artifact initializing`() {
    repeat(1_000) {
      var rootEntity: ArtifactRootElementEntity? = null
      runWriteActionAndWait {
        WorkspaceModel.getInstance(project).updateProjectModel {
          rootEntity = it addEntity ArtifactRootElementEntity(MySource) {
            children = emptyList()
          }
        }
      }
      val threads = List(10) {
        Callable {
          rootEntity!!.toElement(project, (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage)
        }
      }

      val service = AppExecutorUtil.createBoundedApplicationPoolExecutor("Test executor", JobSchedulerImpl.getCPUCoresCount())
      val res = ConcurrencyUtil.invokeAll(threads, service).map { it.get() }.toSet()
      assertThat(res).hasSize(1)
    }
  }

  @Test
  fun `test artifacts with exceptions during initialization`() {
    var exceptionsThrown: List<Int> = emptyList()
    repeat(4) {
      var rootEntity: ArtifactRootElementEntity? = null
      runWriteActionAndWait {
        WorkspaceModel.getInstance(project).updateProjectModel {
          rootEntity = it addEntity ArtifactRootElementEntity(MySource) {
            children = emptyList()
          }
        }
      }
      ArtifactsTestingState.testLevel = it + 1
      try {
        rootEntity!!.toElement(project, (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).entityStorage)
      } catch (e: IllegalStateException) {
        if (e.message?.contains("Exception on level") != true) {
          error("Unexpected exception")
        }
      }

      exceptionsThrown = ArtifactsTestingState.exceptionsThrows
    }
    assertEquals(listOf(1, 2, 3, 4), exceptionsThrown)
  }

  @Test
  fun `test async artifacts requesting`() {
    // This test checks that simultaneous requesting of artifacts from different threads won't lead to a multiple instances
    //   of the same artifact.

    repeat(1000) {
      val workspaceModel = WorkspaceModel.getInstance(project)
      val artifacts = workspaceModel.currentSnapshot.entities(ArtifactEntity::class.java).toList()
      runWriteActionAndWait {
        workspaceModel.updateProjectModel {
          artifacts.forEach { artifact ->
            it.removeEntity(artifact)
          }
        }
      }

      repeat(10) { counter ->
        runWriteActionAndWait {
          workspaceModel.updateProjectModel {
            it addEntity ArtifactEntity("Artifact-$counter", PlainArtifactType.ID, false, MySource) {
              rootElement = ArtifactRootElementEntity(MySource)
            }
          }
        }
      }

      val threads = List(10) {
        Callable {
          runReadAction {
            ArtifactManager.getInstance(project).artifacts
          }
        }
      }

      val service = AppExecutorUtil.createBoundedApplicationPoolExecutor("Test executor", JobSchedulerImpl.getCPUCoresCount())
      val res = ConcurrencyUtil.invokeAll(threads, service).map { it.get().sortedBy { it.name } }
      for (i in res[0].indices) {
        val mainArtifact = res[0][i]
        for (j in 1..res.lastIndex) {
          assertSame(mainArtifact, res[j][i])
        }
      }
    }
  }

  @Test
  fun `test commit and dispose modifiable model`(): Unit = runWriteActionAndWait {
    val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
    val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
    modifiableModel.commit()

    val modifiableModel2 = ArtifactManager.getInstance(project).createModifiableModel()
    val modifiableArtifact = modifiableModel2.getOrCreateModifiableArtifact(artifact)
    modifiableArtifact.name = "AnotherName"
    modifiableModel2.commit()
    modifiableModel2.dispose()
  }

  @Test
  fun `test replace root element`(): Unit = runWriteActionAndWait {
    val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
    val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
    val rootElement = ArtifactRootElementImpl()
    artifact.rootElement = rootElement
    modifiableModel.commit()

    val anotherModifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
    val anotherModifiableArtifact = anotherModifiableModel.getOrCreateModifiableArtifact(artifact)
    val anotherRootElement = ArtifactRootElementImpl()
    anotherModifiableArtifact.rootElement = anotherRootElement
    anotherModifiableModel.commit()

    val rootElements = WorkspaceModel.getInstance(project).currentSnapshot.entities(ArtifactRootElementEntity::class.java).toList()
    assertThat(rootElements).hasSize(1)
    Unit
  }

  @Test
  fun `test set property`(): Unit = runWriteActionAndWait {
    runWithRegisteredExtension(MockArtifactPropertiesProvider(), ArtifactPropertiesProvider.EP_NAME) {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
      artifact.setProperties(MockArtifactPropertiesProvider.getInstance(), MockArtifactProperties().apply { data = "data" })
      modifiableModel.commit()

      val anotherModifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val anotherModifiableArtifact = anotherModifiableModel.getOrCreateModifiableArtifact(artifact)
      anotherModifiableArtifact.setProperties(MockArtifactPropertiesProvider.getInstance(), null)
      anotherModifiableModel.commit()

      val properties = WorkspaceModel.getInstance(project)
        .currentSnapshot
        .entities(ArtifactPropertiesEntity::class.java)
        .filter { it.providerType == MockArtifactPropertiesProvider.getInstance().id }
        .toList()
      assertThat(properties).isEmpty()
    }
  }

  @Test
  fun `test default properties are added`(): Unit = runWriteActionAndWait {
    runWithRegisteredExtension(MockArtifactPropertiesProvider(), ArtifactPropertiesProvider.EP_NAME) {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
      modifiableModel.commit()

      val defaultProperties = artifact.getProperties(MockArtifactPropertiesProvider.getInstance())
      assertNotNull(defaultProperties)
    }
  }

  @Test
  fun `test default properties are added with modification`(): Unit = runWriteActionAndWait {
    runWithRegisteredExtension(MockArtifactPropertiesProvider(), ArtifactPropertiesProvider.EP_NAME) {
      val modifiableModel = ArtifactManager.getInstance(project).createModifiableModel()
      val artifact = modifiableModel.addArtifact("MyArtifact", PlainArtifactType.getInstance())
      modifiableModel.commit()

      val defaultProperties = artifact.getProperties(MockArtifactPropertiesProvider.getInstance())
      assertNotNull(defaultProperties)

      val modifiableModel1 = ArtifactManager.getInstance(project).createModifiableModel()
      val modifiableArtifact = modifiableModel1.getOrCreateModifiableArtifact(artifact)
      modifiableArtifact.setProperties(MockArtifactPropertiesProvider.getInstance(), MockArtifactProperties().also { it.data = "123" })
      modifiableModel1.commit()

      val defaultProperties2 = artifact.getProperties(MockArtifactPropertiesProvider.getInstance())
      assertNotNull(defaultProperties2)
      assertEquals("123", (defaultProperties2 as MockArtifactProperties).data)
    }
  }

  @Test
  fun `test work with removed artifact via bridge`(): Unit = runWriteActionAndWait {
    WorkspaceModel.getInstance(project).updateProjectModel {
      it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.getInstance().id, true, MySource) {
        rootElement = ArtifactRootElementEntity(MySource)
      }
    }
    val artifactEntity = WorkspaceModel.getInstance(project).currentSnapshot.entities(ArtifactEntity::class.java).single()
    val artifactBridge = ArtifactManager.getInstance(project).artifacts[0]

    WorkspaceModel.getInstance(project).updateProjectModel {
      it.removeEntity(artifactEntity.createPointer<ArtifactEntity>().resolve(it)!!)
    }

    artifactBridge.rootElement.children
    Unit
  }

  @Test
  fun `test invalid artifact`(): Unit = runWriteActionAndWait {
    ProjectLoadingErrorsHeadlessNotifier.setErrorHandler(fixture.testRootDisposable, {})
    val workspaceModel = WorkspaceModel.getInstance(project)
    workspaceModel.updateProjectModel {
      val customElement = CustomPackagingElementEntity("Custom-element", "<CustomPackagingElementState>\n" +
                                                                                      "  <option name=\"data\" value=\"Name-2\" />\n" +
                                                                                      "</CustomPackagingElementState>", MySource)
      val rootElement = ArtifactRootElementEntity(MySource) {
        children = listOf(customElement)
      }
      it addEntity ArtifactEntity("MyArtifact", PlainArtifactType.ID, false, MySource) {
        this@ArtifactEntity.rootElement = rootElement
      }
    }

    val newArtifact = ArtifactManager.getInstance(project).allArtifactsIncludingInvalid.single() as InvalidArtifact

    // Assert empty and assert no exceptions
    // Invalid artifact always has only one root element without children
    assertThat(newArtifact.rootElement.children).isEmpty()
  }

  private fun createTempFile(name: String): File = tempDir.resolve(name).createFile().toFile()

  private inline fun <T : Any> runWithRegisteredExtension(extension: T, extensionPoint: ExtensionPointName<T>, action: () -> Unit) {
    val disposable = Disposer.newDisposable()
    registerExtension(extension, extensionPoint, disposable)
    try {
      action()
    }
    finally {
      Disposer.dispose(disposable)
    }
  }

  private fun <T : Any> registerExtension(type: T, extensionPointName: ExtensionPointName<T>, disposable: Disposable) {
    val artifactTypeDisposable = Disposer.newDisposable()
    Disposer.register(disposable, Disposable {
      runWriteActionAndWait {
        Disposer.dispose(artifactTypeDisposable)
      }
    })
    extensionPointName.point.registerExtension(type, artifactTypeDisposable)
  }

  object MySource : EntitySource
}
