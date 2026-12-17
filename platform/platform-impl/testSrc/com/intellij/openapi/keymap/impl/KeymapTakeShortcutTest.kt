// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.keymap.impl

import com.intellij.configurationStore.SchemeDataHolder
import com.intellij.ide.plugins.IdeaPluginDescriptor
import com.intellij.ide.plugins.IdeaPluginDescriptorImpl
import com.intellij.ide.plugins.PluginMainDescriptor
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.KeyboardGestureAction
import com.intellij.openapi.actionSystem.KeyboardModifierGestureShortcut
import com.intellij.openapi.actionSystem.KeyboardShortcut
import com.intellij.openapi.actionSystem.Shortcut
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl
import com.intellij.openapi.actionSystem.impl.AddShortcutOperation
import com.intellij.openapi.actionSystem.impl.KeymapShortcutOperation
import com.intellij.openapi.actionSystem.impl.RemoveAllShortcutsOperation
import com.intellij.openapi.actionSystem.impl.RemoveShortcutOperation
import com.intellij.openapi.actionSystem.impl.TakeShortcutOperation
import com.intellij.openapi.actionSystem.impl.processKeyboardGestureShortcutNode
import com.intellij.openapi.actionSystem.impl.processKeyboardShortcutNode
import com.intellij.openapi.actionSystem.impl.processMouseShortcutNode
import com.intellij.openapi.keymap.Keymap
import com.intellij.openapi.keymap.KeymapManager
import com.intellij.openapi.keymap.KeymapUtil
import com.intellij.openapi.keymap.ex.KeymapManagerEx
import com.intellij.openapi.util.JDOMUtil
import com.intellij.platform.pluginSystem.parser.impl.PluginDescriptorBuilder
import com.intellij.platform.pluginSystem.parser.impl.elements.ActionElement.ActionDescriptorAction
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.ui.KeyStrokeAdapter
import com.intellij.util.xml.dom.XmlElement
import org.assertj.core.api.Assertions.assertThat
import org.jdom.Element
import org.junit.jupiter.api.Test
import java.lang.reflect.Proxy
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@Suppress("UnresolvedPluginConfigReference")
@TestApplication
internal class KeymapTakeShortcutTest {
  @Test
  fun `xml parsing emits take operation for keyboard gesture and mouse shortcuts unless removed`() {
    val operations = HashMap<String, MutableList<KeymapShortcutOperation>>()
    val module = dummyPluginDescriptor()

    processKeyboardShortcutNode(
      element = XmlElement(
        name = "keyboard-shortcut",
        attributes = mapOf("keymap" to "\$default", "first-keystroke" to "control BACK_SLASH", "take-from" to "Prev.Key"),
        children = emptyList(),
        content = null,
      ),
      actionId = "New.Key",
      module = module,
      keymapToOperations = operations,
    )
    processKeyboardGestureShortcutNode(
      element = XmlElement(
        name = "keyboard-gesture-shortcut",
        attributes = mapOf("keymap" to "\$default", "keystroke" to "ctrl control", "modifier" to "dblClick", "take-from" to "Prev.Gesture"),
        children = emptyList(),
        content = null,
      ),
      actionId = "New.Gesture",
      module = module,
      keymapToOperations = operations,
    )
    processMouseShortcutNode(
      element = XmlElement(
        name = "mouse-shortcut",
        attributes = mapOf("keymap" to "\$default", "keystroke" to "button2", "take-from" to "Prev.Mouse"),
        children = emptyList(),
        content = null,
      ),
      actionId = "New.Mouse",
      module = module,
      keymapToOperations = operations,
    )
    processKeyboardShortcutNode(
      element = XmlElement(
        name = "keyboard-shortcut",
        attributes = mapOf("keymap" to "Xcode", "first-keystroke" to "meta BACK_SLASH", "remove" to "true", "take-from" to "Prev.Key"),
        children = emptyList(),
        content = null,
      ),
      actionId = "New.Key",
      module = module,
      keymapToOperations = operations,
    )
    processKeyboardShortcutNode(
      element = XmlElement(
        name = "keyboard-shortcut",
        attributes = mapOf("keymap" to "\$default", "first-keystroke" to "alt 3", "take-from" to "Self.Action"),
        children = emptyList(),
        content = null,
      ),
      actionId = "Self.Action",
      module = module,
      keymapToOperations = operations,
    )

    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val doubleCtrl = KeyboardModifierGestureShortcut.newInstance(
      KeyboardGestureAction.ModifierType.dblClick,
      KeyStrokeAdapter.getKeyStroke("ctrl control")!!,
    )
    val button2 = KeymapUtil.parseMouseShortcut("button2")
    val alt3 = keyboardShortcut("alt 3")

    assertThat(operations["\$default"]).containsExactly(
      AddShortcutOperation("New.Key", ctrlBackslash),
      TakeShortcutOperation("New.Key", "Prev.Key", ctrlBackslash),
      AddShortcutOperation("New.Gesture", doubleCtrl),
      TakeShortcutOperation("New.Gesture", "Prev.Gesture", doubleCtrl),
      AddShortcutOperation("New.Mouse", button2),
      TakeShortcutOperation("New.Mouse", "Prev.Mouse", button2),
      AddShortcutOperation("Self.Action", alt3),
    )
    assertThat(operations["Xcode"]).containsExactly(
      RemoveShortcutOperation("New.Key", keyboardShortcut("meta BACK_SLASH")),
    )
  }

