// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.codeInsight.daemon.impl.HighlightInfo
import com.intellij.codeInsight.daemon.impl.HighlightInfo.IntentionActionDescriptor
import com.intellij.codeInsight.daemon.impl.analysis.XmlUnresolvedReferenceInspection
import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.lang.LanguageExtensionPoint
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.extensions.ExtensionPointName
import com.intellij.openapi.module.JavaModuleType
import com.intellij.openapi.module.Module
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.RecursionManager
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.fixtures.IdeaTestFixtureFactory
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.fixtures.TempDirTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.TestFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.PathUtil
import org.jetbrains.jps.model.java.JavaResourceRootProperties
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import java.io.File
import java.util.function.Consumer

/**
 * Checks [PluginXmlRegistrationCheckInspection] on a plugin that consists of three JPS modules. Create it with [pluginXmlRegistrationCheckFixture].
 * The main module and `additionalModule` belong to one plugin module set. `anotherModule` is a separate plugin module.
 * The registration of a class of `anotherModule` in the descriptor of the main module is a problem, and the quick fix
 * moves the registration to the descriptor of `anotherModule`.
 *
 * The descriptors are always XML, and the source file extension of the fixture selects the language of the registered classes.
 */
class PluginXmlRegistrationCheckFixture internal constructor(
  /**
   * The code insight fixture of the test.
   */
  val fixture: JavaCodeInsightTestFixture,
  private val tempDirFixture: TempDirTestFixture,
  private val inspection: PluginXmlRegistrationCheckInspection,
  private val sourceFileExtension: String,
  private val configureLanguageRuntime: Consumer<Module>,
) {
  /**
   * When [dependencyDescriptorInSingleFileRoot] is `true`, the descriptor of `anotherModule` is not in a `META-INF` directory.
   * It is a single-file resource root with the `META-INF` output path.
   * When [moduleSetInAnotherProfile] is `true`, the current profile declares no plugin module sets, and the set of the main
   * module and `additionalModule` comes from another project profile.
   */
  @JvmOverloads
  fun doTestRegistrationCheck(dependencyDescriptorInSingleFileRoot: Boolean = false, moduleSetInAnotherProfile: Boolean = false) {
    val module = fixture.module
    val project = fixture.project
    val anotherModule = addModule("anotherModule", "../anotherModuleDir")
    ModuleRootModificationUtil.addModuleLibrary(anotherModule, libraryUrlOf(AnAction::class.java))
    ModuleRootModificationUtil.addModuleLibrary(anotherModule, libraryUrlOf(LanguageExtensionPoint::class.java))
    val additionalModule = addModule("additionalModule", "../additionalModuleDir")
    // the inspection reads the type of the `EP_NAME` field, so `ExtensionPointName` must resolve
    for (epModule in listOf(anotherModule, additionalModule)) {
      ModuleRootModificationUtil.addModuleLibrary(epModule, libraryUrlOf(ExtensionPointName::class.java))
    }
    ModuleRootModificationUtil.addDependency(module, anotherModule)
    ModuleRootModificationUtil.addDependency(module, additionalModule)
    configureLanguageRuntime.accept(module)

    if (moduleSetInAnotherProfile) {
      addProjectProfileWithPluginModuleSets(project, fixture.testRootDisposable, listOf(module.name, additionalModule.name))
    }
    else {
      val moduleSet = PluginXmlRegistrationCheckInspection.PluginModuleSet()
      moduleSet.modules.add(module.name)
      moduleSet.modules.add(additionalModule.name)
      inspection.pluginsModules.add(moduleSet)
    }

    for (name in DEPENDENCY_MODULE_CLASSES) {
      copySourceFile("dependencyModule", name, "../anotherModuleDir")
    }
    copySourceFile("additionalModule", "AdditionalModuleClass", "../additionalModuleDir")
    for (name in MAIN_MODULE_CLASSES) {
      copySourceFile("module", name, "")
    }

    val dependencyModulePluginPath =
      if (dependencyDescriptorInSingleFileRoot) "../anotherModuleDir/descriptor/DependencyModulePlugin.xml"
      else "../anotherModuleDir/META-INF/DependencyModulePlugin.xml"
    val dependencyModulePlugin = copyAndConfigure("registrationCheck/dependencyModule/DependencyModulePlugin.xml", dependencyModulePluginPath)
    if (dependencyDescriptorInSingleFileRoot) {
      PsiTestUtil.addSourceRoot(anotherModule, dependencyModulePlugin, JavaResourceRootType.RESOURCE, JavaResourceRootProperties("META-INF", false))
    }
    val mainModulePlugin = copyAndConfigure("registrationCheck/module/MainModulePlugin.xml",
                                            "META-INF/MainModulePlugin.xml")

    fixture.allowTreeAccessForAllFiles()

    runInEdtAndWait { fixture.openFileInEditor(dependencyModulePlugin) }
    fixture.checkHighlighting(true, false, false)
    runInEdtAndWait { fixture.openFileInEditor(mainModulePlugin) }
    fixture.checkHighlighting(true, false, false)
    val highlightInfos = fixture.doHighlighting(HighlightSeverity.WARNING)
    assertEquals(6, highlightInfos.size, highlightInfos.toString())

    for (info in highlightInfos) {
      val quickFixes = quickFixesOf(info)
      assertEquals(1, quickFixes.size, quickFixes.toString())
      fixture.launchAction(quickFixes[0])
    }

    fixture.checkResultByFile(dependencyModulePluginPath,
                              "registrationCheck/dependencyModule/DependencyModulePlugin_after.xml",
                              true)
    fixture.checkResultByFile("META-INF/MainModulePlugin.xml",
                              "registrationCheck/module/MainModulePlugin_after.xml",
                              true)
  }

  private fun addModule(name: String, relativeDir: String): Module {
    val newModule = PsiTestUtil.addModule(fixture.project, JavaModuleType.getModuleType(), name, tempDirFixture.findOrCreateDir(relativeDir))
    ModuleRootManager.getInstance(fixture.module).sdk?.let { ModuleRootModificationUtil.setModuleSdk(newModule, it) }
    configureLanguageRuntime.accept(newModule)
    return newModule
  }

  private fun copySourceFile(sourceDir: String, className: String, targetDir: String) {
    val fileName = "$className.$sourceFileExtension"
    val target = if (targetDir.isEmpty()) fileName else "$targetDir/$fileName"
    copyAndConfigure("registrationCheck/$sourceDir/$fileName", target)
  }

  private fun copyAndConfigure(sourcePath: String, targetPath: String): VirtualFile {
    val file = fixture.copyFileToProject(sourcePath, targetPath)
    fixture.configureFromExistingVirtualFile(file)
    return file
  }

  private fun libraryUrlOf(aClass: Class<*>): String {
    return VfsUtil.getUrlForLibraryRoot(File(PathUtil.getJarPathForClass(aClass)))
  }

  private fun quickFixesOf(info: HighlightInfo): List<IntentionAction> {
    val result = ArrayList<IntentionAction>()
    info.findRegisteredQuickFix<Any?> { descriptor: IntentionActionDescriptor, _: TextRange? ->
      result.add(descriptor.action)
      null
    }
    return result
  }
}

