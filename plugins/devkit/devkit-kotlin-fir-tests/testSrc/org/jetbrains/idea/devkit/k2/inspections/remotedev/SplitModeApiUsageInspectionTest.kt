// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.inspections.remotedev

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.IntelliJProjectUtil
import com.intellij.openapi.roots.ModuleOrderEntry
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.registry.RegistryManager
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.fixtures.lightJavaCodeInsightFixture
import com.intellij.testFramework.fixtures.lightJavaProjectFixture
import com.intellij.testFramework.junit5.TestApplication
import org.jetbrains.idea.devkit.inspections.remotedev.SplitModeApiUsageInspection
import org.jetbrains.idea.devkit.inspections.remotedev.analysis.SplitModeApiRestrictionsService
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@TestApplication
class SplitModeApiUsageInspectionTest {
  companion object {
    private val projectFixture = lightJavaProjectFixture()
  }

  private val myFixture by lightJavaCodeInsightFixture(projectFixture, "inspections/apiUsageRestrictedToModuleType")

  @BeforeEach
  fun setUp() {
    IntelliJProjectUtil.markAsIntelliJPlatformProject(myFixture.project, true)

    val service = SplitModeApiRestrictionsService.getInstance(myFixture.project)
    service.scheduleLoadRestrictions()
    timeoutRunBlocking {
      waitUntil("API restrictions failed to load", 2.seconds) { service.isLoaded() }
    }

    PsiTestUtil.addResourceContentToRoots(myFixture.module, myFixture.tempDirFixture.findOrCreateDir("resources"), false)

    myFixture.addClass("""
      package com.intellij.util.remdev;

      import org.jetbrains.annotations.ApiStatus;

      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      /**
       * Marks an API that can only be used from frontend modules in split mode.
       */
      @Retention(RetentionPolicy.CLASS)
      @Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD})
      @ApiStatus.Internal
      public @interface FrontendApi {
      }
    """.trimIndent())

    myFixture.addClass("""
      package com.intellij.util.remdev;

      import org.jetbrains.annotations.ApiStatus;

      import java.lang.annotation.Documented;
      import java.lang.annotation.ElementType;
      import java.lang.annotation.Retention;
      import java.lang.annotation.RetentionPolicy;
      import java.lang.annotation.Target;

      /**
       * Marks an API that can only be used from backend modules in split mode.
       */
      @Retention(RetentionPolicy.CLASS)
      @Target({ElementType.TYPE, ElementType.METHOD, ElementType.CONSTRUCTOR, ElementType.FIELD})
      @ApiStatus.Internal
      public @interface BackendApi {
      }

    """.trimIndent())
    // Frontend API: com.intellij.openapi.wm.ToolWindowFactory
    myFixture.addClass(
      """
      package com.intellij.openapi.wm;
            
      public interface ToolWindowFactory {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.fileEditor;
            
      public interface FileEditorManager {
        static FileEditorManager getInstance() {
          return null;
        }
        
        void getFocusedEditor();
      }
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.wm;
      
      public interface ToolWindow {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.project;
      
      public interface Project {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.roots;

      public interface FileIndex {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.roots;

      import com.intellij.openapi.project.Project;

      public interface ProjectFileIndex extends FileIndex {
        static ProjectFileIndex getInstance(Project project) {
          return null;
        }
      }
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.roots;

      public interface ModuleFileIndex extends FileIndex {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.options;

      public interface Configurable {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.fileEditor;

      public interface FileEditorManagerListener {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.ide.plugins;

      public interface DynamicPluginListener {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.lang;

      public interface ParserDefinition {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.project;

      public interface ProjectManagerListener {}
    """.trimIndent()
    )

    // Backend API: com.intellij.openapi.vfs.VirtualFileManager
    myFixture.addClass(
      """
      package com.intellij.openapi.vfs;
      
      public abstract class VirtualFileManager {
        public static VirtualFileManager getInstance() {
          return null;
        }
        
        public abstract VirtualFile findFileByUrl(String url);
      }
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.openapi.vfs;
      
      public interface VirtualFile {}
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.example.annotated;

      import com.intellij.util.remdev.BackendApi;

      @BackendApi
      public final class AnnotatedBackendApi {
        public static AnnotatedBackendApi getInstance() {
          return null;
        }
      }
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.example.annotated;

      import com.intellij.util.remdev.FrontendApi;

      @FrontendApi
      public final class AnnotatedFrontendApi {
        public static AnnotatedFrontendApi getInstance() {
          return null;
        }
      }
    """.trimIndent()
    )

    myFixture.enableInspections(SplitModeApiUsageInspection())
  }

