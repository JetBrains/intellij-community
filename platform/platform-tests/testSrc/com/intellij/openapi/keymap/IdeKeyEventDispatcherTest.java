// Copyright 2000-2017 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.keymap;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.KeyboardShortcut;
import com.intellij.openapi.actionSystem.Shortcut;
import com.intellij.openapi.keymap.ex.KeymapManagerEx;
import com.intellij.openapi.keymap.impl.IdeKeyEventDispatcher;
import com.intellij.openapi.keymap.impl.KeymapImpl;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.system.OS;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.swing.JTextField;
import javax.swing.KeyStroke;
import java.awt.event.InputEvent;
import java.awt.event.KeyEvent;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class IdeKeyEventDispatcherTest {
  private static final String ACTION_EMPTY = "!!!EmptyAction";
  private static final String ACTION_DISABLED_EMPTY = "!!!DisabledEmptyAction";
  private static final String OUR_KEYMAP_NAME = "IdeKeyEventDispatcherTestKeymap";

  private final JTextField myTextField = new JTextField();
  private KeymapImpl myKeymap;
  private Keymap mySavedKeymap;

  @BeforeEach
  public void setUp() {
    myKeymap = new KeymapImpl();
    myKeymap.setName(OUR_KEYMAP_NAME);
    KeymapManagerEx.getInstanceEx().getSchemeManager().addScheme(myKeymap, false);
    mySavedKeymap = KeymapManagerEx.getInstanceEx().getActiveKeymap();
    KeymapManagerEx.getInstanceEx().setActiveKeymap(myKeymap);

    ActionManager actionManager = ActionManager.getInstance();
    if (actionManager.getAction(ACTION_EMPTY) == null) {
      actionManager.registerAction(ACTION_EMPTY, new EmptyAction());
    }
    myKeymap.addShortcut(ACTION_EMPTY, new KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_LEFT, InputEvent.ALT_MASK), null));

    if (actionManager.getAction(ACTION_DISABLED_EMPTY) == null) {
      actionManager.registerAction(ACTION_DISABLED_EMPTY, new DisabledEmptyAction());
    }
    myKeymap.addShortcut(ACTION_DISABLED_EMPTY, new KeyboardShortcut(KeyStroke.getKeyStroke('z'), KeyStroke.getKeyStroke('z')));
  }

  @AfterEach
  public void tearDown() {
    KeymapManagerEx.getInstanceEx().getSchemeManager().removeScheme(myKeymap);
    KeymapManagerEx.getInstanceEx().setActiveKeymap(mySavedKeymap);
    ActionManager.getInstance().unregisterAction(ACTION_EMPTY);
    ActionManager.getInstance().unregisterAction(ACTION_DISABLED_EMPTY);
  }

  @Test
  public void testKeymapIsEmpty() {
    Keymap activeKeymap = KeymapManagerEx.getInstanceEx().getActiveKeymap();

    for (String actionId : activeKeymap.getActionIdList()) {
      if (ACTION_EMPTY.equals(actionId) || ACTION_DISABLED_EMPTY.equals(actionId)) {
        continue;
      }
      Shortcut[] shortcuts = activeKeymap.getShortcuts(actionId);
      assertEquals(0, shortcuts.length);
    }
  }

  @Test
  public void testOneKeyTyped() {
    IdeKeyEventDispatcher dispatcher = new IdeKeyEventDispatcher(null);

    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_A, 'a')));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, 'a')));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_A, 'a')));
  }

  @Test
  public void testGermanTildaSpace() {
    IdeKeyEventDispatcher dispatcher = new IdeKeyEventDispatcher(null);

    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_PRESSED, 0, 0, KeyEvent.VK_SPACE, ' ')));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, '^')));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_SPACE, ' ')));
  }


  @Test
  public void testJapan() {
    IdeKeyEventDispatcher dispatcher = new IdeKeyEventDispatcher(null);

    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_Q, 'q', KeyEvent.KEY_LOCATION_STANDARD)));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_Q, 'q', KeyEvent.KEY_LOCATION_STANDARD)));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED,'q', KeyEvent.KEY_LOCATION_UNKNOWN)));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED,'q', KeyEvent.KEY_LOCATION_UNKNOWN)));
    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_RELEASED, 0, 0, KeyEvent.VK_ENTER, (char)0, KeyEvent.KEY_LOCATION_STANDARD)));
  }

  @Test
  public void testKeyTypedIfBoundActionDisabled() {
    IdeKeyEventDispatcher dispatcher = new IdeKeyEventDispatcher(null);

    assertFalse(dispatch(dispatcher, new KeyEvent(myTextField, KeyEvent.KEY_TYPED, 0, 0, KeyEvent.VK_UNDEFINED, 'z')));
  }

  /**
   * Checks that when pressing META+SHIFT+MINUS once, we only get one single action invocation
   * instead of redundant events for the same physical key (reported with keyChar '_' / '-' / '_'
   * while the keyCode stays VK_MINUS).
   */
  @Test
  public void testTripleCallRedundancyUnderscoreAndMinusKeys() {
    assumeTrue(OS.CURRENT == OS.macOS, "Only on macOS three events are generated instead of one");
    IdeKeyEventDispatcher dispatcher = new IdeKeyEventDispatcher(null);
    AtomicInteger counter = new AtomicInteger();
    AnAction action = new AnAction() {
      @Override
      public void actionPerformed(@NotNull AnActionEvent e) {
        counter.incrementAndGet();
      }
    };
    String actionId = "TripleCallAction";
    ActionManager.getInstance().registerAction(actionId, action);
    try {
      int metaShift = InputEvent.META_DOWN_MASK | InputEvent.SHIFT_DOWN_MASK;
      myKeymap.addShortcut(actionId, new KeyboardShortcut(KeyStroke.getKeyStroke(KeyEvent.VK_MINUS, metaShift), null));

      assertEquals(0, counter.get(), "Wrong init value");

      // 1. META+SHIFT+MINUS (reports '_' for a German layout)
      KeyEvent event1 = new KeyEvent(myTextField, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), metaShift, KeyEvent.VK_MINUS, '_');
      assertTrue(dispatch(dispatcher, event1));

      assertEquals(1, counter.get(), "Action have been performed");

      // Should be consumed as a redundant event if in STATE_PROCESSED

      // 2. META+MINUS (no shift, reports '-')
      KeyEvent event2 = new KeyEvent(myTextField, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), InputEvent.META_DOWN_MASK, KeyEvent.VK_MINUS, '-');
      assertTrue(dispatch(dispatcher, event2));

      assertEquals(1, counter.get(), "Action should be performed only once");

      // 3. META+SHIFT+MINUS again
      KeyEvent event3 = new KeyEvent(myTextField, KeyEvent.KEY_PRESSED, System.currentTimeMillis(), metaShift, KeyEvent.VK_MINUS, '_');
      assertTrue(dispatch(dispatcher, event3));

      assertEquals(1, counter.get(), "Action should be performed only once");
    }
    finally {
      ActionManager.getInstance().unregisterAction(actionId);
    }
  }

  private static boolean dispatch(@NotNull IdeKeyEventDispatcher dispatcher, @NotNull KeyEvent event) {
    return EdtTestUtil.runInEdtAndGet(() -> dispatcher.dispatchKeyEvent(event));
  }

  private static class EmptyAction extends AnAction {
    EmptyAction() {
      setEnabledInModalContext(true);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) { }
  }

  private static class DisabledEmptyAction extends AnAction {
    @Override
    public @NotNull ActionUpdateThread getActionUpdateThread() {
      return ActionUpdateThread.BGT;
    }

    @Override
    public void update(@NotNull AnActionEvent e) {
      e.getPresentation().setEnabled(false);
    }

    @Override
    public void actionPerformed(@NotNull AnActionEvent e) { }
  }
}
