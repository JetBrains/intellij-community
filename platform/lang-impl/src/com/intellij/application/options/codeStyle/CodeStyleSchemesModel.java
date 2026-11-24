// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.application.options.codeStyle;

import com.intellij.application.options.schemes.SchemeNameGenerator;
import com.intellij.application.options.schemes.SchemesModel;
import com.intellij.openapi.application.ApplicationBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleScheme;
import com.intellij.psi.codeStyle.CodeStyleSchemes;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.codeStyle.CodeStyleSettingsManager;
import com.intellij.psi.codeStyle.modifier.CodeStyleSettingsModifier;
import com.intellij.psi.impl.source.codeStyle.CodeStyleSchemeImpl;
import com.intellij.psi.impl.source.codeStyle.CodeStyleSchemesImpl;
import com.intellij.util.EventDispatcher;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantLock;

public final class CodeStyleSchemesModel implements SchemesModel<CodeStyleScheme> {
  private static final Logger LOG = Logger.getInstance(CodeStyleSchemesModel.class);

  private final EventDispatcher<CodeStyleSchemesModelListener> myDispatcher = EventDispatcher.create(CodeStyleSchemesModelListener.class);
  private final Project myProject;
  private boolean myUiEventsEnabled = true;
  private final Object myStateLock = new Object();
  private volatile @Nullable State myState;

  private final @NotNull OverridingStatus myOverridingStatus = new OverridingStatus();

  /**
   * Creates a model that loads the schemes and clones their settings at its first use.
   * Each build of the Settings tree creates a model, and most Settings sessions show no code style page.
   */
  public CodeStyleSchemesModel(@NotNull Project project) {
    myProject = project;
  }

  private @NotNull State state() {
    State state = myState;
    if (state != null) return state;

    boolean justInitialized = false;
    synchronized (myStateLock) {
      state = myState;
      if (state == null) {
        state = new State(myProject);
        myState = state;
        justInitialized = true;
      }
    }
    if (justInitialized) {
      updateOverridingStatus();
    }
    return state;
  }

  private static final class State {
    private final List<CodeStyleScheme> mySchemes = new ArrayList<>();
    private CodeStyleScheme mySelectedScheme;
    private final CodeStyleScheme myProjectScheme;
    private final CodeStyleScheme myDefault;
    private final Map<CodeStyleScheme, CodeStyleSettings> mySettingsToClone = new HashMap<>();

    private State(@NotNull Project project) {
      myProjectScheme = new ProjectScheme(project);
      myDefault = CodeStyleSchemes.getInstance().getDefaultScheme();
      loadSchemes(project);
    }

    private void loadSchemes(@NotNull Project project) {
      mySchemes.clear();
      mySchemes.addAll(CodeStyleSchemesImpl.getSchemeManager().getAllSchemes());
      mySchemes.add(myProjectScheme);
      cloneSchemeSettings();

      CodeStyleSettingsManager projectSettings = CodeStyleSettingsManager.getInstance(project);
      mySelectedScheme = projectSettings.USE_PER_PROJECT_SETTINGS ? myProjectScheme : CodeStyleSchemes.getInstance().findPreferredScheme(projectSettings.PREFERRED_PROJECT_CODE_STYLE);
    }

    private @NotNull CodeStyleSettings getOrCreateCloneSettings(@NotNull CodeStyleScheme scheme) {
      if (!mySettingsToClone.containsKey(scheme)) {
        mySettingsToClone.put(scheme, ModelSettings.createFrom(scheme.getCodeStyleSettings()));
      }
      return mySettingsToClone.get(scheme);
    }

    private void cloneSchemeSettings() {
      for (Iterator<CodeStyleScheme> schemeIterator = mySettingsToClone.keySet().iterator(); schemeIterator.hasNext();) {
        CodeStyleScheme scheme = schemeIterator.next();
        if (!mySchemes.contains(scheme)) {
          schemeIterator.remove();
        }
      }
      for (CodeStyleScheme scheme : mySchemes) {
        CodeStyleSettings current = scheme.getCodeStyleSettings();
        CodeStyleSettings clonedSettings = getOrCreateCloneSettings(scheme);
        clonedSettings.copyFrom(current);
      }
    }
  }

  public void selectScheme(CodeStyleScheme selected, @Nullable Object source) {
    State state = state();
    if (state.mySelectedScheme != selected) {
      state.mySelectedScheme = selected;
      myDispatcher.getMulticaster().currentSchemeChanged(source);
    }
  }

