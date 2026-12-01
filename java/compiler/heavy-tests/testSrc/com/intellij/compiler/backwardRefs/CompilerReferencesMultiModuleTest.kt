// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.backwardRefs

import com.intellij.compiler.CompilerReferenceService
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.io.IoTestUtil
import com.intellij.openapi.util.registry.Registry
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileDeleteEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import com.intellij.pom.java.LanguageLevel
import com.intellij.psi.PsiClassOwner
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.search.searches.ClassInheritorsSearch
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.compilerAwareCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.FileContentUtilCore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.intellij.lang.annotations.Language
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.time.Duration.Companion.minutes

@TestApplication
class CompilerReferencesMultiModuleTest {
  private val compiler by compilerAwareCodeInsightFixture(PathManager.getHomePath())
  private val myFixture get() = compiler.fixture
  private val project get() = myFixture.project
  private val module get() = myFixture.module
  private var moduleA: Module? = null
  private var moduleB: Module? = null

  @BeforeEach
  fun setUp() {
    CompilerReferenceService.getInstance(project)
    addTwoModules()
    compiler.installCompiler()
  }

  @Test
  fun testNoChanges(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    addClass("BaseClass.java", "public interface BaseClass{}")
    addClass("A/ClassA.java", "public class ClassA implements BaseClass{}")
    addClass("B/ClassB.java", "public class ClassB implements BaseClass{}")
    compiler.rebuildProject()
    assertThat(dirtyModules()).isEmpty()
  }

  @Test
  fun testDirtyScopeCachedResults() {
    val file1 = addClass("A/Foo.java", """public class Foo { 
                                       static class Bar extends Foo {} 
                                       }""")
    addClass("B/Unrelated.java", "public class Unrelated {}")
    compiler.rebuildProject()
    val foo = runReadActionBlocking { (file1 as PsiClassOwner).classes[0] }
    assertThat(runReadActionBlocking { ClassInheritorsSearch.search(foo, foo.useScope, false).findAll()}).singleElement()

    val registryValue = Registry.get("compiler.ref.index")
    try {
      registryValue.setValue(false)
      assertThat(runReadActionBlocking { ClassInheritorsSearch.search(foo, foo.useScope, false).findAll()}).singleElement()
    }
    finally {
      registryValue.setValue(true)
    }
  }

