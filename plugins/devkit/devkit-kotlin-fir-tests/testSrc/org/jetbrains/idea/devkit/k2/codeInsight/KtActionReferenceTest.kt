// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.devkit.k2.codeInsight

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementPresentation
import com.intellij.codeInspection.LocalInspectionEP
import com.intellij.execution.executors.DefaultRunExecutor
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.fileEditor.impl.EditorEmptyTextPainter
import com.intellij.openapi.options.Scheme
import com.intellij.testFramework.ExpectedHighlightingData
import com.intellij.testFramework.TestDataPath
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.CodeInsightTestFixture
import com.intellij.testFramework.javaModuleCodeInsightFixture
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.components.JBList
import com.intellij.util.PathUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.assertj.core.api.Assertions.assertThat
import org.jetbrains.idea.devkit.inspections.UnresolvedPluginConfigReferenceInspection
import org.jetbrains.idea.devkit.kotlin.DevkitKtTestsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestDataPath("\$CONTENT_ROOT/testData/codeInsight/actionReference")
@TestApplication
class KtActionReferenceTest {

  private val myFixture by javaModuleCodeInsightFixture(
    PathManager.getHomePath() + DevkitKtTestsUtil.TESTDATA_PATH + "codeInsight/actionReference"
  ) { moduleBuilder ->
    moduleBuilder.addLibrary("platform-core", PathUtil.getJarPathForClass(Scheme::class.java))
    moduleBuilder.addLibrary("platform-ide", PathUtil.getJarPathForClass(JBList::class.java))
    moduleBuilder.addLibrary("platform-impl", PathUtil.getJarPathForClass(EditorEmptyTextPainter::class.java))
    moduleBuilder.addLibrary("platform-editor", PathUtil.getJarPathForClass(ActionManager::class.java))
    moduleBuilder.addLibrary("execution", PathUtil.getJarPathForClass(DefaultRunExecutor::class.java))
    moduleBuilder.addLibrary("platform-resources", PathManager.getResourceRoot(LocalInspectionEP::class.java, "/intellij.platform.resources.xml")!!)
    moduleBuilder.addLibrary("platform-impl-resources", PathManager.getResourceRoot(EditorEmptyTextPainter::class.java, "/idea/PlatformActions.xml")!!)
    moduleBuilder.addLibrary("lang-impl-resources", PathManager.getResourceRoot(EditorEmptyTextPainter::class.java, "/intellij.platform.lang.impl.actions.xml")!!)
    moduleBuilder.addLibrary("testFramework", PathUtil.getJarPathForClass(CodeInsightTestFixture::class.java))
  }

  private fun pluginXmlActions(actionsText: String): String {
    return """
      <idea-plugin>
        <actions>
        ${actionsText.trimIndent()}
        </actions>
      </idea-plugin>  
    """
  }

  @Test
  fun testResolveDuplicateActionId() {
    val pluginXmlActions = pluginXmlActions("""
      <action id="myAction"/>
    """.trimIndent())
    val text = """
      fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
      
         actionManager.getAction("my<caret>Action")
      
      }
    """.trimIndent()
    myFixture.createFile("plugin.xml", pluginXmlActions)
    myFixture.createFile("anotherPlugin.xml", pluginXmlActions)
    myFixture.configureByText("Caller.kt", text)
    myFixture.enableInspections(UnresolvedPluginConfigReferenceInspection::class.java)
    myFixture.testHighlighting()
  }

  @Test
  fun testResolveLibraryActionId() {
    val pluginXmlActions = pluginXmlActions("""
      <action id="myAction"/>
    """.trimIndent())
    val text = """
      fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
      
         actionManager.getAction("$DLR{"\$DLR"}Undo")
         actionManager.getAction("Find")
         actionManager.getAction("<error>Unknown1</error>")
      
      }
    """.trimIndent()
    myFixture.createFile("plugin.xml", pluginXmlActions)
    myFixture.createFile("anotherPlugin.xml", pluginXmlActions)
    myFixture.configureByText("Caller.kt", text)
    myFixture.enableInspections(UnresolvedPluginConfigReferenceInspection::class.java)
    myFixture.testHighlighting()
  }

