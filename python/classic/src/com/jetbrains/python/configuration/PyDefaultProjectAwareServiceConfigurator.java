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
import com.jetbrains.python.documentation.PyDocumentationSettings;
import com.jetbrains.python.documentation.PyDocumentationSettingsDetector;
import com.jetbrains.python.packaging.PyPackageRequirementsSettings;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.testing.TestRunnerService;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;


/**
 * Sets up the Python Integrated Tools settings of the main Python project when the IDE opens a directory.
 */
@ApiStatus.Internal
final class PyDefaultProjectAwareServiceConfigurator implements DirectoryProjectConfigurator {
  private static final PyDocumentationSettingsDetector PY_DOCUMENTATION_SETTINGS_DETECTOR = new PyDocumentationSettingsDetector();

  /** The file scan and the settings writes run on a background thread, see {@link TestRunnerService#configure}. */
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

    final PyProject pyProject = ContainerUtil.find(PyProjectKt.getPyProjects(project), PyProjectKt::isMain);
    if (pyProject == null) {
      return;
    }
    TestRunnerService.configure(pyProject, isProjectCreatedWithWizard);
    ReSTService.configure(pyProject);
    PyPackageRequirementsSettings.configure(pyProject);
    // The documentation settings are in the basic plugin, which has no Python projects. They stay in the module.
    Module module = pyProject.getPlatformModule();
    if (module != null) {
      new PyDefaultProjectAwareModuleConfiguratorImpl<>(PyDocumentationSettings.SERVICE_CLASSES, PY_DOCUMENTATION_SETTINGS_DETECTOR)
        .configureModule(module, isProjectCreatedWithWizard);
    }
  }
}
