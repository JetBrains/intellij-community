// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.configurationStore

import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.components.impl.stores.stateStore
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.roots.impl.storage.ClasspathStorage
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.impl.storage.ClasspathStorageProvider
import com.intellij.openapi.util.text.Strings
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.project.isDirectoryBased
import com.intellij.project.stateStore
import com.intellij.testFramework.assertions.Assertions.assertThat
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.loadAndUseProjectInLoadComponentStateMode
import com.intellij.testFramework.newVirtualDirectory
import com.intellij.testFramework.newVirtualFile
import com.intellij.testFramework.writeChild
import com.intellij.util.containers.forEachGuaranteed
import com.intellij.util.io.Ksuid
import com.intellij.workspaceModel.ide.legacyBridge.impl.java.JAVA_MODULE_ENTITY_TYPE_ID_NAME
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.assertj.core.api.SoftAssertions
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.nio.file.Path
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.readText

const val ESCAPED_MODULE_DIR = "\$MODULE_DIR$"

@TestApplication
class ModuleStoreTest {
  companion object {
    private val projectFixture = iprProjectFixture()
  }

  private val project get() = projectFixture.get()

  private val tempDirFixture = tempPathFixture()
  private val tempDir get() = tempDirFixture.get()

  @BeforeEach
  fun setUp() {
    project.stateStore.isOptimiseTestLoadSpeed = false
  }

  @AfterEach
  fun tearDown() {
    val moduleManager = ModuleManager.getInstance(project)
    ApplicationManager.getApplication().invokeAndWait {
      moduleManager.modules.forEachGuaranteed {
        if (!it.isDisposed) {
          moduleManager.disposeModule(it)
        }
      }
    }
    project.stateStore.isOptimiseTestLoadSpeed = true
  }

