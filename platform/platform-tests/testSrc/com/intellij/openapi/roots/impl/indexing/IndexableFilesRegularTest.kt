// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.roots.impl.indexing

import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.AdditionalLibraryRootsProvider
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.roots.SyntheticLibrary
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileWithId
import com.intellij.psi.impl.cache.CacheManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.UsageSearchContext
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.addModuleLevelLibrary
import com.intellij.testFramework.addSdk
import com.intellij.testFramework.createModule
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.FileBasedIndexEx
import com.intellij.util.indexing.FileBasedIndexImpl
import com.intellij.util.indexing.IndexableSetContributor
import com.intellij.util.indexing.roots.IndexableEntityProviderMethods
import com.intellij.util.indexing.roots.kind.LibraryOrigin
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import kotlin.test.assertNotNull

@TestApplication
class IndexableFilesRegularTest {
  private val indexableFiles by indexableFilesFixture()
  private val project: Project get() = indexableFiles.project
  @Test
  fun `indexing files of a module content root`() {
    lateinit var contentFile: FileSpec
    lateinit var sourceFile: FileSpec
    lateinit var testFile: FileSpec
    lateinit var resourceFile: FileSpec
    lateinit var testResourceFile: FileSpec
    indexableFiles.createJavaModule("moduleName") {
      content("contentRoot") {
        contentFile = file("ContentFile.java", "class ContentFile {}")
        source("sources") {
          sourceFile = file("SourceFile.java", "class SourceFile {}")
        }
        resourceRoot("resources") {
          resourceFile = file("resource.txt", "no data")
        }
        testSourceRoot("tests") {
          testFile = file("Test.java", "class Test {}")
        }
        testResourceRoot("testResources") {
          testResourceFile = file("testResource.txt", "no data")
        }
      }
    }
    indexableFiles.assertIndexableFiles(contentFile.file, sourceFile.file, testFile.file, resourceFile.file, testResourceFile.file)
  }

  @Test
  fun `indexing files of a Library`() {
    val libraryRoot = indexableFiles.newVirtualDirectory("library")
    lateinit var classFile: FileSpec
    lateinit var classesDir: DirectorySpec
    lateinit var excludedClassesDir: DirectorySpec

    lateinit var sourceFile: FileSpec
    lateinit var sourcesDir: DirectorySpec
    lateinit var excludedSourcesDir: DirectorySpec

    buildDirectoryContent(libraryRoot) {
      dir("library") {
        classesDir = dir("classes") {
          excludedClassesDir = dir("excluded") {
            file("ExcludedClassFile.java", "class ExcludedClassFile {}")
          }
          classFile = file("ClassFile.java", "class ClassFile {}")
        }
        sourcesDir = dir("sources") {
          excludedSourcesDir = dir("excluded") {
            file("ExcludedSourceFile.java", "class ExcludedSourceFile {}")
          }
          sourceFile = file("SourceFile.java", "class SourceFile {}")
        }
      }
    }
    val module = project.createModule()
    module.addModuleLevelLibrary("libraryName") { model ->
      model.addRoot(classesDir.file, OrderRootType.CLASSES)
      model.addRoot(sourcesDir.file, OrderRootType.SOURCES)
      model.addExcludedRoot(excludedClassesDir.file.url)
      model.addExcludedRoot(excludedSourcesDir.file.url)
    }
    indexableFiles.assertIndexableFiles(classFile.file, sourceFile.file)
  }

