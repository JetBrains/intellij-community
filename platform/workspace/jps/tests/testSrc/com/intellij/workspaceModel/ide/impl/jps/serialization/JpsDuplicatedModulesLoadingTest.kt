// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.entities.ModuleEntity
import com.intellij.platform.workspace.jps.serialization.impl.JpsFileEntitiesSerializer
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectEntitiesLoader
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectSerializersImpl
import com.intellij.platform.workspace.jps.serialization.impl.ModuleImlFileEntitiesSerializer
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.io.write
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
class JpsDuplicatedModulesLoadingTest {
  private val project by projectFixture(openAfterCreation = true)

  @Test
  fun `duplicate removal keeps the external module for either load result order`(@TempDir tempDir: Path) {
    val projectDir = tempDir.resolve("project")
    val virtualFileUrlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    val serializers = createSerializersForDuplicateRemoval(projectDir, virtualFileUrlManager)
    val fileSerializers = serializers.fileSerializersByUrl.values.toList()
    val moduleSerializers = fileSerializers.filterIsInstance<ModuleImlFileEntitiesSerializer>()
      .filter { it.fileUrl.url.endsWith(".iml") }
    val internalSerializer = moduleSerializers.single { Path.of(it.modulePath.path) == projectDir.resolve("test.iml") }
    val externalSerializer = moduleSerializers.single { Path.of(it.modulePath.path) == projectDir.resolve("duplicate/test.iml") }
    val serializerOrders = listOf(
      listOf(internalSerializer, externalSerializer),
      listOf(externalSerializer, internalSerializer),
    )

    val sourcesToUpdate = withDuplicateModuleIssueReported {
      serializerOrders.map { serializerOrder ->
        val loadResults = serializerOrder.map(::createLoadResult)
        val result = serializers.removeDuplicatingEntities(loadResults)
        assertThat(loadResults.filter { it.builder.entities(ModuleEntity::class.java).any() }.map { it.serializer })
          .containsExactly(externalSerializer)
        result
      }
    }

    sourcesToUpdate.forEach { assertThat(it).containsExactly(internalSerializer.internalEntitySource) }
  }

  @Test
  fun `duplicate removal skips project serializers with module entities`(@TempDir tempDir: Path) {
    val projectDir = tempDir.resolve("project")
    val virtualFileUrlManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
    val serializers = createSerializersForDuplicateRemoval(projectDir, virtualFileUrlManager)
    val fileSerializers = serializers.fileSerializersByUrl.values.toList()
    val moduleSerializers = fileSerializers.filterIsInstance<ModuleImlFileEntitiesSerializer>()
      .filter { it.fileUrl.url.endsWith(".iml") }
    val internalSerializer = moduleSerializers.single { Path.of(it.modulePath.path) == projectDir.resolve("test.iml") }
    val externalSerializer = moduleSerializers.single { Path.of(it.modulePath.path) == projectDir.resolve("duplicate/test.iml") }
    val projectSerializer = fileSerializers.first { it.fileUrl.url.endsWith("/.idea/misc.xml") }
    val loadResults = listOf(internalSerializer, projectSerializer, externalSerializer).map(::createLoadResult)

    val sourcesToUpdate = withDuplicateModuleIssueReported {
      serializers.removeDuplicatingEntities(loadResults)
    }

    assertThat(sourcesToUpdate).containsExactly(internalSerializer.internalEntitySource)
    assertThat(loadResults.single { it.serializer === projectSerializer }.builder.entities(ModuleEntity::class.java).map { it.name }.toList())
      .containsExactly("test")
  }

  private fun createSerializersForDuplicateRemoval(
    projectDir: Path,
    virtualFileUrlManager: VirtualFileUrlManager,
  ): JpsProjectSerializersImpl {
    writeProjectFilesForDuplicateRemoval(projectDir)
    val configLocation = toConfigLocation(projectDir, virtualFileUrlManager)
    val fileContentReader = CachingJpsFileContentReader(configLocation)
    return JpsProjectEntitiesLoader.createProjectSerializers(
      configLocation,
      projectDir.resolve("cache"),
      SerializationContextForTests(virtualFileUrlManager, fileContentReader, isExternalStorageEnabled = true),
    ) as JpsProjectSerializersImpl
  }

  private fun writeProjectFilesForDuplicateRemoval(projectDir: Path) {
    val ideaDirectory = Files.createDirectories(projectDir.resolve(".idea"))
    val cacheProjectDirectory = Files.createDirectories(projectDir.resolve("cache/project"))
    Files.createDirectories(projectDir.resolve("cache/modules"))
    Files.createDirectories(projectDir.resolve("duplicate"))

    ideaDirectory.resolve("misc.xml").write(
      """
        <project version="4">
          <component name="ExternalStorageConfigurationManager" enabled="true" />
        </project>
      """.trimIndent()
    )
    ideaDirectory.resolve("modules.xml").write(moduleListXml("ProjectModuleManager", listOf("test.iml")))
    cacheProjectDirectory.resolve("modules.xml").write(moduleListXml("ExternalProjectModuleManager", listOf("duplicate/test.iml")))
    projectDir.resolve("test.iml").write(moduleXml)
    projectDir.resolve("duplicate/test.iml").write(moduleXml)
  }

  private fun createLoadResult(serializer: JpsFileEntitiesSerializer<*>): JpsProjectSerializersImpl.SerializerLoadResult {
    val builder = MutableEntityStorage.create()
    builder.addEntity(ModuleEntity(name = "test", dependencies = emptyList(), entitySource = serializer.internalEntitySource))
    return JpsProjectSerializersImpl.SerializerLoadResult(serializer, builder, MutableEntityStorage.create(), unloaded = false)
  }

  private fun <T> withDuplicateModuleIssueReported(action: () -> T): T {
    val issueReported = AtomicBoolean()
    val token = LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
      override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<LoggedErrorProcessor.Action> {
        if (message.startsWith("Trying to load multiple modules with the same name.")) {
          issueReported.set(true)
          return LoggedErrorProcessor.Action.NONE
        }
        return super.processError(category, message, details, t)
      }
    })
    val result = try {
      action()
    }
    finally {
      token.finish()
    }
    assertThat(issueReported.get()).isTrue()
    return result
  }

  private fun moduleListXml(componentName: String, modulePaths: List<String>): String {
    val moduleElements = modulePaths.joinToString("\n") { modulePath ->
      $$"""            <module fileurl="file://$PROJECT_DIR$/$$modulePath" filepath="$PROJECT_DIR$/$$modulePath" />"""
    }
    return $$"""
      <project version="4">
        <component name="$$componentName">
          <modules>
$$moduleElements
          </modules>
        </component>
      </project>
    """.trimIndent()
  }

  private val moduleXml =
    $$"""
      <module type="JAVA_MODULE" version="4">
        <component name="NewModuleRootManager" inherit-compiler-output="true">
          <content url="file://$MODULE_DIR$" />
          <orderEntry type="sourceFolder" forTests="false" />
        </component>
      </module>
    """.trimIndent()
}
