// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.options;

import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * A list of checkboxes that choose items of one kind. Two or more checkboxes have "Select all" and "Unselect all" under them.
 * The buttons change only the checkboxes of the list. A checkbox under one of them keeps its state.
 * <p>
 * For example, "Select all" chooses {@code foo()} and {@code bar()}, and does not change "Make abstract":
 * <pre>
 * [x] foo()
 *       [ ] Make abstract
 * [ ] bar()
 * [Select all] [Unselect all]
 * </pre>
 * Use separate {@linkplain OptCheckbox checkboxes} for options that do not depend on each other.
 *
 * @param children the checkboxes of the list, one under another
 */
@ApiStatus.Experimental
public record OptCheckboxList(@NotNull List<@NotNull OptCheckbox> children) implements OptRegularComponent {
  @Override
  public @NotNull OptCheckboxList prefix(@NotNull String bindPrefix) {
    return new OptCheckboxList(ContainerUtil.map(children, c -> c.prefix(bindPrefix)));
  }
}
