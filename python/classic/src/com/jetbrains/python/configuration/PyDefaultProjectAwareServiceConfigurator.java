// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.jetbrains.python.configuration;

import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.platform.DirectoryProjectConfigurator;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.ReSTService;
import com.jetbrains.python.defaultProjectAwareService.PyDefaultProjectAwareModuleConfiguratorImpl;
import com.jetbrains.python.defaultProjectAwareService.PyDefaultProjectAwareService;
import com.jetbrains.python.defaultProjectAwareService.PyDefaultProjectAwareServiceModuleConfigurator;
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.PyDocumentationSettingsDetector;
import com.jetbrains.python.packaging.PyPackageRequirementsSettings;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.testing.TestRunnerService;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
 * Configures {@link PyDefaultProjectAwareService}s
 * for new project.
 */
@ApiStatus.Internal
final class PyDefaultProjectAwareServiceConfigurator implements DirectoryProjectConfigurator {
  private static final PyDocumentationSettingsDetector PY_DOCUMENTATION_SETTINGS_DETECTOR = new PyDocumentationSettingsDetector();

  /** The module scan and the service configurators run on a background thread; see {@link PyDefaultProjectAwareModuleConfiguratorImpl}. */
  @Override
  public boolean isEdtRequired() {
    return false;
  }

  @Override
  @SuppressWarnings("deprecation") // The configurators set up a module.
  public void configureProject(@NotNull Project project,
                               @NotNull VirtualFile baseDir,
                               @NotNull Ref<Module> moduleRef,
                               boolean isProjectCreatedWithWizard) {
    final Application application = ApplicationManager.getApplication();
    if (application.isUnitTestMode()) {
      return;
    }

    final PyProject pyProject = ContainerUtil.getFirstItem(PyProjectKt.getPyProjectsWithoutJpsSync(project));
    if (pyProject != null) {
      updateServices(pyProject.getResidesOnModule(), isProjectCreatedWithWizard);
    }
  }

  private static void updateServices(@NotNull Module module, boolean newProject) {
    List<PyDefaultProjectAwareServiceModuleConfigurator> configurators = Arrays.asList(
      TestRunnerService.getConfigurator(),
      new PyDefaultProjectAwareModuleConfiguratorImpl<>(PyDocumentationSettings.SERVICE_CLASSES, PY_DOCUMENTATION_SETTINGS_DETECTOR),
      ReSTService.getConfigurator(),
      PyPackageRequirementsSettings.getConfigurator());
    for (PyDefaultProjectAwareServiceModuleConfigurator configurator : configurators) {
      configurator.configureModule(module, newProject);
    }
  }
}
