package com.intellij.searchEverywhereMl.ranking.core.features

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path

/**
 * Creates modules, directories and files on disk for [project], and finds their virtual files and PSI.
 *
 * Each directory and file goes to a new directory under [tempDir].
 * The modules that [module] creates go away after the test.
 */
internal class TestFilesFixture(val project: Project, private val tempDir: Path) {
  private val createdModules = mutableListOf<Module>()

  val psiManager: PsiManager
    get() = PsiManager.getInstance(project)

  inner class ModuleBuilder(moduleName: String) {
    private val defaultSourceName = "src"
    private val defaultTestSourceName = "test"
    private val defaultExcludedName = "excluded"

    private val moduleDirectory = createTempDir(moduleName)
    private val module = createModuleAt(moduleName, moduleDirectory.toPath())

    fun source(name: String = defaultSourceName, init: Content.() -> Unit) {
      val content = Content(name)
      content.init()

      ModuleRootModificationUtil.updateModel(module) {
        val srcDirectoryUrl = VfsUtilCore.pathToUrl(content.contentDirectory.path)
        val contentEntry = it.addContentEntry(srcDirectoryUrl)
        contentEntry.addSourceFolder(srcDirectoryUrl, false)
      }
    }

    fun test(name: String = defaultTestSourceName, init: Content.() -> Unit) {
      val content = Content(name)
      content.init()

      ModuleRootModificationUtil.updateModel(module) {
        val srcDirectoryUrl = VfsUtilCore.pathToUrl(content.contentDirectory.path)
        val contentEntry = it.addContentEntry(srcDirectoryUrl)
        contentEntry.addSourceFolder(srcDirectoryUrl, true)
      }
    }

    fun excluded(name: String = defaultExcludedName, init: Content.() -> Unit) {
      val content = Content(name)
      content.init()

      ModuleRootModificationUtil.updateModel(module) {
        val excludedDirectoryUrl = VfsUtilCore.pathToUrl(content.contentDirectory.path)
        val contentEntry = it.addContentEntry(excludedDirectoryUrl)
        contentEntry.addExcludeFolder(excludedDirectoryUrl)
      }
    }

    private fun get(filename: String, packageName: String = "", contentRoot: String): VirtualFile {
      val packageDirectory = packageName.replace('.', File.separatorChar)
      val pathInsideModule = listOf(contentRoot, packageDirectory, filename).joinToString(File.separator)
      val file = File(moduleDirectory, pathInsideModule)
      if (!file.exists()) {
        throw FileNotFoundException("File not found: ${file.path}")
      }
      else {
        return file.toVirtualFile()
      }
    }

    fun getFromSource(filename: String, packageName: String = "", contentRoot: String = defaultSourceName) = get(filename,
                                                                                                                 packageName,
                                                                                                                 contentRoot)

    fun getFromTestSource(filename: String, packageName: String = "", contentRoot: String = defaultTestSourceName) = get(filename,
                                                                                                                         packageName,
                                                                                                                         contentRoot)

    fun getFromExcluded(filename: String, packageName: String = "", contentRoot: String = defaultExcludedName) = get(filename,
                                                                                                                     packageName,
                                                                                                                     contentRoot)

    inner class Content(name: String) {
      val contentDirectory = File(moduleDirectory, name).apply { mkdir() }

      fun createPackage(packageName: String, init: Package.() -> Unit) {
        val pack = Package(packageName)
        pack.init()
      }

      fun file(filename: String, afterCreate: ((file: VirtualFile) -> Unit)? = null) {
        File(contentDirectory, filename).apply { createNewFile() }
          .run { this.toVirtualFile() }
          .also { file -> afterCreate?.let { callback -> callback(file) } }
      }

      fun directory(filename: String, afterCreate: ((file: VirtualFile) -> Unit)?) {
        File(contentDirectory, filename).apply { mkdir() }
          .run { this.toVirtualFile() }
          .also { file -> afterCreate?.let { callback -> callback(file) } }
      }

      inner class Package(private val packageName: String) {
        private val packageDirectory = File(contentDirectory, packageName.replace('.', File.separatorChar)).apply { mkdirs() }

        fun file(filename: String, afterCreate: ((file: VirtualFile) -> Unit)? = null) {
          File(packageDirectory, filename).apply { createNewFile() }
            .run { this.toVirtualFile() }
            .also { file -> afterCreate?.let { callback -> callback(file) } }
        }

        fun directory(filename: String, afterCreate: ((file: VirtualFile) -> Unit)?) {
          File(packageDirectory, filename).apply { mkdir() }
            .run { this.toVirtualFile() }
            .also { file -> afterCreate?.let { callback -> callback(file) } }
        }

        fun createPackage(packageName: String, init: Package.() -> Unit) {
          Package("${this.packageName}.$packageName").init()
        }
      }
    }
  }

  fun module(name: String = "testModule", init: ModuleBuilder.() -> Unit): ModuleBuilder {
    return ModuleBuilder(name).apply(init)
  }

  /** Creates a new directory with a name that starts with [prefix]. */
  fun createTempDir(prefix: String): File = Files.createTempDirectory(tempDir, prefix).toFile()

  fun createTempDirectory(): File = createTempDir("")

  /** Creates the file [fileName] with [bom] and [content] in a new directory, and returns its virtual file. */
  fun createTempVirtualFile(fileName: String, bom: ByteArray?, content: String, charset: Charset): VirtualFile {
    val file = File(createTempDirectory(), fileName)
    val stream = FileOutputStream(file)
    if (bom != null) {
      stream.write(bom)
    }
    OutputStreamWriter(stream, charset).use { writer -> writer.write(content) }
    return LocalFileSystem.getInstance().refreshAndFindFileByPath(file.absolutePath)!!
  }

  fun File.toVirtualFile() = VirtualFileManager.getInstance().refreshAndFindFileByNioPath(this.toPath())!!

  fun File.toPsi() = this.toVirtualFile().toPsi()

  fun VirtualFile.toPsi(): PsiFileSystemItem = ReadAction.computeBlocking<PsiFileSystemItem, Throwable> {
    if (this.isDirectory) {
      psiManager.findDirectory(this)!!
    }
    else {
      psiManager.findFile(this)!!
    }
  }

  private fun createModuleAt(moduleName: String, path: Path): Module {
    val moduleFile = path.resolve(moduleName + ".iml")
    val moduleTypeId = ModuleType.EMPTY.id
    val module = WriteAction.computeAndWait<Module, Throwable> {
      ModuleManager.getInstance(project).newModule(moduleFile, moduleTypeId)
    }
    createdModules.add(module)
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    return module
  }

  internal suspend fun disposeCreatedModules() {
    val manager = ModuleManager.getInstance(project)
    edtWriteAction {
      createdModules.filterNot { it.isDisposed }.forEach { manager.disposeModule(it) }
    }
    createdModules.clear()
  }
}

/**
 * Creates a [TestFilesFixture] for the project of this fixture.
 *
 * The directories and files go to the project directory, as in a heavy test.
 * A feature that reads a path relative to the project directory needs this.
 */
internal fun TestFixture<Project>.testFilesFixture(): TestFixture<TestFilesFixture> = testFixture {
  val project = this@testFilesFixture.init()
  val fixture = TestFilesFixture(project, Path.of(project.basePath!!))
  initialized(fixture) {
    fixture.disposeCreatedModules()
  }
}
