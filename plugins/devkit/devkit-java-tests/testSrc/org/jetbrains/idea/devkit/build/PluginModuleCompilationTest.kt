// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.build

import com.intellij.compiler.CompilerTestFixture.Companion.assertOutput
import com.intellij.compiler.compilerTestFixture
import com.intellij.devkit.ide.build.PrepareToDeployAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.ex.PathManagerEx
import com.intellij.openapi.application.runWriteActionAndWait
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.projectRoots.Sdk
import com.intellij.openapi.projectRoots.SdkType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.roots.NativeLibraryOrderRootType
import com.intellij.openapi.roots.OrderRootType
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.io.FileUtilRt
import com.intellij.openapi.vfs.StandardFileSystems
import com.intellij.pom.java.LanguageLevel
import com.intellij.project.stateStore
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.util.SmartList
import com.intellij.util.io.assertMatches
import com.intellij.util.io.directoryContent
import com.intellij.util.io.zipFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.idea.devkit.projectRoots.IdeaJdk
import org.jetbrains.idea.devkit.projectRoots.Sandbox
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.time.Duration.Companion.minutes

@TestApplication
class PluginModuleCompilationTest {
  // minimal runtime SDK version for JPS build
  private val fixture by compilerTestFixture(LanguageLevel.JDK_11)
  private val projectBasePath get() = fixture.projectBasePath

  @BeforeEach
  fun setUpPluginSdk() {
    runWriteActionAndWait {
      val table = ProjectJdkTable.getInstance()
      val pluginSdk: Sdk = table.createSdk("IDEA plugin SDK", SdkType.findInstance(IdeaJdk::class.java))
      val modificator = pluginSdk.sdkModificator
      modificator.sdkAdditionalData = Sandbox(getSandboxPath(), fixture.testProjectJdk, pluginSdk)
      val rootPath = FileUtil.toSystemIndependentName(PathManager.getJarPathForClass(FileUtilRt::class.java)!!)
      modificator.addRoot(StandardFileSystems.local().refreshAndFindFileByPath(rootPath)!!, OrderRootType.CLASSES)
      modificator.commitChanges()
      table.addJdk(pluginSdk, fixture.testRootDisposable)
    }
  }

  private fun getSandboxPath() = "$projectBasePath/sandbox"

  @Test
  fun testMakeSimpleModule() {
    val module = setupSimplePluginProject()
    fixture.make(module)
    assertOutput(module, directoryContent {
      dir("xxx") {
        file("MyAction.class")
      }
    })


    val sandbox = File(getSandboxPath())
    sandbox.assertMatches(directoryContent {
      dir("plugins") {
        dir("pluginProject") {
          dir("META-INF") {
            file("plugin.xml")
          }
          dir("classes") {
            dir("xxx") {
              file("MyAction.class")
            }
          }
        }
      }
    })
  }

  @Test
  fun testRebuildSimpleProject() {
    setupSimplePluginProject()
    val log = fixture.rebuild()
    assertThat(log.warnings).`as`("Rebuild finished with warnings: ${log.warnings.contentToString()}").isEmpty()
  }

  @Test
  fun testPrepareSimpleProjectForDeployment() {
    val module = setupSimplePluginProject()
    fixture.rebuild()
    prepareForDeployment(module)

    val outputFile = File("$projectBasePath/pluginProject.jar")
    outputFile.assertMatches(zipFile {
      dir("META-INF") {
        file("plugin.xml")
        file("MANIFEST.MF")
      }
      dir("xxx") {
        file("MyAction.class")
      }
    })
  }

  @Test
  fun testNativeLibraries() {
    val module = setupSimplePluginProject()
    ModuleRootModificationUtil.updateModel(module) { model ->
      val library = model.moduleLibraryTable.createLibrary()
      val libModel = library.modifiableModel
      libModel.addRoot(fixture.createFile("lib/a.so"), NativeLibraryOrderRootType.getInstance())
      libModel.commit()
    }
    fixture.rebuild()
    prepareForDeployment(module)

    val outputFile = File("$projectBasePath/pluginProject.zip")
    outputFile.assertMatches(zipFile {
      dir("pluginProject") {
        dir("lib") {
          zip("pluginProject.jar") {
            dir("META-INF") {
              file("plugin.xml")
              file("MANIFEST.MF")
            }
            dir("xxx") {
              file("MyAction.class")
            }
          }
          file("a.so")
        }
      }
    })
  }

  @Test
  fun testBuildProjectWithJpsModule() {
    val module = setupPluginProjectWithJpsModule()
    fixture.rebuild()
    prepareForDeployment(module)

    val outputFile = File("$projectBasePath/pluginProject.zip")
    outputFile.assertMatches(zipFile {
      dir("pluginProject") {
        dir("lib") {
          zip("pluginProject.jar") {
            dir("META-INF") {
              file("plugin.xml")
              file("MANIFEST.MF")
            }
            dir("xxx") {
              file("MyAction.class")
            }
          }
          dir("jps") {
            zip("jps-plugin.jar") { file("Builder.class") }
          }
        }
      }
    })
  }

  private fun prepareForDeployment(module: Module) {
    val errorMessages = SmartList<String>()
    timeoutRunBlocking(timeout = 1.minutes) {
      withContext(Dispatchers.EDT) {
        PrepareToDeployAction.doPrepare(module, errorMessages, SmartList())
      }
    }
    assertThat(errorMessages).`as`("Building plugin zip finished with errors: $errorMessages").isEmpty()
  }

  private fun setupSimplePluginProject() = copyAndCreateModule("plugins/devkit/devkit-java-tests/testData/build/simple")

  private fun copyAndCreateModule(relativePath: String): Module {
    fixture.copyToProject(PathManagerEx.findFileUnderCommunityHome(relativePath).toPath())
    val module = fixture.loadModule(fixture.project.stateStore.projectBasePath.resolve("pluginProject.iml"))
    assertThat(ModuleType.get(module)).isEqualTo(PluginModuleType.getInstance())
    return module
  }

  private fun setupPluginProjectWithJpsModule(): Module {
    val module = copyAndCreateModule("plugins/devkit/devkit-java-tests/testData/build/withJpsModule")
    val jpsModule = fixture.loadModule(fixture.project.stateStore.projectBasePath.resolve("jps-plugin/jps-plugin.iml"))
    ModuleRootModificationUtil.setModuleSdk(jpsModule, fixture.testProjectJdk)
    return module
  }
}
