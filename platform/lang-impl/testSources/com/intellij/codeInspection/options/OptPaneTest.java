// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.options;

import org.junit.jupiter.api.Test;

import static com.intellij.codeInspection.options.OptPane.EMPTY;
import static com.intellij.codeInspection.options.OptPane.checkbox;
import static com.intellij.codeInspection.options.OptPane.number;
import static com.intellij.codeInspection.options.OptPane.pane;
import static com.intellij.codeInspection.options.OptPane.tabs;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("InjectedReferences")
public class OptPaneTest {
  @Test
  public void construction() {
    assertEquals(EMPTY, pane());
    assertEquals(2, pane(checkbox("one", "One"), checkbox("two", "Two")).components().size());
    assertThrows(IllegalArgumentException.class,
                 () -> 
                   pane(
                     checkbox("one", "One"), 
                     checkbox("two", "Two", 
                              checkbox("one", "Three"))));
  }
  
  @Test
  public void findControl() {
    OptPane pane = pane(
      checkbox("one", "One"),
      checkbox("two", "Two",
               checkbox("three", "Three"),
               number("four", "Four", 0, 10)));
    OptControl four = pane.findControls("four").getFirst();
    assertInstanceOf(OptNumber.class, four);
    OptControl three = pane.findControls("three").getFirst();
    assertTrue(three instanceof OptCheckbox checkbox && checkbox.label().label().equals("Three"));
  }
  
  @Test
  public void asTab() {
    OptPane pane1 = pane(checkbox("one", "One"),
                        checkbox("two", "Two"));
    OptPane pane2 = pane(checkbox("three", "Three"),
                        checkbox("four", "Four"));
    OptPane result = pane(tabs(
      pane1.asTab("Tab1"),
      pane2.asTab("Tab2")
    ));
    OptControl three = result.findControls("three").getFirst();
    assertTrue(three instanceof OptCheckbox checkbox && checkbox.label().label().equals("Three"));
  }
  
  @Test
  public void asCheckbox() {
    OptPane pane = pane(checkbox("nested", "Nested"));
    OptPane outer = pane(pane.asCheckbox("outer", "Outer"));
    assertTrue(outer.findControls("nested").getFirst() instanceof OptCheckbox checkbox && checkbox.label().label().equals("Nested"));
  }
}
