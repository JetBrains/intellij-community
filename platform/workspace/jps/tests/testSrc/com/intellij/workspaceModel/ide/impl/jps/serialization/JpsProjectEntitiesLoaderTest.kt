// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.java.workspace.entities.ArchivePackagingElementEntity
import com.intellij.java.workspace.entities.ArtifactEntity
import com.intellij.java.workspace.entities.ArtifactOutputPackagingElementEntity
import com.intellij.java.workspace.entities.CustomPackagingElementEntity
import com.intellij.java.workspace.entities.DirectoryCopyPackagingElementEntity
import com.intellij.java.workspace.entities.DirectoryPackagingElementEntity
import com.intellij.java.workspace.entities.ExtractedDirectoryPackagingElementEntity
import com.intellij.java.workspace.entities.FileCopyPackagingElementEntity
import com.intellij.java.workspace.entities.LibraryFilesPackagingElementEntity
import com.intellij.java.workspace.entities.ModuleOutputPackagingElementEntity
import com.intellij.java.workspace.entities.javaSettings
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleSourceOrderEntry
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.DependencyScope
import com.intellij.platform.workspace.jps.entities.InheritedSdkDependency
import com.intellij.platform.workspace.jps.entities.LibraryDependency
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.ModuleDependency
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleSourceDependency
import com.intellij.platform.workspace.jps.entities.SourceRootTypeId
import com.intellij.platform.workspace.jps.entities.customImlData
import com.intellij.platform.workspace.jps.entities.customSourceRootProperties
import com.intellij.platform.workspace.jps.entities.getModuleLibraries
import com.intellij.platform.workspace.jps.entities.projectLibraries
import com.intellij.platform.workspace.jps.entities.sourceRoots
import com.intellij.platform.workspace.storage.EntityStorage
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.tests.checkConsistency
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.project.stateStore
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.io.write
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_SOURCE_ROOT_ENTITY_TYPE_ID
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.util.JpsPathUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.fail
import java.io.File
import java.io.IOException

@TestApplication
class JpsProjectEntitiesLoaderTest {
  private val project by projectFixture(openAfterCreation = true)

  @Test
  fun `test load project`() {
    val storage = loadProject(sampleDirBasedProjectFile)
    checkSampleProjectConfiguration(storage, sampleDirBasedProjectFile)
  }

  @Test
  fun `test load project in ipr format`() {
    val projectFile = sampleFileBasedProjectFile
    val storage = loadProject(projectFile)
    storage.checkConsistency()
    checkSampleProjectConfiguration(storage, projectFile.parentFile)
  }

  @Test
  fun `test load module without NewModuleRootManager component`() {
    val moduleFile = project.stateStore.projectBasePath.resolve("xxx.iml")
    moduleFile.write("""
      <?xml version="1.0" encoding="UTF-8"?>
      <module type="JAVA_MODULE" version="4">
      </module>
    """.trimIndent())

    try {
      WriteAction.computeAndWait<Module, Exception> { ModuleManager.getInstance(project).loadModule(moduleFile) }
      fail("Should throw, because this module only declares additional module components, not the module itself")
    }
    catch (e: IOException) {
      assertTrue(e.message!!.startsWith("The file only declares additional module components"))
    }
  }

  @Test
  fun `test load module with empty NewModuleRootManager component`() {
    val moduleFile = project.stateStore.projectBasePath.resolve("xxx.iml")
    moduleFile.write("""
      <?xml version="1.0" encoding="UTF-8"?>
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager" />
      </module>
    """.trimIndent())

    val module = runWriteActionAndWait { ModuleManager.getInstance(project).loadModule(moduleFile) }
    val orderEntries = ModuleRootManager.getInstance(module).orderEntries
    assertEquals(1, orderEntries.size)
    assertTrue(orderEntries[0] is ModuleSourceOrderEntry)
  }