  public void addScheme(final CodeStyleScheme newScheme, boolean changeSelection) {
    State state = state();
    state.mySchemes.add(newScheme);
    myDispatcher.getMulticaster().schemeListChanged();
    if (changeSelection) {
      selectScheme(newScheme, this);
    }
  }

  @Override
  public void removeScheme(final @NotNull CodeStyleScheme scheme) {
    State state = state();
    state.mySchemes.remove(scheme);
    myDispatcher.getMulticaster().schemeListChanged();
    if (state.mySelectedScheme == scheme) {
      selectScheme(state.myDefault, this);
    }
  }

  public @NotNull CodeStyleSettings getCloneSettings(final CodeStyleScheme scheme) {
    return state().getOrCreateCloneSettings(scheme);
  }

  public CodeStyleScheme getSelectedScheme(){
    return state().mySelectedScheme;
  }

  @ApiStatus.Internal
  public void addListener(CodeStyleSchemesModelListener listener) {
    myDispatcher.addListener(listener);
  }

  /**
   * Returns whether the model has loaded its schemes.
   */
  @TestOnly
  @ApiStatus.Internal
  public boolean isLoaded() {
    return myState != null;
  }

  public List<CodeStyleScheme> getSchemes() {
    return Collections.unmodifiableList(state().mySchemes);
  }

  public void reset() {
    State state = myState;
    boolean justInitialized = state == null;
    if (justInitialized) {
      state = state();
    }
    if (!justInitialized) {
      state.loadSchemes(myProject);
    }

    myDispatcher.getMulticaster().schemeListChanged();
    myDispatcher.getMulticaster().currentSchemeChanged(this);

    if (!justInitialized) {
      updateOverridingStatus();
    }
  }

  public void updateClonedSettings() {
    state().cloneSchemeSettings();
  }

  public boolean isUsePerProjectSettings() {
    State state = myState;
    if (state == null) {
      return CodeStyleSettingsManager.getInstance(myProject).USE_PER_PROJECT_SETTINGS;
    }
    return state.mySelectedScheme instanceof ProjectScheme;
  }

  public boolean isSchemeListModified() {
    State state = myState;
    if (state == null) return false;
    CodeStyleSchemes schemes = CodeStyleSchemes.getInstance();
    CodeStyleSettingsManager projectSettings = CodeStyleSettingsManager.getInstance(myProject);
    if (projectSettings.USE_PER_PROJECT_SETTINGS != isProjectScheme(state.mySelectedScheme)) {
      return true;
    }
    if (!isProjectScheme(state.mySelectedScheme) &&
        state.mySelectedScheme != schemes.findPreferredScheme(projectSettings.PREFERRED_PROJECT_CODE_STYLE)) {
      return true;
    }
    Set<CodeStyleScheme> configuredSchemesSet = new HashSet<>(getIdeSchemes(state));
    return !configuredSchemesSet.equals(new HashSet<>(CodeStyleSchemesImpl.getSchemeManager().getAllSchemes()));
  }

  public void apply() {
    State state = state();
    commitClonedSettings(state);
    commitProjectSettings(state);
    CodeStyleSchemesImpl.getSchemeManager().setSchemes(getIdeSchemes(state), state.mySelectedScheme instanceof ProjectScheme ? null : state.mySelectedScheme, null);
    updateOverridingStatus();
  }

  private void commitProjectSettings(@NotNull State state) {
    CodeStyleSettingsManager projectSettingsManager = CodeStyleSettingsManager.getInstance(myProject);
    projectSettingsManager.USE_PER_PROJECT_SETTINGS = isProjectScheme(state.mySelectedScheme);
    projectSettingsManager.PREFERRED_PROJECT_CODE_STYLE = state.mySelectedScheme instanceof ProjectScheme ? null : state.mySelectedScheme.getName();
    CodeStyleSettings projectSettings = state.myProjectScheme.getCodeStyleSettings();
    projectSettings.getModificationTracker().incModificationCount();
    projectSettingsManager.setMainProjectCodeStyle(projectSettings);
  }

  private static void commitClonedSettings(@NotNull State state) {
    for (CodeStyleScheme scheme : state.mySettingsToClone.keySet()) {
      if (!(scheme instanceof ProjectScheme)) {
        CodeStyleSettings settings = scheme.getCodeStyleSettings();
        settings.copyFrom(state.mySettingsToClone.get(scheme));
        settings.getModificationTracker().incModificationCount();
      }
    }
  }

  private static @Unmodifiable @NotNull List<CodeStyleScheme> getIdeSchemes(@NotNull State state) {
    return ContainerUtil.filter(state.mySchemes, scheme -> !(scheme instanceof ProjectScheme));
  }

