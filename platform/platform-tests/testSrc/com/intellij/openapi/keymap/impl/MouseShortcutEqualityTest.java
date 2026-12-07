/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.openapi.keymap.impl;

import com.intellij.openapi.actionSystem.MouseShortcut;
import com.intellij.openapi.actionSystem.PressureShortcut;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

@TestApplication
public class MouseShortcutEqualityTest {
  @Test
  public void testTheSameMouseShortcutIsEqual () {
    MouseShortcut mouseShortcut = new MouseShortcut(MouseEvent.BUTTON1, 0, 1);

    assertEquals(mouseShortcut, mouseShortcut, "The same MouseShortcut should be equals to itself");

    mouseShortcut = new MouseShortcut(MouseEvent.BUTTON2, 0, 1);

    assertEquals(mouseShortcut, mouseShortcut, "The same MouseShortcut should be equals to itself");

    mouseShortcut = new MouseShortcut(MouseEvent.BUTTON1, InputEvent.ALT_DOWN_MASK, 1);

    assertEquals(mouseShortcut, mouseShortcut, "The same MouseShortcut should be equals to itself");

    mouseShortcut = new MouseShortcut(MouseEvent.BUTTON1, InputEvent.CTRL_DOWN_MASK, 2);

    assertEquals(mouseShortcut, mouseShortcut, "The same MouseShortcut should be equals to itself");
  }

  @Test
  public void testEqualMouseShortcutsAreEqual () {
    assertEquals(new MouseShortcut(MouseEvent.BUTTON1, 0, 1),
                 new MouseShortcut(MouseEvent.BUTTON1, 0, 1),
                 "Mouse shortcuts with equal data are equal");

    assertEquals(new MouseShortcut(MouseEvent.BUTTON2, InputEvent.ALT_DOWN_MASK, 2),
                 new MouseShortcut(MouseEvent.BUTTON2, InputEvent.ALT_DOWN_MASK, 2),
                 "Mouse shortcuts with equal data are equal");
  }

  @Test
  public void testSubclassesOfMouseEventsAreNotEqualToMouseEvents () {
    MouseShortcut mouseShortcut = new MouseShortcut(MouseEvent.BUTTON2, InputEvent.ALT_DOWN_MASK, 2);
    PressureShortcut pressureShortcut = new PressureShortcut(1);
    assertNotEquals(mouseShortcut, pressureShortcut, "MouseShortcut is not equal to PressureShortcut");
    assertNotEquals(pressureShortcut, mouseShortcut, "MouseShortcut is not equal to PressureShortcut");
  }

  @Test
  public void testPressureShortcutsWithTheSameDataAreEqual () {
    PressureShortcut pressureShortcut = new PressureShortcut(1);
    PressureShortcut anotherPressureShortcut = new PressureShortcut(1);

    assertEquals(pressureShortcut, anotherPressureShortcut, "Pressure shortcuts with the same data are equal");
  }

  @Test
  public void testUnequalPressureShortcuts () {
    PressureShortcut pressureShortcut = new PressureShortcut(1);
    PressureShortcut anotherPressureShortcut = new PressureShortcut(2);

    assertNotEquals(pressureShortcut, anotherPressureShortcut, "Pressure shortcuts with different data are not equal");
    assertNotEquals(anotherPressureShortcut, pressureShortcut, "Pressure shortcuts with different data are not equal");
  }
}
