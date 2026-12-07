// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.ide.actions;

import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

@TestApplication
public class ActionsWithoutUpdateMethodTest {
  @Test
  public void testActionsWithShortcuts() throws Exception {
    ActionsWithoutUpdateMethodTestUtil.assertActionsWithShortcutsOverrideUpdate();
  }
}