/**
 * Creates a [PluginXmlRegistrationCheckFixture] with a new heavy project for each test. Declare it as an instance field.
 *
 * [testDataPath] is the absolute test data path. [sourceFileExtension] is the extension of the test data source files, without the dot.
 * [configureLanguageRuntime] adds the language runtime that the test data needs to each module. Java needs no runtime.
 * The fixture enables [PluginXmlRegistrationCheckInspection] and [XmlUnresolvedReferenceInspection].
 * A recursion prevention fails the test.
 */
@JvmOverloads
fun pluginXmlRegistrationCheckFixture(
  testDataPath: String,
  sourceFileExtension: String,
  configureLanguageRuntime: Consumer<Module> = Consumer { },
): TestFixture<PluginXmlRegistrationCheckFixture> = testFixture("pluginXmlRegistrationCheckFixture") {
  val fixture = javaModuleCodeInsightFixture(testDataPath).init()
  val tempDirFixture = IdeaTestFixtureFactory.getFixtureFactory().createTempDirTestFixture()
  tempDirFixture.setUp()
  val inspection = PluginXmlRegistrationCheckInspection()
  fixture.enableInspections(inspection, XmlUnresolvedReferenceInspection())
  RecursionManager.assertOnRecursionPrevention(fixture.testRootDisposable)
  initialized(PluginXmlRegistrationCheckFixture(fixture, tempDirFixture, inspection, sourceFileExtension, configureLanguageRuntime)) {
    tempDirFixture.tearDown()
  }
}

private val DEPENDENCY_MODULE_CLASSES = listOf(
  "DependencyModuleClass",
  "MyLanguageExtension",
  "MyLanguageExtensionPoint",
  "MyFileTypeExtension",
  "MyFileTypeExtensionPoint",
  "DependencyModuleAction",
  "DependencyModuleClassWithEpName",
  "MyServiceInterface",
  "MyServiceImplementation",
)

private val MAIN_MODULE_CLASSES = listOf(
  "MainModuleClass",
  "MainModuleBeanClass",
  "MyServiceImplementation2",
)
