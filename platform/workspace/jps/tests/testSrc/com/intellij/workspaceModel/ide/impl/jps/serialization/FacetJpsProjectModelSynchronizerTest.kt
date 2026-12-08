// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.facet.mock.MockFacetType
import com.intellij.facet.mock.registerFacetType
import com.intellij.openapi.application.ApplicationInfo
import com.intellij.openapi.project.ex.ProjectManagerEx.Companion.getInstanceEx
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.backend.workspace.impl.WorkspaceModelInternal
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.FacetEntity
import com.intellij.platform.workspace.jps.entities.FacetId
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.ModuleId
import com.intellij.platform.workspace.jps.entities.modifyModuleEntity
import com.intellij.platform.workspace.storage.EntitySource
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.SerializationResult
import com.intellij.platform.workspace.storage.WorkspaceEntityInternalApi
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.MutableEntityStorageImpl
import com.intellij.platform.workspace.storage.impl.WorkspaceEntityBase
import com.intellij.platform.workspace.storage.impl.serialization.EntityStorageSerializerImpl
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.OpenProjectTaskBuilder
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.utils.io.createFile
import com.intellij.workspace.ide.Source
import com.intellij.workspaceModel.ide.MOCK_FACET_TYPE_ID
import com.intellij.workspaceModel.ide.ProjectSynchronizerUtil
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheImpl
import com.intellij.workspaceModel.ide.impl.WorkspaceModelCacheSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.seconds

/** IJPL-258289 */
@TestApplication
class FacetJpsProjectModelSynchronizerTest {
  private val disposable by disposableFixture()
  private val tempDir by tempPathFixture()

  private val facetName = "MockFacet"
  private val facetTypeId = MOCK_FACET_TYPE_ID
  private val configurationXmlTagInCache = """<configuration data="fromCache" />"""
  private val configurationXmlTagAfterSync = """<configuration data="fromIml" />"""

  @BeforeEach
  fun setUp() {
    registerFacetType(MockFacetType(), disposable)
    WorkspaceModelCacheImpl.forceEnableCaching(disposable)
  }

  @AfterEach
  fun tearDown() {
    WorkspaceModelCacheImpl.testCacheFile = null
  }