  @Test
  fun testLeafModuleTyping(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    addClass("BaseClass.java", "public interface BaseClass{}")
    val classA = addClass("A/ClassA.java", "public class ClassA implements BaseClass{}")
    addClass("B/ClassB.java", "public class ClassB implements BaseClass{}")
    compiler.rebuildProject()
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(classA.virtualFile)
      myFixture.type("/*typing in module A*/")
    }
    assertEquals("A", assertThat(dirtyModules()).singleElement().actual())
    FileDocumentManager.getInstance().saveAllDocuments()
    assertEquals("A", assertThat(dirtyModules()).singleElement().actual())
  }

  @Test
  fun testNoScopeRestrictionWhenMostModulesAreDirty(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val moduleC = PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), "C", myFixture.tempDirFixture.findOrCreateDir("C"))
    IdeaTestUtil.setModuleLanguageLevel(moduleC, LanguageLevel.JDK_11)
    ModuleRootModificationUtil.setModuleSdk(moduleC, ModuleRootManager.getInstance(module).sdk)
    ModuleRootModificationUtil.addDependency(moduleC, module)
    addClass("BaseClass.java", "public interface BaseClass{}")
    val classA = addClass("A/ClassA.java", "public class ClassA implements BaseClass{}")
    val classB = addClass("B/ClassB.java", "public class ClassB implements BaseClass{}")
    val classC = addClass("C/ClassC.java", "public class ClassC implements BaseClass{}")
    val unrelatedB = addClass("B/UnrelatedB.java", "public class UnrelatedB {}")
    val textB = myFixture.addFileToProject("B/notes.txt", "BaseClass")
    compiler.rebuildProject()
    val service = CompilerReferenceService.getInstance(project)
    val baseClass = readAction { myFixture.findClass("BaseClass") }
    assertNotNull(readAction { service.getScopeWithCodeReferences(baseClass) })

    edit(classA)
    assertEquals(setOf("A"), dirtyModules().toSet())
    val scope = readAction { service.getScopeWithCodeReferences(baseClass) }
    assertNotNull(scope, "1 of 4 modules is dirty")
    assertTrue(classA.virtualFile in scope!!, "dirty file")
    assertTrue(classB.virtualFile in scope, "clean file with a reference")
    assertTrue(textB.virtualFile in scope, "file that is not Java")
    assertFalse(unrelatedB.virtualFile in scope, "clean file without a reference")

    edit(classB)
    assertEquals(setOf("A", "B"), dirtyModules().toSet())
    assertNotNull(readAction { service.getScopeWithCodeReferences(baseClass) }, "2 of 4 modules are dirty")

    edit(classC)
    assertEquals(setOf("A", "B", "C"), dirtyModules().toSet())
    assertNull(readAction { service.getScopeWithCodeReferences(baseClass) }, "3 of 4 modules are dirty")
  }

  @Test
  fun testNoScopeRestrictionAfterVfsChangesMakeMostModulesDirty(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    val moduleC = PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), "C", myFixture.tempDirFixture.findOrCreateDir("C"))
    IdeaTestUtil.setModuleLanguageLevel(moduleC, LanguageLevel.JDK_11)
    ModuleRootModificationUtil.setModuleSdk(moduleC, ModuleRootManager.getInstance(module).sdk)
    ModuleRootModificationUtil.addDependency(moduleC, module)
    addClass("BaseClass.java", "public interface BaseClass{}")
    val files = runWriteActionAndWait {
      listOf("A", "B", "C").map {
        val file = myFixture.tempDirFixture.findOrCreateDir(it).createChildData(this, "Class$it.java")
        VfsUtil.saveText(file, "public class Class$it implements BaseClass{}")
        file
      }
    }
    compiler.rebuildProject()
    val service = CompilerReferenceService.getInstance(project)
    val baseClass = readAction { myFixture.findClass("BaseClass") }
    assertNotNull(readAction { service.getScopeWithCodeReferences(baseClass) })

    // With a loaded document and PSI, a VFS change reloads the document. The PSI modification count changes only at the next commit.
    val documents = readAction { files.map { PsiManager.getInstance(project).findFile(it)!!.viewProvider.document!! } }
    runWriteActionAndWait {
      for (file in files) {
        VfsUtil.saveText(file, VfsUtil.loadText(file) + "\n// Edited")
      }
    }
    assertTrue(documents.all { PsiDocumentManager.getInstance(project).isUncommited(it) })
    assertEquals(setOf("A", "B", "C"), dirtyModules().toSet())
    assertNull(readAction { service.getScopeWithCodeReferences(baseClass) }, "3 of 4 modules are dirty")
  }

  private suspend fun edit(file: PsiFile) {
    withContext(Dispatchers.EDT) {
      myFixture.openFileInEditor(file.virtualFile)
      myFixture.type("/*edit*/")
      PsiDocumentManager.getInstance(project).commitAllDocuments()
    }
  }

  private fun addClass(relativePath: String, @Language("JAVA") text: String) = myFixture.addFileToProject(relativePath, text)

  @Test
  fun testModulePathRename(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    addClass("A/Foo.java", "class Foo { void m() {System.out.println(123);} }")
    compiler.rebuildProject()
    val moduleARoot = readAction { PsiManager.getInstance(myFixture.project).findDirectory(myFixture.findFileInTempDir("A"))!! }
    withContext(Dispatchers.EDT) {
      myFixture.renameElement(moduleARoot, "XXX")
    }
    assertTrue(dirtyModules().contains("A"))
    addClass("XXX/Bar.java", "class Bar { void m() {System.out.println(123);} }")
    compiler.rebuildProject()
    assertThat(dirtyModules()).isEmpty()
    val referentFiles = readAction {
      val javaLangSystem = myFixture.javaFacade.findClass("java.lang.System")!!
      (CompilerReferenceService.getInstance(myFixture.project) as CompilerReferenceServiceImpl).getReferentFilesForTests(javaLangSystem)!!
    }
    assertEquals(setOf("Foo.java", "Bar.java"), referentFiles.map { it.name }.toSet())
  }

  @Test
  fun testReparseDoesNotMarkModulesUnderReparsedFileDirty(): Unit = timeoutRunBlocking {
    val foo = addClass("A/Foo.java", "class Foo {}").virtualFile
    // A reparse event has the PROP_NAME property but does not rename the file.
    // The module file path is below the file path, so a module scan for this event marks module C dirty.
    // The test does not build the project, because a save cannot write the module file below a file.
    val moduleC = runWriteActionAndWait { ModuleManager.getInstance(project).newModule(foo.path + "/C.iml", JavaModuleType.getModuleType().id) }
    val dirtyScopeHolder = (CompilerReferenceService.getInstance(project) as CompilerReferenceServiceImpl).dirtyScopeHolder
    dirtyScopeHolder.compilerActivityStarted()
    dirtyScopeHolder.compilerActivityFinished(listOf(moduleC))
    assertFalse(dirtyModules().contains("C"))
    FileContentUtilCore.reparseFiles(foo)
    assertFalse(dirtyModules().contains("C"))
  }

  @Test
  fun testSymlinkRetargetFromDirectoryToDirectoryMarksModuleBelowLinkDirty(): Unit = timeoutRunBlocking {
    IoTestUtil.assumeSymLinkCreationIsSupported()
    val root = Path.of(myFixture.tempDirPath)
    val link = Files.createSymbolicLink(root.resolve("link"), Files.createDirectories(root.resolve("dir1/inner")).parent)
    Files.createDirectories(root.resolve("dir2/inner"))
    addCleanModules("$link/C.iml", "$link/inner/D.iml", "$root/link2/E.iml")
    val events = retargetSymlink(link, root.resolve("dir2"))
    assertEquals(listOf(VirtualFile.PROP_SYMLINK_TARGET), events)
    assertEquals(setOf("C", "D"), dirtyModules().filter { it in setOf("C", "D", "E") }.toSet())
  }

  @Test
  fun testSymlinkRetargetFromFileToDirectoryIsDeleteAndCreate(): Unit = timeoutRunBlocking {
    IoTestUtil.assumeSymLinkCreationIsSupported()
    val root = Path.of(myFixture.tempDirPath)
    val link = Files.createSymbolicLink(root.resolve("link"), Files.createFile(root.resolve("file1")))
    addCleanModules("$link/C.iml")
    val events = retargetSymlink(link, Files.createDirectories(root.resolve("dir1")))
    assertEquals(listOf("delete", "create"), events)
    assertFalse(dirtyModules().contains("C"))
  }

  @Test
  fun testSymlinkRetargetFromFileToFileDoesNotMarkModuleBelowLinkDirty(): Unit = timeoutRunBlocking {
    IoTestUtil.assumeSymLinkCreationIsSupported()
    val root = Path.of(myFixture.tempDirPath)
    val link = Files.createSymbolicLink(root.resolve("link"), Files.createFile(root.resolve("file1")))
    addCleanModules("$link/C.iml")
    val events = retargetSymlink(link, Files.createFile(root.resolve("file2")))
    // The new target is a different file, so the refresh can also send a content change for the link.
    assertThat(events).contains(VirtualFile.PROP_SYMLINK_TARGET)
    assertThat(events).doesNotContain("delete", "create")
    assertFalse(dirtyModules().contains("C"))
  }

  /**
   * Adds a module for each of [moduleFilePaths]. The module name is the file name without the extension.
   * The modules are not dirty after the call.
   */
  private suspend fun addCleanModules(vararg moduleFilePaths: String) {
    val modules = runWriteActionAndWait {
      moduleFilePaths.map { ModuleManager.getInstance(project).newModule(it, JavaModuleType.getModuleType().id) }
    }
    val dirtyScopeHolder = (CompilerReferenceService.getInstance(project) as CompilerReferenceServiceImpl).dirtyScopeHolder
    dirtyScopeHolder.compilerActivityStarted()
    dirtyScopeHolder.compilerActivityFinished(modules)
    assertThat(dirtyModules().filter { name -> modules.any { it.name == name } }).isEmpty()
  }

  /**
   * Changes the target of [link] to [newTarget] and refreshes the VFS.
   * Returns the VFS events for [link].
   */
  private fun retargetSymlink(link: Path, newTarget: Path): List<String> {
    val linkFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(link)!!
    val events = mutableListOf<String>()
    ApplicationManager.getApplication().messageBus.connect(myFixture.testRootDisposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
      override fun before(vfsEvents: List<VFileEvent>) {
        for (event in vfsEvents.filter { it.path == linkFile.path }) {
          events += when (event) {
            is VFilePropertyChangeEvent -> event.propertyName
            is VFileDeleteEvent -> "delete"
            is VFileCreateEvent -> "create"
            else -> event.javaClass.simpleName
          }
        }
      }
    })
    Files.delete(link)
    Files.createSymbolicLink(link, newTarget)
    VfsUtil.markDirtyAndRefresh(false, true, true, linkFile.parent)
    return events
  }

  private fun addTwoModules() {
    moduleA = PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), "A", myFixture.tempDirFixture.findOrCreateDir("A"))
    moduleB = PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), "B", myFixture.tempDirFixture.findOrCreateDir("B"))

    IdeaTestUtil.setModuleLanguageLevel(moduleA!!, LanguageLevel.JDK_11)
    IdeaTestUtil.setModuleLanguageLevel(moduleB!!, LanguageLevel.JDK_11)
    ModuleRootModificationUtil.addDependency(moduleA!!, module)
    ModuleRootModificationUtil.addDependency(moduleB!!, module)
  }

  private suspend fun dirtyModules(): Collection<String> = readAction {
    (CompilerReferenceService.getInstance(project) as CompilerReferenceServiceImpl).dirtyScopeHolder.allDirtyModules.map { module -> module.name }
  }
}