  @Test
  fun `indexing files of two libraries pointing to the same files must skip the same files`() {
    val commonRoot = indexableFiles.newVirtualDirectory("library")
    lateinit var classFile: FileSpec
    lateinit var classesDir: DirectorySpec
    lateinit var excludedClassesDir: DirectorySpec

    lateinit var sourceFile: FileSpec
    lateinit var sourcesDir: DirectorySpec
    lateinit var excludedSourcesDir: DirectorySpec

    lateinit var firstLibraryClassesDir: DirectorySpec
    lateinit var firstLibraryFile: FileSpec

    buildDirectoryContent(commonRoot) {
      dir("library") {
        classesDir = dir("classes") {
          excludedClassesDir = dir("excluded") {
            file("ExcludedClassFile.java", "class ExcludedClassFile {}")
          }
          classFile = file("ClassFile.java", "class ClassFile {}")
        }
        sourcesDir = dir("sources") {
          excludedSourcesDir = dir("excluded") {
            file("ExcludedSourceFile.java", "class ExcludedSourceFile {}")
          }
          sourceFile = file("SourceFile.java", "class SourceFile {}")
        }
        firstLibraryClassesDir = dir("firstLibraryClasses") {
          firstLibraryFile = file("FirstLibraryFile.java", "class FirstLibraryFile {}")
        }
      }
    }
    val module = project.createModule()
    for (libraryName in listOf("libraryOne", "libraryTwo")) {
      module.addModuleLevelLibrary(libraryName) { model ->
        model.addRoot(classesDir.file, OrderRootType.CLASSES)
        model.addRoot(sourcesDir.file, OrderRootType.SOURCES)
        model.addExcludedRoot(excludedClassesDir.file.url)
        model.addExcludedRoot(excludedSourcesDir.file.url)
        if ("libraryOne" == libraryName) {
          model.addRoot(firstLibraryClassesDir.file, OrderRootType.CLASSES)
        }
      }
    }
    // ClassFile.java and SourceFile.java are iterated by only one of the "file iterators"
    // So they must be skipped when iterating for the second time.
    indexableFiles.assertIndexableFiles(expectedNumberOfSkippedFiles = 2,
                         expectedFiles = arrayOf(classFile.file, sourceFile.file, firstLibraryFile.file))
  }

  @Test
  fun `indexing files of an SDK`() {
    val sdkRoot = indexableFiles.newVirtualDirectory("sdkRoot")
    lateinit var classFile: FileSpec
    lateinit var classesDir: DirectorySpec

    lateinit var sourceFile: FileSpec
    lateinit var sourcesDir: DirectorySpec

    buildDirectoryContent(sdkRoot) {
      dir("sdk") {
        classesDir = dir("classes") {
          classFile = file("ClassFile.java", "class ClassFile {}")
        }
        sourcesDir = dir("sources") {
          sourceFile = file("SourceFile.java", "class SourceFile {}")
        }
      }
    }

    val sdk = project.addSdk("sdk", indexableFiles.disposable) { sdkModificator ->
      sdkModificator.addRoot(classesDir.file, OrderRootType.CLASSES)
      sdkModificator.addRoot(sourcesDir.file, OrderRootType.SOURCES)
    }

    val module = project.createModule()
    ModuleRootModificationUtil.setModuleSdk(module, sdk)
    indexableFiles.assertIndexableFiles(classFile.file, sourceFile.file)
  }

  @Test
  fun `indexing files provided by IndexableSetContributor`() {
    val moduleRoot = indexableFiles.newVirtualDirectory("moduleRoot")
    lateinit var additionalProjectRoots: DirectorySpec
    lateinit var additionalProjectRootJava: FileSpec

    indexableFiles.createJavaModule("moduleName") {
      dir("additionalProjectRoot") {
        additionalProjectRoots = dir("additionalProjectRoots") {
          additionalProjectRootJava = file("AdditionalProjectRoot.java", "class AdditionalProjectRoot {}")
        }
      }
    }

    lateinit var additionalRoots: DirectorySpec
    lateinit var additionalRootJava: FileSpec
    buildDirectoryContent(moduleRoot) {
      additionalRoots = dir("additionalRoots") {
        additionalRootJava = file("AdditionalRoot.java", "class AdditionalRoot {}")
      }
    }
    val additionalProjectRootsFile = additionalProjectRoots.file  // load VFS synchronously outside read action
    val additionalRootsFile = additionalRoots.file                // load VFS synchronously outside read action
    val contributor = object : IndexableSetContributor() {
      override fun getAdditionalProjectRootsToIndex(project: Project): Set<VirtualFile> =
        setOf(additionalProjectRootsFile)

      override fun getAdditionalRootsToIndex(): Set<VirtualFile> =
        setOf(additionalRootsFile)
    }
    indexableFiles.maskIndexableSetContributors(contributor)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    indexableFiles.assertIndexableFiles(additionalProjectRootJava.file, additionalRootJava.file)
    assertIdIndexContainsWord(additionalRootJava.file, "AdditionalRoot")
    assertIdIndexContainsWord(additionalProjectRootJava.file, "AdditionalProjectRoot")

    // make some change
    runWriteActionAndWait {
      VfsUtil.saveText(additionalRootJava.file, "class Foo {}")
      VfsUtil.saveText(additionalProjectRootJava.file, "class Foo {}")
    }

    assertIdIndexContainsWord(additionalRootJava.file, "Foo")
    assertIdIndexContainsWord(additionalProjectRootJava.file, "Foo")
  }

