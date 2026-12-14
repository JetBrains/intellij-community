// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.gradle.importing

import com.intellij.gradle.testFramework.annotations.GradleImportingVersionsSource
import com.intellij.gradle.testFramework.importing.GradleImportingFixtureOptions
import com.intellij.gradle.testFramework.importing.gradleImportingFixture
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.service.project.manage.ExternalProjectsManagerImpl
import com.intellij.openapi.externalSystem.view.ExternalProjectsViewImpl
import com.intellij.openapi.externalSystem.view.ExternalSystemNode
import com.intellij.openapi.externalSystem.view.ProjectNode
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager.Companion.getInstance
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.BazelTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.toolWindow.ToolWindowHeadlessManagerImpl
import groovy.util.Node
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedClass
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.util.concurrent.atomic.AtomicReference
import java.util.function.UnaryOperator

@TestApplication
@ParameterizedClass(name = "with Gradle-{0}", quoteTextArguments = false)
@GradleImportingVersionsSource(last = 1)
class GradleToolWindowTest(gradleVersion: String) {
  companion object {
    private fun buildTree(name: String?, nodes: Array<ExternalSystemNode<*>>, parent: Node?): Node {
      val node = Node(parent, name)
      for (n in nodes) {
        buildTree(n.getName(), n.getChildren(), node)
      }
      return node
    }
  }
  private val importing by gradleImportingFixture(gradleVersion) {
    it.assumeGradleVersion = GradleImportingFixtureOptions.NO_VERSION_CHECK
    it.importSpec = UnaryOperator { importSpec ->
      val importSpecBuilder = ImportSpecBuilder(importSpec)
      if (isPreview) {
        importSpecBuilder.usePreviewMode()
      }
      importSpecBuilder.build()
    }
  }

  var toolWindow: ToolWindowHeadlessManagerImpl.MockToolWindow? = null
  lateinit var view: ExternalProjectsViewImpl
  var isPreview: Boolean = false

  @BeforeEach
  fun setUp() {
    isPreview = false
    toolWindow = ToolWindowHeadlessManagerImpl.MockToolWindow(importing.project)
    view = ExternalProjectsViewImpl(importing.project, importing.project, toolWindow!!, importing.externalSystemId)
    runInEdtAndWait {
      ExternalProjectsManagerImpl.getInstance(importing.project).registerView(view)
      view.initStructure()
    }
  }