  public void fireBeforeCurrentSettingsChanged() {
    if (myUiEventsEnabled) myDispatcher.getMulticaster().beforeCurrentSettingsChanged();
  }

  void updateScheme(CodeStyleScheme scheme) {
    CodeStyleSettings clonedSettings = getCloneSettings(scheme);
    clonedSettings.copyFrom(scheme.getCodeStyleSettings());
    myDispatcher.getMulticaster().schemeChanged(scheme);
  }

  public void fireSchemeListChanged() {
    myDispatcher.getMulticaster().schemeListChanged();
  }

  public void fireAfterCurrentSettingsChanged() {
    myDispatcher.getMulticaster().afterCurrentSettingsChanged();
  }

  public void copyToProject(final CodeStyleScheme selectedScheme) {
    State state = state();
    state.myProjectScheme.getCodeStyleSettings().copyFrom(selectedScheme.getCodeStyleSettings());
    myDispatcher.getMulticaster().schemeChanged(state.myProjectScheme);
    commitProjectSettings(state);
    selectScheme(state.myProjectScheme, this);
  }

  public CodeStyleScheme exportProjectScheme(@NotNull String name) {
    State state = state();
    CodeStyleScheme newScheme = createNewScheme(name, state.myProjectScheme);
    ((CodeStyleSchemeImpl)newScheme).setCodeStyleSettings(
      CodeStyleSettingsManager.getInstance().cloneSettings(state.getOrCreateCloneSettings(state.myProjectScheme)));
    addScheme(newScheme, false);

    return newScheme;
  }

  public CodeStyleScheme createNewScheme(final String preferredName, final CodeStyleScheme parentScheme) {
    final boolean isProjectScheme = isProjectScheme(parentScheme);
    return new CodeStyleSchemeImpl(SchemeNameGenerator.getUniqueName(preferredName, parentScheme, name -> containsScheme(name, isProjectScheme)),
                                   false,
                                   parentScheme);
  }

  private @Nullable CodeStyleScheme findSchemeByName(@NotNull State state, final String name, boolean isProjectScheme) {
    for (CodeStyleScheme scheme : state.mySchemes) {
      if (isProjectScheme == isProjectScheme(scheme) && name.equals(scheme.getName())) return scheme;
    }
    return null;
  }

  public CodeStyleScheme getProjectScheme() {
    return state().myProjectScheme;
  }

  @Override
  public boolean canDuplicateScheme(@NotNull CodeStyleScheme scheme) {
    return !isProjectScheme(scheme);
  }

  @Override
  public boolean canResetScheme(@NotNull CodeStyleScheme scheme) {
    return scheme.isDefault();
  }

  @Override
  public boolean canDeleteScheme(@NotNull CodeStyleScheme scheme) {
    return !isProjectScheme(scheme) && !scheme.isDefault();
  }

  @Override
  public boolean isProjectScheme(@NotNull CodeStyleScheme scheme) {
    return scheme instanceof ProjectScheme;
  }

  @Override
  public boolean canRenameScheme(@NotNull CodeStyleScheme scheme) {
    return canDeleteScheme(scheme);
  }

  @Override
  public boolean containsScheme(@NotNull String name, boolean isProjectScheme) {
    State state = state();
    return findSchemeByName(state, name, isProjectScheme) != null;
  }

  @Override
  public boolean differsFromDefault(@NotNull CodeStyleScheme scheme) {
    CodeStyleSettings defaults = CodeStyleSettings.getDefaults();
    CodeStyleSettings clonedSettings = getCloneSettings(scheme);
    return !defaults.equals(clonedSettings);
  }

  public List<CodeStyleScheme> getAllSortedSchemes() {
    List<CodeStyleScheme> schemes = new ArrayList<>(getSchemes());
    schemes.sort((s1, s2) -> {
      if (isProjectScheme(s1)) return -1;
      if (isProjectScheme(s2)) return 1;
      if (s1.isDefault()) return -1;
      if (s2.isDefault()) return 1;
      return s1.getName().compareToIgnoreCase(s2.getName());
    });
    return schemes;
  }

  public Project getProject() {
    return myProject;
  }

  private static final class ProjectScheme extends CodeStyleSchemeImpl {
    ProjectScheme(@NotNull Project project) {
      super(PROJECT_SCHEME_NAME, false, CodeStyleSchemes.getInstance().getDefaultScheme());

      CodeStyleSettings perProjectSettings = CodeStyleSettingsManager.getInstance(project).getMainProjectCodeStyle();
      if (perProjectSettings != null) {
        setCodeStyleSettings(perProjectSettings);
      }
    }

