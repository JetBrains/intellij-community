// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.vcs

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.components.ComponentManagerEx
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.FileIndexFacade
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.vcs.actions.DescindingFilesFilter
import com.intellij.openapi.vcs.changes.committed.MockAbstractVcs
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vcs.impl.VcsInitialization
import com.intellij.openapi.vcs.impl.projectlevelman.AllVcses
import com.intellij.openapi.vcs.impl.projectlevelman.NewMappings
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.testFramework.HeavyTestHelper
import com.intellij.testFramework.PerformanceUnitTest
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.TestLoggerFactory
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.tools.ide.metrics.benchmark.Benchmark
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.vcsUtil.VcsUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import java.io.IOException
import java.nio.file.FileSystemException
import java.nio.file.Files
import java.nio.file.Path

@TestApplication
class DirectoryMappingListTest {
  private val tempDirFixture = tempPathFixture()
  private val tempDir: Path get() = tempDirFixture.get()

  @TestDisposable
  lateinit var testRootDisposable: Disposable

  private lateinit var myProject: Project
  private val filesToDelete = mutableListOf<Path>()

  private val BASE_PATH = "/vcs/directoryMappings/"
  private val CVS = "CVSv2"
  private val MOCK = "mock"
  private val MOCK2 = "mock2"

  private lateinit var mappings: NewMappings
  private lateinit var projectRoot: VirtualFile

  private val rootPath: String
    get() = projectRoot.path

  private lateinit var vcsManager: ProjectLevelVcsManagerImpl

  private lateinit var vcsMock: MockAbstractVcs
  private lateinit var vcsMock2: MockAbstractVcs
  private lateinit var vcsCVS: MockAbstractVcs

  @BeforeEach
  fun setUp(): Unit = timeoutRunBlocking {
    TestLoggerFactory.enableDebugLogging(testRootDisposable, NewMappings::class.java, VcsInitialization::class.java)

    val root = FileUtil.toSystemIndependentName(VcsTestUtil.getTestDataPath() + BASE_PATH)
    val projectDir = Files.createDirectories(tempDir.resolve("project"))
    projectRoot = HeavyTestHelper.createTestProjectStructure(null, root, projectDir, false)

    myProject = PlatformTestUtil.loadAndOpenProject(projectRoot.toNioPath().resolve("directoryMappings.ipr"), testRootDisposable)

    vcsMock = MockAbstractVcs(myProject, MOCK)
    vcsMock2 = MockAbstractVcs(myProject, MOCK2)
    vcsCVS = MockAbstractVcs(myProject, CVS)

    val vcses = AllVcses.getInstance(myProject)
    vcses.registerManually(vcsMock)
    vcses.registerManually(vcsMock2)
    vcses.registerManually(vcsCVS)

    vcsManager = ProjectLevelVcsManager.getInstance(myProject) as ProjectLevelVcsManagerImpl
    mappings = NewMappings(myProject, vcsManager, (myProject as ComponentManagerEx).getCoroutineScope())
    Disposer.register(testRootDisposable, mappings)
    mappings.activateActiveVcses()
    withContext(Dispatchers.EDT) {
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
    }
    vcsManager.waitForInitialized()
  }

  @AfterEach
  fun deleteFiles() {
    for (file in filesToDelete) {
      FileUtil.delete(file)
    }
  }

