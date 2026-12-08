// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ui;

import com.intellij.codeInspection.options.CustomComponentExtension;
import com.intellij.codeInspection.options.OptControl;
import com.intellij.codeInspection.options.OptCustom;
import com.intellij.codeInspection.options.OptMultiSelector;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptString;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.text.JTextComponent;
import java.util.List;
import java.util.function.Supplier;

@ApiStatus.Experimental
public final class OptPaneUtils {
  /**
   * Shows UI dialog to edit the specified {@link OptionContainer}.
   *
   * @param project   current project
   * @param data      data container to edit
   * @param title     dialog title
   * @param onSuccess code to run on success
   */
  public static void editOptions(@NotNull Project project,
                                 @NotNull OptionContainer data,
                                 @NlsContexts.DialogTitle String title,
                                 @NotNull Runnable onSuccess) {
    @NotNull Supplier<@NotNull OptPane> paneSupplier = data::getOptionsPane;
    OptPane pane = paneSupplier.get();
    if (pane.equals(OptPane.EMPTY)) {
      throw new IllegalArgumentException("OptPane is not defined for " + data.getClass().getName());
    }
    if (ContainerUtil.getOnlyItem(pane.components()) instanceof OptString stringCtl &&
        stringCtl.validator() instanceof StringValidatorWithSwingSelector validator) {
      // Single control with selector: just call the selector
      String result = validator.select(project);
      if (result != null) {
        stringCtl.setValue(data, result);
        onSuccess.run();
      }
      return;
    }
    if (ContainerUtil.getOnlyItem(pane.components()) instanceof OptCustom customCtl &&
        CustomComponentExtension.find(customCtl.componentId()) instanceof CustomComponentExtensionWithSwingSelector<?> selector) {
      // Single custom control with selector: just call the selector
      if (selector.select(customCtl, data.getOptionController(), project)) {
        onSuccess.run();
      }
      return;
    }

    // TODO: execute validator on focus
    DialogBuilder builder = new DialogBuilder(project).title(title);
    String helpId = pane.helpId();
    if (helpId != null) {
      builder.setHelpId(helpId);
    }
    JComponent component = OptionPaneRenderer.getInstance().render(data.getOptionController(), paneSupplier, builder, project);
    builder.setCenterPanel(component);
    JComponent toFocus = UIUtil.uiTraverser(component)
      .filter(JComponent.class)
      .find(c -> c instanceof JTextComponent || c instanceof JComboBox<?> || c instanceof AbstractButton || c instanceof JList<?>);
    if (toFocus != null) {
      builder.setPreferredFocusComponent(toFocus);
    }
    builder.setOkOperation(() -> {
      String error = findSelectionError(paneSupplier.get(), data);
      builder.setErrorText(error);
      if (error == null) {
        builder.getDialogWrapper().close(DialogWrapper.OK_EXIT_CODE);
      }
    });
    if (builder.showAndGet()) {
      onSuccess.run();
    }
  }

  /**
   * @return the message of the first {@link OptMultiSelector#validator()} that rejects the current selection, or null
   */
  private static @NlsContexts.DialogMessage @Nullable String findSelectionError(@NotNull OptPane pane, @NotNull OptionContainer data) {
    for (OptControl control : pane.allControls()) {
      if (control instanceof OptMultiSelector selector && selector.validator() != null &&
          data.getOptionController().getOption(selector.bindId()) instanceof List<?> selection) {
        @SuppressWarnings("unchecked")
        String error = selector.validator().getErrorMessage((List<? extends OptMultiSelector.OptElement>)selection);
        if (error != null) return error;
      }
    }
    return null;
  }
}