    @Override
    public @NotNull @Nls String getDisplayName() {
      return ApplicationBundle.message("code.style.scheme.project");
    }
  }

  public void restoreDefaults(@NotNull CodeStyleScheme scheme) {
    if (canResetScheme(scheme)) {
      CodeStyleSettings currSettings = getCloneSettings(scheme);
      currSettings.copyFrom(CodeStyleSettings.getDefaults());
      fireModelSettingsChanged(currSettings);
    }
  }

  void fireModelSettingsChanged(@NotNull CodeStyleSettings currSettings) {
    myUiEventsEnabled = false;
    try {
      myDispatcher.getMulticaster().settingsChanged(currSettings);
    }
    finally {
      myUiEventsEnabled = true;
    }
  }

  public boolean containsModifiedCodeStyleSettings() {
    State state = myState;
    if (state == null) return false;
    for (CodeStyleScheme scheme : state.mySchemes) {
      CodeStyleSettings originalSettings = scheme.getCodeStyleSettings();
      CodeStyleSettings currentSettings = state.mySettingsToClone.get(scheme);
      if (currentSettings != null && !originalSettings.equals(currentSettings)) {
        return true;
      }
    }
    return false;
  }

  public void updateOverridingStatus() {
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      try {
        myOverridingStatus.getLock().lock();
        List<CodeStyleSettingsModifier> modifiers = getOverridingModifiers();
        if (!modifiers.isEmpty()) {
          myOverridingStatus.update(modifiers);
        }
        else {
          myOverridingStatus.reset();
        }
      }
      finally {
        myOverridingStatus.getLock().unlock();
      }
      myDispatcher.getMulticaster().overridingStatusChanged();
    });
  }

  @ApiStatus.Internal
  public @Nullable OverridingStatus getOverridingStatus() {
    state();
    if (myOverridingStatus.getLock().tryLock()) {
      try {
        return !myOverridingStatus.isEmpty()? myOverridingStatus : null;
      }
      finally {
        myOverridingStatus.getLock().unlock();
      }
    }
    return null;
  }

  private @Unmodifiable List<CodeStyleSettingsModifier> getOverridingModifiers() {
    return
      ContainerUtil.filter(
        CodeStyleSettingsModifier.EP_NAME.getExtensionList(),
        modifier -> safeGetOverridingStatus(modifier, getProject()));
  }

  private static boolean safeGetOverridingStatus(@NotNull CodeStyleSettingsModifier modifier, @NotNull Project project) {
    try {
      return modifier.mayOverrideSettingsOf(project);
    }
    catch (Throwable t) {
      LOG.error(t);
    }
    return false;
  }

  public void setUiEventsEnabled(boolean enabled) {
    myUiEventsEnabled = enabled;
  }

  public boolean isUiEventsEnabled() {
    return myUiEventsEnabled;
  }

  @ApiStatus.Internal
  public static final class ModelSettings extends CodeStyleSettings {
    private volatile boolean myLocked;

    public ModelSettings() {
      super(true, true);
    }

    public static ModelSettings createFrom(@NotNull CodeStyleSettings settings) {
      ModelSettings modelSettings = new ModelSettings();
      modelSettings.copyFrom(settings);
      return modelSettings;
    }

    public void doWithLockedSettings(@NotNull Runnable runnable) {
      myLocked = true;
      runnable.run();
      myLocked = false;
    }

    public boolean isLocked() {
      return myLocked;
    }
  }

  @ApiStatus.Internal
  public static final class OverridingStatus {
    private final Lock myLock = new ReentrantLock();

    private static final CodeStyleSettingsModifier[] EMPTY_MODIFIER_ARRAY = new CodeStyleSettingsModifier[0];

    private @Nullable List<CodeStyleSettingsModifier> myModifiers;

    public @NotNull Lock getLock() {
      return myLock;
    }

    private void update(@NotNull List<CodeStyleSettingsModifier> modifiers) {
      myModifiers = modifiers;
    }

    public CodeStyleSettingsModifier @NotNull [] getModifiers() {
      return myModifiers != null && !myModifiers.isEmpty()
             ? myModifiers.toArray(new CodeStyleSettingsModifier[0])
             : EMPTY_MODIFIER_ARRAY;
    }

    private boolean isEmpty() {
      return myModifiers == null || myModifiers.isEmpty();
    }

    private void reset() {
      myModifiers = null;
    }
  }
}