  @Test
  @OptIn(WorkspaceEntityInternalApi::class)
  @Suppress("INVISIBLE_REFERENCE", "INVISIBLE_MEMBER")
  fun `sync relabels facet with stale symbolic id without duplicate id error`(): Unit = timeoutRunBlocking(timeout = 30.seconds) {
    val projectDir = tempDir.resolve("project")
    createProject(projectDir)

    val (moduleSources, virtualFileManager) = openProjectAndReadModuleSources(projectDir)
    val cacheStorage = MutableEntityStorage.create()
    cacheStorage.addEntity(ModuleEntity("first", emptyList(), moduleSources.getValue("first")))
    val secondModule = cacheStorage.addEntity(ModuleEntity("second", emptyList(), moduleSources.getValue("second")))
    cacheStorage.modifyModuleEntity(secondModule) {
      moduleSettings = listOf(
        createFacetEntity(Source, configurationXmlTagInCache, "OldFacet"),
        createFacetEntity(Source, configurationXmlTagInCache),
      )
    }

    val oldFacet = cacheStorage.entities<FacetEntity>().single { it.name == "OldFacet" }
    val oldFacetEntityId = (oldFacet as WorkspaceEntityBase).id
    // Simulate a cache whose old facet ID resolves to the facet from first.iml.
    (cacheStorage as MutableEntityStorageImpl).indexes.symbolicIdIndex.index(
      oldFacetEntityId,
      FacetId(facetName, facetTypeId, ModuleId("first")),
    )

    val cacheFile = projectDir.resolve("cache.data").createFile()
    WorkspaceModelCacheImpl.testCacheFile = cacheFile
    val serializer = EntityStorageSerializerImpl(
      WorkspaceModelCacheSerializer.PluginAwareEntityTypesResolver,
      virtualFileManager,
      ijBuildVersion = ApplicationInfo.getInstance().build.toString(),
    )
    when (val result = serializer.serializeCache(cacheFile, cacheStorage.toSnapshot())) {
      is SerializationResult.Fail -> throw AssertionError("Failed to serialize the test cache", result.problem)
      is SerializationResult.Success -> Unit
    }

    val cachedStorage = serializer.deserializeCache(cacheFile).getOrThrow()!!.toSnapshot()
    val staleFacet = cachedStorage.resolve(FacetId(facetName, facetTypeId, ModuleId("first")))
    assertNotNull(staleFacet)
    assertEquals("OldFacet", staleFacet?.name)
    assertEquals("second", staleFacet?.module?.name)
    assertEquals(Source, staleFacet?.entitySource)
    assertNotNull(cachedStorage.resolve(FacetId(facetName, facetTypeId, ModuleId("second"))))
    assertNull(cachedStorage.resolve(ModuleId("first"))?.facets?.singleOrNull())

    // Reset IDs so cache sources match the IDs assigned when the project first opened.
    JpsProjectFileEntitySource.FileInDirectory.resetId()

    val project = getInstanceEx().openProjectAsync(projectDir, OpenProjectTaskBuilder().build())!!
    try {
      (WorkspaceModel.getInstance(project) as WorkspaceModelInternal).awaitSynchronizationWithJpsModel()
      ProjectSynchronizerUtil.getInstance(project).applyJpsModelToProjectModel()

      val afterSync = WorkspaceModel.getInstance(project).currentSnapshot
      // The sync relabels OldFacet to the facet from first.iml. It keeps the facet under second, because its source is not a JPS source.
      assertEquals(2, afterSync.entities<FacetEntity>().count())
      val facetAtFirstModule = afterSync.resolve(FacetId(facetName, facetTypeId, ModuleId("first")))
      assertNotNull(facetAtFirstModule)
      assertEquals("first", facetAtFirstModule?.module?.name)
      assertEquals(configurationXmlTagAfterSync, facetAtFirstModule?.configurationXmlTag)
      val facetAtSecondModule = afterSync.resolve(FacetId(facetName, facetTypeId, ModuleId("second")))
      assertNotNull(facetAtSecondModule)
      assertEquals("second", facetAtSecondModule?.module?.name)
      assertEquals(configurationXmlTagInCache, facetAtSecondModule?.configurationXmlTag)
    }
    finally {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  private fun createProject(projectDir: Path) {
    Files.createDirectories(projectDir.resolve(".idea"))
    val projectDirMacro = "\$PROJECT_DIR\$"
    projectDir.resolve(".idea/modules.xml").writeText(
      """<?xml version="1.0" encoding="UTF-8"?>
         |<project version="4">
         |  <component name="ProjectModuleManager">
         |    <modules>
         |      <module fileurl="file://$projectDirMacro/first.iml" filepath="$projectDirMacro/first.iml" />
         |      <module fileurl="file://$projectDirMacro/second.iml" filepath="$projectDirMacro/second.iml" />
         |    </modules>
         |  </component>
         |</project>""".trimMargin(),
    )
    val moduleDirMacro = "\$MODULE_DIR\$"
    projectDir.resolve("first.iml").writeText(
      """<?xml version="1.0" encoding="UTF-8"?>
         |<module type="JAVA_MODULE" version="4">
         |  <component name="FacetManager">
         |    <facet type="${facetTypeId.name}" name="$facetName">
         |      $configurationXmlTagAfterSync
         |    </facet>
         |  </component>
         |  <component name="NewModuleRootManager" inherit-compiler-output="true">
         |    <exclude-output />
         |    <content url="file://$moduleDirMacro" />
         |    <orderEntry type="sourceFolder" forTests="false" />
         |  </component>
         |</module>""".trimMargin(),
    )
    projectDir.resolve("second.iml").writeText(
      """<?xml version="1.0" encoding="UTF-8"?>
         |<module type="JAVA_MODULE" version="4">
         |  <component name="NewModuleRootManager" inherit-compiler-output="true">
         |    <exclude-output />
         |    <content url="file://$moduleDirMacro" />
         |    <orderEntry type="sourceFolder" forTests="false" />
         |  </component>
         |</module>""".trimMargin(),
    )
  }

  private suspend fun openProjectAndReadModuleSources(projectDir: Path): Pair<Map<String, EntitySource>, VirtualFileUrlManager> {
    val project = getInstanceEx().openProjectAsync(projectDir, OpenProjectTaskBuilder().build())!!
    try {
      val workspaceModel = WorkspaceModel.getInstance(project)
      val moduleSources = workspaceModel.currentSnapshot.entities<ModuleEntity>().associate { it.name to it.entitySource }
      return moduleSources to workspaceModel.getVirtualFileUrlManager()
    }
    finally {
      PlatformTestUtil.forceCloseProjectWithoutSaving(project)
    }
  }

  private fun createFacetEntity(
    entitySource: EntitySource,
    configurationXmlTag: String,
    name: String = facetName,
  ) = FacetEntity(
    name = name,
    typeId = facetTypeId,
    entitySource = entitySource,
  ) {
    this.configurationXmlTag = configurationXmlTag
  }
}
