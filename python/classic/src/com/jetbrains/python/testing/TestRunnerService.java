// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.SettingsCategory;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.FilenameIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.xmlb.XmlSerializerUtil;
import com.jetbrains.python.PythonFileType;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.jetbrains.python.project.PyProjectSettingsKey;
import com.jetbrains.python.project.PyProjectSettingsStore;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.concurrent.TimeUnit;

/**
 * The test runner of a {@link PyProject}. The host of the project stores it, see {@link PyProjectSettingsKey}. An instance
 * without a project shows the settings for new projects.
 */
public final class TestRunnerService {

  static final String MODULE_STATE_COMPONENT = "TestRunnerService";

  private static final PyProjectSettingsKey<ServiceState> KEY =
    new PyProjectSettingsKey<>(MODULE_STATE_COMPONENT, ServiceState.class, ServiceState::new, () -> AppService.getInstance().getState());

  private static final TestRunnerDetector DETECTOR = new TestRunnerDetector();

  private final @NotNull PyProjectSettingsStore<ServiceState> myStore;

  private TestRunnerService(@NotNull PyProjectSettingsStore<ServiceState> store) {
    myStore = store;
  }

  /** The test runner of {@code pyProject}. */
  @ApiStatus.Internal
  public static @NotNull TestRunnerService getInstance(@NotNull PyProject pyProject) {
    return new TestRunnerService(KEY.storeOf(pyProject));
  }

  /**
   * The test runner of the Python project of {@code module}, see {@link PyProjectSettingsKey#storeOf(Module)}.
   * A missing module, or a module that cannot store settings, gives the settings for new projects.
   * A module without a Python project gives the default settings, and a change of them is not stored.
   * New code calls {@link #getInstance(PyProject)}.
   */
  public static @NotNull TestRunnerService getInstance(@Nullable Module module) {
    return new TestRunnerService(KEY.storeOf(module));
  }

  /**
   * The test runner of the Python project of {@code element}. A module that is no Python project yet keeps a test
   * runner too, see {@link PyProjectRootsKt#getPyProjectCandidate}. {@code null} when no module holds the element.
   */
  @ApiStatus.Internal
  @RequiresReadLock
  public static @Nullable TestRunnerService findInstance(@NotNull PsiElement element) {
    PyProject pyProject = PyProjectRootsKt.getPyProjectCandidate(element);
    return pyProject != null ? new TestRunnerService(KEY.storeOf(pyProject)) : null;
  }

  /** The settings for new projects. */
  @ApiStatus.Internal
  public static @NotNull TestRunnerService getTemplate() {
    return new TestRunnerService(KEY.templateStore());
  }

  /**
   * Sets up the test runner of {@code pyProject} when the IDE opens its directory as a new project. A project from the
   * wizard gets the settings for new projects. Another project gets the test runner that its files show. A project that
   * stores a test runner keeps it.
   */
  @ApiStatus.Internal
  public static void configure(@NotNull PyProject pyProject, boolean newProject) {
    if (KEY.hasStoredState(pyProject)) return;
    if (newProject) {
      KEY.applyTemplate(pyProject);
      return;
    }
    AppExecutorUtil.getAppScheduledExecutorService().schedule(() -> detect(pyProject), 10, TimeUnit.SECONDS);
  }

  private static void detect(@NotNull PyProject pyProject) {
    Collection<VirtualFile> pyFiles = ReadAction.nonBlocking(() -> {
        String extension = PythonFileType.INSTANCE.getDefaultExtension();
        GlobalSearchScope scope = GlobalSearchScope.projectScope(pyProject.getProject());
        return FilenameIndex.getAllFilesByExt(pyProject.getProject(), extension, scope).stream()
          .filter(file -> PyProjectRootsKt.containsFile(pyProject, file))
          .toList();
      })
      .inSmartMode(pyProject.getProject())
      .executeSynchronously();
    ServiceState detected = DETECTOR.detect(pyProject, pyFiles);
    if (detected != null) {
      KEY.storeOf(pyProject).write(detected);
    }
    else {
      ApplicationManager.getApplication().invokeAndWait(() -> KEY.applyTemplate(pyProject));
    }
  }

  public @NotNull PyAbstractTestFactory<?> getSelectedFactory() {
    return PyTestsSharedKt.getFactoryByIdOrDefault(getProjectConfiguration());
  }

  public void setSelectedFactory(@NotNull PyAbstractTestFactory<?> factory) {
    setProjectConfiguration(factory.getId());
  }

  /**
   * Use {@link #setSelectedFactory(PyAbstractTestFactory)} instead
   */
  public void setProjectConfiguration(@NotNull String projectConfiguration) {
    myStore.update(state -> state.PROJECT_TEST_RUNNER = projectConfiguration);
  }

  /**
   * Use {@link #getSelectedFactory()} instead
   */
  public @NotNull String getProjectConfiguration() {
    return myStore.read().PROJECT_TEST_RUNNER;
  }

  static final class ServiceState {
    public @NotNull String PROJECT_TEST_RUNNER;

    ServiceState(@NotNull String projectTestRunner) {
      assert !projectTestRunner.isEmpty();
      PROJECT_TEST_RUNNER = projectTestRunner;
    }

    ServiceState() {
      this(PythonTestConfigurationType.getInstance().getAutoDetectFactory().getId());
    }
  }

  /** The settings for new projects. */
  @State(name = "AppTestRunnerService", storages = @Storage("TestRunnerService.xml"), category = SettingsCategory.TOOLS)
  static final class AppService implements PersistentStateComponent<ServiceState> {
    private final ServiceState myState = new ServiceState();

    static @NotNull AppService getInstance() {
      return ApplicationManager.getApplication().getService(AppService.class);
    }

    @Override
    public @NotNull ServiceState getState() {
      return myState;
    }

    @Override
    public void loadState(@NotNull ServiceState state) {
      XmlSerializerUtil.copyBean(state, myState);
    }
  }
}