  @Test
  fun `indexing files provided by AdditionalLibraryRootsProvider`() {
    val libraryRoot = indexableFiles.newVirtualDirectory("libraryRoot")

    lateinit var sourceFile: FileSpec
    lateinit var sourcesDir: DirectorySpec
    lateinit var sourcesExcludedDir: DirectorySpec
    lateinit var sourceFileExcludedByCondition: FileSpec

    lateinit var binaryFile: FileSpec
    lateinit var binariesDir: DirectorySpec
    lateinit var binariesExcludedDir: DirectorySpec

    buildDirectoryContent(libraryRoot) {
      sourcesDir = dir("sources") {
        sourceFile = file("SourceClass.java", "class SourceClass {}")
        sourceFileExcludedByCondition = file("SourceFileExcludedByCondition.java", "class SourceFileExcludedByCondition {}")
        // Must not be indexed because it is listed in excluded roots of SyntheticLibrary.
        sourcesExcludedDir = dir("excluded") {
          file("SourceExcluded.java", "class SourceExcluded {}")
        }
      }
      binariesDir = dir("binaries") {
        binaryFile = file("BinaryClass.java", "class BinaryClass {}")
        // Must not be indexed because it is listed in excluded roots of SyntheticLibrary.
        binariesExcludedDir = dir("excluded") {
          file("BinaryExcluded.java", "class BinaryExcluded {}")
        }
      }
    }

    lateinit var moduleExcludedSourcesDir: DirectorySpec
    lateinit var reIncludedSource: FileSpec

    lateinit var moduleExcludedBinariesDir: DirectorySpec
    lateinit var reIncludedBinary: FileSpec

    indexableFiles.createJavaModule("moduleName") {
      content("contentRoot") {
        // Roots provided by AdditionalLibraryRootsProvider are considered source roots beneath excluded roots.
        // So these files must be indexed despite being excluded by the module's exclude root.
        moduleExcludedSourcesDir = excluded("excludedSources") {
          reIncludedSource = file("ExcludedSourcesClass.java", "class ExcludedSourcesClass {}")
        }
        moduleExcludedBinariesDir = excluded("excludedBinaries") {
          reIncludedBinary = file("ExcludedBinariesClass.java", "class ExcludedBinariesClass {}")
        }
      }
    }
    val excludedFile = sourceFileExcludedByCondition.file              // load VFS synchronously outside read action
    val sourcesDirFile = sourcesDir.file                               // load VFS synchronously outside read action
    val moduleExcludedSourcesDirFile = moduleExcludedSourcesDir.file   // load VFS synchronously outside read action
    val binariesDirFile = binariesDir.file                             // load VFS synchronously outside read action
    val moduleExcludedBinariesDirFile = moduleExcludedBinariesDir.file // load VFS synchronously outside read action
    val sourcesExcludedDirFile = sourcesExcludedDir.file               // load VFS synchronously outside read action
    val binariesExcludedDirFile = binariesExcludedDir.file             // load VFS synchronously outside read action
    val additionalLibraryRootsProvider = object : AdditionalLibraryRootsProvider() {
      override fun getAdditionalProjectLibraries(project: Project): List<SyntheticLibrary> {
        return listOf(
          SyntheticLibrary.newImmutableLibrary(
            listOf(sourcesDirFile, moduleExcludedSourcesDirFile),
            listOf(binariesDirFile, moduleExcludedBinariesDirFile),
            setOf(sourcesExcludedDirFile, binariesExcludedDirFile)
          ) { file -> file == excludedFile }
        )
      }
    }
    indexableFiles.maskAdditionalLibraryRootsProviders(additionalLibraryRootsProvider)
    indexableFiles.assertIndexableFiles(sourceFile.file, binaryFile.file, reIncludedSource.file, reIncludedBinary.file)
  }

  private fun assertIdIndexContainsWord(file: VirtualFile, word: String) {
    val fileScope = GlobalSearchScope.fileScope(project, file)
    val cacheManager = CacheManager.getInstance(project)
    val filesFromIndex = runReadActionBlocking {
      cacheManager.getVirtualFilesWithWord(word,
                                           UsageSearchContext.ANY,
                                           fileScope,
                                           true)
    }

    assertThat(filesFromIndex).containsExactly(file)
  }