  @Test
  fun `take from does not depend on plugin load order`() {
    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val takerFirstOps = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
      ),
    )
    val previousFirstOps = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
      ),
    )

    for (ops in listOf(takerFirstOps, previousFirstOps)) {
      val defaultKeymap = createBundledKeymap(name = "\$default", xml = "<keymap name=\"\$default\" version=\"1\"/>")
      initKeymap(defaultKeymap, ops)

      assertThat(defaultKeymap.getShortcuts("Air.Prompt")).containsExactly(ctrlBackslash)
      assertThat(defaultKeymap.getShortcuts("AIA.Prompt")).isEmpty()
    }
  }

  @Test
  fun `three-level bundled keymap chain overriding previous action still loses taken shortcut`() {
    val alt2 = keyboardShortcut("alt 2")
    val ctrlW = keyboardShortcut("control W")
    val defaultKeymap = createBundledKeymap(
      name = "\$default",
      xml = """
        <keymap name="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
    )
    val vsKeymap = createBundledKeymap(
      name = "Visual Studio",
      xml = """
        <keymap name="Visual Studio" parent="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
            <keyboard-shortcut first-keystroke="control W"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap),
    )
    val vs2022 = createBundledKeymap(
      name = "Visual Studio 2022",
      xml = """
        <keymap name="Visual Studio 2022" parent="Visual Studio" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap, "Visual Studio" to vsKeymap),
    )
    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("Activateair.threadsToolWindow", alt2),
        TakeShortcutOperation("Activateair.threadsToolWindow", "ActivateBookmarksToolWindow", alt2),
      ),
    )

    initKeymap(defaultKeymap, ops)
    initKeymap(vsKeymap, ops)
    initKeymap(vs2022, ops)

    assertThat(vsKeymap.getShortcuts("Activateair.threadsToolWindow")).containsExactly(alt2)
    assertThat(vsKeymap.getShortcuts("ActivateBookmarksToolWindow")).containsExactly(ctrlW)
    assertThat(vs2022.getShortcuts("Activateair.threadsToolWindow")).containsExactly(alt2)
    assertThat(vs2022.getShortcuts("ActivateBookmarksToolWindow")).isEmpty()
  }

  @Test
  fun `macOS default keymap converts inherited take shortcut and handles replace-all`() {
    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val metaBackslash = keyboardShortcut("meta BACK_SLASH")
    val alt2 = keyboardShortcut("alt 2")
    val meta2 = keyboardShortcut("meta 2")

    val defaultKeymap = createBundledKeymap(
      name = "\$default",
      xml = """
        <keymap name="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
    )
    val macKeymap = createMacBundledKeymap(
      name = "Mac OS X 10.5+",
      xml = """
        <keymap name="Mac OS X 10.5+" parent="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="meta 2"/>
          </action>
          <action id="AIA.Prompt">
            <keyboard-shortcut first-keystroke="meta BACK_SLASH"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap),
    )

    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("Activateair.threadsToolWindow", alt2),
        TakeShortcutOperation("Activateair.threadsToolWindow", "ActivateBookmarksToolWindow", alt2),
      ),
      "Mac OS X 10.5+" to listOf(
        RemoveAllShortcutsOperation("Activateair.threadsToolWindow"),
        AddShortcutOperation("Activateair.threadsToolWindow", meta2),
        TakeShortcutOperation("Activateair.threadsToolWindow", "ActivateBookmarksToolWindow", meta2),
      ),
    )

    initKeymap(defaultKeymap, ops)
    initKeymap(macKeymap, ops)

    assertThat(macKeymap.getShortcuts("Air.Prompt")).containsExactly(metaBackslash)
    assertThat(macKeymap.getShortcuts("AIA.Prompt")).isEmpty()
    assertThat(macKeymap.getShortcuts("Activateair.threadsToolWindow")).containsExactly(meta2)
    assertThat(macKeymap.getShortcuts("ActivateBookmarksToolWindow")).isEmpty()
  }

  @Test
  fun `remove true in child keymap cancels inherited takeover`() {
    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val metaBackslash = keyboardShortcut("meta BACK_SLASH")

    val defaultKeymap = createBundledKeymap(name = "\$default", xml = "<keymap name=\"\$default\" version=\"1\"/>")
    val macKeymap = createMacBundledKeymap(
      name = "Mac OS X 10.5+",
      xml = "<keymap name=\"Mac OS X 10.5+\" parent=\"\$default\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap),
    )
    val xcodeKeymap = createBundledKeymap(
      name = "Xcode",
      xml = "<keymap name=\"Xcode\" parent=\"Mac OS X 10.5+\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap, "Mac OS X 10.5+" to macKeymap),
    )

    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
      ),
      "Xcode" to listOf(
        RemoveShortcutOperation("Air.Prompt", metaBackslash),
      ),
    )

    initKeymap(defaultKeymap, ops)
    initKeymap(macKeymap, ops)
    initKeymap(xcodeKeymap, ops)

    assertThat(macKeymap.getShortcuts("Air.Prompt")).containsExactly(metaBackslash)
    assertThat(macKeymap.getShortcuts("AIA.Prompt")).isEmpty()
    assertThat(xcodeKeymap.getShortcuts("Air.Prompt")).isEmpty()
    assertThat(xcodeKeymap.getShortcuts("AIA.Prompt")).containsExactly(metaBackslash)
  }

  @Test
  fun `remove true in child keymap does not restore shortcut when previous action also removed it`() {
    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val metaBackslash = keyboardShortcut("meta BACK_SLASH")

    val defaultKeymap = createBundledKeymap(name = "\$default", xml = "<keymap name=\"\$default\" version=\"1\"/>")
    val macKeymap = createMacBundledKeymap(
      name = "Mac OS X 10.5+",
      xml = "<keymap name=\"Mac OS X 10.5+\" parent=\"\$default\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap),
    )
    val xcodeKeymap = createBundledKeymap(
      name = "Xcode",
      xml = "<keymap name=\"Xcode\" parent=\"Mac OS X 10.5+\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap, "Mac OS X 10.5+" to macKeymap),
    )

    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
      ),
      "Xcode" to listOf(
        RemoveShortcutOperation("Air.Prompt", metaBackslash),
        RemoveShortcutOperation("AIA.Prompt", metaBackslash),
      ),
    )

    initKeymap(defaultKeymap, ops)
    initKeymap(macKeymap, ops)
    initKeymap(xcodeKeymap, ops)

    assertThat(xcodeKeymap.getShortcuts("Air.Prompt")).isEmpty()
    assertThat(xcodeKeymap.getShortcuts("AIA.Prompt")).isEmpty()
  }

  @Test
  fun `editable user keymap inherits takeover by default and preserves user revert`() {
    val alt2 = keyboardShortcut("alt 2")
    val defaultKeymap = createBundledKeymap(
      name = "\$default",
      xml = """
        <keymap name="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
    )
    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("Activateair.threadsToolWindow", alt2),
        TakeShortcutOperation("Activateair.threadsToolWindow", "ActivateBookmarksToolWindow", alt2),
      ),
    )
    initKeymap(defaultKeymap, ops)

    val untouchedUserKeymap = createEditableKeymap(
      name = "Default copy",
      xml = "<keymap name=\"Default copy\" parent=\"\$default\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap),
    )
    initKeymap(untouchedUserKeymap, ops)
    assertThat(untouchedUserKeymap.getShortcuts("Activateair.threadsToolWindow")).containsExactly(alt2)
    assertThat(untouchedUserKeymap.getShortcuts("ActivateBookmarksToolWindow")).isEmpty()

    val revertedUserKeymap = createEditableKeymap(
      name = "Default reverted",
      xml = """
        <keymap name="Default reverted" parent="${'$'}default" version="1">
          <action id="Activateair.threadsToolWindow"/>
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap),
    )
    initKeymap(revertedUserKeymap, ops)
    assertThat(revertedUserKeymap.getShortcuts("Activateair.threadsToolWindow")).isEmpty()
    assertThat(revertedUserKeymap.getShortcuts("ActivateBookmarksToolWindow")).containsExactly(alt2)

    val manualBothUserKeymap = createEditableKeymap(
      name = "Default both",
      xml = """
        <keymap name="Default both" parent="${'$'}default" version="1">
          <action id="ActivateBookmarksToolWindow">
            <keyboard-shortcut first-keystroke="alt 2"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap),
    )
    initKeymap(manualBothUserKeymap, ops)
    assertThat(manualBothUserKeymap.getShortcuts("Activateair.threadsToolWindow")).containsExactly(alt2)
    assertThat(manualBothUserKeymap.getShortcuts("ActivateBookmarksToolWindow")).containsExactly(alt2)
  }

  @Test
  fun `intermediate ancestor removal of previous action is not restored by child remove=true`() {
    val ctrlBackslash = keyboardShortcut("control BACK_SLASH")
    val metaBackslash = keyboardShortcut("meta BACK_SLASH")

    val defaultKeymap = createBundledKeymap(name = "\$default", xml = "<keymap name=\"\$default\" version=\"1\"/>")
    val macKeymap = createMacBundledKeymap(
      name = "Mac OS X 10.5+",
      xml = "<keymap name=\"Mac OS X 10.5+\" parent=\"\$default\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap),
    )
    val xcodeKeymap = createBundledKeymap(
      name = "Xcode",
      xml = "<keymap name=\"Xcode\" parent=\"Mac OS X 10.5+\" version=\"1\"/>",
      parents = mapOf("\$default" to defaultKeymap, "Mac OS X 10.5+" to macKeymap),
    )

    val ops = mapOf(
      "\$default" to listOf(
        AddShortcutOperation("AIA.Prompt", ctrlBackslash),
        AddShortcutOperation("Air.Prompt", ctrlBackslash),
        TakeShortcutOperation("Air.Prompt", "AIA.Prompt", ctrlBackslash),
      ),
      "Mac OS X 10.5+" to listOf(
        RemoveShortcutOperation("AIA.Prompt", metaBackslash),
      ),
      "Xcode" to listOf(
        RemoveShortcutOperation("Air.Prompt", metaBackslash),
      ),
    )

    initKeymap(defaultKeymap, ops)
    initKeymap(macKeymap, ops)
    initKeymap(xcodeKeymap, ops)

    assertThat(xcodeKeymap.getShortcuts("Air.Prompt")).isEmpty()
    assertThat(xcodeKeymap.getShortcuts("AIA.Prompt")).isEmpty()
  }

  @Test
  fun `dynamic plugin load and unload updates initialized bundled keymaps and restores taken shortcut`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val macKeymap = keymapManager.getKeymap(KeymapManager.MAC_OS_X_10_5_PLUS_KEYMAP) as KeymapImpl

    val prevActionId = "KeymapTakeShortcutTest.dynamic.init.prev"
    val takerActionId = "KeymapTakeShortcutTest.dynamic.init.taker"
    val ctrlShortcut = keyboardShortcut("control alt shift F9")
    val metaShortcut = keyboardShortcut("meta alt shift F9")

    // Force initialization of both bundled keymaps before dynamic registration.
    defaultKeymap.getShortcuts(prevActionId)
    macKeymap.getShortcuts(prevActionId)

    val prevPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.init.prev",
      actionId = prevActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F9"),
    )
    val takerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.init.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F9", "take-from" to prevActionId),
    )

    var prevLoaded = false
    var takerLoaded = false
    try {
      actionManager.registerActions(sequenceOf(prevPlugin))
      prevLoaded = true
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(ctrlShortcut)
      assertThat(macKeymap.getShortcuts(prevActionId)).containsExactly(metaShortcut)

      actionManager.registerActions(sequenceOf(takerPlugin))
      takerLoaded = true
      assertThat(defaultKeymap.getShortcuts(takerActionId)).containsExactly(ctrlShortcut)
      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()
      assertThat(macKeymap.getShortcuts(takerActionId)).containsExactly(metaShortcut)
      assertThat(macKeymap.getShortcuts(prevActionId)).isEmpty()

      actionManager.unloadActions(takerPlugin)
      takerLoaded = false
      assertThat(defaultKeymap.getShortcuts(takerActionId)).isEmpty()
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(ctrlShortcut)
      assertThat(macKeymap.getShortcuts(takerActionId)).isEmpty()
      assertThat(macKeymap.getShortcuts(prevActionId)).containsExactly(metaShortcut)
    }
    finally {
      if (takerLoaded) actionManager.unloadActions(takerPlugin)
      if (prevLoaded) actionManager.unloadActions(prevPlugin)
    }
  }

  @Test
  fun `dynamic plugin load then unload does not leak operations into lazily initialized keymaps`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl

    val prevActionId = "KeymapTakeShortcutTest.dynamic.lazy.prev"
    val takerActionId = "KeymapTakeShortcutTest.dynamic.lazy.taker"
    val ctrlShortcut = keyboardShortcut("control alt shift F10")

    val prevPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.lazy.prev",
      actionId = prevActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F10"),
    )
    val takerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.lazy.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F10", "take-from" to prevActionId),
    )

    var prevLoaded = false
    var takerLoaded = false
    try {
      actionManager.registerActions(sequenceOf(prevPlugin))
      prevLoaded = true
      actionManager.registerActions(sequenceOf(takerPlugin))
      takerLoaded = true

      actionManager.unloadActions(takerPlugin)
      takerLoaded = false

      assertThat(actionManager.getKeymapPendingOperations("\$default"))
        .noneMatch {
          (it is AddShortcutOperation && it.actionId == takerActionId) ||
          (it is TakeShortcutOperation && it.actionId == takerActionId)
        }

      // Lazily initialize a bundled keymap after unload: it must see prevActionId's shortcut and no taker shortcut.
      val lazyChildKeymap = createBundledKeymap(
        name = "KeymapTakeShortcutTest.LazyChild",
        xml = "<keymap name=\"KeymapTakeShortcutTest.LazyChild\" parent=\"\$default\" version=\"1\"/>",
        parents = mapOf("\$default" to defaultKeymap),
      )
      assertThat(lazyChildKeymap.getShortcuts(takerActionId)).isEmpty()
      assertThat(lazyChildKeymap.getShortcuts(prevActionId)).containsExactly(ctrlShortcut)
    }
    finally {
      if (takerLoaded) actionManager.unloadActions(takerPlugin)
      if (prevLoaded) actionManager.unloadActions(prevPlugin)
    }
  }

  @Test
  fun `dynamic plugin reload without take-from does not keep stale take operation`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl

    val prevActionId = "KeymapTakeShortcutTest.dynamic.reload.prev"
    val takerActionId = "KeymapTakeShortcutTest.dynamic.reload.taker"
    val ctrlShortcut = keyboardShortcut("control alt shift F11")

    defaultKeymap.getShortcuts(prevActionId)

    val prevPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reload.prev",
      actionId = prevActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F11"),
    )
    val takerPluginV1 = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reload.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F11", "take-from" to prevActionId),
    )
    val takerPluginV2 = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reload.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F11"),
    )

    var prevLoaded = false
    var v1Loaded = false
    var v2Loaded = false
    try {
      actionManager.registerActions(sequenceOf(prevPlugin))
      prevLoaded = true
      actionManager.registerActions(sequenceOf(takerPluginV1))
      v1Loaded = true
      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()
      assertThat(defaultKeymap.getShortcuts(takerActionId)).containsExactly(ctrlShortcut)

      actionManager.unloadActions(takerPluginV1)
      v1Loaded = false
      actionManager.registerActions(sequenceOf(takerPluginV2))
      v2Loaded = true

      assertThat(defaultKeymap.getShortcuts(takerActionId)).containsExactly(ctrlShortcut)
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(ctrlShortcut)
    }
    finally {
      if (v2Loaded) actionManager.unloadActions(takerPluginV2)
      if (v1Loaded) actionManager.unloadActions(takerPluginV1)
      if (prevLoaded) actionManager.unloadActions(prevPlugin)
    }
  }

  @Test
  fun `dynamic plugin load and unload preserve runtime shortcuts on bundled keymaps`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl

    val runtimeActionId = "KeymapTakeShortcutTest.runtime.action"
    val runtimeShortcut = keyboardShortcut("control alt shift F8")
    val unrelatedActionId = "KeymapTakeShortcutTest.runtime.unrelated"
    val prevActionId = "KeymapTakeShortcutTest.runtime.prev"
    val takerActionId = "KeymapTakeShortcutTest.runtime.taker"
    val takeShortcut = keyboardShortcut("control alt shift F7")

    defaultKeymap.addShortcut(runtimeActionId, runtimeShortcut)

    val unrelatedPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.runtime.unrelated",
      actionId = unrelatedActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F6"),
    )
    val prevPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.runtime.prev",
      actionId = prevActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F7"),
    )
    val takerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.runtime.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F7", "take-from" to prevActionId),
    )

    var unrelatedLoaded = false
    var prevLoaded = false
    var takerLoaded = false
    try {
      actionManager.registerActions(sequenceOf(unrelatedPlugin))
      unrelatedLoaded = true
      assertThat(defaultKeymap.getShortcuts(runtimeActionId)).containsExactly(runtimeShortcut)

      actionManager.unloadActions(unrelatedPlugin)
      unrelatedLoaded = false
      assertThat(defaultKeymap.getShortcuts(runtimeActionId)).containsExactly(runtimeShortcut)

      actionManager.registerActions(sequenceOf(prevPlugin))
      prevLoaded = true
      actionManager.registerActions(sequenceOf(takerPlugin))
      takerLoaded = true
      assertThat(defaultKeymap.getShortcuts(runtimeActionId)).containsExactly(runtimeShortcut)
      assertThat(defaultKeymap.getShortcuts(takerActionId)).containsExactly(takeShortcut)
      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()

      actionManager.unloadActions(takerPlugin)
      takerLoaded = false
      assertThat(defaultKeymap.getShortcuts(runtimeActionId)).containsExactly(runtimeShortcut)
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(takeShortcut)
    }
    finally {
      if (takerLoaded) actionManager.unloadActions(takerPlugin)
      if (prevLoaded) actionManager.unloadActions(prevPlugin)
      if (unrelatedLoaded) actionManager.unloadActions(unrelatedPlugin)
      defaultKeymap.removeAllActionShortcuts(runtimeActionId)
    }
  }

  @Test
  fun `concurrent lazy initialization and dynamic registration do not drop operations`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl

    val racingKeymapName = "KeymapTakeShortcutTest.RacingChild"
    val anchorActionId = "KeymapTakeShortcutTest.concurrent.anchor"
    val anchorParentShortcut = keyboardShortcut("control alt shift F4")
    val prevActionId = "KeymapTakeShortcutTest.concurrent.prev"
    val takerActionId = "KeymapTakeShortcutTest.concurrent.taker"
    val ctrlShortcut = keyboardShortcut("control alt shift F12")

    // Initialize parent before registering the racing child.
    defaultKeymap.getShortcuts(prevActionId)

    val inPass1Latch = CountDownLatch(1)
    val releasePass1Latch = CountDownLatch(1)
    var blockedOnce = false
    val xml = """
      <keymap name="$racingKeymapName" parent="${'$'}default" version="1">
        <action id="$prevActionId">
          <keyboard-shortcut first-keystroke="control alt shift F12"/>
        </action>
      </keymap>
    """.trimIndent()

    val racingKeymap = object : KeymapImpl(xmlDataHolder(xml)) {
      override var canModify: Boolean
        get() = false
        set(_) {}

      override fun findParentScheme(parentSchemeName: String): Keymap? {
        return if (parentSchemeName == "\$default") defaultKeymap else super.findParentScheme(parentSchemeName)
      }

      override fun convertShortcut(shortcut: Shortcut): Shortcut {
        if (!blockedOnce && shortcut == anchorParentShortcut) {
          blockedOnce = true
          inPass1Latch.countDown()
          assertThat(releasePass1Latch.await(10, TimeUnit.SECONDS)).isTrue()
        }
        return super.convertShortcut(shortcut)
      }
    }.also { it.name = racingKeymapName }

    val anchorPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.concurrent.anchor",
      actionId = anchorActionId,
      shortcutAttributesList = listOf(
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F4"),
        mapOf("keymap" to racingKeymapName, "first-keystroke" to "control alt shift F5"),
      ),
    )
    val takerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.concurrent.taker",
      actionId = takerActionId,
      shortcutAttributes = mapOf("keymap" to racingKeymapName, "first-keystroke" to "control alt shift F12", "take-from" to prevActionId),
    )

    var schemeAdded = false
    var anchorLoaded = false
    var takerLoaded = false
    val bgError = AtomicReference<Throwable?>()
    val regError = AtomicReference<Throwable?>()
    try {
      actionManager.registerActions(sequenceOf(anchorPlugin))
      anchorLoaded = true

      keymapManager.schemeManager.addScheme(racingKeymap)
      schemeAdded = true

      val bgThread = Thread({
        try {
          racingKeymap.getShortcuts(prevActionId)
        }
        catch (t: Throwable) {
          bgError.set(t)
        }
      }, "KeymapTakeShortcutTest-lazy-init")
      bgThread.start()

      // Wait until bgThread has already snapshotted getKeymapPendingOperations(racingKeymapName) and entered pass 1.
      assertThat(inPass1Latch.await(10, TimeUnit.SECONDS)).isTrue()

      val versionBeforeReg = actionManager.getKeymapOperationsVersion()
      val regThread = Thread({
        try {
          actionManager.registerActions(sequenceOf(takerPlugin))
          takerLoaded = true
        }
        catch (t: Throwable) {
          regError.set(t)
        }
      }, "KeymapTakeShortcutTest-dynamic-register")
      regThread.start()

      val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
      while (actionManager.getKeymapOperationsVersion() == versionBeforeReg && System.nanoTime() < deadlineNanos) {
        Thread.sleep(5)
      }
      assertThat(actionManager.getKeymapOperationsVersion()).isGreaterThan(versionBeforeReg)

      releasePass1Latch.countDown()
      bgThread.join(10_000)
      regThread.join(10_000)

      assertThat(bgError.get()).isNull()
      assertThat(regError.get()).isNull()
      assertThat(racingKeymap.getShortcuts(takerActionId)).containsExactly(ctrlShortcut)
      assertThat(racingKeymap.getShortcuts(prevActionId)).isEmpty()
    }
    finally {
      releasePass1Latch.countDown()
      if (schemeAdded) keymapManager.schemeManager.removeScheme(racingKeymap)
      if (takerLoaded) actionManager.unloadActions(takerPlugin)
      if (anchorLoaded) actionManager.unloadActions(anchorPlugin)
    }
  }

  @Test
  fun `unload of override with replace-all restores base shortcuts on bundled keymaps`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val macKeymap = keymapManager.getKeymap(KeymapManager.MAC_OS_X_10_5_PLUS_KEYMAP) as KeymapImpl
    val actionId = "CollapseAll"
    val defaultBefore = defaultKeymap.getShortcuts(actionId).toList()
    val macBefore = macKeymap.getShortcuts(actionId).toList()
    assertThat(defaultBefore).hasSizeGreaterThan(1)

    val plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.override.replaceAll",
      actionId = actionId,
      shortcutAttributesList = listOf(
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F3", "replace-all" to "true"),
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F4"),
      ),
      actionAttributes = mapOf("overrides" to "true"),
    )
    var loaded = false
    try {
      actionManager.registerActions(sequenceOf(plugin))
      loaded = true
      assertThat(defaultKeymap.getShortcuts(actionId))
        .containsExactly(keyboardShortcut("control alt shift F3"), keyboardShortcut("control alt shift F4"))

      actionManager.unloadActions(plugin)
      loaded = false
      assertThat(defaultKeymap.getShortcuts(actionId)).containsExactlyElementsOf(defaultBefore)
      assertThat(macKeymap.getShortcuts(actionId)).containsExactlyElementsOf(macBefore)
    }
    finally {
      if (loaded) actionManager.unloadActions(plugin)
    }
  }

  @Test
  fun `unload of override with replace-all in child bundled keymap restores inherited shortcuts`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val macKeymap = keymapManager.getKeymap(KeymapManager.MAC_OS_X_10_5_PLUS_KEYMAP) as KeymapImpl
    val actionId = "CollapseAll"
    val defaultBefore = defaultKeymap.getShortcuts(actionId).toList()
    val macBefore = macKeymap.getShortcuts(actionId).toList()
    assertThat(macBefore).isNotEmpty()

    val plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.override.childReplaceAll",
      actionId = actionId,
      shortcutAttributes = mapOf("keymap" to KeymapManager.MAC_OS_X_10_5_PLUS_KEYMAP,
                                 "first-keystroke" to "meta alt shift F3",
                                 "replace-all" to "true"),
      actionAttributes = mapOf("overrides" to "true"),
    )
    var loaded = false
    try {
      actionManager.registerActions(sequenceOf(plugin))
      loaded = true
      assertThat(macKeymap.getShortcuts(actionId)).containsExactly(keyboardShortcut("meta alt shift F3"))
      assertThat(defaultKeymap.getShortcuts(actionId)).containsExactlyElementsOf(defaultBefore)

      actionManager.unloadActions(plugin)
      loaded = false
      assertThat(macKeymap.getShortcuts(actionId)).containsExactlyElementsOf(macBefore)
      assertThat(defaultKeymap.getShortcuts(actionId)).containsExactlyElementsOf(defaultBefore)
    }
    finally {
      if (loaded) actionManager.unloadActions(plugin)
    }
  }

  @Test
  fun `unload of override with remove true restores the removed shortcut and keeps runtime shortcuts of other actions`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val actionId = "CollapseAll"
    val defaultBefore = defaultKeymap.getShortcuts(actionId).toList()
    val runtimeActionId = "KeymapTakeShortcutTest.override.remove.runtime"
    val runtimeShortcut = keyboardShortcut("control alt shift F2")
    defaultKeymap.addShortcut(runtimeActionId, runtimeShortcut)

    val plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.override.remove",
      actionId = actionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control MINUS", "remove" to "true"),
      actionAttributes = mapOf("overrides" to "true"),
    )
    var loaded = false
    try {
      actionManager.registerActions(sequenceOf(plugin))
      loaded = true
      assertThat(defaultKeymap.getShortcuts(actionId)).containsExactly(keyboardShortcut("control SUBTRACT"))

      actionManager.unloadActions(plugin)
      loaded = false
      assertThat(defaultKeymap.getShortcuts(actionId)).containsExactlyElementsOf(defaultBefore)
      assertThat(defaultKeymap.getShortcuts(runtimeActionId)).containsExactly(runtimeShortcut)
    }
    finally {
      if (loaded) actionManager.unloadActions(plugin)
      defaultKeymap.removeAllActionShortcuts(runtimeActionId)
    }
  }

  @Test
  fun `unload of override restores the own xml entry of a bundled keymap that read the plugin at initialization`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val actionId = "CollapseAll"
    val childName = "KeymapTakeShortcutTest.XmlEntryChild"
    val child = createBundledKeymap(
      name = childName,
      xml = """
        <keymap name="$childName" parent="${'$'}default" version="1">
          <action id="$actionId">
            <keyboard-shortcut first-keystroke="control alt shift F1"/>
          </action>
        </keymap>
      """.trimIndent(),
      parents = mapOf("\$default" to defaultKeymap),
    )
    val plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.override.xmlEntry",
      actionId = actionId,
      shortcutAttributes = mapOf("keymap" to childName, "first-keystroke" to "control alt shift F3", "replace-all" to "true"),
      actionAttributes = mapOf("overrides" to "true"),
    )
    var schemeAdded = false
    var loaded = false
    try {
      keymapManager.schemeManager.addScheme(child)
      schemeAdded = true
      actionManager.registerActions(sequenceOf(plugin))
      loaded = true
      // the first read initializes the keymap with the operation of the plugin
      assertThat(child.getShortcuts(actionId)).containsExactly(keyboardShortcut("control alt shift F3"))

      actionManager.unloadActions(plugin)
      loaded = false
      assertThat(child.getShortcuts(actionId)).containsExactly(keyboardShortcut("control alt shift F1"))
    }
    finally {
      if (loaded) actionManager.unloadActions(plugin)
      if (schemeAdded) keymapManager.schemeManager.removeScheme(child)
    }
  }

  @Test
  fun `reconstructActions preserves child remove true operation when parent take-from owner is later unloaded`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val childName = "KeymapTakeShortcutTest.ReconstructChildRemove"
    val prevActionId = "KeymapTakeShortcutTest.reconstruct.prev"
    val takeOwnerActionId = "KeymapTakeShortcutTest.reconstruct.takeOwner"
    val takenShortcut = keyboardShortcut("control alt shift F5")
    val overrideShortcut = keyboardShortcut("control alt shift F6")

    val child = createBundledKeymap(
      name = childName,
      xml = """<keymap name="$childName" parent="${'$'}default" version="1"/>""",
      parents = mapOf("\$default" to defaultKeymap),
    )
    val basePlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reconstruct.base",
      actionId = prevActionId,
      shortcutAttributesList = listOf(
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F5"),
        mapOf("keymap" to childName, "first-keystroke" to "control alt shift F5", "remove" to "true"),
      ),
    )
    val takeOwnerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reconstruct.takeOwner",
      actionId = takeOwnerActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F5", "take-from" to prevActionId),
    )
    val childOverridePlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.reconstruct.childOverride",
      actionId = prevActionId,
      shortcutAttributes = mapOf("keymap" to childName, "first-keystroke" to "control alt shift F6"),
      actionAttributes = mapOf("overrides" to "true"),
    )

    var schemeAdded = false
    var baseLoaded = false
    var takeOwnerLoaded = false
    var childOverrideLoaded = false
    try {
      keymapManager.schemeManager.addScheme(child)
      schemeAdded = true
      actionManager.registerActions(sequenceOf(basePlugin, takeOwnerPlugin, childOverridePlugin))
      baseLoaded = true
      takeOwnerLoaded = true
      childOverrideLoaded = true

      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()
      assertThat(defaultKeymap.getShortcuts(takeOwnerActionId)).containsExactly(takenShortcut)
      assertThat(child.getShortcuts(prevActionId)).containsExactly(overrideShortcut)

      // Unload childOverridePlugin while takeOwnerPlugin still owns the shortcut in parent.
      // reconstructActions replays the remaining remove="true" operation in child.
      actionManager.unloadActions(childOverridePlugin)
      childOverrideLoaded = false
      assertThat(child.getShortcuts(prevActionId)).isEmpty()

      // Unload takeOwnerPlugin: parent restores takenShortcut, but child must keep it removed.
      actionManager.unloadActions(takeOwnerPlugin)
      takeOwnerLoaded = false
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(takenShortcut)
      assertThat(child.getShortcuts(prevActionId)).isEmpty()
    }
    finally {
      if (childOverrideLoaded) actionManager.unloadActions(childOverridePlugin)
      if (takeOwnerLoaded) actionManager.unloadActions(takeOwnerPlugin)
      if (baseLoaded) actionManager.unloadActions(basePlugin)
      if (schemeAdded) keymapManager.schemeManager.removeScheme(child)
    }
  }

  @Test
  fun `clearOwnActionsId clears preTakeOwnShortcuts so unloading take-from owner does not restore stale snapshot`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val keymapName = "KeymapTakeShortcutTest.ClearOwnActionId"
    val prevActionId = "KeymapTakeShortcutTest.clearOwn.prev"
    val takeOwnerActionId = "KeymapTakeShortcutTest.clearOwn.owner"

    val keymap = createBundledKeymap(
      name = keymapName,
      xml = """
        <keymap name="$keymapName" version="1">
          <action id="$prevActionId">
            <keyboard-shortcut first-keystroke="control alt shift F7"/>
          </action>
        </keymap>
      """.trimIndent(),
    )
    val takeOwnerPlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.clearOwn.owner",
      actionId = takeOwnerActionId,
      shortcutAttributes = mapOf("keymap" to keymapName, "first-keystroke" to "control alt shift F7", "take-from" to prevActionId),
    )

    var schemeAdded = false
    var loaded = false
    try {
      keymapManager.schemeManager.addScheme(keymap)
      schemeAdded = true
      actionManager.registerActions(sequenceOf(takeOwnerPlugin))
      loaded = true

      assertThat(keymap.getShortcuts(prevActionId)).isEmpty()
      assertThat(keymap.preTakeOwnShortcuts).containsKey(prevActionId)

      keymap.clearOwnActionsId(prevActionId)
      assertThat(keymap.preTakeOwnShortcuts).isNull()

      actionManager.unloadActions(takeOwnerPlugin)
      loaded = false
      assertThat(keymap.getShortcuts(prevActionId)).isEmpty()
    }
    finally {
      if (loaded) actionManager.unloadActions(takeOwnerPlugin)
      if (schemeAdded) keymapManager.schemeManager.removeScheme(keymap)
    }
  }

  @Test
  fun `consecutive dynamic updates advance initOperationsVersion and ignore stale replay`() {
    val actionManager = ActionManager.getInstance() as ActionManagerImpl
    val keymapManager = KeymapManagerEx.getInstanceEx()
    val defaultKeymap = keymapManager.getKeymap(KeymapManager.DEFAULT_IDEA_KEYMAP) as KeymapImpl
    val prevActionId = "KeymapTakeShortcutTest.consecutive.prev"
    val owner1ActionId = "KeymapTakeShortcutTest.consecutive.owner1"
    val owner2ActionId = "KeymapTakeShortcutTest.consecutive.owner2"
    val shortcut1 = keyboardShortcut("control alt shift F8")
    val shortcut2 = keyboardShortcut("control alt shift F9")
    val staleShortcut = keyboardShortcut("control alt shift F10")

    val basePlugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.consecutive.base",
      actionId = prevActionId,
      shortcutAttributesList = listOf(
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F8"),
        mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F9"),
      ),
    )
    val owner1Plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.consecutive.owner1",
      actionId = owner1ActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F8", "take-from" to prevActionId),
    )
    val owner2Plugin = createShortcutPluginDescriptor(
      pluginId = "com.intellij.keymapTakeShortcutTest.consecutive.owner2",
      actionId = owner2ActionId,
      shortcutAttributes = mapOf("keymap" to "\$default", "first-keystroke" to "control alt shift F9", "take-from" to prevActionId),
    )

    var baseLoaded = false
    var owner1Loaded = false
    var owner2Loaded = false
    try {
      // Ensure defaultKeymap is initialized before dynamic changes.
      defaultKeymap.getShortcuts(prevActionId)

      actionManager.registerActions(sequenceOf(basePlugin))
      baseLoaded = true
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactlyInAnyOrder(shortcut1, shortcut2)
      assertThat(defaultKeymap.initOperationsVersion).isEqualTo(actionManager.getKeymapOperationsVersion())

      actionManager.registerActions(sequenceOf(owner1Plugin))
      owner1Loaded = true
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(shortcut2)
      assertThat(defaultKeymap.initOperationsVersion).isEqualTo(actionManager.getKeymapOperationsVersion())

      actionManager.registerActions(sequenceOf(owner2Plugin))
      owner2Loaded = true
      val versionAfterOwner2 = actionManager.getKeymapOperationsVersion()
      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()
      assertThat(defaultKeymap.initOperationsVersion).isEqualTo(versionAfterOwner2)

      // Replaying an already-applied version must be ignored.
      defaultKeymap.applyDynamicBundledShortcutChange(
        addedOperations = listOf(AddShortcutOperation(prevActionId, staleShortcut)),
        removedOperations = emptyList(),
        targetVersion = versionAfterOwner2,
        actionManager = actionManager,
      )
      assertThat(defaultKeymap.getShortcuts(prevActionId)).isEmpty()

      actionManager.unloadActions(owner2Plugin)
      owner2Loaded = false
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactly(shortcut2)
      assertThat(defaultKeymap.initOperationsVersion).isEqualTo(actionManager.getKeymapOperationsVersion())

      actionManager.unloadActions(owner1Plugin)
      owner1Loaded = false
      assertThat(defaultKeymap.getShortcuts(prevActionId)).containsExactlyInAnyOrder(shortcut1, shortcut2)
      assertThat(defaultKeymap.initOperationsVersion).isEqualTo(actionManager.getKeymapOperationsVersion())
    }
    finally {
      if (owner2Loaded) actionManager.unloadActions(owner2Plugin)
      if (owner1Loaded) actionManager.unloadActions(owner1Plugin)
      if (baseLoaded) actionManager.unloadActions(basePlugin)
    }
  }

  @Test
  fun `take-from uses backing parent when getParent is overridden`() {
    val parentName = "KeymapTakeShortcutTest.BackingParent"
    val unrelatedParentName = "KeymapTakeShortcutTest.OverriddenParent"
    val childName = "KeymapTakeShortcutTest.ParentAccessorChild"
    val previousActionId = "KeymapTakeShortcutTest.parentAccessor.prev"
    val ownerActionId = "KeymapTakeShortcutTest.parentAccessor.owner"
    val shortcut = keyboardShortcut("control alt shift F8")
    val parent = createBundledKeymap(
      name = parentName,
      xml = """
        <keymap name="$parentName" version="1">
          <action id="$previousActionId">
            <keyboard-shortcut first-keystroke="control alt shift F8"/>
          </action>
          <action id="$ownerActionId">
            <keyboard-shortcut first-keystroke="control alt shift F8"/>
          </action>
        </keymap>
      """.trimIndent(),
    )
    val unrelatedParent = createBundledKeymap(
      name = unrelatedParentName,
      xml = "<keymap name=\"$unrelatedParentName\" version=\"1\"/>",
    )
    val child = object : KeymapImpl(xmlDataHolder("<keymap name=\"$childName\" parent=\"$parentName\" version=\"1\"/>")) {
      override var canModify: Boolean
        get() = false
        set(_) {}

      override fun findParentScheme(parentSchemeName: String): Keymap? = if (parentSchemeName == parentName) parent else null

      override fun getParent(): KeymapImpl? = unrelatedParent
    }.also { it.name = childName }

    child.initShortcuts(
      operations = emptyList(),
      actionBinding = { null },
      operationsProvider = { keymapName ->
        if (keymapName == parentName) {
          listOf(TakeShortcutOperation(ownerActionId, previousActionId, shortcut))
        }
        else {
          emptyList()
        }
      },
    )

    assertThat(child.getShortcuts(previousActionId)).isEmpty()
  }

  private fun initKeymap(keymap: KeymapImpl, operationsByKeymap: Map<String, List<KeymapShortcutOperation>>) {
    keymap.initShortcuts(
      operations = operationsByKeymap[keymap.name] ?: emptyList(),
      actionBinding = { null },
      operationsProvider = { operationsByKeymap[it] ?: emptyList() },
    )
  }

  private fun createBundledKeymap(
    name: String,
    xml: String,
    parents: Map<String, KeymapImpl> = emptyMap(),
  ): KeymapImpl {
    return object : KeymapImpl(xmlDataHolder(xml)) {
      override var canModify: Boolean
        get() = false
        set(_) {}

      override fun findParentScheme(parentSchemeName: String): Keymap? = parents[parentSchemeName]
    }.also { it.name = name }
  }

  private fun createMacBundledKeymap(
    name: String,
    xml: String,
    parents: Map<String, KeymapImpl> = emptyMap(),
  ): KeymapImpl {
    return object : KeymapImpl(xmlDataHolder(xml)) {
      override var canModify: Boolean
        get() = false
        set(_) {}

      override fun findParentScheme(parentSchemeName: String): Keymap? = parents[parentSchemeName]

      override fun convertShortcut(shortcut: Shortcut): Shortcut = MacOSDefaultKeymap.convertShortcutFromParent(shortcut)
    }.also { it.name = name }
  }

  private fun createEditableKeymap(
    name: String,
    xml: String,
    parents: Map<String, KeymapImpl> = emptyMap(),
  ): KeymapImpl {
    return object : KeymapImpl(xmlDataHolder(xml)) {
      override fun findParentScheme(parentSchemeName: String): Keymap? = parents[parentSchemeName]
    }.also { it.name = name }
  }

  private fun xmlDataHolder(xml: String): SchemeDataHolder<KeymapImpl> {
    return object : SchemeDataHolder<KeymapImpl> {
      override fun read(): Element = JDOMUtil.load(xml)
    }
  }

  private fun keyboardShortcut(firstKeystroke: String): KeyboardShortcut {
    return KeyboardShortcut(KeymapUtil.getKeyStroke(firstKeystroke)!!, null)
  }

  private fun createShortcutPluginDescriptor(
    pluginId: String,
    actionId: String,
    shortcutAttributes: Map<String, String>,
    actionAttributes: Map<String, String> = emptyMap(),
  ): IdeaPluginDescriptorImpl = createShortcutPluginDescriptor(pluginId, actionId, listOf(shortcutAttributes), actionAttributes)

  private fun createShortcutPluginDescriptor(
    pluginId: String,
    actionId: String,
    shortcutAttributesList: List<Map<String, String>>,
    actionAttributes: Map<String, String> = emptyMap(),
  ): IdeaPluginDescriptorImpl {
    val actionElement = XmlElement(
      name = "action",
      attributes = mapOf("id" to actionId, "class" to DummyTestAction::class.java.name) + actionAttributes,
      children = shortcutAttributesList.map { attrs ->
        XmlElement(
          name = "keyboard-shortcut",
          attributes = attrs,
          children = emptyList(),
          content = null,
        )
      },
      content = null,
    )
    val builder = PluginDescriptorBuilder.builder()
    builder.id = pluginId
    builder.addAction(ActionDescriptorAction(className = DummyTestAction::class.java.name,
                                            isInternal = false,
                                            element = actionElement,
                                            resourceBundle = null))
    return PluginMainDescriptor(raw = builder.build(),
                                pluginPath = Path.of("KeymapTakeShortcutTest"),
                                isBundled = false)
  }

  private class DummyTestAction : AnAction() {
    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    override fun actionPerformed(e: AnActionEvent) {
    }
  }

  private fun dummyPluginDescriptor(): IdeaPluginDescriptor {
    return Proxy.newProxyInstance(
      IdeaPluginDescriptor::class.java.classLoader,
      arrayOf(IdeaPluginDescriptor::class.java),
    ) { _, method, _ ->
      when (method.name) {
        "toString" -> "TestPluginDescriptor"
        else -> null
      }
    } as IdeaPluginDescriptor
  }
}
