// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.options;

import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * Represents a name field with a list of kinds, as in the "New Java Class" popup.
 * It is the only component of its {@link OptPane}. The IDE shows it as a popup without buttons: Enter or a double click accepts the values,
 * and Escape or a click outside cancels them. The popup does not accept an empty name.
 * <p>
 * For example, a form for the name and the kind of a new class:
 * <pre>{@code
 * pane(nameWithList(string("name", "Name"),
 *                   multiSelector("kinds", List.of(classKind, recordKind), SelectionMode.SINGLE)))
 * }</pre>
 * The popup shows an {@linkplain StringValidator error of the name} and an
 * {@linkplain OptionContainer#findFormError() error of the form} at the name field, and stays open.
 *
 * @param name the field for the name
 * @param list the list with {@link OptMultiSelector.SelectionMode#SINGLE one selected element}. An element can have an icon.
 */
@ApiStatus.Experimental
public record OptNameWithList(@NotNull OptString name, @NotNull OptMultiSelector list) implements OptRegularComponent {
  public OptNameWithList {
    if (list.mode() != OptMultiSelector.SelectionMode.SINGLE || list.elements().isEmpty()) {
      throw new IllegalArgumentException("The list must have elements and the mode SINGLE: " + list.bindId());
    }
  }

  @Override
  public @NotNull List<@NotNull OptRegularComponent> children() {
    return List.of(name, list);
  }

  @Override
  public @NotNull OptNameWithList prefix(@NotNull String bindPrefix) {
    return new OptNameWithList(name.prefix(bindPrefix), list.prefix(bindPrefix));
  }
}
