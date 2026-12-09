package com.intellij.workspaceModel.ide.impl.jps.serialization

import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.systemIndependentPath
import com.intellij.platform.backend.workspace.WorkspaceModel
import com.intellij.platform.workspace.jps.JpsEntitySourceFactory
import com.intellij.platform.workspace.jps.entities.LibraryEntity
import com.intellij.platform.workspace.jps.entities.LibraryRoot
import com.intellij.platform.workspace.jps.entities.LibraryRootTypeId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.platform.workspace.storage.MutableEntityStorage
import com.intellij.platform.workspace.storage.url.VirtualFileUrlManager
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File

@TestApplication
class JpsProjectSaveAllEntitiesTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project get() = projectFixture.get()

  private lateinit var virtualFileManager: VirtualFileUrlManager

  @BeforeEach
  fun setUp() {
    virtualFileManager = WorkspaceModel.getInstance(project).getVirtualFileUrlManager()
  }

  @Test
  fun `test save sample directory based project`() = runBlocking {
    val projectFile = File(PathManagerEx.getCommunityHomePath(), "jps/model-serialization/testData/sampleProject")
    checkLoadSave(projectFile)
  }

  @Test
  fun `test save sample ipr project`() = runBlocking {
    val projectFile = File(PathManagerEx.getCommunityHomePath(), "jps/model-serialization/testData/sampleProject-ipr/sampleProject.ipr")
    checkLoadSave(projectFile)
  }

  @Test
  fun `test save facets`() = runBlocking {
    val projectFile = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/facets/facets.ipr")
    checkLoadSave(projectFile)
  }

  @Test
  fun `test order of attributes in NewModuleRootManager component`() = runBlocking {
    val projectFile = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/orderOfAttributesInRootManagerTag/orderOfAttributes.ipr")
    checkLoadSave(projectFile)
  }

  @Test
  fun `add library to empty project`() = runBlocking {
    val projectDir = FileUtil.createTempDirectory("jpsSaveTest", null)
    val (serializers, configLocation) = createProjectSerializers(projectDir, virtualFileManager)
    val builder = MutableEntityStorage.create()
    val jarUrl = virtualFileManager.storeAndGet("jar://${projectDir.systemIndependentPath}/lib/foo.jar!/")
    val libraryRoot = LibraryRoot(jarUrl, LibraryRootTypeId.COMPILED)
    val source = JpsEntitySourceFactory.createJpsEntitySourceForProjectLibrary(projectDir.asConfigLocation(virtualFileManager))
    builder addEntity LibraryEntity("foo", LibraryTableId.ProjectLibraryTableId, listOf(libraryRoot), source)
    val storage = builder.toSnapshot()
    serializers.saveAllEntities(storage, configLocation)
    val expectedDir = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/fromScratch/addLibrary")
    assertDirectoryMatches(projectDir, expectedDir, emptySet(), emptyList())
  }

  @Test
  fun `escape special symbols in library name`() = runBlocking {
    val projectDir = FileUtil.createTempDirectory("jpsSaveTest", null)
    val (serializers, configLocation) = createProjectSerializers(projectDir, virtualFileManager)
    val builder = MutableEntityStorage.create()
    for (libName in listOf("a lib", "my-lib", "group-id:artifact-id")) {
      val source = JpsEntitySourceFactory.createJpsEntitySourceForProjectLibrary(projectDir.asConfigLocation(virtualFileManager))
      builder addEntity LibraryEntity(libName, LibraryTableId.ProjectLibraryTableId, emptyList(), source)
    }
    val storage = builder.toSnapshot()
    serializers.saveAllEntities(storage, configLocation)
    val expectedDir = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/specialSymbolsInLibraryName")
    assertDirectoryMatches(projectDir, expectedDir, emptySet(), emptyList())
  }

  @Test
  fun `escape special symbols in library name2`() = runBlocking {
    val projectDir = FileUtil.createTempDirectory("jpsSaveTest", null)
    val (serializers, configLocation) = createProjectSerializers(projectDir, virtualFileManager)


    val builder = MutableEntityStorage.create()
    for (libName in listOf("a lib", "my-lib", "group-id:artifact-id")) {
      val source = JpsEntitySourceFactory.createJpsEntitySourceForProjectLibrary(projectDir.asConfigLocation(virtualFileManager))
      builder addEntity LibraryEntity(libName, LibraryTableId.ProjectLibraryTableId, emptyList(), source)
    }
    val storage = builder.toSnapshot()
    serializers.saveAllEntities(storage, configLocation)
    val expectedDir = File(PathManagerEx.getCommunityHomePath(),
                           "platform/workspace/jps/tests/testData/serialization/specialSymbolsInLibraryName")
    assertDirectoryMatches(projectDir, expectedDir, emptySet(), emptyList())
  }

  private suspend fun checkLoadSave(originalProjectFile: File) {
    val projectData = copyAndLoadProject(originalProjectFile, virtualFileManager)
    FileUtil.delete(projectData.projectDir)
    projectData.serializers.saveAllEntities(projectData.storage, projectData.configLocation)
    val componentsToIgnore = mutableListOf("CompilerConfiguration", "Encoding")
    val filesToIgnore = mutableSetOf(".idea/encodings.xml", ".idea/compiler.xml", ".idea/.name")
    assertDirectoryMatches(projectData.projectDir, projectData.originalProjectDir,
                           filesToIgnore,
                           componentsToIgnore)
  }
}
