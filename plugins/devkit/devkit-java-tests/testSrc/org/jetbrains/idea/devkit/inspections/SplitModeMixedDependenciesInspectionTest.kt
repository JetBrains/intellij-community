// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.inspections

import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.psi.PsiFile
import com.intellij.psi.xml.XmlFile
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import org.jetbrains.idea.devkit.build.PluginBuildConfiguration
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeImplicitModuleKindInspection
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeMixedDependenciesInspection
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeModuleKindResolver
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.recognizeSplitModeModuleKind
import org.jetbrains.idea.devkit.module.PluginModuleType
import org.jetbrains.jps.model.java.JavaResourceRootType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class SplitModeMixedDependenciesInspectionTest {
  private val myFixture by javaModuleCodeInsightFixture(PathManager.getHomePath())
  private val project get() = myFixture.project
  private val module get() = myFixture.module

  @BeforeEach
  fun setUp() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(project, true)
    RegistryManager.getInstance().get("devkit.split.mode.analysis.containing.plugins")
      .setValue(true, myFixture.testRootDisposable)
    RegistryManager.getInstance().get("devkit.split.mode.inspections.enable.in.implicit.module.kind")
      .setValue(true, myFixture.testRootDisposable)

    val service = SplitModeApiRestrictionsService.getInstance(project)
    service.scheduleLoadRestrictions()
    timeoutRunBlocking {
      waitUntil("API restrictions failed to load", 2.seconds) { service.isLoaded() }
    }

    myFixture.enableInspections(SplitModeMixedDependenciesInspection(), SplitModeImplicitModuleKindInspection())
  }

  @Test
  fun testMixedModuleDependenciesInPluginXml() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.17",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'unique.module.name.17'

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'unique.module.name.17'">idea-plugin</error>>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc.split"/>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testMixedDependsInPluginXml() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.28",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'unique.module.name.28'

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'unique.module.name.28'">idea-plugin</error>>
          <depends>intellij.platform.frontend</depends>
          <depends>intellij.platform.backend</depends>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testOptionalDependsDoesNotMakePluginXmlMixed() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.64",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
          <depends optional="true" config-file="optional-backend.xml">intellij.platform.backend</depends>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testMixedDependenciesInContentModuleXml() {
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.19",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.19.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend.split' from descriptor 'unique.module.name.19.xml' in module 'unique.module.name.19'

Backend dependency 'intellij.platform.backend' from descriptor 'unique.module.name.19.xml' in module 'unique.module.name.19'">idea-plugin</error>>
          <dependencies>
            <module name="intellij.platform.frontend.split"/>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testOnlyFrontendDependenciesAreAllowed() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.20",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
            <module name="intellij.platform.plugins.frontend.split"/>
            <plugin id="com.intellij.jetbrains.client"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testMixedDependenciesInContentModuleOfBackendOnlyPlugin() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.21",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>com.example.backend.plugin</id>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
          <content>
            <module name="unique.module.name.22"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.22",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.22.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.plugins.frontend.split' from descriptor 'unique.module.name.22.xml' in module 'unique.module.name.22'

Backend dependency 'intellij.platform.backend' from containing plugin descriptor 'plugin.xml' in module 'unique.module.name.21'">idea-plugin</error>>
          <dependencies>
            <module name="intellij.platform.plugins.frontend.split"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testMixedDependenciesInContentModuleOfFrontendOnlyPlugin() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.23",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>com.example.frontend.plugin</id>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
          <content>
            <module name="unique.module.name.24"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.24",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.24.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from containing plugin descriptor 'plugin.xml' in module 'unique.module.name.23'

Backend dependency 'intellij.platform.backend' from descriptor 'unique.module.name.24.xml' in module 'unique.module.name.24'">idea-plugin</error>>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testNoMixedErrorForSharedContentModuleWithoutOwnDependenciesBlock() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.25",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>com.example.frontend.plugin</id>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
          <content>
            <module name="unique.module.name.27"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.26",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>com.example.backend.plugin</id>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
          <content>
            <module name="unique.module.name.27"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.27",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.27.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testMixedDependenciesWithExplicitMonolithDependency() {
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.29",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.backend"/>
            <module name="intellij.platform.monolith"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testPluginXmlWithIndirectFrontendOnlyDependenciesGetsSingleRootErrorWhenXmlInspectionsAreDisabled() {
    RegistryManager.getInstance().get("devkit.split.mode.inspections.enable.in.implicit.module.kind")
      .setValue(false, myFixture.testRootDisposable)

    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.50.frontend.support",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.50.frontend.support.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.50",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <<weak_warning descr="This plugin effectively depends on frontend-only modules and will work only in frontend in Split Mode. Consider adding a frontend dependency to explicitly indicate target IDE.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'unique.module.name.50'
via dependency 'unique.module.name.50.frontend.support' -> descriptor 'unique.module.name.50.frontend.support.xml' in module 'unique.module.name.50.frontend.support'.">idea-plugin</weak_warning>>
          <dependencies>
            <module name="unique.module.name.50.frontend.support"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
    moveCaretToIdeaPluginTag()
    myFixture.findSingleIntention("Make module 'unique.module.name.50' work in 'frontend' only")
    myFixture.findSingleIntention("Make module 'unique.module.name.50' work in 'monolith' only")
    assertTrue(myFixture.filterAvailableIntentions("Make module 'unique.module.name.50' work in 'backend' only").isEmpty())
  }

  @Test
  fun testPluginXmlWithIndirectBackendOnlyDependenciesGetsSingleRootErrorWhenXmlInspectionsAreDisabled() {
    RegistryManager.getInstance().get("devkit.split.mode.inspections.enable.in.implicit.module.kind")
      .setValue(false, myFixture.testRootDisposable)

    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.52.backend.support",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.52.backend.support.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.52",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <<weak_warning descr="This plugin effectively depends on backend-only modules and will work only in backend in Split Mode. Consider adding a backend dependency to explicitly indicate target IDE.

Computed module kind reasoning:

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'unique.module.name.52'
via dependency 'unique.module.name.52.backend.support' -> descriptor 'unique.module.name.52.backend.support.xml' in module 'unique.module.name.52.backend.support'.">idea-plugin</weak_warning>>
          <dependencies>
            <module name="unique.module.name.52.backend.support"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
    moveCaretToIdeaPluginTag()
    myFixture.findSingleIntention("Make module 'unique.module.name.52' work in 'backend' only")
    myFixture.findSingleIntention("Make module 'unique.module.name.52' work in 'monolith' only")
    assertTrue(myFixture.filterAvailableIntentions("Make module 'unique.module.name.52' work in 'frontend' only").isEmpty())
  }

  @Test
  fun testPluginXmlWithAmbiguousAliasDependencyBecomesMixed() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.53.frontend.alias.provider",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>unique.module.name.53.frontend.alias.provider</id>
          <module value="unique.module.name.53.shared.alias"/>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.53.backend.alias.provider",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <id>unique.module.name.53.backend.alias.provider</id>
          <module value="unique.module.name.53.shared.alias"/>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.53.consumer",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <depends>unique.module.name.53.shared.alias</depends>
        </idea-plugin>
      """.trimIndent()
    )

    val recognizedKind = runReadActionBlocking {
      recognizeSplitModeModuleKind(pluginXml as com.intellij.psi.xml.XmlFile)
    }
    assertNotNull(recognizedKind, "Module kind should be recognized")
    assertEquals("unique.module.name.53.consumer", recognizedKind!!.moduleName)
    assertEquals("mixed", recognizedKind.kind.id)
    assertTrue(
      recognizedKind.reasoning.contains("unique.module.name.53.frontend.alias.provider"),
      "Reasoning should mention the frontend alias provider.\nReasoning: ${recognizedKind.reasoning}",
    )
    assertTrue(
      recognizedKind.reasoning.contains("unique.module.name.53.backend.alias.provider"),
      "Reasoning should mention the backend alias provider.\nReasoning: ${recognizedKind.reasoning}",
    )
  }

  @Test
  fun testMixedPluginXmlGetsSingleRootErrorWhenXmlInspectionsAreDisabled() {
    RegistryManager.getInstance().get("devkit.split.mode.inspections.enable.in.implicit.module.kind")
      .setValue(false, myFixture.testRootDisposable)

    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.51.frontend.support",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.51.frontend.support.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.51.backend.support",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.51.backend.support.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val pluginXml = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.51",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <<error descr="This module effectively depends on frontend-only and backend-only modules simultaneously. It will not get loaded in Split Mode.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'unique.module.name.51'
via dependency 'unique.module.name.51.frontend.support' -> descriptor 'unique.module.name.51.frontend.support.xml' in module 'unique.module.name.51.frontend.support'.

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'unique.module.name.51'
via dependency 'unique.module.name.51.backend.support' -> descriptor 'unique.module.name.51.backend.support.xml' in module 'unique.module.name.51.backend.support'.">idea-plugin</error>>
          <dependencies>
            <module name="unique.module.name.51.frontend.support"/>
            <module name="unique.module.name.51.backend.support"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(pluginXml.virtualFile)

    myFixture.checkHighlighting()
  }

  @Test
  fun testContentModuleWithDifferentContainingPluginKindsByNamingConventionIsShared() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.30.frontend",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <content>
            <module name="unique.module.name.32"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.31.backend",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <content>
            <module name="unique.module.name.32"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.32",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.32.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent()
    )

    assertSharedModuleKindWithContainingPluginsOfDifferentKinds("unique.module.name.32")
  }

  @Test
  fun testContentModuleWithDifferentContainingPluginKindsByTransitiveDependenciesIsShared() {
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.33",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="unique.module.name.35"/>
          </dependencies>
          <content>
            <module name="unique.module.name.37"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.34",
      descriptorRelativePathToResourcesDirectory = "META-INF/plugin.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="unique.module.name.36"/>
          </dependencies>
          <content>
            <module name="unique.module.name.37"/>
          </content>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.35",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.35.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.frontend"/>
            <module name="intellij.platform.rpc"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.36",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.36.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.37",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.37.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent()
    )

    assertSharedModuleKindWithContainingPluginsOfDifferentKinds("unique.module.name.37")
  }

  @Test
  fun testRecognizeModuleKindApiReturnsKindAndReasoning() {
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.38",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.38.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )

    val recognizedKind = runReadActionBlocking {
      recognizeSplitModeModuleKind(contentModuleDescriptor as com.intellij.psi.xml.XmlFile)
    }
    assertNotNull(recognizedKind, "Module kind should be recognized")
    assertEquals("unique.module.name.38", recognizedKind!!.moduleName)
    assertEquals("backend", recognizedKind.kind.id)
    assertTrue(
      recognizedKind.reasoning.contains("intellij.platform.backend"),
      "Reasoning should mention the backend dependency.\nReasoning: ${recognizedKind.reasoning}",
    )
  }

  @Test
  fun testPredefinedSharedDependencyOverridesFrontendSuffix() {
    addModuleWithXmlDescriptor(
      moduleName = "intellij.platform.resources",
      descriptorRelativePathToResourcesDirectory = "META-INF/WorkspaceModel.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent(),
      resourceRootDirectoryName = "src",
    )
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.39",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.39.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
            <module name="intellij.platform.resources"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()

    val recognizedKind = runReadActionBlocking {
      recognizeSplitModeModuleKind(contentModuleDescriptor as com.intellij.psi.xml.XmlFile)
    }
    assertNotNull(recognizedKind, "Module kind should be recognized")
    assertEquals("unique.module.name.39", recognizedKind!!.moduleName)
    assertEquals("backend", recognizedKind.kind.id)
  }

  @Test
  fun testTransitivelyPredefinedSharedDependencyOverridesFrontendSuffix() {
    addModuleWithXmlDescriptor(
      moduleName = "intellij.platform.resources",
      descriptorRelativePathToResourcesDirectory = "META-INF/WorkspaceModel.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent(),
      resourceRootDirectoryName = "src",
    )
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.40",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.40.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
            <module name="intellij.platform.resources"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.41",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.41.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="unique.module.name.40"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    )
    myFixture.configureFromExistingVirtualFile(contentModuleDescriptor.virtualFile)

    myFixture.checkHighlighting()

    val recognizedKind = runReadActionBlocking {
      recognizeSplitModeModuleKind(contentModuleDescriptor as com.intellij.psi.xml.XmlFile)
    }
    assertNotNull(recognizedKind, "Module kind should be recognized")
    assertEquals("unique.module.name.41", recognizedKind!!.moduleName)
    assertEquals("backend", recognizedKind.kind.id)
  }

  @Test
  fun testDescriptorAnalysisStaysStableAfterCacheInvalidation() {
    val contentModuleDescriptor = addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.65",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.65.xml",
      pluginXmlContent = """
        <idea-plugin>
          <dependencies>
            <module name="intellij.platform.backend"/>
          </dependencies>
        </idea-plugin>
      """.trimIndent()
    ) as XmlFile

    val firstAnalysis = runReadActionBlocking {
      SplitModeModuleKindResolver.getOrComputeDescriptorAnalysis(contentModuleDescriptor)
    }

    // A new module invalidates the cached analysis. The platform then checks that the cached value provider is idempotent.
    addModuleWithXmlDescriptor(
      moduleName = "unique.module.name.66",
      descriptorRelativePathToResourcesDirectory = "unique.module.name.66.xml",
      pluginXmlContent = """
        <idea-plugin/>
      """.trimIndent()
    )

    val secondAnalysis = runReadActionBlocking {
      SplitModeModuleKindResolver.getOrComputeDescriptorAnalysis(contentModuleDescriptor)
    }
    assertEquals("backend", secondAnalysis.resolvedModuleKind.kind.id)
    assertEquals(firstAnalysis, secondAnalysis)
  }

  private fun assertSharedModuleKindWithContainingPluginsOfDifferentKinds(moduleName: String) {
    val module = ModuleManager.getInstance(project).findModuleByName(moduleName)
    assertNotNull(module, "Module $moduleName was not created")

    val moduleAnalysis = runReadActionBlocking {
      SplitModeModuleKindResolver.getOrComputeModuleAnalysis(module!!)
    }
    assertEquals(SplitModeApiRestrictionsService.ModuleKind.SHARED, moduleAnalysis.resolvedModuleKind.kind)
    assertTrue(
      moduleAnalysis.resolvedModuleKind.reasoning.isNotBlank(),
      "Computed module kind reasoning should not be blank for shared module '$moduleName'",
    )
    assertTrue(
      moduleAnalysis.resolvedModuleKind.reasoning.contains("containing plugin.xml files do"),
      "Shared module reasoning should mention containing plugin descriptors.\nReasoning: ${moduleAnalysis.resolvedModuleKind.reasoning}",
    )
  }

  private fun moveCaretToIdeaPluginTag() {
    val ideaPluginTagOffset = runReadActionBlocking {
      myFixture.file.text.indexOf("idea-plugin")
    }
    assertTrue(ideaPluginTagOffset >= 0, "idea-plugin tag should be present in the test descriptor")
    timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
      myFixture.editor.caretModel.moveToOffset(ideaPluginTagOffset)
    }
  }

  private fun addModuleWithXmlDescriptor(
    moduleName: String,
    descriptorRelativePathToResourcesDirectory: String,
    pluginXmlContent: String,
    resourceRootDirectoryName: String = "resources",
  ): PsiFile {
    val addedModule =
      PsiTestUtil.addModule(project, PluginModuleType.getInstance(), moduleName, myFixture.tempDirFixture.findOrCreateDir(moduleName))
    PsiTestUtil.addSourceRoot(
      addedModule,
      myFixture.tempDirFixture.findOrCreateDir("$moduleName/$resourceRootDirectoryName"),
      JavaResourceRootType.RESOURCE,
    )
    val createdDescriptorFile = myFixture.addFileToProject(
      "$moduleName/$resourceRootDirectoryName/$descriptorRelativePathToResourcesDirectory",
      pluginXmlContent,
    )
    assertNotNull(createdDescriptorFile, "XML descriptor for module $moduleName was not created")
    if (descriptorRelativePathToResourcesDirectory == "META-INF/plugin.xml") {
      val buildConfiguration = PluginBuildConfiguration.getInstance(addedModule)
      assertNotNull(buildConfiguration, "Plugin build configuration for module $moduleName was not created")
      buildConfiguration!!.setPluginXmlFromVirtualFile(createdDescriptorFile!!.virtualFile)
    }
    return createdDescriptorFile!!
  }
}
