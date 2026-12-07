// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions;

import com.intellij.openapi.actionSystem.ActionManager;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.impl.ActionManagerImpl;
import com.intellij.openapi.keymap.Keymap;
import com.intellij.openapi.keymap.ex.KeymapManagerEx;
import org.jetbrains.annotations.TestOnly;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * The check of {@link ActionsWithoutUpdateMethodTest}. Each test class calls it on its own classpath.
 */
@TestOnly
public final class ActionsWithoutUpdateMethodTestUtil {
  private static final List<String> PLATFORM_WIDE_ACTIONS = Arrays.asList(
    "TestGestureAction",
    "Synchronize",
    "SaveAll",
    "ShowProjectStructureSettings",
    "FocusEditor",
    "SearchEverywhere",
    "Terminal.SmartCommandExecution.Run",
    "Terminal.SmartCommandExecution.Debug",
    "UiInspector",
    "CopyUiLabel"
  );

  private ActionsWithoutUpdateMethodTestUtil() {
  }

  /**
   * Asserts that each registered action with a shortcut in a keymap overrides {@link AnAction#update(AnActionEvent)}.
   * The platform-wide actions are exempt.
   */
  public static void assertActionsWithShortcutsOverrideUpdate() throws NoSuchMethodException {
    Set<String> ids = new HashSet<>();
    for (String id : ((ActionManagerImpl)ActionManager.getInstance()).getActionIds()) {
      for (Keymap keymap : KeymapManagerEx.getInstanceEx().getAllKeymaps()) {
        if (keymap.getShortcuts(id).length > 0 && !PLATFORM_WIDE_ACTIONS.contains(id)) {
          ids.add(id);
        }
      }
    }

    ActionManager mgr = ActionManager.getInstance();
    ArrayList<String> failed = new ArrayList<>();
    for (String id : ids) {
      AnAction action = mgr.getAction(id);
      if (action == null) {
        fail("Can't find action: " + id);
        continue;
      }
      Method updateMethod = action.getClass().getMethod("update", AnActionEvent.class);
      if (updateMethod.getDeclaringClass() == AnAction.class) {
        failed.add(action + " ID: " + mgr.getId(action) + " Class: " + action.getClass());
      }
    }

    assertThat(failed).as("The following actions have shortcuts, but don't have update() method redefined").isEmpty();
  }
}
