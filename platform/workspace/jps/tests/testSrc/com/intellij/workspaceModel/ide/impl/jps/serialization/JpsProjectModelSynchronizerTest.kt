// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.configurationStore.saveSettings
import com.intellij.ide.impl.OpenProjectTask
import com.intellij.ide.impl.ProjectUtil
import com.intellij.java.workspace.entities.ArtifactEntity
import com.intellij.java.workspace.entities.ArtifactPropertiesEntity
import com.intellij.java.workspace.entities.ArtifactRootElementEntity
import com.intellij.openapi.application.writeAction
import com.intellij.openapi.components.serviceAsync
import com.intellij.openapi.module.EmptyModuleType
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.ex.ProjectManagerEx
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.workspace.jps.JpsImportedEntitySource
import com.intellij.platform.workspace.jps.JpsProjectConfigLocation
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryPropertiesEntity
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.libraryProperties
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.project.stateStore
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.useProjectAsync
import kotlinx.coroutines.delay
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.exists
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class JpsProjectModelSynchronizerTest {
  @Test
  fun `module library is loaded when project is opened with all module files present`(
    @TempDir projectDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    projectDir.resolve(".idea").createDirectories()
    projectDir.resolve("main.iml").writeText(moduleIml(projectDir))
    val moduleDir = projectDir.resolve("module")
    moduleDir.createDirectories()
    moduleDir.resolve("module.iml").writeText(moduleIml(moduleDir, withLibrary = true))
    projectDir.resolve(".idea/modules.xml").writeText(modulesXml("main.iml", "module/module.iml"))

    ProjectUtil.openProject(projectDir, OpenProjectTask { createModule = false })!!.useProjectAsync { project ->
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      val libraryEntities = project.workspaceModel.currentSnapshot.entities<LibraryEntity>().toList()
      assertThat(libraryEntities.any { it.name == "junit.jupiter" }).isTrue
    }
  }

  @Test
  fun `module library is loaded when module and modules file are updated simultaneously`(
    @TempDir projectDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    projectDir.resolve(".idea").createDirectories()
    projectDir.resolve("main.iml").writeText(moduleIml(projectDir))
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesXml("main.iml"))

    ProjectUtil.openProject(projectDir, OpenProjectTask { createModule = false })!!.useProjectAsync { project ->
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      val moduleDir = projectDir.resolve("module")
      moduleDir.createDirectories()
      moduleDir.resolve("module.iml").writeText(moduleIml(moduleDir, withLibrary = true))
      modulesFile.writeText(modulesXml("main.iml", "module/module.iml"))
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      val libraryEntities = project.workspaceModel.currentSnapshot.entities<LibraryEntity>().toList()
      assertThat(libraryEntities.any { it.name == "junit.jupiter" }).isTrue
    }
  }

  @Test
  fun `module library is loaded when module directory is created after project synchronization`(
    @TempDir projectDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    projectDir.resolve(".idea").createDirectories()
    projectDir.resolve("main.iml").writeText(moduleIml(projectDir))
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesXml("main.iml"))

    ProjectUtil.openProject(projectDir, OpenProjectTask { createModule = false })!!.useProjectAsync { project ->
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      modulesFile.writeText(modulesXml("main.iml", "module/module.iml"))
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      val moduleDir = projectDir.resolve("module")
      moduleDir.createDirectories()
      moduleDir.resolve("module.iml").writeText(moduleIml(moduleDir, withLibrary = true))
      refreshProject(projectDir)
      (project.workspaceModel as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()

      val libraryEntities = project.workspaceModel.currentSnapshot.entities<LibraryEntity>().toList()
      val libraryNames = libraryEntities.map { it.name }
      assertThat(libraryNames).contains("junit.jupiter")
    }
  }

  @ParameterizedTest
  @ValueSource(booleans = [false, true])
  fun `module configuration is loaded when its file appears outside the project`(
    createModuleDirectory: Boolean,
    @TempDir testDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val projectDir = testDir.resolve("project").createDirectories()
    projectDir.resolve(".idea").createDirectories()
    projectDir.resolve("main.iml").writeText(moduleIml(projectDir))
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesXml("main.iml"))
    val moduleDir = testDir.resolve("modules")
    if (createModuleDirectory) {
      moduleDir.createDirectories()
    }

    ProjectUtil.openProject(projectDir, OpenProjectTask { createModule = false })!!.useProjectAsync { project ->
      refreshProject(testDir)
      val workspaceModel = project.workspaceModel as WorkspaceModelInternal
      workspaceModel.awaitSynchronizationWithJpsModel()

      modulesFile.writeText(modulesXml("main.iml", "../modules/module.iml"))
      refreshProject(testDir)
      workspaceModel.awaitSynchronizationWithJpsModel()

      val module = workspaceModel.currentSnapshot.entities<ModuleEntity>().single { it.name == "module" }
      assertThat(module.contentRoots).isEmpty()

      moduleDir.createDirectories()
      val contentRoot = testDir.resolve("content").createDirectories()
      moduleDir.resolve("module.iml").writeText(moduleIml(contentRoot, withLibrary = true))
      refreshProject(testDir)
      workspaceModel.awaitSynchronizationWithJpsModel()

      val loadedModule = workspaceModel.currentSnapshot.entities<ModuleEntity>().single { it.name == "module" }
      assertThat(loadedModule.contentRoots.map { Path.of(it.url.presentableUrl) }).containsExactly(contentRoot)
      assertThat(workspaceModel.currentSnapshot.entities<LibraryEntity>().map { it.name }.toList()).contains("junit.jupiter")

      modulesFile.writeText(modulesXml("main.iml"))
      refreshProject(testDir)
      workspaceModel.awaitSynchronizationWithJpsModel()

      assertThat(workspaceModel.currentSnapshot.entities<ModuleEntity>().map { it.name }.toList()).containsExactly("main")
    }
  }

  @Test
  fun `saving a new module writes its file outside the project`(@TempDir testDir: Path): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val projectDir = testDir.resolve("project").createDirectories()
    projectDir.resolve(".idea").createDirectories()
    projectDir.resolve("main.iml").writeText(moduleIml(projectDir))
    val modulesFile = projectDir.resolve(".idea/modules.xml")
    modulesFile.writeText(modulesXml("main.iml"))
    val moduleFile = testDir.resolve("modules").createDirectories().resolve("external.iml")

    ProjectUtil.openProject(projectDir, OpenProjectTask { createModule = false })!!.useProjectAsync { project ->
      val workspaceModel = project.workspaceModel as WorkspaceModelInternal
      workspaceModel.awaitSynchronizationWithJpsModel()

      val moduleManager = ModuleManager.getInstance(project)
      val module = writeAction {
        moduleManager.newModule(moduleFile, EmptyModuleType.EMPTY_MODULE)
      }
      project.stateStore.save(forceSavingAllSettings = true)

      assertThat(modulesFile.readText()).contains("external.iml")
      assertThat(moduleFile).isRegularFile()

      writeAction {
        moduleManager.disposeModule(module)
      }
      project.stateStore.save(forceSavingAllSettings = true)

      assertThat(modulesFile.readText()).doesNotContain("external.iml")
    }
  }

  @Test
  fun `changeEntitySourcesToDirectoryBasedFormat converts only file-based sources and preserves non-JPS sources`(
    @TempDir projectDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val virtualFileManager = VirtualFileUrlManagerImpl()
    val (serializers, directoryConfigLocation) = createProjectSerializers(projectDir.toFile(), virtualFileManager)
    val iprUrl = virtualFileManager.fromPath(projectDir.resolve("sample.ipr").toString())
    val fileBasedLocation = JpsProjectConfigLocation.FileBased(iprUrl, virtualFileManager.fromPath(projectDir.toString()))
    val iprSource = JpsProjectFileEntitySource.ExactFile(iprUrl, fileBasedLocation)
    val importedIprSource = JpsImportedEntitySource(iprSource, "MAVEN", storedExternally = false)
    val existingDirSource = JpsProjectFileEntitySource.FileInDirectory(
      (directoryConfigLocation as JpsProjectConfigLocation.DirectoryBased).ideaFolder.append("libraries"),
      directoryConfigLocation,
    )
    val nonJpsSource = object : EntitySource {}

    val builder = MutableEntityStorage.create()
    builder addEntity LibraryEntity("ipr-lib", LibraryTableId.ProjectLibraryTableId, emptyList(), iprSource) {
      libraryProperties = LibraryPropertiesEntity(iprSource)
    }
    builder addEntity LibraryEntity("imported-lib", LibraryTableId.ProjectLibraryTableId, emptyList(), importedIprSource) {
      libraryProperties = LibraryPropertiesEntity(importedIprSource)
    }
    builder addEntity LibraryEntity("dir-lib", LibraryTableId.ProjectLibraryTableId, emptyList(), existingDirSource) {
      libraryProperties = LibraryPropertiesEntity(existingDirSource)
    }
    builder addEntity LibraryEntity("non-jps-lib", LibraryTableId.ProjectLibraryTableId, emptyList(), nonJpsSource) {
      libraryProperties = LibraryPropertiesEntity(nonJpsSource)
    }

    builder addEntity ArtifactEntity("ipr-artifact", "jar", false, iprSource) {
      rootElement = ArtifactRootElementEntity(iprSource)
      customProperties = listOf(ArtifactPropertiesEntity("custom", iprSource))
    }
    builder addEntity ArtifactEntity("non-jps-artifact", "jar", false, nonJpsSource) {
      rootElement = ArtifactRootElementEntity(nonJpsSource)
      customProperties = listOf(ArtifactPropertiesEntity("custom", nonJpsSource))
    }

    serializers.changeEntitySourcesToDirectoryBasedFormat(builder)

    val librariesByName = builder.entities<LibraryEntity>().associateBy { it.name }
    val iprLibSourceAfter = librariesByName.getValue("ipr-lib").entitySource
    assertThat(iprLibSourceAfter).isInstanceOf(JpsProjectFileEntitySource.FileInDirectory::class.java)
    assertThat(builder.entities<LibraryPropertiesEntity>().single { it.library.name == "ipr-lib" }.entitySource)
      .isEqualTo(iprLibSourceAfter)

    val importedLibSourceAfter = librariesByName.getValue("imported-lib").entitySource
    assertThat(importedLibSourceAfter).isInstanceOf(JpsImportedEntitySource::class.java)
    assertThat((importedLibSourceAfter as JpsImportedEntitySource).internalFile)
      .isInstanceOf(JpsProjectFileEntitySource.FileInDirectory::class.java)
    assertThat(importedLibSourceAfter.externalSystemId).isEqualTo("MAVEN")
    assertThat(importedLibSourceAfter.storedExternally).isFalse()
    assertThat(builder.entities<LibraryPropertiesEntity>().single { it.library.name == "imported-lib" }.entitySource)
      .isEqualTo(importedLibSourceAfter)

    assertThat(librariesByName.getValue("dir-lib").entitySource).isEqualTo(existingDirSource)
    assertThat(builder.entities<LibraryPropertiesEntity>().single { it.library.name == "dir-lib" }.entitySource)
      .isEqualTo(existingDirSource)

    assertThat(librariesByName.getValue("non-jps-lib").entitySource).isSameAs(nonJpsSource)
    assertThat(builder.entities<LibraryPropertiesEntity>().single { it.library.name == "non-jps-lib" }.entitySource)
      .isSameAs(nonJpsSource)

    val artifactsByName = builder.entities<ArtifactEntity>().associateBy { it.name }
    val iprArtifactSourceAfter = artifactsByName.getValue("ipr-artifact").entitySource
    assertThat(iprArtifactSourceAfter).isInstanceOf(JpsProjectFileEntitySource.FileInDirectory::class.java)
    assertThat(artifactsByName.getValue("ipr-artifact").rootElement!!.entitySource).isEqualTo(iprArtifactSourceAfter)
    assertThat(builder.entities<ArtifactPropertiesEntity>().single { it.artifact.name == "ipr-artifact" }.entitySource)
      .isEqualTo(iprArtifactSourceAfter)

    assertThat(artifactsByName.getValue("non-jps-artifact").entitySource).isSameAs(nonJpsSource)
    assertThat(artifactsByName.getValue("non-jps-artifact").rootElement!!.entitySource).isSameAs(nonJpsSource)
    assertThat(builder.entities<ArtifactPropertiesEntity>().single { it.artifact.name == "non-jps-artifact" }.entitySource)
      .isSameAs(nonJpsSource)
  }

  @Test
  fun `prepareForSave saves modules of a new project without changing non-JPS library entity sources`(
    @TempDir projectDir: Path,
  ): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val nonJpsSource = object : EntitySource {}
    ProjectManagerEx.getInstanceEx().newProjectAsync(projectDir, OpenProjectTask { isNewProject = true }).useProjectAsync { project ->
      val imlPath = projectDir.resolve(".idea/created.iml")
      writeAction {
        ModuleManager.getInstance(project).newModule(imlPath, EmptyModuleType.EMPTY_MODULE)
      }
      project.workspaceModel.update("Add non-JPS project library") { builder ->
        builder addEntity LibraryEntity("non-jps-lib", LibraryTableId.ProjectLibraryTableId, emptyList(), nonJpsSource)
      }

      project.serviceAsync<JpsProjectModelSynchronizer>().prepareForSave()
      saveSettings(project, forceSavingAllSettings = true)

      assertThat(projectDir.resolve(".idea/modules.xml").exists()).isTrue()
      assertThat(imlPath.exists()).isTrue()
      assertThat(projectDir.resolve(".idea/libraries").exists()).isFalse()
      val library = project.workspaceModel.currentSnapshot.entities<LibraryEntity>().single { it.name == "non-jps-lib" }
      assertThat(library.entitySource).isSameAs(nonJpsSource)
    }
  }

  private companion object {

    private suspend fun refreshProject(projectDir: Path) {
      val root = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(projectDir)!!
      VfsUtil.markDirtyAndRefresh(false, true, true, root)
      delay(1.seconds)
    }

    private fun moduleIml(contentRoot: Path, withLibrary: Boolean = false): String {
      val moduleLibrary = if (withLibrary) """
        <orderEntry type="module-library">
          <library name="junit.jupiter">
            <CLASSES />
            <JAVADOC />
            <SOURCES />
          </library>
        </orderEntry>
      """.trimIndent() else ""
      return """<?xml version="1.0" encoding="UTF-8"?>
        <module type="JAVA_MODULE" version="4">
          <component name="NewModuleRootManager">
            <content url="${contentRoot.toUri()}" />
            $moduleLibrary
            <orderEntry type="sourceFolder" forTests="false" />
          </component>
        </module>
      """.trimIndent()
    }

    private fun modulesXml(vararg modulePaths: String): String {
      val modules = modulePaths.joinToString("\n") { path ->
        val modulePath = buildString {
          append('$')
          append("PROJECT_DIR")
          append('$')
          append('/')
          append(path)
        }
        "      <module fileurl=\"file://$modulePath\" filepath=\"$modulePath\" />"
      }
      return """<?xml version="1.0" encoding="UTF-8"?>
        <project version="4">
          <component name="ProjectModuleManager">
            <modules>
        $modules
            </modules>
          </component>
        </project>
      """.trimIndent()
    }
  }
}
