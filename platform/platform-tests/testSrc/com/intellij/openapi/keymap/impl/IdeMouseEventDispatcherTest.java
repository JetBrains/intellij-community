// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.keymap.impl;

import com.intellij.ide.IdeEventQueue;
import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.MouseShortcut;
import com.intellij.openapi.keymap.Keymap;
import com.intellij.openapi.keymap.ex.KeymapManagerEx;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.SkipInHeadlessEnvironment;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.ui.JdkConstants;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JFrame;
import java.awt.GraphicsEnvironment;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

@TestApplication
@SkipInHeadlessEnvironment
public class IdeMouseEventDispatcherTest {
  private static final String OUR_KEYMAP_NAME = "IdeMouseEventDispatcherTestKeymap";
  private static final String OUR_TEST_ACTION = "IdeMouseEventDispatcherTestAction";
  private static final MouseShortcut OUR_SHORTCUT = new MouseShortcut(MouseEvent.BUTTON2, 0, 1);
  private static final @JdkConstants.InputEventMask int MODIFIERS = InputEvent.CTRL_MASK;
  private static final @JdkConstants.InputEventMask int NEW_MODIFIERS = InputEvent.CTRL_DOWN_MASK;
  private static final @JdkConstants.InputEventMask int EXPECTED_MODIFIERS = MODIFIERS | NEW_MODIFIERS;
  private static final MouseShortcut OUR_SHORTCUT_WITH_MODIFIER = new MouseShortcut(MouseEvent.BUTTON1, MODIFIERS, 1);

  private final IdeMouseEventDispatcher myDispatcher = new IdeMouseEventDispatcher();
  private KeymapImpl keymap;
  private Keymap mySavedKeymap;
  private JFrame myEventSource;
  private int myActionExecutionCount;
  private int myActionActualModifiers;

  @BeforeEach
  public void setUp() {
    assumeFalse(GraphicsEnvironment.isHeadless(), "Test cannot be run in headless environment");

    ActionManager.getInstance().registerAction(OUR_TEST_ACTION, new EmptyAction());

    keymap = new KeymapImpl();
    keymap.setName(OUR_KEYMAP_NAME);
    keymap.addShortcut(OUR_TEST_ACTION, OUR_SHORTCUT);
    keymap.addShortcut(OUR_TEST_ACTION, OUR_SHORTCUT_WITH_MODIFIER);
    KeymapManagerEx.getInstanceEx().getSchemeManager().addScheme(keymap, false);
    mySavedKeymap = KeymapManagerEx.getInstanceEx().getActiveKeymap();
    KeymapManagerEx.getInstanceEx().setActiveKeymap(keymap);

    EdtTestUtil.runInEdtAndWait(() -> {
      myEventSource = new JFrame();
      myEventSource.setSize(1,1);
    });
  }

  @AfterEach
  public void tearDown() {
    if (keymap == null) return;
    if (myEventSource != null) {
      EdtTestUtil.runInEdtAndWait(() -> myEventSource.dispose());
    }
    KeymapManagerEx.getInstanceEx().getSchemeManager().removeScheme(keymap);
    KeymapManagerEx.getInstanceEx().setActiveKeymap(mySavedKeymap);
    ActionManager.getInstance().unregisterAction(OUR_TEST_ACTION);
  }

  @Test
  public void testActionTriggering() {
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON2)));
    MouseEvent mouseEvent = new MouseEvent(myEventSource, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON2);
    assertTrue(!dispatch(mouseEvent) && mouseEvent.isConsumed());
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_CLICKED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON2)));
    assertEquals(1, myActionExecutionCount);
  }

  @Test
  public void testActionTriggeringWithModifiers() {
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_PRESSED, 0, MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1)));
    MouseEvent mouseEvent = new MouseEvent(myEventSource, MouseEvent.MOUSE_RELEASED, 0, MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1);
    assertTrue(!dispatch(mouseEvent) && mouseEvent.isConsumed());
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_CLICKED, 0, MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1)));
    assertEquals(1, myActionExecutionCount);
    assertEquals(EXPECTED_MODIFIERS, myActionActualModifiers & EXPECTED_MODIFIERS);
  }

  @Test
  public void testActionTriggeringWithNewModifiers() {
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_PRESSED, 0, NEW_MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1)));
    MouseEvent mouseEvent = new MouseEvent(myEventSource, MouseEvent.MOUSE_RELEASED, 0, NEW_MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1);
    assertTrue(!dispatch(mouseEvent) && mouseEvent.isConsumed());
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_CLICKED, 0, NEW_MODIFIERS, 0, 0, 1, false, MouseEvent.BUTTON1)));
    assertEquals(1, myActionExecutionCount);
    assertEquals(EXPECTED_MODIFIERS, myActionActualModifiers & EXPECTED_MODIFIERS);
  }

  @Test
  public void testActionBlocking() {
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON2)));
    MouseEvent dragEvent = new MouseEvent(myEventSource, MouseEvent.MOUSE_DRAGGED, 0, 0, 0, 0, 0, false, MouseEvent.BUTTON2);
    assertFalse(dispatch(dragEvent));
    EdtTestUtil.runInEdtAndWait(() -> myDispatcher.blockNextEvents(dragEvent, IdeEventQueue.BlockMode.ACTIONS));
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_RELEASED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON2)));
    assertEquals(0, myActionExecutionCount);
  }

  @Test
  public void testModifiersArePickedAtMousePressed() {
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_PRESSED, 0, 0, 0, 0, 1, false, MouseEvent.BUTTON1)));
    assertFalse(dispatch(new MouseEvent(myEventSource, MouseEvent.MOUSE_RELEASED, 0, InputEvent.CTRL_MASK, 0, 0, 1, false, MouseEvent.BUTTON1)));
    assertEquals(0, myActionExecutionCount);
  }

  private boolean dispatch(@NotNull MouseEvent event) {
    return EdtTestUtil.runInEdtAndGet(() -> myDispatcher.dispatchMouseEvent(event));
  }

  private final class EmptyAction extends AnAction {
    private EmptyAction() {
      setEnabledInModalContext(true);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e){
      myActionActualModifiers = e.getModifiers();
      myActionExecutionCount++;
    }
  }

}
