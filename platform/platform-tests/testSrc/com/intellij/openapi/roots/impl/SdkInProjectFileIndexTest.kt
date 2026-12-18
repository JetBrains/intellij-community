// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.ProjectFileIndex
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_LIBRARY
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.IN_SOURCE
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.NOT_IN_PROJECT
import com.intellij.openapi.roots.impl.ProjectFileIndexScopes.assertScope
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.backend.workspace.workspaceModel
import com.intellij.platform.testFramework.assertion.collectionAssertion.CollectionAssertions.assertEmpty
import com.intellij.platform.testFramework.assertion.collectionAssertion.CollectionAssertions.assertEqualsUnordered
import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.createModule
import com.intellij.testFramework.createSdk
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.testFramework.modifySdk
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.removeModule
import com.intellij.workspaceModel.ide.NonPersistentEntitySource
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.test.assertEquals

@TestApplication
@RunInEdt(writeIntent = true)
class SdkInProjectFileIndexTest {

  private val unreferencedProjectSdkScope = IN_LIBRARY

  private val projectDirFixture = vfsDeletedTempPathFixture()
  private val projectFixture = projectFixture(projectDirFixture, openAfterCreation = true)
  private val disposableFixture = disposableFixture()

  private val baseSdkDirFixture = vfsDeletedTempPathFixture()
  private val baseSdkDir: Path get() = baseSdkDirFixture.get()

  private val fileIndex
    get() = ProjectFileIndex.getInstance(projectFixture.get())

  private lateinit var module: Module
  private lateinit var sdkRoot: VirtualFile
  
  @BeforeEach
  fun setUp() {
    module = projectFixture.get().createModule()
    sdkRoot = baseSdkDir.newVirtualDirectory("sdk")
  }

