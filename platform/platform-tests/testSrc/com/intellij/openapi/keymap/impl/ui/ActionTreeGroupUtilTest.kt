// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("DEPRECATION")

package com.intellij.openapi.keymap.impl.ui

import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.openapi.actionSystem.ActionStub
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.ActionManagerEx
import com.intellij.openapi.actionSystem.ex.QuickList
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.keymap.KeyMapBundle
import com.intellij.platform.pluginSystem.parser.impl.PluginDescriptorBuilder
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.RunInEdt
import com.intellij.testFramework.junit5.RunMethodInEdt
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.runInEdtAndWait
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.function.Supplier
import javax.swing.SwingUtilities

@RunInEdt(allMethods = false)
@TestApplication
internal class ActionTreeGroupUtilTest {
  @Test
  @RunMethodInEdt(writeIntent = RunMethodInEdt.WriteIntentMode.True)
  fun `create main group skips unexpected other-group children`() {
    val actionManager = ActionManagerEx.getInstanceEx()
    val originalOtherGroup = actionManager.getAction(OTHER_KEYMAP_GROUP_ID) as? DefaultActionGroup
                             ?: error("$OTHER_KEYMAP_GROUP_ID is not a DefaultActionGroup")
    val replacementOtherGroup = DefaultActionGroup()
    val alphaGroup = DefaultActionGroup(OTHER_GROUP_ALPHA_NAME, true)
    val omegaGroup = DefaultActionGroup(OTHER_GROUP_OMEGA_NAME, true)
    val alphaAction = TestAction("alpha action")
    val omegaAction = TestAction("omega action")
    val plainAction = TestAction("plain action")
    val loggedErrors = ArrayList<String>()

    try {
      actionManager.unregisterAction(OTHER_KEYMAP_GROUP_ID)
      actionManager.registerAction(OTHER_KEYMAP_GROUP_ID, replacementOtherGroup)
      actionManager.registerAction(OTHER_GROUP_ALPHA_ID, alphaGroup)
      actionManager.registerAction(OTHER_GROUP_ALPHA_ACTION_ID, alphaAction)
      actionManager.registerAction(OTHER_GROUP_OMEGA_ID, omegaGroup)
      actionManager.registerAction(OTHER_GROUP_OMEGA_ACTION_ID, omegaAction)
      actionManager.registerAction(OTHER_GROUP_PLAIN_ACTION_ID, plainAction)
      alphaGroup.add(alphaAction)
      omegaGroup.add(omegaAction)
      replacementOtherGroup.add(alphaGroup)
      replacementOtherGroup.add(plainAction)
      replacementOtherGroup.add(omegaGroup)

      LoggedErrorProcessor.executeWith(object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<out String?>, t: Throwable?): Set<Action> {
          if (category == ACTION_TREE_GROUP_UTIL_LOG_CATEGORY) {
            loggedErrors.add(message)
            return Action.NONE
          }
          return super.processError(category, message, details, t)
        }
      }).use {
        val mainGroup = ActionTreeGroupUtil.createMainGroup(null, null, emptyArray<QuickList>())
        val otherGroup = requireNotNull(findGroup(mainGroup, KeyMapBundle.message("other.group.title")))
        assertThat(otherGroup.children.indexOf(OTHER_GROUP_PLAIN_ACTION_ID)).isEqualTo(1)
      }

