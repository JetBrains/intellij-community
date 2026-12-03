// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.module

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleType
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.idea.devkit.build.PluginBuildConfiguration
import org.jetbrains.jps.model.java.JavaResourceRootProperties
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Test

@TestApplication
class PluginModuleTypeTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project
  private val module get() = myFixture.module

  @Test
  fun `test plugin xml in directory resource root`() {
    val module = addModule()
    val pluginXml = addDescriptor("META-INF/plugin.xml")
    addResourceRoot(module, pluginXml.parent.parent)

    runReadActionBlocking {
      assertThat(PluginModuleType.getPluginXml(module)?.virtualFile).isEqualTo(pluginXml)
    }
  }

  @Test
  fun `test plugin xml in META-INF directory resource root`() {
    val module = addModule()
    val pluginXml = addDescriptor("META-INF/plugin.xml")
    addResourceRoot(module, pluginXml.parent, relativeOutputPath = "META-INF")

    runReadActionBlocking {
      assertThat(PluginModuleType.getPluginXml(module)?.virtualFile).isEqualTo(pluginXml)
    }
  }

  @Test
  fun `test plugin xml in single-file resource root`() {
    val module = addModule()
    val pluginXml = addDescriptor("META-INF/plugin.xml")
    addResourceRoot(module, pluginXml, relativeOutputPath = "META-INF")

    runReadActionBlocking {
      assertThat(PluginModuleType.getPluginXml(module)?.virtualFile).isEqualTo(pluginXml)
    }
  }

  @Test
  fun `test no plugin xml outside META-INF in output`() {
    val module = addModule()
    val pluginXml = addDescriptor("META-INF/plugin.xml")
    addResourceRoot(module, pluginXml.parent)

    runReadActionBlocking {
      assertThat(PluginModuleType.getPluginXml(module)).isNull()
    }
  }

  @Test
  fun `test content module descriptor in single-file resource root`() {
    val module = addModule()
    val moduleXml = addDescriptor("com.example.module.xml")
    addResourceRoot(module, moduleXml)

    runReadActionBlocking {
      assertThat(PluginModuleType.getContentModuleDescriptorXml(module)?.virtualFile).isEqualTo(moduleXml)
    }
  }

  @Test
  fun `test no content module descriptor outside output root`() {
    val module = addModule()
    val moduleXml = addDescriptor("sub/com.example.module.xml")
    addResourceRoot(module, moduleXml, relativeOutputPath = "sub")

    runReadActionBlocking {
      assertThat(PluginModuleType.getContentModuleDescriptorXml(module)).isNull()
    }
  }

  @Test
  fun `test plugin module type by id`() {
    val pluginModule = addModule("plugin", PluginModuleType())
    val javaModule = addModule("java", JavaModuleType.getModuleType())

    assertThat(pluginModule.moduleTypeName).isEqualTo(PluginModuleType.ID)
    assertThat(PluginModuleType.isOfType(pluginModule)).isTrue()
    assertThat(PluginModuleType.isOfType(javaModule)).isFalse()
    assertThat(PluginBuildConfiguration.getInstance(pluginModule)).isNotNull()
    assertThat(PluginBuildConfiguration.getInstance(javaModule)).isNull()
  }

  @Test
  fun `test candidate modules are plugin modules depending on the module`() {
    val library = addModule("library", JavaModuleType.getModuleType())
    val pluginModule = addModule("plugin", PluginModuleType())
    val otherJavaModule = addModule("other", JavaModuleType.getModuleType())
    ModuleRootModificationUtil.addDependency(pluginModule, library)
    ModuleRootModificationUtil.addDependency(otherJavaModule, library)
    val pluginXml = myFixture.addFileToProject("plugin/META-INF/plugin.xml", "<idea-plugin/>").virtualFile
    PluginBuildConfiguration.getInstance(pluginModule)!!.setPluginXmlFromVirtualFile(pluginXml)

    runReadActionBlocking {
      assertThat(PluginModuleType.getCandidateModules(library)).containsExactly(pluginModule)
    }
    assertThat(PluginModuleType.isPluginModuleOrDependency(library)).isTrue()
    assertThat(PluginModuleType.isPluginModuleOrDependency(otherJavaModule)).isFalse()
  }

  private fun addModule(): Module {
    return PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), "com.example.module", myFixture.tempDirFixture.findOrCreateDir("module"))
  }

  private fun addModule(name: String, type: ModuleType<*>): Module {
    return PsiTestUtil.addModule(project, type, name, myFixture.tempDirFixture.findOrCreateDir(name))
  }

  private fun addDescriptor(path: String): VirtualFile {
    return myFixture.addFileToProject("module/resources/$path", "<idea-plugin/>").virtualFile
  }

  private fun addResourceRoot(module: Module, root: VirtualFile, relativeOutputPath: String = "") {
    PsiTestUtil.addSourceRoot(module, root, JavaResourceRootType.RESOURCE, JavaResourceRootProperties(relativeOutputPath, false))
  }
}
