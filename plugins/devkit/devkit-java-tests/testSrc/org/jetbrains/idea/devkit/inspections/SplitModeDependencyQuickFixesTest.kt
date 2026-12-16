// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.psi.PsiFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.jetbrains.idea.devkit.build.PluginBuildConfiguration
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeMixedDependenciesInspection
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeXmlApiUsageInspection
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class SplitModeDependencyQuickFixesTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project
  private val module get() = myFixture.module

  @BeforeEach
  fun setUp() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(project, true)
    RegistryManager.getInstance().get("devkit.split.mode.inspections.enable.in.implicit.module.kind")
      .setValue(true, myFixture.testRootDisposable)

    val service = SplitModeApiRestrictionsService.getInstance(project)
    service.scheduleLoadRestrictions()
    timeoutRunBlocking {
      waitUntil("API restrictions failed to load", 2.seconds) { service.isLoaded() }
    }

    myFixture.enableInspections(SplitModeXmlApiUsageInspection(), SplitModeMixedDependenciesInspection())
  }

  @Test
  fun testAddFrontendDependencyFixInXmlInspection() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.1",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    val intention = myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.1' work in 'frontend' only")
    timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention)
    }
    timeoutRunBlocking {
      waitUntil("Quick fix was not applied", 5.seconds) {
        getModuleDependencyNames(pluginXml).contains("intellij.platform.frontend")
      }
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertTrue(getModuleDependencyNames(pluginXml).contains("intellij.platform.frontend"))
  }

  @Test
  fun testMakeModuleFrontendDependenciesFixPreviewInXmlInspection() {
    addModuleWithXmlDescriptor(
      moduleName = "intellij.codeWithMe.abstract.main",
      pluginXmlContent = """
        <idea-plugin />
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.2",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
            <module name="intellij.codeWithMe.abstract.main"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.codeWithMe.abstract.main")

    val intention = myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.2' work in 'frontend' only")
    timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
      myFixture.checkPreviewAndLaunchAction(intention)
    }
    timeoutRunBlocking {
      waitUntil("Quick fix was not applied", 5.seconds) {
        val moduleDependencies = getModuleDependencyNames(pluginXml)
        moduleDependencies.contains("intellij.platform.frontend") && !moduleDependencies.contains("intellij.codeWithMe.abstract.main")
      }
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertFalse(result.contains("intellij.codeWithMe.abstract.main"))

    val moduleDependencies = getModuleDependencyNames(pluginXml)
    assertTrue(moduleDependencies.contains("intellij.platform.frontend"))
    assertFalse(moduleDependencies.contains("intellij.codeWithMe.abstract.main"))
  }

  @Test
  fun testMakeModuleFrontendDependenciesFixInXmlInspection() {
    addModuleWithXmlDescriptor(
      moduleName = "intellij.codeWithMe.abstract.main",
      pluginXmlContent = """
        <idea-plugin />
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.2",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
            <module name="intellij.platform.backend"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.backend")

    launchActionAndWait("Make module 'unique.module.name.quick.fix.2' work in 'frontend' only") {
      val moduleDependencies = getModuleDependencyNames(pluginXml)
      moduleDependencies.contains("intellij.platform.frontend") && !moduleDependencies.contains("intellij.platform.backend")
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertFalse(result.contains("intellij.platform.backend"))

    val moduleDependencies = getModuleDependencyNames(pluginXml)
    assertTrue(moduleDependencies.contains("intellij.platform.frontend"))
    assertFalse(moduleDependencies.contains("intellij.platform.backend"))
  }

  @Test
  fun testMakeModuleFrontendDependenciesFixInMixedInspection() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.3",
      pluginXmlContent = """
        <idea-<caret>plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.frontend", "intellij.platform.backend")

    launchActionAndWait("Make module 'unique.module.name.quick.fix.3' work in 'frontend' only") {
      val moduleDependencies = getModuleDependencyNames(pluginXml)
      moduleDependencies.contains("intellij.platform.frontend") && !moduleDependencies.contains("intellij.platform.backend")
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertFalse(result.contains("intellij.platform.backend"))

    val moduleDependencies = getModuleDependencyNames(pluginXml)
    assertTrue(moduleDependencies.contains("intellij.platform.frontend"))
    assertFalse(moduleDependencies.contains("intellij.platform.backend"))
  }

  @Test
  fun testMakeModuleMonolithOnlyFixInXmlInspection() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.4",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    val intention = myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.4' work in 'monolith' only")
    myFixture.launchAction(intention)

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.monolith\"/>"))
    assertTrue(getModuleDependencyNames(pluginXml).contains("intellij.platform.monolith"))
  }

  @Test
  fun testMakeModuleMonolithOnlyFixInMixedInspection() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.5",
      pluginXmlContent = """
        <idea-<caret>plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.backend"/>
            <plugin id="com.intellij.jetbrains.client"/>
            <plugin id="com.jetbrains.remoteDevelopment"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(
      pluginXml,
      "intellij.platform.frontend",
      "intellij.platform.backend",
      "com.intellij.jetbrains.client",
      "com.jetbrains.remoteDevelopment",
    )

    val intention = myFixture.filterAvailableIntentions("Make module 'unique.module.name.quick.fix.5' work in 'monolith' only").single()
    myFixture.launchAction(intention)

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.monolith\"/>"))
    assertFalse(result.contains("intellij.platform.frontend"))
    assertFalse(result.contains("intellij.platform.backend"))
    assertTrue(result.contains("<plugin id=\"com.intellij.jetbrains.client\"/>"))
    assertTrue(result.contains("<plugin id=\"com.jetbrains.remoteDevelopment\"/>"))

    val moduleDependencies = getModuleDependencyNames(pluginXml)
    assertTrue(moduleDependencies.contains("intellij.platform.monolith"))
    assertTrue(moduleDependencies.contains("com.intellij.jetbrains.client"))
    assertTrue(moduleDependencies.contains("com.jetbrains.remoteDevelopment"))
    assertFalse(moduleDependencies.contains("intellij.platform.frontend"))
    assertFalse(moduleDependencies.contains("intellij.platform.backend"))
    myFixture.checkHighlighting()
  }

  @Test
  fun testPluginXmlQuickFixDoesNotTouchOwnContentModuleDescriptor() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.6",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <content>
            <module name="unique.module.name.quick.fix.6" loading="embedded"/>
          </content>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    val contentDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.6",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.quick.fix.6.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val originalContentDescriptorText = runReadActionBlocking {
      contentDescriptor.text
    }
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    launchActionAndWait("Make module 'unique.module.name.quick.fix.6' work in 'frontend' only") {
      runReadActionBlocking {
        myFixture.file.text.contains("<module name=\"intellij.platform.frontend\"/>")
      }
    }

    runReadActionBlocking {
      assertTrue(myFixture.file.text.contains("<module name=\"intellij.platform.frontend\"/>"))
    }
    runReadActionBlocking {
      assertEquals(originalContentDescriptorText, contentDescriptor.text)
    }
  }

  @Test
  fun testCompositeTargetOffersFrontendAndBackendFixes() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.7",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.core"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <annotator<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.7' work in 'frontend' only")
    myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.7' work in 'backend' only")
    myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.7' work in 'monolith' only")
  }

  @Test
  fun testMakeModuleFrontendOnlyFixRemovesBackendBaselineMarker() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.baseline.1",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend.baseline"/>
          </dependencies>
          <extensions defaultExtensionNs="com.intellij">
            <toolWindow<caret>/>
          </extensions>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.backend.baseline")

    launchActionAndWait("Make module 'unique.module.name.quick.fix.baseline.1' work in 'frontend' only") {
      val moduleDependencies = getModuleDependencyNames(pluginXml)
      moduleDependencies.contains("intellij.platform.frontend") && !moduleDependencies.contains("intellij.platform.backend.baseline")
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertFalse(result.contains("intellij.platform.backend.baseline"))
  }

  @Test
  fun testMakeModuleFrontendOnlyFixRemovesBackendBaselineMarkerInMixedInspection() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.baseline.2",
      pluginXmlContent = """
        <idea-<caret>plugin>
          <dependencies>
            <module name="intellij.platform.backend.baseline"/>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.backend.baseline", "intellij.platform.frontend", "intellij.platform.rpc")

    launchActionAndWait("Make module 'unique.module.name.quick.fix.baseline.2' work in 'frontend' only") {
      !getModuleDependencyNames(pluginXml).contains("intellij.platform.backend.baseline")
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.rpc\"/>"))
    assertFalse(result.contains("intellij.platform.backend.baseline"))
  }

  @Test
  fun testMakeModuleBackendOnlyFixForBackendBaselineTarget() {
    withProjectApiRestrictions(
      """
        [
          {"apiName": "custom.backend.baseline.api", "extensionPointNames": ["com.intellij.localInspection"], "targetModules": ["backendBaseline"], "restrictionKind": "genericPlatformApi"}
        ]
      """.trimIndent(),
    ) {
      val pluginXml = addModuleWithXmlDescriptor(
        moduleName = "unique.module.name.quick.fix.baseline.3",
        pluginXmlContent = """
          <idea-plugin>
            <dependencies>
              <module name="intellij.platform.frontend"/>
              <module name="intellij.platform.rpc"/>
            </dependencies>
            <extensions defaultExtensionNs="com.intellij">
              <localInspection<caret>/>
            </extensions>
          </idea-plugin>
        """.trimIndent()
      )
      myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
      addModuleDependencies(pluginXml, "intellij.platform.frontend", "intellij.platform.rpc")
      myFixture.findSingleIntention("Make module 'unique.module.name.quick.fix.baseline.3' work in 'monolith' only")

      launchActionAndWait("Make module 'unique.module.name.quick.fix.baseline.3' work in 'backend' only") {
        val moduleDependencies = getModuleDependencyNames(pluginXml)
        moduleDependencies.contains("intellij.platform.backend") && !moduleDependencies.contains("intellij.platform.frontend")
      }
    }
  }

  @Test
  fun testMakeModuleFrontendOnlyFixRemovesBackendBaselineDependency() {
    val baselineDependencyName = "unique.module.name.quick.fix.baseline.dependency.4"
    addModuleWithXmlDescriptor(
      moduleName = baselineDependencyName,
      descriptorRelativePathToResourcesDirectory = "$baselineDependencyName.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend.baseline"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.baseline.4",
      pluginXmlContent = """
        <idea-<caret>plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
            <module name="$baselineDependencyName"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.frontend", "intellij.platform.rpc", baselineDependencyName)

    launchActionAndWait("Make module 'unique.module.name.quick.fix.baseline.4' work in 'frontend' only") {
      !getModuleDependencyNames(pluginXml).contains(baselineDependencyName)
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.rpc\"/>"))
    assertFalse(result.contains(baselineDependencyName))
  }

  @Test
  fun testMakeModuleBackendOnlyFixRemovesMonolithLightDependency() {
    val monolithLightDependencyName = "unique.module.name.quick.fix.baseline.dependency.5"
    addModuleWithXmlDescriptor(
      moduleName = monolithLightDependencyName,
      descriptorRelativePathToResourcesDirectory = "$monolithLightDependencyName.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend.baseline"/>
            <module name="intellij.platform.frontend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.quick.fix.baseline.5",
      pluginXmlContent = """
        <idea-<caret>plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
            <module name="$monolithLightDependencyName"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)
    addModuleDependencies(pluginXml, "intellij.platform.backend", monolithLightDependencyName)

    launchActionAndWait("Make module 'unique.module.name.quick.fix.baseline.5' work in 'backend' only") {
      !getModuleDependencyNames(pluginXml).contains(monolithLightDependencyName)
    }

    val result = runReadActionBlocking {
      myFixture.file.text
    }
    assertTrue(result.contains("<module name=\"intellij.platform.backend\"/>"))
    assertFalse(result.contains(monolithLightDependencyName))
  }

  private fun withProjectApiRestrictions(content: String, action: () -> Unit) {
    val projectFile = createProjectResourceFile(project, API_RESTRICTIONS_PROJECT_RELATIVE_PATH, content)
    val registryValue = RegistryManager.getInstance().get("devkit.split.mode.analysis.api.restrictions.source")
    registryValue.setValue("project", myFixture.testRootDisposable)
    try {
      SplitModeApiRestrictionsService.getInstance(project).reloadRestrictionsForTest()
      action()
    }
    finally {
      deleteProjectResourceFile(project, projectFile)
    }
  }

  private fun addModuleDependencies(file: PsiFile, vararg dependencyNames: String) {
    val module = runReadActionBlocking { ModuleUtilCore.findModuleForPsiElement(file) } ?: return
    ModuleRootModificationUtil.updateModel(module) { model ->
      for (dependencyName in dependencyNames) {
        if (model.orderEntries.filterIsInstance<ModuleOrderEntry>().none { it.moduleName == dependencyName }) {
          model.addInvalidModuleEntry(dependencyName)
        }
      }
    }
  }

  private fun getModuleDependencyNames(file: PsiFile): Set<String> {
    val module = runReadActionBlocking { ModuleUtilCore.findModuleForPsiElement(file) } ?: return emptySet()
    return ModuleRootManager.getInstance(module).orderEntries.filterIsInstance<ModuleOrderEntry>().map { it.moduleName }.toSet()
  }

  private fun launchActionAndWait(intentionText: String, condition: () -> Boolean) {
    val intention = myFixture.findSingleIntention(intentionText)
    launchActionAndWait(intention, condition)
  }

  private fun launchActionAndWait(intention: IntentionAction, condition: () -> Boolean) {
    myFixture.launchAction(intention)
    timeoutRunBlocking(15.seconds) {
      waitUntil("Quick fix was not applied", 15.seconds) { condition() }
    }
  }

  private fun addModuleWithXmlDescriptor(
    moduleName: String,
    descriptorRelativePathToResourcesDirectory: String = "META-INF/plugin.xml",
    pluginXmlContent: String,
  ): PsiFile {
    val existingModule = ModuleManager.getInstance(project).findModuleByName(moduleName)
    val targetModule = if (existingModule != null) {
      existingModule
    }
    else {
      val addedModule =
        PsiTestUtil.addModule(project, PluginModuleType.getInstance(), moduleName, myFixture.tempDirFixture.findOrCreateDir(moduleName))
      PsiTestUtil.addSourceRoot(
        addedModule,
        myFixture.tempDirFixture.findOrCreateDir("$moduleName/resources"),
        JavaResourceRootType.RESOURCE,
      )
      addedModule
    }
    val createdDescriptorFile = myFixture.addFileToProject("$moduleName/resources/$descriptorRelativePathToResourcesDirectory", pluginXmlContent)
    assertNotNull(createdDescriptorFile, "XML descriptor for module $moduleName was not created")
    if (descriptorRelativePathToResourcesDirectory == "META-INF/plugin.xml") {
      val buildConfiguration = PluginBuildConfiguration.getInstance(targetModule)
      assertNotNull(buildConfiguration, "Plugin build configuration for module $moduleName was not created")
      buildConfiguration!!.setPluginXmlFromVirtualFile(createdDescriptorFile!!.virtualFile)
    }
    return createdDescriptorFile
  }

}