  private fun checkSampleProjectConfiguration(storage: EntityStorage, projectDir: File) {
    val projectUrl = projectDir.toVirtualFileUrl(WorkspaceModel.getInstance(project).getVirtualFileUrlManager())
    val modules = storage.entities(ModuleEntity::class.java).sortedBy { it.name }.toList()
    assertEquals(3, modules.size)

    val mainModule = modules[0]
    assertEquals("main", mainModule.name)
    assertNull(mainModule.customImlData)
    val mainJavaSettings = mainModule.javaSettings!!
    assertEquals(true, mainJavaSettings.inheritedCompilerOutput)
    assertEquals(true, mainJavaSettings.excludeOutput)
    assertNull(mainJavaSettings.compilerOutput)
    assertNull(mainJavaSettings.compilerOutputForTests)
    assertEquals(projectDir.absolutePath, JpsPathUtil.urlToOsPath(assertThat(mainModule.contentRoots.toList()).singleElement().actual().url.url))
    val mainModuleSrc = assertThat(mainModule.sourceRoots.toList()).singleElement().actual()
    assertEquals(File(projectDir, "src").absolutePath, JpsPathUtil.urlToOsPath(mainModuleSrc.url.url))
    assertEquals(JAVA_SOURCE_ROOT_ENTITY_TYPE_ID, mainModuleSrc.rootTypeId)

    assertEquals(6, mainModule.dependencies.size)
    assertEquals(InheritedSdkDependency, mainModule.dependencies[0])
    assertEquals(ModuleSourceDependency, mainModule.dependencies[1])
    assertEquals("log4j", (mainModule.dependencies[2] as LibraryDependency).library.name)
    assertFalse((mainModule.dependencies[2] as LibraryDependency).exported)
    assertEquals(DependencyScope.COMPILE,
                 (mainModule.dependencies[2] as LibraryDependency).scope)
    assertEquals(DependencyScope.TEST,
                 (mainModule.dependencies[3] as LibraryDependency).scope)
    assertTrue((mainModule.dependencies[4] as LibraryDependency).exported)
    assertEquals("util", (mainModule.dependencies[5] as ModuleDependency).module.name)

    val utilModule = modules[1]
    assertEquals("util", utilModule.name)
    assertEquals("""<component>
  <annotation-paths>
    <root url="$projectUrl/lib/anno" />
  </annotation-paths>
  <javadoc-paths>
    <root url="$projectUrl/lib/javadoc" />
  </javadoc-paths>
</component>""", utilModule.customImlData!!.rootManagerTagCustomData)
    val utilJavaSettings = utilModule.javaSettings!!
    assertEquals(false, utilJavaSettings.inheritedCompilerOutput)
    assertEquals(true, utilJavaSettings.excludeOutput)
    assertEquals("JDK_1_7", utilJavaSettings.languageLevelId)
    assertEquals("$projectUrl/out/production-util", utilJavaSettings.compilerOutput?.url)
    assertEquals("$projectUrl/out/test-util", utilJavaSettings.compilerOutputForTests?.url)
    val utilContentRoot = assertThat(utilModule.contentRoots.toList()).singleElement().actual()
    assertEquals("$projectUrl/util", utilContentRoot.url.url)
    assertEquals("$projectUrl/util/exc", assertThat(utilContentRoot.excludedUrls).singleElement().actual().url.url)
    assertEquals(listOf("*.xml", "cvs"), utilContentRoot.excludedPatterns)
    val utilModuleSrc = assertThat(utilModule.sourceRoots.toList()).singleElement().actual()
    assertEquals("$projectUrl/util/src", utilModuleSrc.url.url)
    val utilModuleLibraries = utilModule.getModuleLibraries(storage).sortedBy { it.name }.toList()
    val log4jModuleLibrary = utilModuleLibraries[1]
    assertEquals("log4j", log4jModuleLibrary.name)
    val log4jRoot = log4jModuleLibrary.roots[0]
    assertTrue(log4jRoot.url.url.contains("log4j.jar"))
    assertEquals("CLASSES", log4jRoot.type.name)
    assertEquals(LibraryRoot.InclusionOptions.ROOT_ITSELF, log4jRoot.inclusionOptions)


    assertEquals("xxx", modules[2].name)
    assertNull(modules[2].customImlData)
    val xxxJavaSettings = modules[2].javaSettings!!
    assertEquals(false, xxxJavaSettings.inheritedCompilerOutput)
    assertEquals(true, xxxJavaSettings.excludeOutput)
    assertEquals("$projectUrl/xxx/output", xxxJavaSettings.compilerOutput?.url)
    assertNull(xxxJavaSettings.compilerOutputForTests)

    val projectLibraries = storage.projectLibraries.sortedBy { it.name }.toList()
    assertEquals("jarDir", projectLibraries[0].name)
    val roots = projectLibraries[0].roots
    assertEquals(2, roots.size)
    assertEquals("CLASSES", roots[0].type.name)
    assertEquals(LibraryRoot.InclusionOptions.ARCHIVES_UNDER_ROOT, roots[0].inclusionOptions)
    assertEquals("SOURCES", roots[1].type.name)
    assertEquals(LibraryRoot.InclusionOptions.ARCHIVES_UNDER_ROOT, roots[1].inclusionOptions)
    val junitProjectLibrary = projectLibraries[1]
    assertEquals("junit", junitProjectLibrary.name)

    val artifacts = storage.entities(ArtifactEntity::class.java).sortedBy { it.name }.toList()
    assertEquals(2, artifacts.size)

    assertEquals("dir", artifacts[0].name)
    assertTrue(artifacts[0].includeInProjectBuild)
    assertEquals(File(projectDir, "out/artifacts/dir").absolutePath, JpsPathUtil.urlToOsPath(artifacts[0].outputUrl!!.url))
    val children = artifacts[0].rootElement!!.children.sortedBy { it::class.qualifiedName }.toList()
    assertEquals(2, children.size)
    val innerJar = children[0] as ArchivePackagingElementEntity
    assertEquals("x.jar", innerJar.fileName)
    assertEquals(utilModule, (innerJar.children.single() as ModuleOutputPackagingElementEntity).module!!.resolve(storage))
    val innerDir = children[1] as DirectoryPackagingElementEntity
    assertEquals("lib", innerDir.directoryName)
    val innerChildren = innerDir.children.toList()
    assertEquals(5, innerChildren.size)
    assertNotNull(innerChildren.find { it is LibraryFilesPackagingElementEntity && it.library?.resolve(storage) == log4jModuleLibrary })
    assertNotNull(innerChildren.find { it is LibraryFilesPackagingElementEntity && it.library?.resolve(storage) == junitProjectLibrary })
    assertEquals(File(projectDir, "main.iml").absolutePath, JpsPathUtil.urlToOsPath(
      innerChildren.filterIsInstance<FileCopyPackagingElementEntity>().single().filePath.url))
    assertEquals(File(projectDir, "lib/junit-anno").absolutePath, JpsPathUtil.urlToOsPath(
      innerChildren.filterIsInstance<DirectoryCopyPackagingElementEntity>().single().filePath.url))
    innerChildren.filterIsInstance<ExtractedDirectoryPackagingElementEntity>().single().let {
      assertEquals(File(projectDir, "lib/junit.jar").absolutePath, JpsPathUtil.urlToOsPath(it.filePath.url))
      assertEquals("/junit/", it.pathInArchive)
    }

    assertEquals("jar", artifacts[1].name)
    assertEquals(File(projectDir, "out/artifacts/jar").absolutePath, JpsPathUtil.urlToOsPath(artifacts[1].outputUrl!!.url))
    val archiveRoot = artifacts[1].rootElement!! as ArchivePackagingElementEntity
    assertEquals("jar.jar", archiveRoot.fileName)
    val archiveChildren = archiveRoot.children.toList()
    assertEquals(3, archiveChildren.size)
    assertEquals(artifacts[0],
                 archiveChildren.filterIsInstance<ArtifactOutputPackagingElementEntity>().single().artifact!!.resolve(storage))
  }

