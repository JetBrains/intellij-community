// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.configuration;

import com.intellij.openapi.options.UnnamedConfigurable;
import com.intellij.openapi.project.Project;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.project.PyProject;
import org.jetbrains.annotations.NotNull;

final class PyIntegratedToolsModulesConfigurable extends PyProjectAwareProjectConfigurable<UnnamedConfigurable> {
  PyIntegratedToolsModulesConfigurable(@NotNull Project project) {
    super(project, PyBundle.message("configurable.PyIntegratedToolsModulesConfigurable.display.name"), "reference-python-integrated-tools");
  }

  @Override
  protected @NotNull UnnamedConfigurable createPyProjectConfigurable(@NotNull PyProject pyProject) {
    return new PyIntegratedToolsConfigurable(pyProject);
  }

  @Override
  protected @NotNull UnnamedConfigurable createDefaultProjectConfigurable() {
    return new PyIntegratedToolsConfigurable();
  }
}