  @Test
  fun `partial indexing does not reset indexed files cache`() {
    lateinit var contentRootDirSpec: DirectorySpec
    lateinit var contentFile: FileSpec
    lateinit var sourceFile: FileSpec

    val projectIndexableFiles = (FileBasedIndex.getInstance() as FileBasedIndexImpl).projectIndexableFiles(project)
    assertNotNull(projectIndexableFiles)

    val module = indexableFiles.createJavaModule("moduleName") {
      contentRootDirSpec = dir("contentRoot") {
        //files should be created before content root addition to be indexed at that moment
        contentFile = file("ContentFile.java", "class ContentFile {}")
        sourceFile = file("SourceFile.java", "class SourceFile {}")
      }
    }
    ModuleRootModificationUtil.addContentRoot(module, contentRootDirSpec.file.path)
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertFilesInIndexableFilesFilter(contentFile, sourceFile)

    lateinit var contentFile2: FileSpec
    lateinit var sourceFile2: FileSpec

    val secondContentRoot = indexableFiles.newVirtualDirectory("secondContentRoot")
    buildDirectoryContent(secondContentRoot) {
      contentFile2 = file("ContentFile2.java", "class ContentFile2 {}")
      sourceFile2 = file("SourceFile2.java", "class SourceFile2 {}")
    }
    ModuleRootModificationUtil.addContentRoot(module, secondContentRoot.path)
    IndexingTestUtil.waitUntilIndexesAreReady(project)

    assertFilesInIndexableFilesFilter(contentFile, sourceFile, contentFile2, sourceFile2)
  }

  private fun assertFilesInIndexableFilesFilter(vararg fileSpecs: FileSpec) {
    val projectIndexableFiles = (FileBasedIndex.getInstance() as FileBasedIndexImpl).projectIndexableFiles(project)
    assertNotNull(projectIndexableFiles)
    for (fileSpec in fileSpecs) {
      assert(projectIndexableFiles.containsFileId((fileSpec.file as VirtualFileWithId).id)) {
        "File ${fileSpec.file} is not in filter"
      }
    }
  }

  @Test
  fun `indexing and unloading modules`() {
    lateinit var contentFileToUnload: FileSpec
    lateinit var contentFileToRetain: FileSpec
    indexableFiles.createJavaModule("moduleToUnload") {
      content("contentRoot") {
        contentFileToUnload = file("ContentFileToUnload.java", "class ContentFileToUnload {}")
      }
    }
    indexableFiles.createJavaModule("moduleToRetail") {
      content("contentRoot") {
        contentFileToRetain = file("contentFileToRetain.java", "class contentFileToRetain {}")
      }
    }
    indexableFiles.assertIndexableFiles(contentFileToUnload.file, contentFileToRetain.file)
    ModuleManager.getInstance(project).setUnloadedModulesSync(listOf("moduleToUnload"))
    indexableFiles.assertIndexableFiles(contentFileToRetain.file)
    ModuleManager.getInstance(project).setUnloadedModulesSync(emptyList())
    indexableFiles.assertIndexableFiles(contentFileToUnload.file, contentFileToRetain.file)
  }

  @Test
  fun `test iterators from different modules for same libs are merged`() {
    val libraryRoot = indexableFiles.newVirtualDirectory("library")
    lateinit var classesDir: DirectorySpec

    buildDirectoryContent(libraryRoot) {
      dir("library") {
        classesDir = dir("classes") {
          file("ClassFile.java", "class ClassFile {}")
        }
      }
    }
    val module = project.createModule(name = "first")
    module.addModuleLevelLibrary("libraryName") { model ->
      model.addRoot(classesDir.file, OrderRootType.CLASSES)
    }
    val otherModule = project.createModule(name = "second")
    otherModule.addModuleLevelLibrary("libraryName") { model ->
      model.addRoot(classesDir.file, OrderRootType.CLASSES)
    }
    val fileBasedIndexEx = FileBasedIndex.getInstance() as FileBasedIndexEx
    val providers = fileBasedIndexEx.getIndexableFilesProviders(project)

    assertThat(providers.filter { it.origin is LibraryOrigin }.map { it.origin })
      .containsExactlyInAnyOrderElementsOf(IndexableEntityProviderMethods.createLibraryIterators("libraryName", project).map { it.origin })
  }
}