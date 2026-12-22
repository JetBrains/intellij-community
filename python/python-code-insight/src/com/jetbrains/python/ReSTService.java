// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.xmlb.XmlSerializerUtil;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.jetbrains.python.project.PyProjectSettingsKey;
import com.jetbrains.python.project.PyProjectSettingsStore;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * The reStructuredText settings of a {@link PyProject}. The host of the project stores them, see {@link PyProjectSettingsKey}.
 * An instance without a project shows the settings for new projects.
 */
@ApiStatus.Internal
public final class ReSTService {

  static final String MODULE_STATE_COMPONENT = "ReSTService";

  private static final PyProjectSettingsKey<ServiceState> KEY =
    new PyProjectSettingsKey<>(MODULE_STATE_COMPONENT, ServiceState.class, ServiceState::new, () -> AppService.getInstance().getState());

  private final @NotNull PyProjectSettingsStore<ServiceState> myStore;

  private ReSTService(@NotNull PyProjectSettingsStore<ServiceState> store) {
    myStore = store;
  }

  /** The settings of {@code pyProject}. */
  public static @NotNull ReSTService getInstance(@NotNull PyProject pyProject) {
    return new ReSTService(KEY.storeOf(pyProject));
  }

  /**
   * The settings of the Python project of {@code module}, see {@link PyProjectSettingsKey#storeOf(Module)}.
   * A missing module, or a module that cannot store settings, gives the settings for new projects.
   * A module without a Python project gives the default settings, and a change of them is not stored.
   */
  public static @NotNull ReSTService getInstance(@Nullable Module module) {
    return new ReSTService(KEY.storeOf(module));
  }

  /**
   * The settings of the Python project of {@code element}. A module that is no Python project yet keeps settings too,
   * see {@link PyProjectRootsKt#getPyProjectCandidate}. {@code null} when no module holds the element.
   */
  @RequiresReadLock
  public static @Nullable ReSTService findInstance(@NotNull PsiElement element) {
    PyProject pyProject = PyProjectRootsKt.getPyProjectCandidate(element);
    return pyProject != null ? new ReSTService(KEY.storeOf(pyProject)) : null;
  }

  /** The settings of the Python project of {@code file}, as {@link #findInstance(PsiElement)} gives them. */
  @RequiresReadLock
  public static @Nullable ReSTService findInstance(@NotNull Project project, @NotNull VirtualFile file) {
    PyProject pyProject = PyProjectRootsKt.findPyProjectCandidateForFile(project, file);
    return pyProject != null ? new ReSTService(KEY.storeOf(pyProject)) : null;
  }

  /** The settings for new projects. */
  public static @NotNull ReSTService getTemplate() {
    return new ReSTService(KEY.templateStore());
  }

  /**
   * Gives {@code pyProject} the settings for new projects, when the IDE opens its directory as a new project. A project
   * that stores settings keeps them.
   */
  public static void configure(@NotNull PyProject pyProject) {
    KEY.applyTemplate(pyProject);
  }

  public void setWorkdir(String workDir) {
    myStore.update(state -> state.DOC_DIR = workDir);
  }

  public String getWorkdir() {
    return myStore.read().DOC_DIR;
  }

  public boolean txtIsRst() {
    return myStore.read().TXT_IS_RST;
  }

  public void setTxtIsRst(boolean isRst) {
    myStore.update(state -> state.TXT_IS_RST = isRst);
  }

  public static final class ServiceState {
    public String DOC_DIR = "";
    public boolean TXT_IS_RST = false;
  }

  /** The settings for new projects. */
  @State(name = "AppReSTService", storages = @Storage(value = "ReSTService.xml", roamingType = RoamingType.DISABLED))
  public static final class AppService implements PersistentStateComponent<ServiceState> {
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