  @Test
  @Suppress("DEPRECATION")
  fun `set option`(): Unit = runBlocking {
    val moduleFile = tempDir.newVirtualFile("test.iml", """
        <?xml version="1.0" encoding="UTF-8"?>
        <module type="JAVA_MODULE" foo="bar" version="4">
            <component name="NewModuleRootManager" />
        </module>
        """.trimIndent().toByteArray())

    project.loadModule(moduleFile).useAndDispose {
      assertThat(getOptionValue("foo")).isEqualTo("bar")

      setOption("foo", "not bar")
      project.stateStore.save()
    }

    project.loadModule(moduleFile).useAndDispose {
      assertThat(getOptionValue("foo")).isEqualTo("not bar")

      setOption("foo", "not bar")
      // ensure that save the same data will not lead to any problems (like "Content equals, but it must be handled not at this level")
      project.stateStore.save()
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun `newModule should always create a new module from scratch`(): Unit = runBlocking {
    val moduleFile = tempDir.newVirtualFile("test.iml", "<module type=\"JAVA_MODULE\" foo=\"bar\" version=\"4\" />".toByteArray())
    project.createModule(moduleFile.toNioPath()).useAndDispose {
      assertThat(getOptionValue("foo")).isNull()
    }
  }

  @Test
  fun `must be empty if classpath storage`() {
    assumeTrue(ClasspathStorageProvider.EXTENSION_POINT_NAME.extensionList.any { it.id == "eclipse" },
               "eclipse plugin is not found in classpath")
    runBlocking<Unit> {
      // we must not use VFS here, file must not be created
      val moduleFile = tempDir.resolve("module").resolve("test.iml")
      project.createModule(moduleFile).useAndDispose {
        ModuleRootModificationUtil.addContentRoot(this, moduleFile.parent.invariantSeparatorsPathString)
        project.stateStore.save()
        assertThat(moduleFile).isRegularFile
        assertThat(Strings.convertLineSeparators(moduleFile.readText())).startsWith("""
        <?xml version="1.0" encoding="UTF-8"?>
        <module type="JAVA_MODULE" version="4">""".trimIndent())

        ClasspathStorage.setStorageType(ModuleRootManager.getInstance(this), "eclipse")
        project.stateStore.save()
        assertThat(moduleFile).isEqualTo("""
        <?xml version="1.0" encoding="UTF-8"?>
        <module classpath="eclipse" classpath-dir="$ESCAPED_MODULE_DIR" type="JAVA_MODULE" version="4" />""")
      }
    }
  }

  @Test
  fun `one batch update session if several modules changed`(): Unit = runBlocking {
    val nameToCount = Object2IntOpenHashMap<String>()
    val root = tempDir.resolve("root")

    fun addContentRoot(module: Module) {
      val moduleName = module.name
      module.project.messageBus.connect(module).subscribe(BatchUpdateListener.TOPIC, object : BatchUpdateListener {
        override fun onBatchUpdateStarted() {
          nameToCount.addTo(moduleName, 1)
        }
      })

      ModuleRootModificationUtil.addContentRoot(module, root.resolve(moduleName).invariantSeparatorsPathString)
      assertThat(module.contentRootUrls).hasSize(1)
    }

    fun removeContentRoot(module: Module) {
      val moduleFile = module.stateStore.storageManager.expandMacro(StoragePathMacros.MODULE_FILE)
      assertThat(moduleFile).isRegularFile

      val virtualFile = VirtualFileManager.getInstance().findFileByNioPath(moduleFile)!!
      val oldText = moduleFile.readText()
      val newText = oldText.replace("""<content url="file://${"$"}MODULE_DIR$" />""", "")
      assertThat(oldText).isNotEqualTo(newText)
      ApplicationManager.getApplication().runWriteAction {
        virtualFile.setBinaryContent(newText.toByteArray())
      }
    }

    fun assertChangesApplied(module: Module) {
      assertThat(module.contentRootUrls).isEmpty()
    }

    val m1 = project.createModule(root.resolve("m1/m1.iml"))
    val m2 = project.createModule(root.resolve("m2/m2.iml"))

    project.messageBus.connect(m1).subscribe(BatchUpdateListener.TOPIC, object : BatchUpdateListener {
      override fun onBatchUpdateStarted() {
        nameToCount.addTo("p", 1)
      }
    })

    addContentRoot(m1)
    addContentRoot(m2)
    project.stateStore.save()

    withContext(Dispatchers.EDT) {
      removeContentRoot(m1)
      removeContentRoot(m2)
    }

    StoreReloadManager.getInstance(project).reloadChangedStorageFiles()

    assertChangesApplied(m1)
    assertChangesApplied(m2)

    assertThat(nameToCount.size).isEqualTo(3)
    assertThat(nameToCount.getInt("p")).isEqualTo(1)
    assertThat(nameToCount.getInt("m1")).isEqualTo(1)
    assertThat(nameToCount.getInt("m1")).isEqualTo(1)
  }

  @Test
  fun `non-persistent module`(): Unit = runBlocking {
    val iprFileContent = """
      |<?xml version="1.0" encoding="UTF-8"?>
      |<project version="4">
      |</project>""".trimMargin()

    val projectCreator: (VirtualFile) -> Path = {
      it.writeChild("misc.xml", iprFileContent)
      Path.of(it.path)
    }

    loadAndUseProjectInLoadComponentStateMode(tempDir, projectCreator) { project ->
      // creating a persistent module to make non-empty valid modules.xml
      withContext(Dispatchers.EDT) {
        ApplicationManager.getApplication().runWriteAction {
          ModuleManager.getInstance(project).newModule(tempDir.resolve("persistent").resolve("persistent.iml"), JAVA_MODULE_ENTITY_TYPE_ID_NAME)
        }
      }
      project.stateStore.save()

      assertThat(project.isDirectoryBased).isTrue()
      val modulesFilePath = project.stateStore.directoryStorePath!!.resolve("modules.xml")
      val modulesFileAtStart = modulesFilePath.readText()

      val moduleName = "tmp-module-${Ksuid.generate()}"
      val contentRoot = tempDir.newVirtualDirectory("contentRoot")


      val module = edtWriteAction {
        ModuleManager.getInstance(project).newNonPersistentModule(moduleName, JAVA_MODULE_ENTITY_TYPE_ID_NAME)
      }
      withContext(Dispatchers.EDT) {
        SoftAssertions.assertSoftly {
          it.assertThat(module.moduleFilePath).isEmpty()
          it.assertThat(module.isLoaded).isTrue
          it.assertThat(module.moduleFile).isNull()
          it.assertThat(module.name).isEqualTo(moduleName)
        }

        ModuleRootModificationUtil.addContentRoot(module, contentRoot)
      }
      project.stateStore.save()

      val modulesFileAtEnd = modulesFilePath.readText()

      SoftAssertions.assertSoftly {
        it.assertThat(modulesFileAtEnd).isEqualTo(modulesFileAtStart)
        it.assertThat(ProjectRootManager.getInstance(project).contentRootUrls).contains("file://${contentRoot.path}")
      }
    }
  }

  @Test
  fun `do not fix format of iml if nothing was changed`(): Unit = runBlocking {
    val testData = Path.of(PathManagerEx.getCommunityHomePath(), "platform/configuration-store-impl/testData/moduleWithBlankLineAtEnd")
    val imlFileText = testData.resolve("module.iml").readText()
    val projectCreator: (VirtualFile) -> Path = {
      it.writeChild(".idea/modules.xml", testData.resolve(".idea/modules.xml").readText())
      it.writeChild("module.iml", imlFileText)
      Path.of(it.path)
    }

    loadAndUseProjectInLoadComponentStateMode(tempDir, projectCreator) { project ->
      project.stateStore.save()
      val moduleFilePath = Path.of(project.basePath!!).resolve("module.iml")
      assertThat(moduleFilePath.readText()).isEqualTo(imlFileText)
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun `custom module options in iml attributes are preserved on save`(): Unit = runBlocking {
    val imlFileText = """
      |<?xml version="1.0" encoding="UTF-8"?>
      |<module type="JAVA_MODULE" uml-param="show" version="4">
      |  <component name="NewModuleRootManager" />
      |</module>""".trimMargin()
    val modulesXmlText = """
      |<?xml version="1.0" encoding="UTF-8"?>
      |<project version="4">
      |  <component name="ProjectModuleManager">
      |    <modules>
      |      <module fileurl="file://PROJECT_DIR_MACRO/module.iml" filepath="PROJECT_DIR_MACRO/module.iml" />
      |    </modules>
      |  </component>
      |</project>""".trimMargin().replace("PROJECT_DIR_MACRO", "$" + "PROJECT_DIR$")
    val projectCreator: (VirtualFile) -> Path = {
      it.writeChild(".idea/modules.xml", modulesXmlText)
      it.writeChild("module.iml", imlFileText)
      Path.of(it.path)
    }

    loadAndUseProjectInLoadComponentStateMode(tempDir, projectCreator) { project ->
      val module = ModuleManager.getInstance(project).modules.single()
      assertThat(module.getOptionValue("uml-param")).isEqualTo("show")

      module.setOption("uml-param", "show")
      project.stateStore.save()

      val moduleFilePath = Path.of(project.basePath!!).resolve("module.iml")
      assertThat(moduleFilePath.readText()).isEqualTo(imlFileText)
    }
  }
}

suspend inline fun <T> Module.useAndDispose(task: Module.() -> T): T {
  try {
    return task()
  }
  finally {
    withContext(Dispatchers.EDT) {
      ModuleManager.getInstance(project).disposeModule(this@useAndDispose)
    }
  }
}

suspend fun Project.loadModule(file: VirtualFile): Module {
  val project = this
  return edtWriteAction { ModuleManager.getInstance(project).loadModule(file.toNioPath()) }
}

val Module.contentRootUrls: Array<String>
  get() = ModuleRootManager.getInstance(this).contentRootUrls

internal suspend fun Project.createModule(path: Path): Module {
  val project = this
  return edtWriteAction {
    ModuleManager.getInstance(project).newModule(path, JAVA_MODULE_ENTITY_TYPE_ID_NAME)
  }
}
