// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ui;

import com.intellij.codeInspection.options.CustomComponentExtension;
import com.intellij.codeInspection.options.OptCustom;
import com.intellij.codeInspection.options.OptPane;
import com.intellij.codeInspection.options.OptString;
import com.intellij.codeInspection.options.OptionContainer;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogBuilder;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.ui.ScreenUtil;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import javax.swing.AbstractButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JList;
import javax.swing.text.JTextComponent;
import java.awt.Dimension;
import java.util.function.Supplier;

@ApiStatus.Experimental
public final class OptPaneUtils {
  /** The part of the screen height that a form takes at most, see {@link #createScrollPane}. */
  private static final double MAX_SCREEN_PART = 0.7;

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
    OptionController controller = data.getOptionController().onValueSet((bindId, value) -> showFormError(builder, data));
    JComponent component = OptionPaneRenderer.getInstance().render(controller, paneSupplier, builder, project,
                                                                   OptionPaneRendererSettings.DEFAULT.withSelectAllButtons());
    builder.setCenterPanel(createScrollPane(component));
    JComponent toFocus = UIUtil.uiTraverser(component)
      .filter(JComponent.class)
      .find(c -> c instanceof JTextComponent || c instanceof JComboBox<?> || c instanceof AbstractButton || c instanceof JList<?>);
    if (toFocus != null) {
      builder.setPreferredFocusComponent(toFocus);
    }
    builder.setOkOperation(() -> {
      showFormError(builder, data);
      if (data.findFormError() == null) {
        builder.getDialogWrapper().close(DialogWrapper.OK_EXIT_CODE);
      }
    });
    if (builder.showAndGet()) {
      onSuccess.run();
    }
  }

  /**
   * Shows the {@linkplain OptionContainer#findFormError() error of the values} of {@code data} in the dialog, and disables OK while it is
   * there. The dialog checks the values after each change and on OK, so the start values show no error before the user acts, as a
   * validator of one control does.
   */
  private static void showFormError(@NotNull DialogBuilder builder, @NotNull OptionContainer data) {
    OptionContainer.FormError error = data.findFormError();
    builder.setErrorText(error == null ? null : error.message());
    builder.setOkActionEnabled(error == null);
  }

  /**
   * A form taller than {@link #MAX_SCREEN_PART} of the screen scrolls, so the buttons of the dialog stay on the screen.
   * A lower form keeps its own height and shows no scroll bar.
   */
  private static @NotNull JComponent createScrollPane(@NotNull JComponent component) {
    JBScrollPane scrollPane = new JBScrollPane(component) {
      @Override
      public Dimension getPreferredSize() {
        Dimension size = super.getPreferredSize();
        int maxHeight = (int)(ScreenUtil.getMainScreenBounds().height * MAX_SCREEN_PART);
        if (size.height <= maxHeight) return size;
        // The vertical scroll bar takes a part of the width, so the form gets it back and needs no horizontal scroll bar.
        return new Dimension(size.width + getVerticalScrollBar().getPreferredSize().width, maxHeight);
      }
    };
    scrollPane.setBorder(JBUI.Borders.empty());
    return scrollPane;
  }
}