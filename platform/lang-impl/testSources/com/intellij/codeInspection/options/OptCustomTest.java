// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.options;

import com.intellij.codeInspection.LocalInspectionTool;
import com.intellij.codeInspection.ui.CustomComponentExtensionWithSwingRenderer;
import com.intellij.codeInspection.ui.UiDslOptPaneRenderer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JLabel;

import static com.intellij.codeInspection.options.OptPane.pane;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class OptCustomTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private static class MyInspection extends LocalInspectionTool {
    @Override
    public @NotNull OptPane getOptionsPane() {
      return pane(
        new OptCustom("x", "2"),
        new OptCustom("y")
      );
    }
  }
  
  @Test
  public void customControls(@TestDisposable Disposable disposable) {
    CustomComponentExtension.EP_NAME.getPoint().registerExtension(
      new CustomComponentExtensionWithSwingRenderer<String>("x") {
        @Override
        public @NotNull String serializeData(String s) {
          return s;
        }

        @Override
        public String deserializeData(@NotNull String data) {
          return data;
        }

        @Override
        public @NotNull JComponent render(String data, @NotNull OptionController controller, @NotNull Project project,
                                          @NotNull Runnable refreshPane) {
          return new JLabel(data);
        }
      }, disposable);
    CustomComponentExtension.EP_NAME.getPoint().registerExtension(
      new CustomComponentExtensionWithSwingRenderer<Void>("y") {
        @Override
        public @NotNull JComponent render(Void data, @NotNull OptionController controller, @NotNull Project project,
                                          @NotNull Runnable refreshPane) {
          return new JButton("3");
        }
      }, disposable);
    MyInspection inspection = new MyInspection();
    JComponent component = EdtTestUtil.runInEdtAndGet(() -> new UiDslOptPaneRenderer().render(inspection.getOptionController(), 
                                                                                               inspection.getOptionsPane(), disposable,
                                                                                               projectFixture.get()));
    JButton button = UIUtil.findComponentOfType(component, JButton.class);
    assertEquals("3", button.getText());
    JLabel label = UIUtil.findComponentOfType(component, JLabel.class);
    assertEquals("2", label.getText());
  }
}