  @Test
  fun testSimpleBuild() {
    importing.createSettingsFile("""
rootProject.name='rooot'
include ':child1'
include ':child2'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child2/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    doTest()
  }

  @Test
  fun testDotInModuleName() {
    importing.createSettingsFile("""
rootProject.name='rooot.dot'
include ':child1'
include ':child2'
include ':child2:dot.child'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())
    importing.createProjectSubFile("child2/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child2/dot.child/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    doTest()
  }

  @Test
  fun testBuildSrc() {
    importing.createSettingsFile("""
rootProject.name='rooot'
include ':child1'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
def foo = new testBuildSrcClassesUsages.BuildSrcClass().sayHello()
""".trimIndent())

    importing.createProjectSubFile("buildSrc/src/main/groovy/testBuildSrcClassesUsages/BuildSrcClass.groovy", """
package testBuildSrcClassesUsages;
public class BuildSrcClass {
  public String sayHello() { 'Hello!' }
}
""".trimIndent())

    doTest()
  }


  @Test
  fun testSimpleBuildWithoutGrouping() {
    importing.createSettingsFile("""
rootProject.name='rooot'
include ':child1'
include ':child2'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())
    importing.createProjectSubFile("child2/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())
    view.groupModules = false
    doTest()
  }


  @Test
  fun testWithExistedRootModule() {
    createMainModule()

    importing.createSettingsFile("""
rootProject.name='rooot'
include ':child1'
include ':child2'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())
    importing.createProjectSubFile("child2/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())
    isPreview = true
    importing.importProject()
    isPreview = false

    doTest()
    assert(getInstance(importing.project).modules.size == 3)
  }

  @Test
  fun testWithExistedRootModuleWithoutPreviewImport() {
    createMainModule()

    importing.createSettingsFile("""
rootProject.name='rooot'
include ':child1'
include ':child2'
""".trimIndent())

    importing.createProjectSubFile("build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child1/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    importing.createProjectSubFile("child2/build.gradle", """
group = 'test'
version = '1.0-SNAPSHOT'
""".trimIndent())

    doTest()
    assert(getInstance(importing.project).modules.size == 3)
  }

  fun createMainModule() {
    val module = AtomicReference<Module?>()
    runBlocking {
      edtWriteAction {
        val f = importing.createProjectSubFile("project" + ".iml")
        module.set(getInstance(importing.project).newModule(f.getPath(), JavaModuleType.getModuleType().getName()))
        PsiTestUtil.addContentRoot(module.get()!!, f.getParent())
      }
    }
  }

  @Test
  fun testBasicCompositeBuild() {
    importing.createSettingsFile("""
rootProject.name='adhoc'
includeBuild '../my-app'
includeBuild '../my-utils'
""".trimIndent())

    importing.createProjectSubFile("../my-app/settings.gradle", "rootProject.name = 'my-app'\n")
    importing.createProjectSubFile("../my-app/build.gradle", """
      plugins {
        id 'java'
      }
group = 'org.sample'
version = '1.0'

dependencies {
  implementation 'org.sample:number-utils:1.0'
  implementation 'org.sample:string-utils:1.0'
}
""".trimIndent())

    importing.createProjectSubFile("../my-utils/settings.gradle", """
rootProject.name = 'my-utils'
include 'number-utils', 'string-utils'
""".trimIndent())

    importing.createProjectSubFile("../my-utils/build.gradle", importing.injectRepo("""
""".trimIndent()))

    importing.createProjectSubFile("../my-utils/string-utils/build.gradle", """
      plugins {
        id 'java-library'
      }
  group = 'org.sample'
  version = '1.0'
  dependencies {
    api 'org.apache.commons:commons-lang3:3.4'
  }
    """.trimIndent())

    importing.createProjectSubFile("../my-utils/number-utils/build.gradle", """
      plugins {
        id 'java'
      }
  group = 'org.sample'
  version = '1.0'
    """.trimIndent())

    doTest()
  }

  @Test
  fun testDuplicatingProjectLeafNames() {
    importing.createSettingsFile("""
rootProject.name = 'rootProject'
include 'p1', 'p2', 'p1:sub:sp1', 'p2:p2sub:sub:sp2'
include 'p1:leaf', 'p2:leaf'
""".trimIndent())

    importing.createProjectSubFile("p1/build.gradle", """""")
    importing.createProjectSubFile("p2/build.gradle", """""")
    importing.createProjectSubFile("p1/sub/sp1/build.gradle", """""")
    importing.createProjectSubFile("p2/p2sub/sub/sp2/build.gradle", """""")
    importing.createProjectSubFile("p1/leaf/build.gradle", """""")
    importing.createProjectSubFile("p2/leaf/build.gradle", """""")

    doTest()
  }

  private fun doTest() {
    importing.importProject()
    checkToolWindowState()
  }

  private fun checkToolWindowState() {
    val data = ProjectDataManager.getInstance().getExternalProjectsData(importing.project, importing.externalSystemId).map { it.externalProjectStructure  }

    val rootNodes = data.map { ProjectNode(view, it) }

    val tree: Node = buildTree("View root", rootNodes.toTypedArray(), null)
    val sw = StringWriter()
    val writer = PrintWriter(sw)
    tree.print(writer)

    val path = this.path
    assert(File(path).exists()) { "File \$path doesn't exist" }

    PlatformTestUtil.assertSameLinesWithFile(path, sw.toString())
  }

  private val path: String
    get() {
      val testDataPath = if (BazelTestUtil.isUnderBazelTest) {
        BazelTestUtil.getFileFromBazelRuntime("@community//plugins/gradle/java:testData").toString()
      }
      else {
        val communityPath = PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/')
        "$communityPath/plugins/gradle/java/testData"
      }
      var testName = importing.getTestName(true)
      testName = PlatformTestUtil.getTestName(testName, true)
      return "$testDataPath/toolWindow/$testName.test"
    }
}
