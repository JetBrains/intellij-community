// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide

import com.intellij.java.workspace.entities.JavaSourceRootPropertiesEntity
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.JpsProjectConfigLocation
import com.intellij.platform.workspace.jps.JpsProjectFileEntitySource
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.entities.SourceRootEntity
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectEntitiesLoader
import com.intellij.platform.workspace.storage.EntityChange
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.impl.url.toVirtualFileUrl
import com.intellij.platform.workspace.storage.instrumentation.EntityStorageInstrumentationApi
import com.intellij.platform.workspace.storage.instrumentation.MutableEntityStorageInstrumentation
import com.intellij.platform.workspace.storage.tests.checkConsistency
import com.intellij.platform.workspace.storage.toBuilder
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.vfsDeletedTempPathFixture
import com.intellij.workspaceModel.ide.impl.jps.serialization.CachingJpsFileContentReader
import com.intellij.workspaceModel.ide.impl.jps.serialization.SerializationContextForTests
import com.intellij.workspaceModel.ide.impl.jps.serialization.TestErrorReporter
import com.intellij.workspaceModel.ide.impl.jps.serialization.asConfigLocation
import kotlinx.coroutines.runBlocking
import org.jetbrains.jps.model.serialization.PathMacroUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.io.path.createFile

@OptIn(EntityStorageInstrumentationApi::class)
@TestApplication
class ImlReplaceBySourceTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()
  private val tempDir by vfsDeletedTempPathFixture()

  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
  }

  @Test
  fun sampleProject() {
    val projectDir = File(PathManagerEx.getCommunityHomePath(), "jps/model-serialization/testData/sampleProject")
    replaceBySourceFullReplace(projectDir)
  }

  @Test
  fun communityProject() {
    val projectDir = File(PathManagerEx.getCommunityHomePath())
    replaceBySourceFullReplace(projectDir)
  }

  @Test
  fun addSourceRootToModule() {
    val moduleFile = tempDir.resolve("a.iml").createFile().toFile()
    moduleFile.writeText("""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager" inherit-compiler-output="true">
          <exclude-output />
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/src" isTestSource="false" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/testSrc" isTestSource="true" />
          </content>
          <orderEntry type="inheritedJdk" />
          <orderEntry type="sourceFolder" forTests="false" />
          <orderEntry type="library" name="kotlin-stdlib-jdk8" level="project" />
        </component>
      </module>
    """.trimIndent())

    val projectDir = tempDir.toFile().toVirtualFileUrl(virtualFileManager)
    val configLocation = JpsProjectConfigLocation.DirectoryBased(projectDir, projectDir.append(PathMacroUtil.DIRECTORY_STORE_NAME))

    var builder = MutableEntityStorage.create() as MutableEntityStorageInstrumentation
    JpsProjectEntitiesLoader.loadModule(moduleFile.toPath(), configLocation, builder, TestErrorReporter,
                                        SerializationContextForTests(virtualFileManager, CachingJpsFileContentReader(configLocation)))

    moduleFile.writeText("""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager" inherit-compiler-output="true">
          <exclude-output />
          <content url="file://${'$'}MODULE_DIR${'$'}">
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/src" isTestSource="false" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/src2" generated="true" />
            <sourceFolder url="file://${'$'}MODULE_DIR${'$'}/testSrc" isTestSource="true" />
          </content>
          <orderEntry type="inheritedJdk" />
          <orderEntry type="sourceFolder" forTests="false" />
        </component>
      </module>
    """.trimIndent())

    val replaceWith = MutableEntityStorage.create()
    val source = builder.entities(ModuleEntity::class.java).first().entitySource as JpsProjectFileEntitySource.FileInDirectory
    JpsProjectEntitiesLoader.loadModule(moduleFile.toPath(), source, replaceWith, replaceWith, TestErrorReporter,
                                        SerializationContextForTests(virtualFileManager, CachingJpsFileContentReader(configLocation)))

    val before = builder.toSnapshot()

    builder = before.toBuilder() as MutableEntityStorageInstrumentation
    builder.replaceBySource({ true }, replaceWith.toSnapshot())

    val changes = builder.collectChanges().values.flatten()
    assertEquals(6, changes.size)

    @Suppress("UNCHECKED_CAST")
    val moduleChange = changes.filterIsInstance<EntityChange.Replaced<*>>()
      .single { it.newEntity is ModuleEntity } as EntityChange.Replaced<ModuleEntity>
    assertEquals(3, moduleChange.oldEntity.dependencies.size)
    assertEquals(2, moduleChange.newEntity.dependencies.size)

    // Changes 1 & 2 handle source roots ordering [ModuleSerializersFactory.SourceRootOrderEntry]
    @Suppress("USELESS_IS_CHECK")
    val sourceRootChange = changes.filterIsInstance<EntityChange.Added<SourceRootEntity>>().single { it.newEntity is SourceRootEntity }

    @Suppress("USELESS_IS_CHECK")
    val javaSourceRootChange = changes.filterIsInstance<EntityChange.Added<JavaSourceRootPropertiesEntity>>().single { it.newEntity is JavaSourceRootPropertiesEntity }
    assertEquals(tempDir.resolve("src2").toFile().toVirtualFileUrl(virtualFileManager).url, sourceRootChange.newEntity.url.url)
    assertEquals(true, javaSourceRootChange.newEntity.generated)
  }

  private fun replaceBySourceFullReplace(projectFile: File) {
    var storageBuilder1 = MutableEntityStorage.create() as MutableEntityStorageInstrumentation
    val data = com.intellij.workspaceModel.ide.impl.jps.serialization.loadProject(projectFile.asConfigLocation(virtualFileManager),
                                                                                  storageBuilder1, storageBuilder1, virtualFileManager)

    val storageBuilder2 = MutableEntityStorage.create()
    val reader = CachingJpsFileContentReader(projectFile.asConfigLocation(virtualFileManager))
    runBlocking {
      val builder = MutableEntityStorage.create()
      data.loadAll(reader, storageBuilder2, builder, builder, com.intellij.platform.workspace.jps.UnloadedModulesNameHolder.DUMMY, TestErrorReporter)
    }

    val before = storageBuilder1.toSnapshot()
    storageBuilder1 = before.toBuilder() as MutableEntityStorageInstrumentation
    storageBuilder1.checkConsistency()
    storageBuilder1.replaceBySource(sourceFilter = { true }, replaceWith = storageBuilder2.toSnapshot())
    storageBuilder1.checkConsistency()

    val changes = storageBuilder1.collectChanges()
    assertTrue(changes.isEmpty(), changes.toString())
  }
}