  @Test
  fun testRenameAction(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.createFile("plugin.xml", pluginXmlActions("""
                <group id="myGroup"></group>
                <action id="myAction" class="foo.bar.BarAction"></action>
                """
      ));
      myFixture.configureByText("Caller.kt", """
        fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
        
           actionManager.getAction("my<caret>Action")
        
        }
      """.trimIndent())
      myFixture.renameElementAtCaret("myActionRenamed")
      myFixture.checkResult("plugin.xml", pluginXmlActions("""
                <group id="myGroup"></group>
                <action id="myActionRenamed" class="foo.bar.BarAction"></action>
                """
      ), true)
    }
  }

  @Test
  fun testCompletion(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.createFile("plugin.xml", pluginXmlActions("""
                <group id="myGroup"></group>
                <action id="myAction" class="foo.bar.BarAction"></action>
                <action class="foo.bar.myActionWithoutExplicitId"/>
                """
      ));
      myFixture.configureByText("Caller.kt", """
        fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
        
           actionManager.getAction("my<caret>")
        
        }
      """.trimIndent())
      assertThat(myFixture.getCompletionVariants("Caller.kt").orEmpty()).containsExactlyInAnyOrder("myAction", "myGroup", "myActionWithoutExplicitId")
    }
  }

  @Test
  @Suppress("DEPRECATION")
  fun testActionReferenceHighlighting() {
    myFixture.enableInspections(UnresolvedPluginConfigReferenceInspection::class.java)
    myFixture.createFile("plugin.xml", pluginXmlActions("""
            <group id="myGroup"></group>
            <action id="myAction" class="foo.bar.BarAction"></action>
            """
    ))
    myFixture.addClass("""
      package java.awt.event;
      public class KeyEvent {}
    """.trimIndent())

    ExpectedHighlightingData.expectedDuplicatedHighlighting {
      // missed a number of different dependencies which are hidden by the same key
      myFixture.testHighlighting("ActionReferenceHighlighting.kt")
    }
  }

  @Test
  fun testActionReferenceToolWindowHighlighting() {
    myFixture.enableInspections(UnresolvedPluginConfigReferenceInspection::class.java)
    configureToolWindowTest()

    myFixture.testHighlighting("ActionReferenceToolWindowHighlighting.kt")
  }

  @Test
  fun testActionReferenceToolWindowCompletion(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      configureToolWindowTest()
      myFixture.configureByText("Caller.kt", """
        fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
          actionManager.getAction("ActivateT<caret>")
        }
      """.trimIndent())

      assertThat(myFixture.getCompletionVariants("Caller.kt").orEmpty()).contains(
        "ActivateToolWindowIdToolWindow", "ActivateToolWindowIdWithSpacesToolWindow",
        "ActivateToolWindowIdFromConstantsToolWindow",
        "ActivateToolWindowIdFromConstantsWithSpacesToolWindow",
        "ActivateToolWindowIdFromConstants_DeprecatedToolWindow",
      )

      val extension = getLookupElementPresentation("ActivateToolWindowIdToolWindow")
      assertTrue(extension.isItemTextBold)
      assertEquals("FactoryClass", extension.typeText)

      val deprecated = getLookupElementPresentation("ActivateToolWindowIdFromConstants_DeprecatedToolWindow")
      assertTrue(deprecated.isStrikeout)
      assertEquals("com.intellij.openapi.wm.ToolWindowId#DEPRECATED", deprecated.typeText)
    }
  }

  private fun configureToolWindowTest() {
    myFixture.copyFileToProject("actionReferenceToolWindowHighlighting.xml")
    myFixture.addClass("""
        package com.intellij.openapi.wm;
        interface ToolWindowId {
          String FAVORITES = "ToolWindowIdFromConstants";
          String WITH_SPACES = "Tool Window Id From Constants With Spaces";
          @Deprecated
          String DEPRECATED = "ToolWindowIdFromConstants_Deprecated";        
        }
      """.trimIndent())
  }

  @Test
  fun testRenameGroup(): Unit = timeoutRunBlocking {
    withContext(Dispatchers.EDT) {
      myFixture.createFile("plugin.xml", pluginXmlActions("""
                <group id="myGroup"></group>
                <action id="myAction" class="foo.bar.BarAction"></action>
                """
      ));
      myFixture.configureByText("Caller.kt", """
        fun usage(actionManager: com.intellij.openapi.actionSystem.ActionManager){
        
           actionManager.getAction("my<caret>Group")
        
        }
      """.trimIndent())
      myFixture.renameElementAtCaret("myGroupRenamed")
      myFixture.checkResult("plugin.xml", pluginXmlActions("""
                <group id="myGroupRenamed"></group>
                <action id="myAction" class="foo.bar.BarAction"></action>
                """
      ), true)
    }
  }

  private val DLR = '$'.toString()

  private fun getLookupElementPresentation(lookupString: String): LookupElementPresentation {
    val lookupElement: LookupElement? = myFixture.getLookupElements()!!.find({ element: LookupElement -> element.getLookupString() == lookupString })
    assertNotNull(lookupElement, lookupString)
    return LookupElementPresentation.renderElement(lookupElement)
  }
}
