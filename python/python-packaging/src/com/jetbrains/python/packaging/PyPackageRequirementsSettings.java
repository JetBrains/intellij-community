// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PersistentStateComponent;
import com.intellij.openapi.components.RoamingType;
import com.intellij.openapi.components.State;
import com.intellij.openapi.components.Storage;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.util.xmlb.XmlSerializerUtil;
import com.intellij.util.xmlb.annotations.OptionTag;
import com.jetbrains.python.packaging.requirementsTxt.PythonRequirementTxtSdkUtils;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectSettingsKey;
import com.jetbrains.python.project.PyProjectSettingsStore;
import com.jetbrains.python.sdk.PythonSdkAdditionalData;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;

/**
 * The requirements settings of a {@link PyProject}. The host of the project stores them, see {@link PyProjectSettingsKey}.
 * An instance without a project shows the settings for new projects.
 */
@ApiStatus.Internal
public final class PyPackageRequirementsSettings {

  static final String MODULE_STATE_COMPONENT = "PackageRequirementsSettings";

  private static final PyProjectSettingsKey<ServiceState> KEY =
    new PyProjectSettingsKey<>(MODULE_STATE_COMPONENT, ServiceState.class, ServiceState::new, () -> AppService.getInstance().getState());

  private final @NotNull PyProjectSettingsStore<ServiceState> myStore;

  private PyPackageRequirementsSettings(@NotNull PyProjectSettingsStore<ServiceState> store) {
    myStore = store;
  }

  /** The settings of {@code pyProject}. */
  public static @NotNull PyPackageRequirementsSettings getInstance(@NotNull PyProject pyProject) {
    return new PyPackageRequirementsSettings(KEY.storeOf(pyProject));
  }

  /**
   * The settings of the Python project of {@code module}, see {@link PyProjectSettingsKey#storeOf(Module)}.
   * A missing module, or a module that cannot store settings, gives the settings for new projects.
   * A module without a Python project gives the default settings, and a change of them is not stored.
   */
  public static @NotNull PyPackageRequirementsSettings getInstance(@Nullable Module module) {
    return new PyPackageRequirementsSettings(KEY.storeOf(module));
  }

  /** The settings for new projects. */
  public static @NotNull PyPackageRequirementsSettings getTemplate() {
    return new PyPackageRequirementsSettings(KEY.templateStore());
  }

  /**
   * Gives {@code pyProject} the settings for new projects, when the IDE opens its directory as a new project. A project
   * that stores settings keeps them.
   */
  public static void configure(@NotNull PyProject pyProject) {
    KEY.applyTemplate(pyProject);
  }

  /**
   * @deprecated Use {@link PythonRequirementTxtSdkUtils#resolvePersistedRequirementsFile(Sdk)} instead.
   */
  @Deprecated(forRemoval = true)
  public @NotNull String getRequirementsPath() {
    return myStore.read().myRequirementsPath;
  }

  /**
   * @deprecated Use {@link PythonRequirementTxtSdkUtils#saveRequirementsTxtPath(Project, Sdk, Path)} instead.
   */
  @Deprecated(forRemoval = true)
  public void setRequirementsPath(@NotNull String path) {
    myStore.update(state -> state.myRequirementsPath = path);
  }

  public boolean getSpecifyVersion() {
    return myStore.read().myVersionSpecifier != PyRequirementsVersionSpecifierType.NO_VERSION;
  }

  public PyRequirementsVersionSpecifierType getVersionSpecifier() {
    return myStore.read().myVersionSpecifier;
  }

  public void setVersionSpecifier(PyRequirementsVersionSpecifierType versionSpecifier) {
    myStore.update(state -> state.myVersionSpecifier = versionSpecifier);
  }

  public boolean getRemoveUnused() {
    return myStore.read().myRemoveUnused;
  }

  public boolean setRemoveUnused(boolean removeUnused) {
    myStore.update(state -> state.myRemoveUnused = removeUnused);
    return removeUnused;
  }

  public boolean getModifyBaseFiles() {
    return myStore.read().myModifyBaseFiles;
  }

  public boolean setModifyBaseFiles(boolean modifyBaseFiles) {
    myStore.update(state -> state.myModifyBaseFiles = modifyBaseFiles);
    return modifyBaseFiles;
  }

  public boolean getKeepMatchingSpecifier() {
    return myStore.read().myKeepMatchingSpecifier;
  }

  public void setKeepMatchingSpecifier(boolean forceUpdateVersionSpecifier) {
    myStore.update(state -> state.myKeepMatchingSpecifier = forceUpdateVersionSpecifier);
  }

  public static final class ServiceState {
    /**
     * @deprecated Use {@link PythonRequirementTxtSdkUtils#resolvePersistedRequirementsFile(Sdk)} instead.
     */
    @Deprecated(forRemoval = true)
    @OptionTag("requirementsPath") public @NotNull String myRequirementsPath = PythonSdkAdditionalData.REQUIREMENT_TXT_DEFAULT.toString();

    @OptionTag("versionSpecifier") public @NotNull PyRequirementsVersionSpecifierType myVersionSpecifier =
      PyRequirementsVersionSpecifierType.COMPATIBLE;

    @OptionTag("removeUnused")
    public boolean myRemoveUnused = false;

    @OptionTag("modifyBaseFiles")
    public boolean myModifyBaseFiles = false;

    @OptionTag("keepMatchingSpecifier")
    public boolean myKeepMatchingSpecifier = true;
  }

  /** The settings for new projects. */
  @State(name = "AppPackageRequirementsSettings", storages = @Storage(value = "PackageRequirementsSettings.xml", roamingType = RoamingType.DISABLED))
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
