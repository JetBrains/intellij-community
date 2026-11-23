// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import org.jetbrains.idea.devkit.build.PluginBuildConfiguration
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeMixedDependenciesInspection
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeXmlApiUsageInspection
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.ResolvedModuleKind
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService.ModuleKind
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeModuleKindResolver
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.BeforeEach
import kotlin.time.Duration.Companion.seconds

/**
 * Sets up a project with loaded API restrictions.
 * Adds plugin modules and content modules with XML descriptors, and asserts the resolved module kind of a descriptor.
 */
internal abstract class SplitModeModuleKindTestBase {
  protected val myFixture: JavaCodeInsightTestFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  protected val project: Project get() = myFixture.project

  @BeforeEach
  fun setUpSplitModeAnalysis() {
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

  protected fun assertModuleKind(expectedModuleKind: ModuleKind, descriptor: PsiFile): ResolvedModuleKind {
    val resolvedModuleKind = runReadActionBlocking {
      SplitModeModuleKindResolver.getOrComputeDescriptorAnalysis(descriptor as XmlFile).resolvedModuleKind
    }
    assertEquals(expectedModuleKind, resolvedModuleKind.kind, "Reasoning: ${resolvedModuleKind.reasoning}")
    return resolvedModuleKind
  }

  protected fun addContentModule(moduleName: String, descriptorContent: String): PsiFile {
    return addModuleWithXmlDescriptor(moduleName, "$moduleName.xml", descriptorContent)
  }

  protected fun addPluginModule(moduleName: String, pluginXmlContent: String): PsiFile {
    return addModuleWithXmlDescriptor(moduleName, "META-INF/plugin.xml", pluginXmlContent)
  }

  private fun addModuleWithXmlDescriptor(
    moduleName: String,
    descriptorRelativePathToResourcesDirectory: String,
    descriptorContent: String,
  ): PsiFile {
    val addedModule =
      PsiTestUtil.addModule(project, PluginModuleType.getInstance(), moduleName, myFixture.tempDirFixture.findOrCreateDir(moduleName))
    PsiTestUtil.addSourceRoot(addedModule, myFixture.tempDirFixture.findOrCreateDir("$moduleName/resources"), JavaResourceRootType.RESOURCE)
    val createdDescriptorFile =
      myFixture.addFileToProject("$moduleName/resources/$descriptorRelativePathToResourcesDirectory", descriptorContent)
    if (descriptorRelativePathToResourcesDirectory == "META-INF/plugin.xml") {
      val buildConfiguration = PluginBuildConfiguration.getInstance(addedModule)
      assertNotNull(buildConfiguration, "Plugin build configuration for module $moduleName was not created")
      buildConfiguration!!.setPluginXmlFromVirtualFile(createdDescriptorFile.virtualFile)
    }
    return createdDescriptorFile
  }
}