  @Test
  fun `test custom packaging elements`() {
    val projectDir = PathManagerEx.findFileUnderCommunityHome(
      "platform/workspace/jps/tests/testData/serialization/customPackagingElements/javaeeSampleProject.ipr")
    val storage = loadProject(projectDir)
    val artifacts = storage.entities(ArtifactEntity::class.java).sortedBy { it.name }.toList()
    assertEquals(6, artifacts.size)
    assertEquals("javaeeSampleProject:war exploded", artifacts[5].name)
    val artifactChildren = artifacts[5].rootElement!!.children.toList().sortedBy { it::class.qualifiedName }
    assertEquals(2, artifactChildren.size)
    val customElement = artifactChildren.filterIsInstance<CustomPackagingElementEntity>().single()
    assertEquals("javaee-facet-resources", customElement.typeId)
    assertEquals("<element id=\"javaee-facet-resources\" facet=\"javaeeSampleProject/web/Web\" />", customElement.propertiesXmlTag)
  }

  @Test
  fun `test custom source root`() {
    val projectDir = PathManagerEx.findFileUnderCommunityHome(
      "platform/workspace/jps/tests/testData/serialization/customSourceRoot/customSourceRoot.ipr")
    val storage = loadProject(projectDir)
    val module = assertThat(storage.entities(ModuleEntity::class.java).toList()).singleElement().actual()
    val sourceRoot = assertThat(module.sourceRoots.toList()).singleElement().actual()
    assertEquals(SourceRootTypeId("erlang-include"), sourceRoot.rootTypeId)
    assertNull(sourceRoot.customSourceRootProperties)
  }

  @Test
  fun `test load facets`() {
    val projectDir = PathManagerEx.findFileUnderCommunityHome("platform/workspace/jps/tests/testData/serialization/facets/facets.ipr")
    val storage = loadProject(projectDir)
    val modules = storage.entities(ModuleEntity::class.java).associateBy { it.name }
    val single = modules.getValue("single").facets.single()
    assertEquals("foo", single.typeId.name)
    assertEquals("Foo", single.name)
    assertEquals("""
                    <configuration>
                      <data />
                    </configuration>""".trimIndent(), single.configurationXmlTag)

    val two = modules.getValue("two").facets.toList()
    assertEquals(setOf("a", "b"), two.mapTo(HashSet()) { it.name })

    val twoReversed = modules.getValue("two.reversed").facets.toList()
    assertEquals(setOf("a", "b"), twoReversed.mapTo(HashSet()) { it.name })

    val subFacets = modules.getValue("subFacets").facets.sortedBy { it.name }.toList()
    assertEquals(listOf("Bar", "Foo"), subFacets.map { it.name })
    val (bar, foo) = subFacets
    assertEquals("Foo", bar.underlyingFacet!!.name)
    assertEquals("""
                    <configuration>
                      <data />
                    </configuration>""".trimIndent(), foo.configurationXmlTag)
    assertEquals("""
                    <configuration>
                      <data2 />
                    </configuration>""".trimIndent(), bar.configurationXmlTag)
  }

  private fun loadProject(projectFile: File): EntityStorage {
    val storageBuilder = MutableEntityStorage.create()
    val virtualFileManager: VirtualFileUrlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    loadProject(projectFile.asConfigLocation(virtualFileManager), storageBuilder, storageBuilder, virtualFileManager)
    return storageBuilder.toSnapshot()
  }
}
