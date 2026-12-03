// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.codeInsight

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.ObjectArrayAssert
import org.intellij.lang.annotations.Language
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.jps.model.java.JavaResourceRootProperties
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Test

@TestApplication
class PluginXmlContentModuleCompletionTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project
  private val module get() = myFixture.module

  @Test
  fun `test should complete modules in plugin content`() {
    myFixture.addModuleWithPluginDescriptor(
      "com.example.module1",
      "com.example.module1/com.example.module1.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())
    myFixture.addModuleWithPluginDescriptor(
      "com.example.module2",
      "com.example.module2/com.example.module2.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())
    myFixture.addModuleWithPluginDescriptor(
      "com.example.module3",
      "com.example.module3/com.example.module3.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())

    myFixture.assertThatCompletion(
      "com.example.plugin/src/main/resources/META-INF/plugin.xml",
      """
      <idea-plugin>
        <id>com.example.plugin</id>
        <content>
          <module name="<caret>"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    ).extracting<String> { it.lookupString }
      .containsExactlyInAnyOrder(
        "com.example.module1",
        "com.example.module2",
        "com.example.module3"
      )
  }

  @Test
  fun `test should complete modules in plugin content Gradle module structure`() {
    myFixture.addModule("SplitPlugin", "split-plugin")

    myFixture.addModule("SplitPlugin.backend", "split-plugin/backend")
    myFixture.addModule("SplitPlugin.frontend", "split-plugin/frontend")
    myFixture.addModule("SplitPlugin.shared", "split-plugin/shared")

    myFixture.addModule("SplitPlugin.main", "split-plugin/src/main")
    myFixture.addModuleWithResourcesRoot("SplitPlugin.backend.main", "split-plugin/backend/src/main", "resources")
    myFixture.addModuleWithResourcesRoot("SplitPlugin.frontend.main", "split-plugin/frontend/src/main", "frontendResources")
    myFixture.addModuleWithResourcesRoot("SplitPlugin.shared.main", "split-plugin/shared/src/main", "resources")

    myFixture.addXmlFile(
      "split-plugin/backend/src/main/resources/SplitPlugin.backend.xml",
      """
      <idea-plugin>
          <dependencies>
              <module name="intellij.platform.backend"/>
              <module name="intellij.platform.rpc.backend"/>
              <module name="SplitPlugin.shared"/>
          </dependencies>
      </idea-plugin>
      """.trimIndent())

    myFixture.addXmlFile(
      "split-plugin/frontend/src/main/frontendResources/SplitPlugin.frontend.xml",
      """
      <idea-plugin>
          <dependencies>
              <module name="intellij.platform.frontend"/>
              <module name="SplitPlugin.shared"/>
          </dependencies>
      </idea-plugin>
      """.trimIndent())

    myFixture.addXmlFile(
      "split-plugin/shared/src/main/resources/SplitPlugin.shared.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())

    myFixture.assertThatCompletion(
      "split-plugin/src/main/resources/META-INF/plugin.xml",
      """
      <idea-plugin>
        <id>com.example.splitplugin</id>
        <content>
          <module name="<caret>"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    ).extracting<String> { it.lookupString }
      .containsExactlyInAnyOrder(
        "SplitPlugin.backend",
        "SplitPlugin.frontend",
        "SplitPlugin.shared"
      )
  }

  @Test
  fun `test should complete modules in plugin content Gradle module structure with dots in project name`() {
    myFixture.addModule("modular_plugin", "modular-plugin")

    myFixture.addModule("modular_plugin.backend", "modular-plugin/backend")
    myFixture.addModule("modular_plugin.frontend", "modular-plugin/frontend")
    myFixture.addModule("modular_plugin.shared", "modular-plugin/shared")

    myFixture.addModule("modular_plugin.main", "modular-plugin/src/main")
    myFixture.addModuleWithResourcesRoot("modular_plugin.backend.main", "modular-plugin/backend/src/main", "resources")
    myFixture.addModuleWithResourcesRoot("modular_plugin.frontend.main", "modular-plugin/frontend/src/main", "resources")
    myFixture.addModuleWithResourcesRoot("modular_plugin.shared.main", "modular-plugin/shared/src/main", "resources")

    myFixture.addXmlFile(
      "modular-plugin/backend/src/main/resources/modular.plugin.backend.xml",
      """
      <idea-plugin>
          <dependencies>
              <module name="modular.plugin.shared"/>
          </dependencies>
      </idea-plugin>
      """.trimIndent())

    myFixture.addXmlFile(
      "modular-plugin/frontend/src/main/resources/modular.plugin.frontend.xml",
      """
      <idea-plugin>
          <dependencies>
              <module name="modular.plugin.shared"/>
          </dependencies>
      </idea-plugin>
      """.trimIndent())

    myFixture.addXmlFile(
      "modular-plugin/shared/src/main/resources/modular.plugin.shared.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())

    myFixture.assertThatCompletion(
      "modular-plugin/src/main/resources/META-INF/plugin.xml",
      """
      <idea-plugin>
        <id>com.example.modularplugin</id>
        <content>
          <module name="<caret>"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    ).extracting<String> { it.lookupString }
      .containsExactlyInAnyOrder(
        "modular.plugin.backend",
        "modular.plugin.frontend",
        "modular.plugin.shared"
      )
  }

  @Test
  fun `test should complete modules in plugin content from single-file resource roots`() {
    val module = myFixture.addModule("com.example.module", "com.example.module")
    myFixture.addSingleFileResourceRoot(
      module,
      "com.example.module/resources/com.example.module.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())
    myFixture.addSingleFileResourceRoot(
      module,
      "com.example.module/resources/com.example.module.sub.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())
    myFixture.addSingleFileResourceRoot(
      module,
      "com.example.module/resources/nested/com.example.module.nested.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent(),
      relativeOutputPath = "nested")

    myFixture.assertThatCompletion(
      "com.example.plugin/src/main/resources/META-INF/plugin.xml",
      """
      <idea-plugin>
        <id>com.example.plugin</id>
        <content>
          <module name="<caret>"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    ).extracting<String> { it.lookupString }
      .containsExactlyInAnyOrder(
        "com.example.module",
        "com.example.module/sub"
      )
  }

  @Test
  fun `test should complete modules in plugin content Gradle module structure with single-file resource root`() {
    myFixture.addModule("SplitPlugin", "split-plugin")
    myFixture.addModule("SplitPlugin.frontend", "split-plugin/frontend")
    myFixture.addModule("SplitPlugin.main", "split-plugin/src/main")
    val frontendMainModule = myFixture.addModule("SplitPlugin.frontend.main", "split-plugin/frontend/src/main")
    myFixture.addSingleFileResourceRoot(
      frontendMainModule,
      "split-plugin/frontend/src/main/resources/SplitPlugin.frontend.xml",
      """
      <idea-plugin>
      </idea-plugin>
      """.trimIndent())

    myFixture.assertThatCompletion(
      "split-plugin/src/main/resources/META-INF/plugin.xml",
      """
      <idea-plugin>
        <id>com.example.splitplugin</id>
        <content>
          <module name="<caret>"/>
        </content>
      </idea-plugin>
      """.trimIndent()
    ).extracting<String> { it.lookupString }
      .containsExactlyInAnyOrder("SplitPlugin.frontend")
  }

  private fun CodeInsightTestFixture.addModuleWithPluginDescriptor(
    moduleName: String,
    pluginDescriptorFilePath: String,
    @Language("XML") pluginDescriptorContent: String,
  ): PsiFile {
    PsiTestUtil.addModule(project, PluginModuleType.getInstance(), moduleName, tempDirFixture.findOrCreateDir(moduleName))
    return addXmlFile(pluginDescriptorFilePath, pluginDescriptorContent)
  }

  private fun CodeInsightTestFixture.addModule(name: String, path: String): Module {
    return PsiTestUtil.addModule(project, JavaModuleType.getModuleType(), name, tempDirFixture.findOrCreateDir(path))
  }

  private fun CodeInsightTestFixture.addModuleWithResourcesRoot(name: String, path: String, resourcesDirName: String): Module {
    return addModule(name, path).apply {
      val resourcesDir = myFixture.tempDirFixture.findOrCreateDir("$path/$resourcesDirName")
      PsiTestUtil.addSourceRoot(this, resourcesDir, JavaResourceRootType.RESOURCE)
    }
  }

  private fun CodeInsightTestFixture.addXmlFile(relativePath: String, @Language("XML") fileText: String): PsiFile {
    return addFileToProject(relativePath, fileText)
  }

  private fun CodeInsightTestFixture.addSingleFileResourceRoot(
    module: Module,
    relativePath: String,
    @Language("XML") fileText: String,
    relativeOutputPath: String = "",
  ): PsiFile {
    return addXmlFile(relativePath, fileText).also {
      PsiTestUtil.addSourceRoot(module, it.virtualFile, JavaResourceRootType.RESOURCE, JavaResourceRootProperties(relativeOutputPath, false))
    }
  }

  private fun CodeInsightTestFixture.assertThatCompletion(
    filePath: String,
    @Language("XML") fileText: String,
  ): ObjectArrayAssert<LookupElement> {
    myFixture.configureFromExistingVirtualFile(addXmlFile(filePath, fileText).virtualFile)
    return assertThat(myFixture.completeBasic())
  }

}