      assertThat(loggedErrors).hasSize(1)
      assertThat(loggedErrors.single())
        .contains("Unexpected non-group children")
        .contains(OTHER_GROUP_PLAIN_ACTION_ID)
        .contains(String::class.java.name)
    }
    finally {
      replacementOtherGroup.remove(alphaGroup)
      replacementOtherGroup.remove(plainAction)
      replacementOtherGroup.remove(omegaGroup)
      unregisterIfPresent(actionManager, OTHER_GROUP_ALPHA_ACTION_ID)
      unregisterIfPresent(actionManager, OTHER_GROUP_ALPHA_ID)
      unregisterIfPresent(actionManager, OTHER_GROUP_OMEGA_ACTION_ID)
      unregisterIfPresent(actionManager, OTHER_GROUP_OMEGA_ID)
      unregisterIfPresent(actionManager, OTHER_GROUP_PLAIN_ACTION_ID)
      if (actionManager.getAction(OTHER_KEYMAP_GROUP_ID) === replacementOtherGroup) {
        actionManager.unregisterAction(OTHER_KEYMAP_GROUP_ID)
      }
      if (actionManager.getAction(OTHER_KEYMAP_GROUP_ID) == null) {
        actionManager.registerAction(OTHER_KEYMAP_GROUP_ID, originalOtherGroup)
      }
    }
  }

  @Test
  @RunMethodInEdt(writeIntent = RunMethodInEdt.WriteIntentMode.True)
  fun `getTextToCompare uses action id for empty text consistently`() {
    val actionManager = ActionManagerEx.getInstanceEx()
    actionManager.registerAction(EMPTY_TEXT_ACTION_ID, TestAction(""))

    try {
      assertThat(ActionsTreeUtil.getTextToCompare(EMPTY_TEXT_ACTION_ID)).isEqualTo(EMPTY_TEXT_ACTION_ID)
      assertThat(ActionsTreeUtil.getTextToCompare(EMPTY_TEXT_ACTION_ID)).isEqualTo(EMPTY_TEXT_ACTION_ID)
    }
    finally {
      unregisterIfPresent(actionManager, EMPTY_TEXT_ACTION_ID)
    }
  }

  @Test
  @RunMethodInEdt(writeIntent = RunMethodInEdt.WriteIntentMode.True)
  fun `create main group sorts actions whose text changes on each read`() {
    val actionManager = ActionManagerEx.getInstanceEx()
    val textReadsById = (0 until 300).associate { index ->
      "$UNSTABLE_SORT_ACTION_PREFIX$index" to AtomicInteger()
    }

    try {
      for ((actionId, textReads) in textReadsById) {
        actionManager.registerAction(actionId, DynamicTextAction(Supplier { "text-${textReads.incrementAndGet()}" }))
      }

      val mainGroup = ActionTreeGroupUtil.createMainGroup(null, null, emptyArray<QuickList>())
      val otherGroup = requireNotNull(findGroup(mainGroup, KeyMapBundle.message("other.group.title")))
      assertThat(otherGroup.children).containsAll(textReadsById.keys)
    }
    finally {
      for (actionId in textReadsById.keys) {
        unregisterIfPresent(actionManager, actionId)
      }
    }
  }

  @Test
  @RunMethodInEdt(writeIntent = RunMethodInEdt.WriteIntentMode.True)
  fun `create main group instantiates stubs without text`() {
    val actionManager = ActionManagerEx.getInstanceEx()
    val actionStub = ActionStub(
      ConstructorTextAction::class.java.name,
      CONSTRUCTOR_TEXT_ACTION_ID,
      createPluginDescriptor(),
      null,
      null,
    ) { Presentation.newTemplatePresentation() }

    actionManager.registerAction(CONSTRUCTOR_TEXT_ACTION_ID, actionStub)
    try {
      assertThat(actionManager.getActionOrStub(CONSTRUCTOR_TEXT_ACTION_ID)).isSameAs(actionStub)
      assertThat(ActionsTreeUtil.getStubIdsToInstantiate()).contains(CONSTRUCTOR_TEXT_ACTION_ID)

      val mainGroup = ActionTreeGroupUtil.createMainGroup(null, null, emptyArray<QuickList>())
      val otherGroup = requireNotNull(findGroup(mainGroup, KeyMapBundle.message("other.group.title")))
      val action = actionManager.getAction(CONSTRUCTOR_TEXT_ACTION_ID)

      assertThat(otherGroup.children).contains(CONSTRUCTOR_TEXT_ACTION_ID)
      assertThat(action).isInstanceOf(ConstructorTextAction::class.java)
      assertThat(action!!.templatePresentation.text).isEqualTo(CONSTRUCTOR_TEXT)
      assertThat((action as ConstructorTextAction).createdOnEdt).isFalse()
    }
    finally {
      unregisterIfPresent(actionManager, CONSTRUCTOR_TEXT_ACTION_ID)
    }
  }

  @Test
  fun `instantiate stubs without text runs on a background thread`() {
    val actionManager = ActionManagerEx.getInstanceEx()
    val actionStub = ActionStub(
      ConstructorTextAction::class.java.name,
      BACKGROUND_CONSTRUCTOR_TEXT_ACTION_ID,
      createPluginDescriptor(),
      null,
      null,
    ) { Presentation.newTemplatePresentation() }
    val application = ApplicationManager.getApplication()

    runInEdtAndWait {
      actionManager.registerAction(BACKGROUND_CONSTRUCTOR_TEXT_ACTION_ID, actionStub)
    }
    try {
      val future = application.executeOnPooledThread(Callable {
        ActionTreeGroupUtil.instantiateStubsWithoutText()
        actionManager.getActionOrStub(BACKGROUND_CONSTRUCTOR_TEXT_ACTION_ID)
      })
      val action = future.get(30, TimeUnit.SECONDS)

      assertThat(action).isInstanceOf(ConstructorTextAction::class.java)
      assertThat(action!!.templatePresentation.text).isEqualTo(CONSTRUCTOR_TEXT)
      assertThat((action as ConstructorTextAction).createdOnEdt).isFalse()
    }
    finally {
      runInEdtAndWait {
        unregisterIfPresent(actionManager, BACKGROUND_CONSTRUCTOR_TEXT_ACTION_ID)
      }
    }
  }

  private fun findGroup(parent: Group, groupName: String): Group? {
    for (child in parent.children) {
      if (child is Group && child.name == groupName) {
        return child
      }
    }
    return null
  }

  private fun unregisterIfPresent(actionManager: ActionManagerEx, actionId: String) {
    if (actionManager.getAction(actionId) != null) {
      actionManager.unregisterAction(actionId)
    }
  }

  private class TestAction(text: String) : AnAction(text) {
    override fun actionPerformed(e: AnActionEvent) {
    }
  }

  private class DynamicTextAction(text: Supplier<String>) : AnAction(text) {
    override fun actionPerformed(e: AnActionEvent) {
    }
  }

  private class ConstructorTextAction : AnAction(CONSTRUCTOR_TEXT) {
    val createdOnEdt: Boolean = SwingUtilities.isEventDispatchThread()

    override fun actionPerformed(e: AnActionEvent) {
    }
  }

  private fun createPluginDescriptor(): PluginMainDescriptor {
    val builder = PluginDescriptorBuilder.builder()
    builder.id = TEST_PLUGIN_ID
    return PluginMainDescriptor(raw = builder.build(), pluginPath = Path.of(TEST_PLUGIN_ID), isBundled = true)
  }

  companion object {
    private const val ACTION_TREE_GROUP_UTIL_LOG_CATEGORY = "#com.intellij.openapi.keymap.impl.ui.ActionTreeGroupUtil"
    private const val OTHER_KEYMAP_GROUP_ID = "Other.KeymapGroup"
    private const val OTHER_GROUP_ALPHA_ID = "DummyOtherGroupAlpha"
    private const val OTHER_GROUP_ALPHA_ACTION_ID = "DummyOtherGroupAlphaAction"
    private const val OTHER_GROUP_ALPHA_NAME = "AAA Dummy Other Group"
    private const val OTHER_GROUP_OMEGA_ID = "DummyOtherGroupOmega"
    private const val OTHER_GROUP_OMEGA_ACTION_ID = "DummyOtherGroupOmegaAction"
    private const val OTHER_GROUP_OMEGA_NAME = "ZZZ Dummy Other Group"
    private const val OTHER_GROUP_PLAIN_ACTION_ID = "DummyOtherPlainAction"
    private const val EMPTY_TEXT_ACTION_ID = "DummyEmptyTextActionForSort"
    private const val UNSTABLE_SORT_ACTION_PREFIX = "DummyUnstableSortAction"
    private const val CONSTRUCTOR_TEXT_ACTION_ID = "DummyConstructorTextAction"
    private const val BACKGROUND_CONSTRUCTOR_TEXT_ACTION_ID = "DummyBackgroundConstructorTextAction"
    private const val CONSTRUCTOR_TEXT = "Text set in action constructor"
    private const val TEST_PLUGIN_ID = "com.intellij.keymap.ActionTreeGroupUtilTest"
  }
}
