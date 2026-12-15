// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.platform.workspace.jps.JpsProjectConfigLocation
import com.intellij.platform.workspace.jps.UnloadedModulesNameHolder
import com.intellij.platform.workspace.jps.entities.ImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.ProjectSettingsEntity
import com.intellij.platform.workspace.jps.entities.SdkId
import com.intellij.platform.workspace.jps.entities.effectiveProjectSdk
import com.intellij.platform.workspace.jps.entities.modifyImportedProjectSdkEntity
import com.intellij.platform.workspace.jps.entities.modifyProjectSettingsEntity
import com.intellij.platform.workspace.jps.serialization.impl.JpsConfigurationFilesChange
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectEntitiesLoader
import com.intellij.platform.workspace.jps.serialization.impl.JpsProjectSerializersImpl
import com.intellij.platform.workspace.jps.serialization.impl.toConfigLocation
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.entities
import com.intellij.platform.workspace.storage.impl.url.VirtualFileUrlManagerImpl
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.jps.model.java.JpsJavaSdkType
import org.jetbrains.jps.model.serialization.JpsSerializationManager
import org.jetbrains.jps.model.serialization.impl.JpsSerializationViaWorkspaceModel
import org.jetbrains.jps.service.JpsServiceManager
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText

@TestApplication
class ImportedProjectSdkTest {
  @Test
  fun `a reload keeps the imported SDK and a user selection survives reimport`(@TempDir dir: Path): Unit = timeoutRunBlocking {
    val misc = dir.resolve(".idea").createDirectories().resolve("misc.xml")
    misc.writeText("""
      <project version="4">
        <component name="ExternalStorageConfigurationManager" enabled="true" />
        <component name="ProjectRootManager" version="2" languageLevel="JDK_17" />
      </project>
    """.trimIndent())
    val urls = VirtualFileUrlManagerImpl()
    val location = toConfigLocation(dir, urls) as JpsProjectConfigLocation.DirectoryBased
    fun load(storage: MutableEntityStorage) = loadProject(location, storage, MutableEntityStorage.create(), urls) as JpsProjectSerializersImpl
    fun assertJpsSdk(expected: String?) {
      val cache = dir.resolve("cache")
      val bridge = JpsServiceManager.getInstance().getService(JpsSerializationViaWorkspaceModel::class.java)
      val project = JpsSerializationManager.getInstance().loadProject(dir, cache, emptyMap(), false)
      val workspaceProject = bridge.loadProject(dir, cache, emptyMap(), false)
      for (model in listOf(project, workspaceProject)) {
        assertThat(model.sdkReferencesTable.getSdkReference(JpsJavaSdkType.INSTANCE)?.sdkName).isEqualTo(expected)
      }
    }

    val storage = MutableEntityStorage.create()
    val serializers = load(storage)
    val source = JpsProjectEntitiesLoader.createImportedProjectSdkSource(location.baseDirectoryUrl.append("cache"), location)
    val imported = SdkId("imported", "JavaSDK")
    storage.addEntity(ImportedProjectSdkEntity(imported, source))
    val change = JpsConfigurationFilesChange(
      addedFileUrls = emptyList(),
      removedFileUrls = emptyList(),
      changedFileUrls = listOf(location.ideaFolder.append("misc.xml").url to this),
    )
    val reload = serializers.reloadFromChangedFiles(
      change, CachingJpsFileContentReader(location), UnloadedModulesNameHolder.DUMMY, TestErrorReporter,
    )
    storage.replaceBySource({ it in reload.affectedSources }, reload.builder)
    assertThat(storage.effectiveProjectSdk).isEqualTo(imported)
    serializers.saveAllEntities(storage, location)
    assertThat(misc.readText()).contains("JDK_17").doesNotContain("project-jdk-")
    assertThat(dir.resolve("cache/project/sdk.xml").readText()).contains("imported")
    assertJpsSdk("imported")

    val explicit = SdkId("explicit", "JavaSDK")
    val updated = SdkId("updated", "JavaSDK")
    storage.modifyProjectSettingsEntity(storage.entities<ProjectSettingsEntity>().single()) { projectSdk = explicit }
    storage.modifyImportedProjectSdkEntity(storage.entities<ImportedProjectSdkEntity>().single()) { sdk = updated }
    serializers.saveAllEntities(storage, location)
    assertThat(misc.readText()).contains("explicit").doesNotContain("updated")
    assertJpsSdk("explicit")

    val reopened = MutableEntityStorage.create()
    val newSerializers = load(reopened)
    assertThat(reopened.effectiveProjectSdk).isEqualTo(explicit)
    reopened.modifyProjectSettingsEntity(reopened.entities<ProjectSettingsEntity>().single()) { projectSdk = null }
    assertThat(reopened.effectiveProjectSdk).isEqualTo(updated)
    newSerializers.saveAllEntities(reopened, location)
    assertJpsSdk("updated")

    misc.writeText("<project version=\"4\" />")
    val fresh = MutableEntityStorage.create()
    load(fresh)
    assertThat(fresh.effectiveProjectSdk).isNull()
    assertJpsSdk(null)
  }
}
