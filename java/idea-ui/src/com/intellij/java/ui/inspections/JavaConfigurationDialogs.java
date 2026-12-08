// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.ui.inspections;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.generation.EqualsHashCodeTemplatesManager;
import com.intellij.codeInsight.generation.GenerateGetterSetterHandlerBase;
import com.intellij.codeInsight.generation.GetterTemplatesManager;
import com.intellij.codeInsight.generation.SetterTemplatesManager;
import com.intellij.codeInsight.generation.ui.TemplateChooserStep;
import com.intellij.codeInsight.options.JavaConfigurationDialogInfo;
import com.intellij.codeInsight.options.JavaConfigurationDialogKind;
import com.intellij.codeInspection.ex.EntryPointsManagerBase;
import com.intellij.codeInspection.ex.impl.EntryPointsManagerImpl;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.codeInspection.ui.CustomComponentExtensionWithSwingRenderer;
import com.intellij.java.JavaBundle;
import com.intellij.java.ui.generate.GenerateToStringSettingsDialog;
import com.intellij.lang.Language;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.packageDependencies.ui.DependencyConfigurable;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JPanel;
import java.awt.Component;

public final class JavaConfigurationDialogs extends CustomComponentExtensionWithSwingRenderer<JavaConfigurationDialogInfo> {
  public JavaConfigurationDialogs() {
    super("java.option.buttons");
  }

  @Override
  public @NotNull JComponent render(JavaConfigurationDialogInfo info,
                                    @NotNull OptionController controller,
                                    @NotNull Project project,
                                    @NotNull Runnable refreshPane) {
    if (project.isDefault()) {
      // Do not provide button for default project
      return new JPanel();
    }
    JButton button = new JButton(getButtonLabel(info.kind()));
    button.addActionListener(_ -> {
      showDialog(button, info, project);
      if (info.kind() == JavaConfigurationDialogKind.TO_STRING_TEMPLATE_SETTINGS ||
          info.kind() == JavaConfigurationDialogKind.GETTER_TEMPLATES ||
          info.kind() == JavaConfigurationDialogKind.SETTER_TEMPLATES ||
          info.kind() == JavaConfigurationDialogKind.EQUALS_HASH_CODE_TEMPLATES) {
        // The dialog can add, remove or rename the templates that the pane shows.
        refreshPane.run();
      }
    });
    return button;
  }

  private static @Nls String getButtonLabel(@NotNull JavaConfigurationDialogKind data) {
    return switch (data) {
      case NULLABILITY_ANNOTATIONS, NULLABILITY_ANNOTATIONS_INSTRUMENTATION -> JavaBundle.message("configure.annotations.option");
      case IMPLICIT_WRITE_ANNOTATIONS, ENTRY_POINT_ANNOTATIONS -> JavaBundle.message("button.annotations");
      case ENTRY_POINT_CODE_PATTERNS -> JavaBundle.message("button.code.patterns");
      case DEPENDENCY_CONFIGURATION -> CodeInsightBundle.message("jvm.inspections.dependency.configure.button.text");
      case TO_STRING_TEMPLATE_SETTINGS, GETTER_TEMPLATES, SETTER_TEMPLATES,
           EQUALS_HASH_CODE_TEMPLATES -> JavaBundle.message("button.text.settings");
    };
  } 
  
  public static void showDialog(@Nullable Component parent, @NotNull JavaConfigurationDialogInfo data, @NotNull Project project) {
    switch (data.kind()) {
      case NULLABILITY_ANNOTATIONS -> NullableNotNullDialog.showDialog(project, false);
      case NULLABILITY_ANNOTATIONS_INSTRUMENTATION -> NullableNotNullDialog.showDialog(project, true);
      case ENTRY_POINT_CODE_PATTERNS -> EntryPointsManagerImpl.showEntryPointsDialog(project);
      case IMPLICIT_WRITE_ANNOTATIONS -> EntryPointsManagerBase.getInstance(project).configureAnnotations(true);
      case ENTRY_POINT_ANNOTATIONS -> EntryPointsManagerBase.getInstance(project).configureAnnotations(false);
      case DEPENDENCY_CONFIGURATION -> ShowSettingsUtil.getInstance().editConfigurable(parent, new DependencyConfigurable(project));
      case TO_STRING_TEMPLATE_SETTINGS -> GenerateToStringSettingsDialog.show(parent, project, data.language());
      case GETTER_TEMPLATES -> GenerateGetterSetterHandlerBase.editTemplates(parent, project, GetterTemplatesManager.getInstance(),
                                                                             JavaBundle.message("generate.getter.template"));
      case SETTER_TEMPLATES -> GenerateGetterSetterHandlerBase.editTemplates(parent, project, SetterTemplatesManager.getInstance(),
                                                                             JavaBundle.message("generate.setter.template"));
      case EQUALS_HASH_CODE_TEMPLATES -> TemplateChooserStep.editTemplates(parent, project, EqualsHashCodeTemplatesManager.getInstance());
    }
  }

  @Override
  public @NotNull String serializeData(JavaConfigurationDialogInfo info) {
    return info.kind().name() + ":" + info.language().getID();
  }

  @Override
  public JavaConfigurationDialogInfo deserializeData(@NotNull String data) {
    String[] parts = data.split(":");
    if (parts.length != 2) {
      throw new IllegalArgumentException(data);
    }
    Language language = Language.findLanguageByID(parts[1]);
    if (language == null) {
      throw new IllegalArgumentException("No language: " + parts[1]);
    }
    return new JavaConfigurationDialogInfo(JavaConfigurationDialogKind.valueOf(parts[0]), language);
  }
}