  private fun configurePluginXml(pluginXmlContent: String) {
    myFixture.addFileToProject("resources/META-INF/plugin.xml", pluginXmlContent)
  }

  private fun configureContentModuleXml(pluginXmlContent: String) {
    myFixture.addFileToProject("resources/light_idea_test_case.xml", pluginXmlContent)
  }

  @Test
  fun testFrontendApiInBackendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "BackendService.kt", """
      package com.example.backend
      
      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.wm.ToolWindow
      import com.intellij.openapi.project.Project
      import com.intellij.openapi.vfs.VirtualFileManager
      import com.intellij.openapi.fileEditor.FileEditorManager;
      
      class CustomToolWindowFactory: <warning descr="'com.intellij.openapi.wm.ToolWindowFactory' should be used in 'Frontend' module type. Actual module type is 'Backend'.

Computed module kind reasoning:

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ToolWindowFactory</warning> {}
      
      class BackendService {
        fun doStuff() {
          // no warning here expected
          VirtualFileManager.getInstance()
          
          <warning descr="'com.intellij.openapi.fileEditor.FileEditorManager.getFocusedEditor' should be used in 'Frontend' module type. Actual module type is 'Backend'.

Computed module kind reasoning:

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">FileEditorManager.getInstance().getFocusedEditor()</warning>
        }
      }
    """.trimIndent()
    )
    myFixture.checkHighlighting()
  }

  @Test
  fun testCodeInspectionIsSkippedForLightFrontendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "LightFrontendService.kt", """
      package com.example.frontend

      import com.intellij.openapi.vfs.VirtualFileManager

      class LightFrontendService {
        fun doStuff() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )
    myFixture.checkHighlighting()
  }

  @Test
  fun testIndexAndAnnotatedBackendApiInLightBackendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend.baseline"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.addClass(
      """
      package com.intellij.psi.stubs;

      public abstract class StubIndex {
        public static StubIndex getInstance() {
          return null;
        }
      }
    """.trimIndent()
    )

    myFixture.configureByText(
      "LightBackendService.kt", """
      package com.example.backend.baseline

      import com.example.annotated.AnnotatedBackendApi
      import com.intellij.psi.stubs.StubIndex

      class LightBackendService {
        fun doStuff() {
          <warning descr="'com.intellij.psi.stubs.StubIndex' should be used in 'Backend' module type. Actual module type is 'Unified IDE Backend'.

$LIGHT_BACKEND_HINT

Computed module kind reasoning:

$BACKEND_BASELINE_REASONING">StubIndex</warning>.getInstance()
          <warning descr="'com.example.annotated.AnnotatedBackendApi' should be used in 'Backend' module type. Actual module type is 'Unified IDE Backend'.

$LIGHT_BACKEND_HINT

Computed module kind reasoning:

$BACKEND_BASELINE_REASONING">AnnotatedBackendApi</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()

    val stubIndexReport = myFixture.doHighlighting().single { it.description?.startsWith("'com.intellij.psi.stubs.StubIndex'") == true }
    val toolTip = stubIndexReport.toolTip
    assertTrue(toolTip != null && toolTip.contains("<br><br>$LIGHT_BACKEND_HINT<br><br>"), "Unexpected tooltip: $toolTip")
  }

  @Test
  fun testBackendApiInLightBackendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend.baseline"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "LightBackendService.kt", """
      package com.example.backend.baseline

      import com.intellij.openapi.vfs.VirtualFileManager

      class LightBackendService {
        fun doStuff() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testCodeInspectionIsSkippedForPluginIdWithPredefinedModuleKind() {
    configurePluginXml(
      """
      <idea-plugin>
        <id>com.intellij.modules.lang</id>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "SharedLangModule.kt", """
      package com.example.shared

      import com.intellij.openapi.vfs.VirtualFileManager

      class SharedLangModule {
        fun test() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testCodeInspectionIsNotSkippedForPluginIdWithPredefinedModuleKindWhenFlagDisabled() {
    RegistryManager.getInstance().get("devkit.split.mode.inspections.skip.predefined")
      .setValue(false, myFixture.testRootDisposable)

    configurePluginXml(
      """
      <idea-plugin>
        <id>com.intellij.modules.lang</id>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "SharedLangModule.kt", """
      package com.example.shared

      import com.intellij.openapi.vfs.VirtualFileManager

      class SharedLangModule {
        fun test() {
          <warning descr="'com.intellij.openapi.vfs.VirtualFileManager' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Shared'.

Computed module kind reasoning:

Predefined module kind for plugin/module id 'com.intellij.modules.lang'">VirtualFileManager</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testBackendApiInFrontendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendService.kt", """
      package com.example.frontend
      
      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.wm.ToolWindow
      import com.intellij.openapi.project.Project
      import com.intellij.openapi.vfs.VirtualFileManager
      
      // no warning here expected
      class CustomToolWindowFactory: ToolWindowFactory {}

      class FrontendService {
        fun doStuff() {
          <warning descr="'com.intellij.openapi.vfs.VirtualFileManager' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">VirtualFileManager</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testFileIndexApiInFrontendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendFileIndexService.kt", """
      package com.example.frontend

      import com.intellij.openapi.project.Project
      import com.intellij.openapi.roots.FileIndex
      import com.intellij.openapi.roots.ModuleFileIndex
      import com.intellij.openapi.roots.ProjectFileIndex

      class FrontendFileIndexService(private val project: Project) {
        fun doStuff() {
          <warning descr="'com.intellij.openapi.roots.ProjectFileIndex' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ProjectFileIndex</warning>.getInstance(project)
        }
      }

      class FrontendFileIndex : <warning descr="'com.intellij.openapi.roots.FileIndex' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">FileIndex</warning>

      class FrontendProjectFileIndex : <warning descr="'com.intellij.openapi.roots.ProjectFileIndex' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ProjectFileIndex</warning>

      class FrontendModuleFileIndex : <warning descr="'com.intellij.openapi.roots.ModuleFileIndex' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ModuleFileIndex</warning>
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testFrontendOrBackendApiInBackendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "BackendDynamicPluginListener.kt", """
      package com.example.backend

      import com.intellij.ide.plugins.DynamicPluginListener

      class BackendDynamicPluginListener : DynamicPluginListener
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testFrontendApiInBackendModuleForFileEditorManagerListener() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "BackendFileEditorListener.kt", """
      package com.example.backend

      import com.intellij.openapi.fileEditor.FileEditorManagerListener

      class BackendFileEditorListener : <warning descr="'com.intellij.openapi.fileEditor.FileEditorManagerListener' should be used in 'Frontend' module type. Actual module type is 'Backend'.

Computed module kind reasoning:

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">FileEditorManagerListener</warning>
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testSharedApiInFrontendModuleForParserDefinition() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendParserDefinition.kt", """
      package com.example.frontend

      import com.intellij.lang.ParserDefinition

      class FrontendParserDefinition : <warning descr="'com.intellij.lang.ParserDefinition' should be used in 'Shared' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ParserDefinition</warning>
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testBackendLifecycleListenerInFrontendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendProjectManagerListener.kt", """
      package com.example.frontend

      import com.intellij.openapi.project.ProjectManagerListener

      class FrontendProjectManagerListener : <warning descr="'com.intellij.openapi.project.ProjectManagerListener' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">ProjectManagerListener</warning>
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testBackendApiInFrontendContentModule() {
    configureContentModuleXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendService.kt", """
      package com.example.frontend
      
      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.wm.ToolWindow
      import com.intellij.openapi.project.Project
      import com.intellij.openapi.vfs.VirtualFileManager
      
      // no warning here expected
      class CustomToolWindowFactory: ToolWindowFactory {}

      class FrontendService {
        fun doStuff() {
          <warning descr="'com.intellij.openapi.vfs.VirtualFileManager' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'light_idea_test_case.xml' in module 'light_idea_test_case'">VirtualFileManager</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testAnnotatedBackendApiInFrontendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendService.kt", """
      package com.example.frontend
      
      import com.example.annotated.AnnotatedBackendApi
      
      class FrontendService {
        fun doStuff() {
          <warning descr="'com.example.annotated.AnnotatedBackendApi' should be used in 'Backend' module type. Actual module type is 'Frontend'.

Computed module kind reasoning:

Frontend dependency 'intellij.platform.frontend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">AnnotatedBackendApi</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testAnnotatedFrontendApiInBackendModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.backend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "BackendService.kt", """
      package com.example.backend
      
      import com.example.annotated.AnnotatedFrontendApi
      
      class BackendService {
        fun doStuff() {
          <warning descr="'com.example.annotated.AnnotatedFrontendApi' should be used in 'Frontend' module type. Actual module type is 'Backend'.

Computed module kind reasoning:

Backend dependency 'intellij.platform.backend' from descriptor 'plugin.xml' in module 'light_idea_test_case'">AnnotatedFrontendApi</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testWarningsInSharedModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "SharedService.kt", """
      package com.example.shared
      
      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.vfs.VirtualFileManager
      
      // both warnings are expected in a shared module
      class SharedService {
        fun testFrontendApi() {
          class MyToolWindow: <warning descr="'com.intellij.openapi.wm.ToolWindowFactory' should be used in 'Frontend' module type. Actual module type is 'Shared'.

Computed module kind reasoning:

No frontend or backend dependencies were found for module 'light_idea_test_case'">ToolWindowFactory</warning> {}
        }
        
        fun testBackendApi() {
          <warning descr="'com.intellij.openapi.vfs.VirtualFileManager' should be used in 'Backend or Unified IDE Backend' module type. Actual module type is 'Shared'.

Computed module kind reasoning:

No frontend or backend dependencies were found for module 'light_idea_test_case'">VirtualFileManager</warning>.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testFrontendOrBackendApiInSharedModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "SharedDynamicPluginListener.kt", """
      package com.example.shared

      import com.intellij.ide.plugins.DynamicPluginListener

      class SharedDynamicPluginListener : <warning descr="'com.intellij.ide.plugins.DynamicPluginListener' should be used in 'Frontend or Backend or Unified IDE Backend' module type. Actual module type is 'Shared'.

Plugin lists are different on frontend and backend, prefer listening to them explicitly in desired IDE part

Computed module kind reasoning:

No frontend or backend dependencies were found for module 'light_idea_test_case'">DynamicPluginListener</warning>
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testNoWarningsInMixedModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.backend"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "MixedService.kt", """
      package com.example.mixed

      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.vfs.VirtualFileManager

      class MixedService {
        fun testFrontendApi() {
          class MyToolWindow: ToolWindowFactory {}
        }

        fun testBackendApi() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testNoWarningsInMonolithModule() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.monolith"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "MonolithService.kt", """
      package com.example.monolith

      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.vfs.VirtualFileManager

      class MonolithService {
        fun testFrontendApi() {
          class MyToolWindow: ToolWindowFactory {}
        }

        fun testBackendApi() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testNoWarningsInModuleWithPredefinedMonolithDependency() {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
          <module name="intellij.platform.unified.customization"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "PredefinedMonolithService.kt", """
      package com.example.monolith

      import com.intellij.openapi.wm.ToolWindowFactory
      import com.intellij.openapi.vfs.VirtualFileManager

      class PredefinedMonolithService {
        fun testFrontendApi() {
          class MyToolWindow: ToolWindowFactory {}
        }

        fun testBackendApi() {
          VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )

    myFixture.checkHighlighting()
  }

  @Test
  fun testAddFrontendDependencyFix(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "SharedFrontendService.kt", """
      package com.example.shared

      import com.intellij.openapi.wm.ToolWindowFactory

      class SharedFrontendService {
        fun testFrontendApi() {
          class MyToolWindow: <caret>ToolWindowFactory {}
        }
      }
    """.trimIndent()
    )

    val intention = myFixture.findSingleIntention("Make module 'light_idea_test_case' work in 'Frontend' only")
    assertNull(myFixture.getIntentionPreviewText(intention))
    launchActionAndWait(intention) {
      getModuleDependencyNames().contains("intellij.platform.frontend")
    }

    val pluginXml = myFixture.findFileInTempDir("resources/META-INF/plugin.xml")
    val result = readAction { FileDocumentManager.getInstance().getDocument(pluginXml)!!.text }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.frontend\"/>"))
    assertTrue(getModuleDependencyNames().contains("intellij.platform.frontend"))
  }

  @Test
  fun testMakeModuleMonolithOnlyFixForFrontendApiInBackendModule(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
          <module name="intellij.platform.backend"/>
          <plugin id="com.jetbrains.remoteDevelopment"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "BackendService.kt", """
      package com.example.backend

      import com.intellij.openapi.wm.ToolWindowFactory

      class BackendService {
        fun testFrontendApi() {
          class MyToolWindow: <caret>ToolWindowFactory {}
        }
      }
    """.trimIndent()
    )
    addCurrentModuleDependencies("intellij.platform.backend", "com.jetbrains.remoteDevelopment")

    val intention = myFixture.findSingleIntention("Make module 'light_idea_test_case' work in 'Monolith' only")
    myFixture.launchAction(intention)

    val pluginXml = myFixture.findFileInTempDir("resources/META-INF/plugin.xml")
    val result = readAction { FileDocumentManager.getInstance().getDocument(pluginXml)!!.text }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.monolith\"/>"))
    assertFalse(result.contains("intellij.platform.backend"))
    assertTrue(result.contains("<plugin id=\"com.jetbrains.remoteDevelopment\"/>"))
    assertTrue(getModuleDependencyNames().contains("intellij.platform.monolith"))
    assertFalse(getModuleDependencyNames().contains("intellij.platform.backend"))
    myFixture.checkHighlighting()
  }

  @Test
  fun testMakeModuleMonolithOnlyFixForBackendApiInFrontendModule(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
          <plugin id="com.intellij.jetbrains.client"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendService.kt", """
      package com.example.frontend

      import com.intellij.openapi.vfs.VirtualFileManager

      class FrontendService {
        fun testBackendApi() {
          <caret>VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )
    addCurrentModuleDependencies("intellij.platform.frontend", "com.intellij.jetbrains.client")

    val intention = myFixture.findSingleIntention("Make module 'light_idea_test_case' work in 'Monolith' only")
    myFixture.launchAction(intention)

    val pluginXml = myFixture.findFileInTempDir("resources/META-INF/plugin.xml")
    val result = readAction { FileDocumentManager.getInstance().getDocument(pluginXml)!!.text }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertTrue(result.contains("<module name=\"intellij.platform.monolith\"/>"))
    assertFalse(result.contains("intellij.platform.frontend"))
    assertTrue(result.contains("<plugin id=\"com.intellij.jetbrains.client\"/>"))
    assertTrue(getModuleDependencyNames().contains("intellij.platform.monolith"))
    assertFalse(getModuleDependencyNames().contains("intellij.platform.frontend"))
    myFixture.checkHighlighting()
  }

  @Test
  fun testMakeModuleHaveOnlyBackendDependenciesFix(): Unit = timeoutRunBlocking(timeout = 2.minutes) {
    configurePluginXml(
      """
      <idea-plugin>
        <dependencies>
          <module name="intellij.platform.core"/>
          <module name="intellij.platform.frontend"/>
          <module name="intellij.platform.rpc"/>
        </dependencies>
      </idea-plugin>
    """.trimIndent()
    )

    myFixture.configureByText(
      "FrontendService.kt", """
      package com.example.frontend

      import com.intellij.openapi.vfs.VirtualFileManager

      class FrontendService {
        fun doStuff() {
          <caret>VirtualFileManager.getInstance()
        }
      }
    """.trimIndent()
    )
    addCurrentModuleDependencies("intellij.platform.frontend")

    val intention = myFixture.findSingleIntention("Make module 'light_idea_test_case' work in 'Backend' only")
    launchActionAndWait(intention) {
      !getModuleDependencyNames().contains("intellij.platform.frontend")
    }

    val pluginXml = myFixture.findFileInTempDir("resources/META-INF/plugin.xml")
    val result = readAction { FileDocumentManager.getInstance().getDocument(pluginXml)!!.text }
    assertTrue(result.contains("<module name=\"intellij.platform.core\"/>"))
    assertFalse(result.contains("intellij.platform.frontend"))
    assertFalse(getModuleDependencyNames().contains("intellij.platform.frontend"))
  }

  private fun getModuleDependencyNames(): Set<String> {
    return ModuleRootManager.getInstance(myFixture.module).orderEntries.filterIsInstance<ModuleOrderEntry>().map { it.moduleName }.toSet()
  }

  private fun addCurrentModuleDependencies(vararg dependencyNames: String) {
    ModuleRootModificationUtil.updateModel(myFixture.module) { model ->
      for (dependencyName in dependencyNames) {
        if (model.orderEntries.filterIsInstance<ModuleOrderEntry>().none { it.moduleName == dependencyName }) {
          model.addInvalidModuleEntry(dependencyName)
        }
      }
    }
  }

  private fun launchActionAndWait(intention: IntentionAction, condition: () -> Boolean) {
    myFixture.launchAction(intention)
    timeoutRunBlocking {
      waitUntil("Quick fix was not applied", 5.seconds) { condition() }
    }
  }
}

private const val LIGHT_BACKEND_HINT: String =
  "The module depends on intellij.platform.backend.baseline, so it also loads in JetBrains Light. " +
  "An API is allowed in such a module only when its entry in ApiRestrictions.json5 lists lightBackend. " +
  "An API that reads or registers an IDE index never lists it."

private const val BACKEND_BASELINE_REASONING: String =
  "Backend baseline dependency 'intellij.platform.backend.baseline' from descriptor 'plugin.xml' in module 'light_idea_test_case'"
