// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.options;

import com.intellij.codeInspection.options.OptMultiSelector.SelectionMode;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.codeInspection.options.OptPane.EMPTY;
import static com.intellij.codeInspection.options.OptPane.checkbox;
import static com.intellij.codeInspection.options.OptPane.group;
import static com.intellij.codeInspection.options.OptPane.multiSelector;
import static com.intellij.codeInspection.options.OptPane.nameWithList;
import static com.intellij.codeInspection.options.OptPane.number;
import static com.intellij.codeInspection.options.OptPane.pane;
import static com.intellij.codeInspection.options.OptPane.string;
import static com.intellij.codeInspection.options.OptPane.tabs;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings("InjectedReferences")
public class OptPaneTest {
  private static final List<OptMultiSelector.OptElement> KINDS = List.of(() -> "Class", () -> "Record");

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

  @Test
  public void nameWithListIsTheOnlyComponent() {
    OptNameWithList component = nameWithList(string("name", "Name"), multiSelector("kinds", KINDS, SelectionMode.SINGLE));
    assertEquals(List.of("name", "kinds"), ContainerUtil.map(pane(component).allControls(), OptControl::bindId));
    assertThrows(IllegalArgumentException.class, () -> pane(component, checkbox("one", "One")));
    assertThrows(IllegalArgumentException.class, () -> pane(checkbox("one", "One"), component));
    assertThrows(IllegalArgumentException.class, () -> pane(group("Group", component)));
  }

  @Test
  public void nameWithListPrefix() {
    OptPane pane = pane(nameWithList(string("name", "Name"), multiSelector("kinds", KINDS, SelectionMode.SINGLE))).prefix("form");
    assertEquals(List.of("form.name", "form.kinds"), ContainerUtil.map(pane.allControls(), OptControl::bindId));
  }

  @Test
  public void nameWithListNeedsOneSelectedElement() {
    OptString name = string("name", "Name");
    for (SelectionMode mode : List.of(SelectionMode.SINGLE_OR_EMPTY, SelectionMode.MULTIPLE, SelectionMode.MULTIPLE_OR_EMPTY)) {
      assertThrows(IllegalArgumentException.class, () -> nameWithList(name, multiSelector("kinds", KINDS, mode)));
    }
    assertThrows(IllegalArgumentException.class, () -> nameWithList(name, multiSelector("kinds", List.of(), SelectionMode.SINGLE)));
  }
}
