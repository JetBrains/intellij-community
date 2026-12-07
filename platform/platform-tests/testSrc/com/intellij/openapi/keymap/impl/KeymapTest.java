// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.keymap.impl;

import com.intellij.configurationStore.SchemeDataHolder;
import com.intellij.openapi.actionSystem.KeyboardGestureAction;
import com.intellij.openapi.actionSystem.KeyboardModifierGestureShortcut;
import com.intellij.openapi.actionSystem.KeyboardShortcut;
import com.intellij.openapi.actionSystem.MouseShortcut;
import com.intellij.openapi.actionSystem.Shortcut;
import com.intellij.openapi.actionSystem.ex.ActionManagerEx;
import com.intellij.openapi.keymap.Keymap;
import com.intellij.testFramework.junit5.TestApplication;
import org.jdom.Element;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.KeyStroke;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class KeymapTest {
  private static final String ACTION_1 = "ACTION_1";
  private static final String ACTION_2 = "ACTION_2";
  private static final String ACTION_NON_EXISTENT = "NON_EXISTENT";
  // IJPL-61225: unregistered ids sort alphabetically, so pure registration order puts A_* first
  private static final String A_BUNDLED = "A_BUNDLED";
  private static final String A_OTHER = "A_OTHER";
  private static final String Z_BUNDLED = "Z_BUNDLED";
  private static final String Z_USER = "Z_USER";

  KeyboardShortcut shortcut1 = new KeyboardShortcut(KeyStroke.getKeyStroke('1'), null);
  KeyboardShortcut shortcut2 = new KeyboardShortcut(KeyStroke.getKeyStroke('2'), null);
  KeyboardShortcut shortcutA = new KeyboardShortcut(KeyStroke.getKeyStroke('a'), null);
  KeyboardShortcut shortcutB = new KeyboardShortcut(KeyStroke.getKeyStroke('b'), null);
  KeyboardShortcut shortcutJ = new KeyboardShortcut(KeyStroke.getKeyStroke('j'), null);
  KeyboardShortcut shortcutK = new KeyboardShortcut(KeyStroke.getKeyStroke('k'), null);

  private KeymapImpl parent;
  private KeymapImpl child;

  @BeforeEach
  public void setUp() {
    parent = new KeymapImpl();
    parent.setName("Parent");
    parent.setCanModify(false);

    parent.addShortcut(ACTION_1, shortcut1);
    parent.addShortcut(ACTION_2, shortcut2);

    child = parent.deriveKeymap("Child");
    child.setCanModify(false);
    assertThat(parent).isSameAs(child.getParent());

    child.addShortcut(ACTION_1, shortcutA);
  }

  @Test
  public void testParentAndChildShortcuts() {
    assertTrue(parent.hasOwnActionId(ACTION_1));
    assertTrue(parent.hasOwnActionId(ACTION_2));
    assertFalse(parent.hasOwnActionId(ACTION_NON_EXISTENT));

    assertThat(parent.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1);
    assertThat(parent.getShortcuts(ACTION_2)).containsExactlyInAnyOrder(shortcut2);
    assertThat(parent.getShortcuts(ACTION_NON_EXISTENT)).isEmpty();

    assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(ACTION_1);
    assertThat(parent.getActionIdList(shortcut2)).containsExactlyInAnyOrder(ACTION_2);
    assertThat(parent.getActionIdList(shortcutA)).isEmpty();
    assertThat(parent.getActionIdList(shortcutB)).isEmpty();

    assertTrue(child.hasOwnActionId(ACTION_1));
    assertFalse(child.hasOwnActionId(ACTION_2));
    assertFalse(child.hasOwnActionId(ACTION_NON_EXISTENT));

    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcutA);
    assertThat(child.getShortcuts(ACTION_2)).containsExactlyInAnyOrder(shortcut2);
    assertThat(child.getShortcuts(ACTION_NON_EXISTENT)).isEmpty();

    assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(ACTION_1);
    assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(ACTION_2);
    assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(ACTION_1);
    assertThat(child.getActionIdList(shortcutB)).isEmpty();
  }

  @Test
  public void testKeyboardGestureShortcutSerialization() {
    String actionId = "GESTURE_ACTION";
    Shortcut shortcut = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                    KeyStroke.getKeyStroke("control CONTROL"));
    parent.addShortcut(actionId, shortcut);

    Element keymapElement = parent.writeScheme();
    Element actionElement = keymapElement.getChildren("action").stream()
      .filter(element -> actionId.equals(element.getAttributeValue("id")))
      .findFirst()
      .orElseThrow();
    Element shortcutElement = actionElement.getChild("keyboard-gesture-shortcut");

    assertThat(shortcutElement).isNotNull();
    assertThat(shortcutElement.getAttributeValue("keystroke")).isEqualTo("ctrl control");
    assertThat(shortcutElement.getAttributeValue("modifier")).isEqualTo("dblClick");
    assertThat(shortcutElement.getAttributeValue("keyboard-gesture-shortcut")).isNull();
  }

  @Test
  public void testKeyboardGestureShortcutWriteReadRoundTrip() {
    String actionId = "GESTURE_ACTION";
    Shortcut bareCtrl = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                    KeyStroke.getKeyStroke("control CONTROL"));
    Shortcut altCtrl = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                   KeyStroke.getKeyStroke("alt control CONTROL"));
    parent.addShortcut(actionId, bareCtrl);
    parent.addShortcut(actionId, altCtrl);

    Element written = parent.writeScheme();
    KeymapImpl restored = new KeymapImpl(new SchemeDataHolder<>() {
      @Override
      public @NotNull Element read() { return written; }
    });

    assertThat(restored.getShortcuts(actionId)).containsExactlyInAnyOrder(bareCtrl, altCtrl);
  }

  @Test
  public void testMultipleKeyboardGestureShortcutsForOneAction() {
    String actionId = "GESTURE_ACTION";
    Shortcut doubleCtrl = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                      KeyStroke.getKeyStroke("control CONTROL"));
    Shortcut altDoubleCtrl = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                         KeyStroke.getKeyStroke("alt control CONTROL"));

    parent.addShortcut(actionId, doubleCtrl);
    parent.addShortcut(actionId, altDoubleCtrl);

    assertThat(parent.getShortcuts(actionId)).contains(doubleCtrl, altDoubleCtrl);
    assertThat(parent.getActionIdList(doubleCtrl)).containsExactly(actionId);
    assertThat(parent.getActionIdList(altDoubleCtrl)).containsExactly(actionId);
  }

  @Test
  public void testKeyboardGestureShortcutLookupRequiresSameDoubledModifierKey() {
    String doubleCtrlActionId = "DOUBLE_CTRL_ACTION";
    String doubleAltActionId = "DOUBLE_ALT_ACTION";
    Shortcut altDoubleCtrl = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                         KeyStroke.getKeyStroke("alt control CONTROL"));
    Shortcut ctrlDoubleAlt = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                         KeyStroke.getKeyStroke("ctrl alt ALT"));

    parent.addShortcut(doubleCtrlActionId, altDoubleCtrl);
    parent.addShortcut(doubleAltActionId, ctrlDoubleAlt);

    assertThat(parent.getActionIdList(altDoubleCtrl)).containsExactly(doubleCtrlActionId);
    assertThat(parent.getActionIdList(ctrlDoubleAlt)).containsExactly(doubleAltActionId);
  }

  @Test
  public void testRemovingShortcutsFromParentAndChild() {
    parent.removeShortcut(ACTION_1, shortcut1);

    assertFalse(parent.hasOwnActionId(ACTION_1));
    assertTrue(parent.hasOwnActionId(ACTION_2));
    assertFalse(parent.hasOwnActionId(ACTION_NON_EXISTENT));

    assertThat(parent.getShortcuts(ACTION_1)).isEmpty();
    assertThat(parent.getShortcuts(ACTION_2)).containsExactlyInAnyOrder(shortcut2);

    assertThat(parent.getActionIdList(shortcut1)).isEmpty();
    assertThat(parent.getActionIdList(shortcut2)).containsExactlyInAnyOrder(ACTION_2);

    // child keymap still lists inherited shortcut
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcutA);

    child.removeShortcut(ACTION_1, shortcut1);
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcutA);
    assertThat(child.getActionIdList(shortcut1)).isEmpty();
    assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(ACTION_1);
    assertTrue(child.hasOwnActionId(ACTION_1));

    child.removeShortcut(ACTION_1, shortcutA);
    assertThat(child.getShortcuts(ACTION_1)).isEmpty();
    assertThat(child.getActionIdList(shortcutA)).isEmpty();
    assertFalse(child.hasOwnActionId(ACTION_1)); // since equal to parent list

    child.removeShortcut(ACTION_2, shortcut2);
    assertThat(child.getShortcuts(ACTION_2)).isEmpty();
    assertThat(child.getActionIdList(shortcut2)).isEmpty();
    assertTrue(child.hasOwnActionId(ACTION_2)); // since different from parent list
  }

  @Test
  public void testRemovingShortcutFromChildWhenInheritedDontChangeTheListIfShortcutIsAbsent() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    parent.addShortcut(ACTION_1, shortcut1);

    assertThat(parent.hasOwnActionId(ACTION_1)).isTrue();
    assertThat(child.hasOwnActionId(ACTION_1)).isFalse();
    assertThat(child.getShortcuts(ACTION_1)).containsExactly(shortcut1);

    // should not have any effect
    child.removeShortcut(ACTION_1, shortcutA);

    assertThat(parent.hasOwnActionId(ACTION_1)).isTrue();
    assertThat(child.hasOwnActionId(ACTION_1)).isFalse();
    assertThat(child.getShortcuts(ACTION_1)).containsExactly(shortcut1);

    parent.addShortcut(ACTION_2, shortcut2);
    parent.addShortcut(ACTION_2, shortcutA);
    parent.addShortcut(ACTION_2, shortcutB);

    child.removeShortcut(ACTION_2, shortcutA);
    assertThat(child.getShortcuts(ACTION_2)).containsExactly(shortcut2, shortcutB);
  }

  @Test
  public void testRemovingShortcutFirst() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    parent.addShortcut(ACTION_2, shortcut2);
    parent.addShortcut(ACTION_2, shortcutA);
    parent.addShortcut(ACTION_2, shortcutB);

    child.removeShortcut(ACTION_2, shortcut2);
    assertThat(child.getShortcuts(ACTION_2)).containsExactly(shortcutA, shortcutB);
  }

  @Test
  public void testRemoveMouseShortcut() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    MouseShortcut mouseShortcut = new MouseShortcut(1, InputEvent.BUTTON2_MASK, 1);
    parent.addShortcut(ACTION_2, mouseShortcut);
    assertThat(child.getActionIdList(mouseShortcut)).containsExactly(ACTION_2);
    child.removeShortcut(ACTION_2, mouseShortcut);
    assertThat(child.getActionIdList(mouseShortcut)).isEmpty();
  }

  // decided to not change order and keep old behavior
  //public void testChangeMouseShortcut() throws Exception {
  //  myParent.clearOwnActionsIds();
  //  myChild.clearOwnActionsIds();
  //
  //  ActionManager actionManager = ActionManager.getInstance();
  //  actionManager.registerAction(ACTION_2, new EmptyAction());
  //  actionManager.registerAction(ACTION_1, new EmptyAction());
  //  try {
  //    MouseShortcut mouseShortcut = new MouseShortcut(1, InputEvent.BUTTON2_MASK, 1);
  //    myParent.addShortcut(ACTION_2, mouseShortcut);
  //    assertThat(myChild.getActionIdList(mouseShortcut)).containsExactly(ACTION_2);
  //
  //    Keymap grandChild = myChild.deriveKeymap("GrandChild");
  //    myChild.addShortcut(ACTION_2, mouseShortcut);
  //
  //    grandChild.addShortcut(ACTION_1, mouseShortcut);
  //    assertThat(grandChild.getActionIdList(mouseShortcut)).containsExactly(ACTION_1, ACTION_2);
  //  }
  //  finally {
  //    actionManager.unregisterAction(ACTION_2);
  //    actionManager.unregisterAction(ACTION_1);
  //  }
  //}

  @Test
  public void testChangingMouseShortcutInGrandChild() {
    MouseShortcut mouseShortcut = new MouseShortcut(MouseEvent.BUTTON1, 0, 1);
    parent.addShortcut(ACTION_2, mouseShortcut);
    Keymap grandChild = child.deriveKeymap("GrandChild");
    grandChild.removeShortcut(ACTION_2, mouseShortcut);
    grandChild.addShortcut(ACTION_1, mouseShortcut);
    assertThat(grandChild.getActionIdList(mouseShortcut)).containsExactly(ACTION_1);
  }

  @Test
  public void testRemovingShortcutLast() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    parent.addShortcut(ACTION_2, shortcut2);
    parent.addShortcut(ACTION_2, shortcutA);
    parent.addShortcut(ACTION_2, shortcutB);

    child.removeShortcut(ACTION_2, shortcutB);
    assertThat(child.getShortcuts(ACTION_2)).containsExactly(shortcut2, shortcutA);
  }

  @Test
  public void testRemovingShortcutFromChildWhenInherited() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    parent.addShortcut(ACTION_1, shortcut1);
    parent.addShortcut(ACTION_1, shortcut2);

    assertTrue(parent.hasOwnActionId(ACTION_1));
    assertThat(parent.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcut2);
    assertFalse(child.hasOwnActionId(ACTION_1));
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcut2);

    child.removeShortcut(ACTION_1, shortcut1);

    assertTrue(parent.hasOwnActionId(ACTION_1));
    assertThat(parent.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcut2);
    assertTrue(child.hasOwnActionId(ACTION_1));
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut2);
  }

  @Test
  public void testRemovingShortcutFromChildWhenInheritedAndBound() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    String BASE = "BASE_ACTION";
    String DEPENDENT = "DEPENDENT_ACTION";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE, DEPENDENT);
    try {
      parent.addShortcut(BASE, shortcut1);
      parent.addShortcut(BASE, shortcut2);

      assertTrue(parent.hasOwnActionId(BASE));
      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);

      assertFalse(child.hasOwnActionId(BASE));
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertFalse(child.hasOwnActionId(DEPENDENT));
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);

      // child::BASE don't have it's own mapping
      child.removeShortcut(DEPENDENT, shortcut1);

      assertFalse(child.hasOwnActionId(BASE));
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertTrue(child.hasOwnActionId(DEPENDENT));
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut2);

      child.clearOwnActionsIds();

      // child::BASE has it's own mapping
      child.addShortcut(BASE, shortcutA);
      assertTrue(child.hasOwnActionId(BASE));
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertFalse(child.hasOwnActionId(DEPENDENT));
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);

      child.removeShortcut(DEPENDENT, shortcut1);
      assertTrue(child.hasOwnActionId(BASE));
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertTrue(child.hasOwnActionId(DEPENDENT));
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut2, shortcutA);
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT);
    }
  }

  @Test
  public void testRemovingShortcutNotInheritedBoundAndNotBound() {
    KeymapImpl standalone = new KeymapImpl();
    standalone.setName("standalone");

    String BASE1 = "BASE_ACTION1";
    String DEPENDENT1 = "DEPENDENT_ACTION1";
    String BASE2 = "BASE_ACTION2";
    String DEPENDENT2 = "DEPENDENT_ACTION2";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE1, DEPENDENT1);
    ActionManagerEx.getInstanceEx().bindShortcuts(BASE2, DEPENDENT2);
    try {
      standalone.addShortcut(ACTION_1, shortcut1);
      standalone.addShortcut(BASE1, shortcut1);

      assertTrue(standalone.hasOwnActionId(ACTION_1));
      assertFalse(standalone.hasOwnActionId(ACTION_2));
      assertTrue(standalone.hasOwnActionId(BASE1));
      assertFalse(standalone.hasOwnActionId(DEPENDENT1));
      assertFalse(standalone.hasOwnActionId(BASE2));
      assertFalse(standalone.hasOwnActionId(DEPENDENT2));

      standalone.removeShortcut(ACTION_1, shortcut1);
      standalone.removeShortcut(ACTION_2, shortcut1); // empty mapping -> should not have any effect
      standalone.removeShortcut(DEPENDENT1, shortcut1);
      standalone.removeShortcut(DEPENDENT2, shortcut1);  // empty mapping -> should not have any effect

      assertFalse(standalone.hasOwnActionId(ACTION_1));
      assertFalse(standalone.hasOwnActionId(ACTION_2));
      assertTrue(standalone.hasOwnActionId(BASE1));
      assertTrue(standalone.hasOwnActionId(DEPENDENT1));
      assertThat(standalone.getShortcuts(BASE1)).containsExactlyInAnyOrder(shortcut1);
      assertThat(standalone.getShortcuts(DEPENDENT1)).isEmpty();
      assertFalse(standalone.hasOwnActionId(BASE2));
      assertFalse(standalone.hasOwnActionId(DEPENDENT2));
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT1);
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT2);
    }
  }

  @Test
  public void testResettingMappingInChild() {
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1, shortcutA);
    assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(ACTION_1);
    assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(ACTION_1);
    assertTrue(child.hasOwnActionId(ACTION_1));

    child.clearOwnActionsId(ACTION_1);
    assertThat(child.getShortcuts(ACTION_1)).containsExactlyInAnyOrder(shortcut1);
    assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(ACTION_1);
    assertThat(child.getActionIdList(shortcutA)).isEmpty();
    assertFalse(child.hasOwnActionId(ACTION_1));

    child.removeShortcut(ACTION_2, shortcut2);
    assertThat(child.getShortcuts(ACTION_2)).isEmpty();
    assertThat(child.getActionIdList(shortcut2)).isEmpty();
    assertTrue(child.hasOwnActionId(ACTION_2));
    child.clearOwnActionsId(ACTION_2);

    assertThat(child.getShortcuts(ACTION_2)).containsExactlyInAnyOrder(shortcut2);
    assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(ACTION_2);
    assertFalse(child.hasOwnActionId(ACTION_2));
  }

  @Test
  public void testChangingAndResettingBoundShortcutsInParentKeymap() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    String BASE = "BASE_ACTION";
    String DEPENDENT = "DEPENDENT_ACTION";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE, DEPENDENT);
    try {
      assertThat(parent.getShortcuts(BASE)).isEmpty();
      assertThat(parent.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(parent.getActionIdList(shortcut1)).isEmpty();

      assertThat(child.getShortcuts(BASE)).isEmpty();
      assertThat(child.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(child.getActionIdList(shortcut1)).isEmpty();

      parent.addShortcut(BASE, shortcut1);

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  -
      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));

      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertFalse(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // override BASE action in child
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> child:BASE
      child.addShortcut(BASE, shortcut2);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // extend BASE action, overridden in child
      // parent:
      //  BASE -> shortcut1, shortcutA
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> child:BASE
      parent.addShortcut(BASE, shortcutA);
      // parent
      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcutA);
      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcutA);
      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcutA)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      // child is not affected since the action is overridden
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // extend DEPENDENT action, not-overridden in child
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> shortcut1, shortcutB
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> child:BASE
      parent.removeShortcut(BASE, shortcutA);
      parent.addShortcut(DEPENDENT, shortcutB);
      // parent
      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcutB);
      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcut2)).isEmpty();
      assertThat(parent.getActionIdList(shortcutA)).isEmpty();
      assertThat(parent.getActionIdList(shortcutB)).containsExactlyInAnyOrder(DEPENDENT);
      assertTrue(parent.hasOwnActionId(BASE));
      assertTrue(parent.hasOwnActionId(DEPENDENT));
      // child
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertThat(child.getActionIdList(shortcutB)).isEmpty();
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // override DEPENDENT action in child
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> shortcut1, shortcutB
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> shortcut1, shortcut2, shortcutA
      child.addShortcut(DEPENDENT, shortcutA);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcutB)).isEmpty();
      assertTrue(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT);
    }
  }

  @Test
  public void testChangingAndResettingBoundShortcutsInChildKeymap() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    String BASE = "BASE_ACTION";
    String DEPENDENT = "DEPENDENT_ACTION";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE, DEPENDENT);
    try {
      assertThat(parent.getShortcuts(BASE)).isEmpty();
      assertThat(parent.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(parent.getActionIdList(shortcut1)).isEmpty();

      assertThat(child.getShortcuts(BASE)).isEmpty();
      assertThat(child.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(child.getActionIdList(shortcut1)).isEmpty();

      parent.addShortcut(BASE, shortcut1);

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  -
      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));

      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertFalse(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // overriding BASE in child
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> child:BASE
      child.addShortcut(BASE, shortcut2);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));

      // overriding DEPENDENT in child
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> shortcut1, shortcut2, shortcutA
      child.addShortcut(DEPENDENT, shortcutA);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));

      // removing one of BASE binding
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut2
      //  DEPENDENT -> shortcut1, shortcut2, shortcutA
      child.removeShortcut(BASE, shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut2);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));

      // removing last of BASE binding
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> -
      //  DEPENDENT -> shortcut1, shortcut2, shortcutA
      child.removeShortcut(BASE, shortcut2);
      assertThat(child.getShortcuts(BASE)).isEmpty();
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));

      // clearing BASE binding
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> shortcut1, shortcut2, shortcutA
      child.clearOwnActionsId(BASE);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(DEPENDENT, BASE);
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertFalse(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));

      // clearing DEPENDENT binding
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> child:BASE
      child.clearOwnActionsId(DEPENDENT);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertFalse(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT);
    }
  }

  @Test
  public void testRemovingChildMappingIsTheSameAsResetting() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();

    String BASE = "BASE_ACTION";
    String DEPENDENT = "DEPENDENT_ACTION";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE, DEPENDENT);
    try {
      assertThat(parent.getShortcuts(BASE)).isEmpty();
      assertThat(parent.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(parent.getActionIdList(shortcut1)).isEmpty();

      assertThat(child.getShortcuts(BASE)).isEmpty();
      assertThat(child.getShortcuts(DEPENDENT)).isEmpty();
      assertThat(child.getActionIdList(shortcut1)).isEmpty();

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  -
      parent.addShortcut(BASE, shortcut1);

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcutA
      //  DEPENDENT -> shortcut1, shortcutA, shortcutB
      child.addShortcut(BASE, shortcutA);
      child.addShortcut(DEPENDENT, shortcutB);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcutA);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcutA, shortcutB);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcutB)).containsExactlyInAnyOrder(DEPENDENT);
      assertTrue(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));
      // remove from child:BASE first
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1
      //  DEPENDENT -> shortcut1, shortcutA, shortcutB
      child.removeShortcut(BASE, shortcutA);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcutA, shortcutB);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(child.getActionIdList(shortcutB)).containsExactlyInAnyOrder(DEPENDENT);
      assertFalse(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));
      // remove dependent child:BASE first
      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1 == parent:BASE
      //  DEPENDENT -> shortcut1 == child:BASE
      child.removeShortcut(DEPENDENT, shortcutA);
      child.removeShortcut(DEPENDENT, shortcutB);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertThat(child.getActionIdList(shortcutB)).isEmpty();
      assertFalse(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT);
    }
  }

  @Test
  public void testLookingForShortcutsInParentFirstAndOnlyThenConsiderBoundActions() {
    parent.clearOwnActionsIds();
    child.clearOwnActionsIds();
    KeymapImpl myGrandChild = child.deriveKeymap("GrandChild");
    assertSame(child, myGrandChild.getParent());

    String BASE = "BASE_ACTION";
    String DEPENDENT = "DEPENDENT_ACTION";

    ActionManagerEx.getInstanceEx().bindShortcuts(BASE, DEPENDENT);
    try {
      // parent:
      //  BASE -> shortcut1  <-- change is here
      //  DEPENDENT -> BASE
      // child:
      //  -
      // grand-child:
      //  -
      parent.addShortcut(BASE, shortcut1);

      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(myGrandChild.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);

      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(myGrandChild.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);

      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      assertFalse(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));
      assertFalse(myGrandChild.hasOwnActionId(BASE));
      assertFalse(myGrandChild.hasOwnActionId(DEPENDENT));

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> shortcut1, +shortcut2  <-- change is here
      // grand-child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> child:DEPENDENT
      child.addShortcut(DEPENDENT, shortcut2);

      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(myGrandChild.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);

      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);

      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);

      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      assertFalse(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));
      assertFalse(myGrandChild.hasOwnActionId(BASE));
      assertFalse(myGrandChild.hasOwnActionId(DEPENDENT));

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> shortcut1, +shortcut2
      // grand-child:
      //  BASE -> parent:BASE
      //  DEPENDENT -> shortcut1, shortcut2, + shortcutA  <-- change is here
      myGrandChild.addShortcut(DEPENDENT, shortcutA);

      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(myGrandChild.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);

      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);

      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut2)).containsExactlyInAnyOrder(DEPENDENT);
      assertThat(parent.getActionIdList(shortcutA)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertThat(myGrandChild.getActionIdList(shortcutA)).containsExactlyInAnyOrder(DEPENDENT);

      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      assertFalse(child.hasOwnActionId(BASE));
      assertTrue(child.hasOwnActionId(DEPENDENT));
      assertFalse(myGrandChild.hasOwnActionId(BASE));
      assertTrue(myGrandChild.hasOwnActionId(DEPENDENT));

      // Now let's try the other way round - redefine base shortcut in children and check that DEPENDENT action uses the correct one
      child.clearOwnActionsIds();
      myGrandChild.clearOwnActionsIds();

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, +shortcut2 <-- change is here
      //  DEPENDENT -> child:BASE
      // grand-child:
      //  BASE -> child:BASE
      //  DEPENDENT -> child:BASE
      child.addShortcut(BASE, shortcut2);

      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);

      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);

      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);

      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));
      assertFalse(myGrandChild.hasOwnActionId(BASE));
      assertFalse(myGrandChild.hasOwnActionId(DEPENDENT));

      // parent:
      //  BASE -> shortcut1
      //  DEPENDENT -> BASE
      // child:
      //  BASE -> shortcut1, shortcut2
      //  DEPENDENT -> child:BASE
      // grand-child:
      //  BASE -> shortcut1, shortcut2, +shortcutA <-- change is here
      //  DEPENDENT -> grand-child:BASE
      myGrandChild.addShortcut(BASE, shortcutA);

      assertThat(parent.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(BASE)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);

      assertThat(parent.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1);
      assertThat(child.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2);
      assertThat(myGrandChild.getShortcuts(DEPENDENT)).containsExactlyInAnyOrder(shortcut1, shortcut2, shortcutA);

      assertThat(parent.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(child.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut1)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcut2)).isEmpty();
      assertThat(child.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(myGrandChild.getActionIdList(shortcut2)).containsExactlyInAnyOrder(BASE, DEPENDENT);
      assertThat(parent.getActionIdList(shortcutA)).isEmpty();
      assertThat(child.getActionIdList(shortcutA)).isEmpty();
      assertThat(myGrandChild.getActionIdList(shortcutA)).containsExactlyInAnyOrder(BASE, DEPENDENT);

      assertTrue(parent.hasOwnActionId(BASE));
      assertFalse(parent.hasOwnActionId(DEPENDENT));
      assertTrue(child.hasOwnActionId(BASE));
      assertFalse(child.hasOwnActionId(DEPENDENT));
      assertTrue(myGrandChild.hasOwnActionId(BASE));
      assertFalse(myGrandChild.hasOwnActionId(DEPENDENT));
    }
    finally {
      ActionManagerEx.getInstanceEx().unbindShortcuts(DEPENDENT);
    }
  }

  @Test
  public void testUserAddedShortcutGoesBeforeBundled() {
    parent.addShortcut(A_BUNDLED, shortcutK);
    KeymapImpl user = parent.deriveKeymap("User");
    assertThat(user.canModify()).isTrue();
    user.addShortcut(Z_USER, shortcutK);

    assertThat(user.getActionIdList(shortcutK)).containsExactly(Z_USER, A_BUNDLED);
  }

  @Test
  public void testUserOwnedActionWithInheritedShortcutIsNotPromoted() {
    parent.addShortcut(A_OTHER, shortcutK);
    parent.addShortcut(Z_BUNDLED, shortcutK);
    KeymapImpl user = parent.deriveKeymap("User");
    // the user owns Z_BUNDLED now, but K is still the inherited shortcut
    user.addShortcut(Z_BUNDLED, shortcutJ);

    assertThat(user.getActionIdList(shortcutK)).containsExactly(A_OTHER, Z_BUNDLED);
    assertThat(user.getActionIdList(shortcutJ)).containsExactly(Z_BUNDLED);
  }

  @Test
  public void testBundledDerivedKeymapKeepsRegistrationOrder() {
    parent.addShortcut(A_BUNDLED, shortcutK);
    KeymapImpl bundled = parent.deriveKeymap("Bundled");
    bundled.setCanModify(false);
    bundled.addShortcut(Z_USER, shortcutK);

    assertThat(bundled.getActionIdList(shortcutK)).containsExactly(A_BUNDLED, Z_USER);
  }

  @Test
  public void testUserAddedMouseShortcutGoesBeforeBundled() {
    MouseShortcut mouseShortcut = new MouseShortcut(MouseEvent.BUTTON1, InputEvent.ALT_DOWN_MASK, 2);
    parent.addShortcut(A_BUNDLED, mouseShortcut);
    KeymapImpl user = parent.deriveKeymap("User");
    user.addShortcut(Z_USER, mouseShortcut);

    assertThat(user.getActionIdList(mouseShortcut)).containsExactly(Z_USER, A_BUNDLED);
  }

  @Test
  public void testUserAddedGestureShortcutGoesBeforeBundled() {
    Shortcut gesture = KeyboardModifierGestureShortcut.newInstance(KeyboardGestureAction.ModifierType.dblClick,
                                                                   KeyStroke.getKeyStroke("control CONTROL"));
    parent.addShortcut(A_BUNDLED, gesture);
    KeymapImpl user = parent.deriveKeymap("User");
    user.addShortcut(Z_USER, gesture);

    assertThat(user.getActionIdList(gesture)).containsExactly(Z_USER, A_BUNDLED);
  }

  @Test
  public void testUserAddedTwoStrokeShortcutWithSharedFirstStrokeGoesBeforeBundled() {
    KeyboardShortcut kc = new KeyboardShortcut(KeyStroke.getKeyStroke('k'), KeyStroke.getKeyStroke('c'));
    KeyboardShortcut kd = new KeyboardShortcut(KeyStroke.getKeyStroke('k'), KeyStroke.getKeyStroke('d'));
    parent.addShortcut(A_BUNDLED, kc);
    parent.addShortcut(Z_USER, kd);
    KeymapImpl user = parent.deriveKeymap("User");
    // Z_USER also inherits (K, D), so the first-stroke lookup for K does not promote it
    user.addShortcut(Z_USER, kc);

    assertThat(user.getActionIdList(kc)).containsExactly(Z_USER, A_BUNDLED);
    assertThat(user.getActionIdList(kd)).containsExactly(Z_USER);
  }

  @Test
  public void testParallelGetShortcuts() {
    Keymap grandChild = child.deriveKeymap("GrandChild");
    Runnable task = () -> {
      for (int i = 0; i < 1000; i++) {
        //noinspection UnresolvedPluginConfigReference
        assertEquals(Shortcut.EMPTY_ARRAY, grandChild.getShortcuts("none"));
        List<Shortcut> shortcuts = Arrays.asList(grandChild.getShortcuts(ACTION_1));
        assertTrue(shortcuts.size() >= 2 && shortcuts.size() <= 3);
        String message = shortcuts.toString();
        assertTrue(shortcuts.contains(shortcut1), message);
        assertTrue(shortcuts.contains(shortcutA), message);
        if (shortcuts.size() == 3) {
          assertTrue(shortcuts.contains(shortcut2), message);
        }
      }
    };
    List<CompletableFuture<Void>> tasks = Stream.generate(() -> task).limit(10).map(CompletableFuture::runAsync).toList();
    for (int i = 0; i < 10000; i++) {
      grandChild.addShortcut(ACTION_1, shortcut2);
      grandChild.removeShortcut(ACTION_1, shortcut2);
    }
    tasks.forEach(CompletableFuture::join);
  }
}