  @Test
  fun `sdk roots`() {
    val sdkSourcesRoot = baseSdkDir.newVirtualDirectory("sdk-sources")
    val sdkDocRoot = baseSdkDir.newVirtualDirectory("sdk-docs")
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
      it.addRoot(sdkSourcesRoot, OrderRootType.SOURCES)
      it.addRoot(sdkDocRoot, OrderRootType.DOCUMENTATION)
    }
    assertEmpty(fileIndex.findContainingSdks(sdkRoot))
    ModuleRootModificationUtil.setModuleSdk(module, sdk)
    
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    fileIndex.assertScope(sdkSourcesRoot, IN_LIBRARY or IN_SOURCE)
    fileIndex.assertScope(sdkDocRoot, NOT_IN_PROJECT)
    assertEquals(sdk.name, fileIndex.findContainingSdks(sdkRoot).single().name)
    assertEquals(sdk.name, fileIndex.findContainingSdks(sdkSourcesRoot).single().name)
    assertEmpty(fileIndex.findContainingSdks(sdkDocRoot))
  }

  @Test
  fun `two sdk with same root`() {
    val sdk1 = projectFixture.get().addSdk("sdk1", disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    val sdk2 = projectFixture.get().addSdk("sdk2", disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    val module2 = projectFixture.get().createModule("module2")
    ModuleRootModificationUtil.setModuleSdk(module, sdk1)
    assertEquals("sdk1", fileIndex.findContainingSdks(sdkRoot).single().name)
    ModuleRootModificationUtil.setModuleSdk(module2, sdk2)
    assertEqualsUnordered(listOf("sdk1", "sdk2"), fileIndex.findContainingSdks(sdkRoot).map { it.name })
  }

  @Test
  fun `add and remove dependency on module SDK`() {
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
    
    ModuleRootModificationUtil.setModuleSdk(module, sdk)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)

    ModuleRootModificationUtil.setModuleSdk(module, null)
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
  }
  
  @Test
  fun `add and remove dependency on project SDK`() {
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    val sdk2 = projectFixture.get().addSdk("sdk2", disposableFixture.get()) {
      it.addRoot(projectDirFixture.get().newVirtualDirectory("sdk2"), OrderRootType.CLASSES)
    }
    setProjectSdk(sdk)
    ModuleRootModificationUtil.setModuleSdk(module, sdk2)
    fileIndex.assertScope(sdkRoot, unreferencedProjectSdkScope)
    
    ModuleRootModificationUtil.setSdkInherited(module)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)

    ModuleRootModificationUtil.setModuleSdk(module, projectFixture.get().addSdk("different", disposableFixture.get()))
    fileIndex.assertScope(sdkRoot, unreferencedProjectSdkScope)
  }

  @Test
  fun `add and remove SDK referenced from module`() {
    val sdk = projectFixture.get().createSdk("unresolved") {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    ModuleRootModificationUtil.modifyModel(module) {
      it.setInvalidSdk(sdk.name, sdk.sdkType.name)
      true
    }
    doTestSdkAddingAndRemoving(sdk)
  }

  @Test
  fun `an overridden imported SDK contributes roots only when a module uses it`() {
    val imported = projectFixture.get().addSdk("imported", disposableFixture.get()) { it.addRoot(sdkRoot, OrderRootType.CLASSES) }
    val explicit = projectFixture.get().addSdk("explicit", disposableFixture.get())
    val project = projectFixture.get()
    runWriteActionAndWait {
      project.workspaceModel.updateProjectModel("Import project SDK") {
        it.addEntity(ImportedProjectSdkEntity(SdkId(imported.name, imported.sdkType.name), NonPersistentEntitySource))
      }
    }
    assertEquals(imported, ProjectRootManager.getInstance(project).projectSdk)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    setProjectSdk(explicit)
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
    ModuleRootModificationUtil.setModuleSdk(module, imported)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    ModuleRootModificationUtil.setSdkInherited(module)
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
    projectFixture.get().modifySdk(imported) { it.name = "renamed" }
    assertEquals(explicit, ProjectRootManager.getInstance(project).projectSdk)
    clearProjectSdk()
    assertEquals(imported, ProjectRootManager.getInstance(project).projectSdk)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
  }

  @Test
  fun `a rename updates a project SDK reference that stores another SDK type`() {
    val explicit = projectFixture.get().addSdk("explicit", disposableFixture.get())
    val imported = projectFixture.get().addSdk("imported", disposableFixture.get())
    val project = projectFixture.get()
    val manager = ProjectRootManager.getInstance(project)
    runWriteActionAndWait {
      manager.setProjectSdkName(explicit.name, "JavaSDK")
      project.workspaceModel.updateProjectModel("Import project SDK") {
        it.addEntity(ImportedProjectSdkEntity(SdkId(imported.name, "JavaSDK"), NonPersistentEntitySource))
      }
    }
    assertEquals(explicit, manager.projectSdk)

    projectFixture.get().modifySdk(explicit) { it.name = "renamed explicit" }
    projectFixture.get().modifySdk(imported) { it.name = "renamed imported" }

    assertEquals(explicit, manager.projectSdk)
    clearProjectSdk()
    assertEquals(imported, manager.projectSdk)
  }

  @Test
  fun `change project SDK`() {
    val sdk1 = projectFixture.get().addSdk("sdk1", disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    val sdk2Root = baseSdkDir.newVirtualDirectory("sdk2")
    val sdk2 = projectFixture.get().addSdk("sdk2", disposableFixture.get()) {
      it.addRoot(sdk2Root, OrderRootType.CLASSES)
    }

    setProjectSdk(sdk1)
    ModuleRootModificationUtil.setSdkInherited(module)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    fileIndex.assertScope(sdk2Root, NOT_IN_PROJECT)

    setProjectSdk(sdk2)
    fileIndex.assertScope(sdk2Root, IN_LIBRARY)
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
  }

  @Test
  fun `add and remove project SDK inherited in module`() {
    val module2 = projectFixture.get().createModule("module2")
    val sdk2 = projectFixture.get().createSdk("sdk2")
    WriteAction.runAndWait<RuntimeException> { ProjectJdkTable.getInstance().addJdk(sdk2, disposableFixture.get()) }
    ModuleRootModificationUtil.setModuleSdk(module2, sdk2)
    
    val sdk = projectFixture.get().createSdk("unresolved") {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    runWriteActionAndWait { 
      ProjectRootManager.getInstance(projectFixture.get()).setProjectSdkName(sdk.name, sdk.sdkType.name)
    }
    ModuleRootModificationUtil.setSdkInherited(module)
    doTestSdkAddingAndRemoving(sdk)
  }

  private fun doTestSdkAddingAndRemoving(sdk: Sdk) {
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)

    projectFixture.get().addSdk(sdk, disposableFixture.get())
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)

    removeSdk(sdk)
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
  }

  @Test
  fun `add and remove root from module SDK`() {
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get())
    ModuleRootModificationUtil.setModuleSdk(module, sdk)
    doTestSdkModifications(sdk)
  }

  @Test
  fun `add and remove root from project SDK`() {
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get())
    setProjectSdk(sdk)
    ModuleRootModificationUtil.setSdkInherited(module)
    doTestSdkModifications(sdk)
  }

  private fun removeSdk(sdk: Sdk) {
    runWriteActionAndWait {
      ProjectJdkTable.getInstance().removeJdk(sdk)
    }
  }

  private fun setProjectSdk(sdk: Sdk) {
    runWriteActionAndWait {
      ProjectRootManager.getInstance(projectFixture.get()).projectSdk = sdk
    }
  }

  private fun clearProjectSdk() {
    runWriteActionAndWait {
      ProjectRootManager.getInstance(projectFixture.get()).projectSdk = null
    }
  }

  private fun doTestSdkModifications(sdk: Sdk) {
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)

    projectFixture.get().modifySdk(sdk) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)

    projectFixture.get().modifySdk(sdk) {
      it.removeRoot(sdkRoot, OrderRootType.CLASSES)
    }
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
  }

  @Test
  fun `project SDK in project without modules`() {
    val sdk = projectFixture.get().addSdk(disposable = disposableFixture.get()) {
      it.addRoot(sdkRoot, OrderRootType.CLASSES)
    }
    val sdk2Root = baseSdkDir.newVirtualDirectory("sdk2")
    val sdk2 = projectFixture.get().addSdk("sdk2", disposableFixture.get()) {
      it.addRoot(sdk2Root, OrderRootType.CLASSES)
    }

    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
    fileIndex.assertScope(sdk2Root, NOT_IN_PROJECT)

    setProjectSdk(sdk)
    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    fileIndex.assertScope(sdk2Root, NOT_IN_PROJECT)

    ModuleRootModificationUtil.setModuleSdk(module, sdk2)
    fileIndex.assertScope(sdkRoot, unreferencedProjectSdkScope)
    fileIndex.assertScope(sdk2Root, IN_LIBRARY)

    projectFixture.get().removeModule(module)

    fileIndex.assertScope(sdkRoot, IN_LIBRARY)
    fileIndex.assertScope(sdk2Root, NOT_IN_PROJECT)

    clearProjectSdk()
    fileIndex.assertScope(sdkRoot, NOT_IN_PROJECT)
    fileIndex.assertScope(sdk2Root, NOT_IN_PROJECT)
  }
}