  private fun runInEdt(task: () -> Unit): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      task()
    }
  }

  @Test
  fun testMappingsFilter() {
    vcsMock.setAllowNestedRoots(true)

    val pathsStr = listOf("$rootPath/a",
                          "$rootPath/a/b",
                          "$rootPath/def",
                          "$rootPath/a-b",
                          "$rootPath/a-b/d-e",
                          "$rootPath/a-b1/d-e")
    createDirectories(pathsStr)

    vcsManager.directoryMappings = listOf(
      VcsDirectoryMapping(pathsStr[0], MOCK),
      VcsDirectoryMapping(pathsStr[1], MOCK),
      VcsDirectoryMapping(pathsStr[2], MOCK),
      VcsDirectoryMapping(pathsStr[3], MOCK2),
      VcsDirectoryMapping(pathsStr[4], MOCK2),
      VcsDirectoryMapping(pathsStr[5], MOCK2))

    assertEquals(6, vcsManager.directoryMappings.size)
    assertEquals(3, vcsManager.getRootsUnderVcs(vcsMock).size)
    assertEquals(2, vcsManager.getRootsUnderVcs(vcsMock2).size) // No nested roots allowed

    val paths = pathsStr.map { VcsUtil.getFilePath(it, true) }
    val filePaths = DescindingFilesFilter.filterDescindingFiles(paths.toTypedArray(), myProject)
    assertEquals(5, filePaths.size)
  }

  @Test
  fun testSamePrefix() {
    val childA = projectRoot.findChild("a")!!
    val childAB = projectRoot.findChild("a-b")!!

    mappings.setMapping("$rootPath/a", CVS)
    mappings.setMapping("$rootPath/a-b", MOCK2)
    assertEquals(2, mappings.directoryMappings.size)

    mappings.cleanupMappings()
    assertEquals(2, mappings.directoryMappings.size)
    assertEquals(MOCK2, getVcsFor(childAB))
    assertEquals(CVS, getVcsFor(childA))
  }

  @Test
  fun testSamePrefixEmpty() {
    val childAB = projectRoot.findChild("a-b")!!

    mappings.setMapping("$rootPath/a", CVS)
    assertNull(getVcsFor(childAB))
  }

  @Test
  fun testSame() {
    mappings.setMapping("$rootPath/parent/path1", CVS)
    mappings.setMapping("$rootPath\\parent\\path2", CVS)

    val children = listOf(
      "$rootPath\\parent\\path1",
      "$rootPath/parent/path1",
      "$rootPath\\parent\\path1",
      "$rootPath\\parent\\path2",
      "$rootPath/parent/path2",
      "$rootPath\\parent\\path2"
    )
    createDirectories(children)

    for (child in children) {
      mappings.setMapping(child, CVS)
      mappings.cleanupMappings()
      assertEquals(2, mappings.directoryMappings.size, "cleanup failed: $child")
    }

    for (child in children) {
      mappings.setMapping(child, CVS)
      assertEquals(2, mappings.directoryMappings.size, "cleanup failed: $child")
    }
  }

  @Test
  fun testHierarchy() {
    mappings.setMapping("$rootPath/parent", CVS)

    val children = listOf(
      "$rootPath/parent/child1",
      "$rootPath/parent/middle/child2",
      "$rootPath/parent/middle/child3"
    )
    createDirectories(children)

    for (child in children) {
      mappings.setMapping(child, CVS)
      mappings.cleanupMappings()
      assertEquals(1, mappings.directoryMappings.size, "cleanup failed: $child")
    }
  }

  @Test
  fun testNoneVcsMappings() {
    mappings.setMapping("$rootPath/parent", CVS)

    val children = listOf(
      "$rootPath/parent/child1",
      "$rootPath/parent/middle/child2",
      "$rootPath/parent/middle/child3"
    )
    createDirectories(children)

    mappings.setMapping(children[0], null)
    mappings.cleanupMappings()
    assertEquals(2, mappings.directoryMappings.size, "cleanup failed")

    mappings.setMapping(children[1], "")
    mappings.cleanupMappings()
    assertEquals(3, mappings.directoryMappings.size, "cleanup failed")

    mappings.setMapping(children[2], "Unknown")
    mappings.cleanupMappings()
    assertEquals(4, mappings.directoryMappings.size, "cleanup failed")

    assertEquals(CVS, getVcsFor("$rootPath/parent/some/file".filePath))
    assertEquals(CVS, getVcsFor("$rootPath/parent/middle/file".filePath))
    assertEquals(null, getVcsFor("$rootPath/parent/child1/file".filePath))
    assertEquals(null, getVcsFor("$rootPath/parent/middle/child2".filePath))
    assertEquals(null, getVcsFor("$rootPath/parent/middle/child3".filePath))

    assertEquals("$rootPath/parent".virtualFile, mappings.getMappedRootFor("$rootPath/parent/some/file".filePath)?.root)
    assertEquals("$rootPath/parent/child1".virtualFile, mappings.getMappedRootFor("$rootPath/parent/child1/file".filePath)?.root)
    assertEquals("$rootPath/parent/middle/child2".virtualFile, mappings.getMappedRootFor("$rootPath/parent/middle/child2".filePath)?.root)
    assertEquals("$rootPath/parent/middle/child3".virtualFile, mappings.getMappedRootFor("$rootPath/parent/middle/child3".filePath)?.root)
  }

  @Test
  fun testNestedInnerCopy() {
    mappings.setMapping("$rootPath/parent", CVS)
    mappings.setMapping("$rootPath/parent/child", MOCK)

    val children = listOf(
      "$rootPath/parent/child1",
      "$rootPath\\parent\\middle\\child2",
      "$rootPath/parent/middle/child3",
      "$rootPath/parent/child/inner"
    )
    val files = createDirectories(children)

    mappings.waitMappedRootsUpdate()

    val awaitedVcsNames = listOf(CVS, CVS, CVS, MOCK)
    for (i in children.indices) {
      val mapping = getMappingFor(files[i])
      assertEquals(awaitedVcsNames[i], mapping?.vcs)
    }
  }

  @Test
  fun testMappingInFSRoot() {
    val root = VfsUtil.getRootFile(projectRoot)
    mappings.setMapping(root.path, CVS)
    mappings.setMapping(projectRoot.path, MOCK)
    assertEquals(MOCK, getVcsFor(projectRoot))
    assertEquals(CVS, getVcsFor(VcsUtil.getFilePath(root)))
    assertEquals(CVS, getVcsFor(VcsUtil.getFilePath(root, "/some/folder")))
  }

  @Test
  fun testRootMapping() {
    val roots = listOf(
      "$rootPath/parent/child1",
      "$rootPath/parent/child1/dir/subChild1",
      "$rootPath/parent/child1/dir/subChild2",
      "$rootPath/parent/child1/dir/subChild2/subSubChild",
      "$rootPath/parent/child2",
      "$rootPath/parent/child3"
    )
    createDirectories(roots)

    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }
    assertEquals(6, mappings.getMappingsAsFilesUnderVcs(vcsMock).size)

    assertMappedRoot("$rootPath/parent/file1", null)
    assertMappedRoot("$rootPath/parent/child1/file1", "$rootPath/parent/child1")
    assertMappedRoot("$rootPath/parent/child2/file2", "$rootPath/parent/child2")
    assertMappedRoot("$rootPath/parent/child1/dir/dir/dir/file2", "$rootPath/parent/child1")
    assertMappedRoot("$rootPath/parent/child1/dir/subChild1/file1", "$rootPath/parent/child1/dir/subChild1")
    assertMappedRoot("$rootPath/parent/child1/dir/file1", "$rootPath/parent/child1")

    assertMappedRoot("$rootPath/parent/child1/dir/subChild1", "$rootPath/parent/child1/dir/subChild1", true)
    assertMappedRoot("$rootPath/parent/child1/dir/subChild2", "$rootPath/parent/child1/dir/subChild2", true)
    assertMappedRoot("$rootPath/parent/child2/dir/subChild1", "$rootPath/parent/child2", true)
    assertMappedRoot("$rootPath/parent/child1/dir/subChild2/subSubChild", "$rootPath/parent/child1/dir/subChild2/subSubChild", true)
    assertMappedRoot("$rootPath/parent/child1/dir/subChild2/subSubChild2", "$rootPath/parent/child1/dir/subChild2", true)

    assertMappedRoot("$rootPath/parent/child4/dir/subChild1", null, true)
    assertMappedRoot("$rootPath/parent/child", null, true)
    assertMappedRoot("$rootPath/something/child2", null, true)
    assertMappedRoot(rootPath, null, true)
    assertMappedRoot("/", null, true)
  }

  @Test
  fun testRootMappingCaseSensitive() {
    IoTestUtil.assumeCaseSensitiveFS()

    val roots = listOf(
      "$rootPath/parent/Child",
      "$rootPath/parent/CHILD/dir",
      "$rootPath/parent/child",
      "$rootPath/parent/child/dir/subChild",
      "$rootPath/parent/child/dir/subChild/subSubChild"
    )
    createDirectories(roots)

    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }
    assertEquals(5, mappings.getMappingsAsFilesUnderVcs(vcsMock).size)

    assertMappedRoot("$rootPath/parent/file1", null)

    assertMappedRoot("$rootPath/parent/Child/file1", "$rootPath/parent/Child")
    assertMappedRoot("$rootPath/parent/Child/dir/file1", "$rootPath/parent/Child")
    assertMappedRoot("$rootPath/parent/Child/dir/subChild", "$rootPath/parent/Child", true)
    assertMappedRoot("$rootPath/parent/Child/dir/subChild/subSubChild/file", "$rootPath/parent/Child")

    assertMappedRoot("$rootPath/parent/CHILD/file1", null)
    assertMappedRoot("$rootPath/parent/CHILD/dir/file1", "$rootPath/parent/CHILD/dir")
    assertMappedRoot("$rootPath/parent/CHILD/dir/subChild", "$rootPath/parent/CHILD/dir", true)
    assertMappedRoot("$rootPath/parent/CHILD/dir/subChild/subSubChild/file", "$rootPath/parent/CHILD/dir")

    assertMappedRoot("$rootPath/parent/child/file1", "$rootPath/parent/child")
    assertMappedRoot("$rootPath/parent/child/dir/file1", "$rootPath/parent/child")
    assertMappedRoot("$rootPath/parent/child/dir/subChild", "$rootPath/parent/child/dir/subChild", true)
    assertMappedRoot("$rootPath/parent/child/dir/subChild/subSubChild/file", "$rootPath/parent/child/dir/subChild/subSubChild")
  }

  @Test
  fun testRootMappingCaseInsensitive() {
    IoTestUtil.assumeCaseInsensitiveFS()

    val roots = listOf(
      "$rootPath/parent/Child",
      "$rootPath/parent/child",
      "$rootPath/parent/CHILD",
      "$rootPath/parent/CHILD/dir",
      "$rootPath/parent/child/dir/subChild",
      "$rootPath/parent/child/dir/subChild/subSubChild"
    )
    createDirectories(roots)

    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }
    assertEquals(4, mappings.getMappingsAsFilesUnderVcs(vcsMock).size)

    assertMappedRoot("$rootPath/parent/file1", null)

    assertMappedRoot("$rootPath/parent/Child/file1", "$rootPath/parent/child")
    assertMappedRoot("$rootPath/parent/Child/dir/file1", "$rootPath/parent/child/dir")
    assertMappedRoot("$rootPath/parent/Child/dir/subChild", "$rootPath/parent/child/dir/subChild", true)
    assertMappedRoot("$rootPath/parent/Child/dir/subChild/subSubChild/file", "$rootPath/parent/child/dir/subChild/subSubChild")

    assertMappedRoot("$rootPath/parent/CHILD/file1", "$rootPath/parent/child")
    assertMappedRoot("$rootPath/parent/CHILD/dir/file1", "$rootPath/parent/child/dir")
    assertMappedRoot("$rootPath/parent/CHILD/dir/subChild", "$rootPath/parent/child/dir/subChild", true)
    assertMappedRoot("$rootPath/parent/CHILD/dir/subChild/subSubChild/file", "$rootPath/parent/child/dir/subChild/subSubChild")

    assertMappedRoot("$rootPath/parent/child/file1", "$rootPath/parent/child")
    assertMappedRoot("$rootPath/parent/child/dir/file1", "$rootPath/parent/child/dir")
    assertMappedRoot("$rootPath/parent/child/dir/subChild", "$rootPath/parent/child/dir/subChild", true)
    assertMappedRoot("$rootPath/parent/child/dir/subChild/subSubChild/file", "$rootPath/parent/child/dir/subChild/subSubChild")
  }

  @Test
  fun testExplicitMappedRootUnderIgnoredAncestor(): Unit = runInEdt {
    val fileTypeManager = FileTypeManager.getInstance()
    val originalIgnoredFileList = fileTypeManager.ignoredFilesList

    try {
      runWriteAction {
        fileTypeManager.setIgnoredFilesList("$originalIgnoredFileList;ignored")
      }

      val externalRootPath = FileUtil.toSystemIndependentName(tempDir.resolve("outside").resolve("ignored").resolve("repo").toString())
      val externalRoot = createFile(externalRootPath, isDirectory = true)
      val module = ModuleManager.getInstance(myProject).findModuleByName("a")!!
      PsiTestUtil.addContentRoot(module, externalRoot)
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()

      val fileIndex = FileIndexFacade.getInstance(myProject)
      assertFalse(fileIndex.isUnderIgnored(externalRoot))

      val externalRootFilePath = VcsUtil.getFilePath(externalRoot)
      val versionedFilePath = "$externalRootPath/src/file.txt".filePath
      val versionedFile = createFile(versionedFilePath.path)
      val ignoredUnderRootPath = "$externalRootPath/ignored/nested.txt".filePath
      val ignoredUnderRootFile = createFile(ignoredUnderRootPath.path)

      assertTrue(vcsManager.isIgnored(externalRoot))
      assertTrue(vcsManager.isIgnored(externalRootFilePath))
      assertTrue(vcsManager.isIgnored(versionedFile))
      assertTrue(vcsManager.isIgnored(versionedFilePath))
      assertFalse(vcsManager.isIgnoredFileRoot(externalRoot))
      assertFalse(vcsManager.isIgnoredFileRoot(versionedFile))
      assertTrue(vcsManager.isIgnoredFileRoot(ignoredUnderRootFile))
      assertFalse(vcsManager.isIgnoredUnderRoot(externalRoot, versionedFile))
      assertFalse(vcsManager.isIgnoredUnderRoot(externalRoot, versionedFilePath))
      assertTrue(vcsManager.isIgnoredUnderRoot(externalRoot, ignoredUnderRootFile))
      assertTrue(vcsManager.isIgnoredUnderRoot(externalRoot, ignoredUnderRootPath))

      vcsManager.setDirectoryMappings(listOf(VcsDirectoryMapping(externalRoot.path, MOCK)))
      mappings.waitMappedRootsUpdate()

      assertSame(vcsMock, vcsManager.getVcsFor(externalRoot))
      assertSame(vcsMock, vcsManager.getVcsFor(externalRootFilePath))
      assertSame(vcsMock, vcsManager.getVcsFor(versionedFile))
      assertSame(vcsMock, vcsManager.getVcsFor(versionedFilePath))

      assertEquals(externalRoot, vcsManager.getVcsRootFor(externalRoot))
      assertEquals(externalRoot, vcsManager.getVcsRootFor(externalRootFilePath))
      assertEquals(externalRoot, vcsManager.getVcsRootFor(versionedFile))
      assertEquals(externalRoot, vcsManager.getVcsRootFor(versionedFilePath))

      assertNull(vcsManager.getVcsFor(ignoredUnderRootFile))
      assertNull(vcsManager.getVcsFor(ignoredUnderRootPath))
      assertNull(vcsManager.getVcsRootFor(ignoredUnderRootFile))
      assertNull(vcsManager.getVcsRootFor(ignoredUnderRootPath))
    }
    finally {
      runWriteAction {
        fileTypeManager.setIgnoredFilesList(originalIgnoredFileList)
      }
    }
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceFewRootsFilePaths() {
    val roots = listOf(
      "$rootPath/parent/module1",
      "$rootPath/parent"
    )
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = listOf(
      "$rootPath/parent",
      "$rootPath/parent/module1",
      "$rootPath/parent/module1/foo/bar/dir/dir",
      "$rootPath/parent/non_existent/some/path"
    ).map { it.filePath }

    Benchmark.newBenchmark("NewMappings few roots FilePaths") {
      for (i in 0..20000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceManyRootsFilePaths() {
    val roots = (0..1000).map { "$rootPath/parent/module$it" } +
                "$rootPath/parent"
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = listOf(
      "$rootPath/parent",
      "$rootPath/parent/module1",
      "$rootPath/parent/module100/foo",
      "$rootPath/parent/module500/foo/bar/dir/dir",
      "$rootPath/non_existent/some/path"
    ).map { it.filePath }

    Benchmark.newBenchmark("NewMappings many roots FilePaths") {
      for (i in 0..20000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceNestedRootsFilePaths() {
    var path = "$rootPath/parent"
    val roots = mutableListOf<String>()
    for (i in 0..200) {
      roots.add(path)
      path += "/dir"
    }
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = listOf(
      "$rootPath/parent",
      "$rootPath/parent/" + "dir/".repeat(50),
      "$rootPath/parent/" + "dir/".repeat(150) + "some/other/dirs",
      "$rootPath/parent/" + "dir/".repeat(180),
      "$rootPath/parent/" + "dir/".repeat(220)
    ).map { it.filePath }

    Benchmark.newBenchmark("NewMappings nested roots FilePaths") {
      for (i in 0..2000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceFewRootsVirtualFiles() {
    val roots = listOf(
      "$rootPath/parent/module1",
      "$rootPath/parent"
    )
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = createDirectories(listOf(
      "$rootPath/parent",
      "$rootPath/parent/module1",
      "$rootPath/parent/module1/foo/bar/dir/dir",
      "$rootPath/parent/non_existent/some/path"
    ))

    Benchmark.newBenchmark("NewMappings few roots VirtualFiles") {
      for (i in 0..60000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceManyRootsVirtualFiles() {
    val roots = (0..1000).map { "$rootPath/parent/module$it" } +
                "$rootPath/parent"
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = createDirectories(listOf(
      "$rootPath/parent",
      "$rootPath/parent/module1",
      "$rootPath/parent/module100/foo",
      "$rootPath/parent/module500/foo/bar/dir/dir",
      "$rootPath/non_existent/some/path"
    ))

    Benchmark.newBenchmark("NewMappings many roots VirtualFiles") {
      for (i in 0..80000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  @PerformanceUnitTest
  fun testPerformanceNestedRootsVirtualFiles() {
    var path = "$rootPath/parent"
    val roots = mutableListOf<String>()
    for (i in 0..200) {
      roots.add(path)
      path += "/dir"
    }
    createDirectories(roots)
    mappings.directoryMappings = roots.map { VcsDirectoryMapping(it, MOCK) }

    val toCheck = createDirectories(listOf(
      "$rootPath/parent",
      "$rootPath/parent/" + "dir/".repeat(50),
      "$rootPath/parent/" + "dir/".repeat(150) + "some/other/dirs",
      "$rootPath/parent/" + "dir/".repeat(180),
      "$rootPath/parent/" + "dir/".repeat(200)
    ))

    Benchmark.newBenchmark("NewMappings nested roots VirtualFiles") {
      for (i in 0..15000) {
        for (filePath in toCheck) {
          mappings.getMappedRootFor(filePath)
        }
      }
    }.runAsStressTest().start()
  }

  @Test
  fun testRootMappingAppliedInSync1(): Unit = runInEdt {
    ThreadingAssertions.assertEventDispatchThread() // updateVcsMappings is sync from BGT

    val children = listOf(
      "$rootPath/parent/child1",
      "$rootPath\\parent\\middle\\child2",
      "$rootPath/parent/middle/child3",
      "$rootPath/parent/child/inner"
    )
    val files = createDirectories(children)

    mappings.freezeMappedRootsUpdate(testRootDisposable)
    mappings.setMapping("$rootPath/parent", CVS)
    mappings.setMapping("$rootPath/parent/child", MOCK)

    val awaitedVcsNames = listOf(CVS, CVS, CVS, MOCK)
    for (i in children.indices) {
      val mapping = getMappingFor(files[i])
      assertEquals(awaitedVcsNames[i], mapping?.vcs)
    }
  }

  @Test
  fun testRootMappingAppliedInSync2(): Unit = runInEdt {
    ThreadingAssertions.assertEventDispatchThread() // updateVcsMappings is sync from BGT

    val children = listOf(
      "$rootPath/parent/child1",
      "$rootPath\\parent\\middle\\child2",
      "$rootPath/parent/middle/child3",
      "$rootPath/parent/child/inner"
    )
    val files = createDirectories(children)

    mappings.freezeMappedRootsUpdate(testRootDisposable)
    mappings.setMapping("", CVS)
    mappings.setMapping("$rootPath/parent", CVS)
    mappings.setMapping("$rootPath/parent/child", MOCK)

    val awaitedVcsNames = listOf(CVS, CVS, CVS, MOCK)
    for (i in children.indices) {
      val mapping = getMappingFor(files[i])
      assertEquals(awaitedVcsNames[i], mapping?.vcs)
    }
  }

  private fun createDirectories(paths: List<String>): List<VirtualFile> {
    return paths.map { createFile(it, isDirectory = true) }
  }

  private fun createFile(filePath: String, isDirectory: Boolean = false): VirtualFile {
    // passed path contains backslash - that's why toSystemDependentName is used here
    val file = File(FileUtil.toSystemDependentName(filePath)).toPath()
    try {
      if (isDirectory) {
        Files.createDirectories(file)
      }
      else if (!Files.exists(file)) {
        Files.createDirectories(file.parent)
        Files.createFile(file)
      }
    }
    catch (e: FileSystemException) {
      throw IOException("Cannot create $filePath", e)
    }
    if (filePath != "/" && file.parent != null && !FileUtil.isAncestor(FileUtil.getTempDirectory(), file.toString(), false)) {
      filesToDelete.add(file)
    }
    return VirtualFileManager.getInstance().refreshAndFindFileByNioPath(file)
           ?: throw IllegalStateException("Cannot find virtual file: $file")
  }

  private fun getVcsFor(file: VirtualFile): String? {
    val root = mappings.getMappedRootFor(file)
    return root?.vcs?.name
  }

  private fun getVcsFor(file: FilePath): String? {
    val root = mappings.getMappedRootFor(file)
    return root?.vcs?.name
  }

  private fun getMappingFor(file: VirtualFile): VcsDirectoryMapping? {
    val root = mappings.getMappedRootFor(file)
    return root?.mapping
  }

  private fun assertMappedRoot(path: String, expectedRoot: String?, isDirectory: Boolean = false) {
    createFile(path, isDirectory)
    val root1 = mappings.getMappedRootFor(path.filePath)
    val root2 = mappings.getMappedRootFor(path.virtualFile)
    assertEquals(expectedRoot?.virtualFile, root1?.root)
    assertEquals(expectedRoot?.virtualFile, root2?.root)
  }

  private val String.virtualFile: VirtualFile
    get() = StandardFileSystems.local().refreshAndFindFileByPath(File(FileUtil.toSystemDependentName(this)).absolutePath)!!

  private val String.filePath: FilePath
    get() = VcsUtil.getFilePath(File(FileUtil.toSystemDependentName(this)))
}
