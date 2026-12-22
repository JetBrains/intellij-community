// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInspection.ex;

import com.intellij.codeHighlighting.HighlightDisplayLevel;
import com.intellij.codeInsight.daemon.HighlightDisplayKey;
import com.intellij.codeInsight.daemon.impl.SeverityRegistrar;
import com.intellij.codeInspection.InspectionEP;
import com.intellij.codeInspection.InspectionProfileEntry;
import com.intellij.codeInspection.LocalInspectionEP;
import com.intellij.codeInspection.options.OptionController;
import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.configurationStore.SchemeDataHolder;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.colors.TextAttributesKey;
import com.intellij.openapi.extensions.PluginDescriptor;
import com.intellij.openapi.extensions.TechnologyAwareExtensionPointName;
import com.intellij.openapi.extensions.TechnologyFilter;
import com.intellij.openapi.options.SchemeState;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMUtil;
import com.intellij.openapi.util.Key;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NotNullLazyValue;
import com.intellij.openapi.util.WriteExternalException;
import com.intellij.openapi.util.text.Strings;
import com.intellij.profile.codeInspection.BaseInspectionProfileManager;
import com.intellij.profile.codeInspection.InspectionProfileManager;
import com.intellij.profile.codeInspection.ProjectBasedInspectionProfileManager;
import com.intellij.project.ProjectKt;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.scope.packageSet.NamedScope;
import com.intellij.psi.search.scope.packageSet.NamedScopesHolder;
import com.intellij.util.ArrayUtil;
import com.intellij.util.Consumer;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.containers.NotNullList;
import com.intellij.util.xmlb.annotations.Attribute;
import com.intellij.util.xmlb.annotations.Tag;
import com.intellij.util.xmlb.annotations.Transient;
import kotlin.Unit;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentSkipListMap;

import static com.intellij.openapi.util.NotNullLazyValue.lazy;

public class InspectionProfileImpl extends NewInspectionProfile {
  public static final NotNullLazyValue<InspectionProfileImpl> BASE_PROFILE = lazy(() -> new InspectionProfileImpl(DEFAULT_PROFILE_NAME));

  @SuppressWarnings("StaticNonFinalField") @TestOnly
  public static boolean INIT_INSPECTIONS;

  static final String INSPECTION_TOOL_TAG = "inspection_tool";
  static final String CLASS_TAG = "class";

  protected static final Logger LOG = Logger.getInstance(InspectionProfileImpl.class);

  private static final TechnologyAwareExtensionPointName<LocalInspectionEP> LOCAL_INSPECTIONS =
    new TechnologyAwareExtensionPointName<>(LocalInspectionEP.LOCAL_INSPECTION);
  private static final TechnologyAwareExtensionPointName<InspectionEP> GLOBAL_INSPECTIONS =
    new TechnologyAwareExtensionPointName<>(InspectionEP.GLOBAL_INSPECTION);

  private static final String VALID_VERSION = "1.0";
  private static final String VERSION_TAG = "version";
  private static final String USED_LEVELS = "used_levels";

  protected final @NotNull InspectionToolsSupplier myToolSupplier;
  // `addTool` removes from this map off the EDT, and `writeExternal` reads it without the lock
  protected final Map<String, Element> myUninitializedSettings = new ConcurrentSkipListMap<>();

  protected Map<String, ToolsImpl> myTools = ConcurrentCollectionFactory.createConcurrentMap(); // `addTool` is called concurrently
  protected volatile Set<String> myChangedToolNames;
  @Attribute("is_locked")
  protected boolean myLockedProfile;
  protected final InspectionProfileImpl myBaseProfile;

  // the key registry in HighlightDisplayKey is global, so this lock is static
  private static final Object ourKeyRegistrationLock = new Object();

  private final Object myLock = new Object();
  private BaseInspectionProfileManager myProfileManager;
  private volatile boolean myInitialized;
  private boolean myProjectLevel;
  private volatile String myToolShortName;
  private List<String> myScopeOrder = new ArrayList<>();
  private @NlsContexts.DetailedDescription String myDescription;
  private @Nullable SchemeState mySchemeState;
  private Disposable myDisposable;
  private SchemeDataHolder<? super InspectionProfileImpl> myDataHolder;

  public InspectionProfileImpl(@NotNull String profileName) {
    this(profileName, InspectionToolRegistrar.getInstance(), (BaseInspectionProfileManager)InspectionProfileManager.getInstance(), null,
         null);
  }

  public InspectionProfileImpl(@NotNull String profileName,
                               @NotNull InspectionToolsSupplier toolSupplier,
                               @NotNull BaseInspectionProfileManager profileManager) {
    this(profileName, toolSupplier, profileManager, BASE_PROFILE.get(), null);
  }

  public InspectionProfileImpl(@NotNull String profileName,
                               @NotNull InspectionToolsSupplier toolSupplier,
                               @Nullable InspectionProfileImpl baseProfile) {
    this(profileName, toolSupplier, (BaseInspectionProfileManager)InspectionProfileManager.getInstance(), baseProfile, null);
  }

  public InspectionProfileImpl(@NotNull String profileName,
                               @NotNull InspectionToolsSupplier toolSupplier,
                               @NotNull BaseInspectionProfileManager profileManager,
                               @Nullable SchemeDataHolder<? super InspectionProfileImpl> dataHolder) {
    this(profileName, toolSupplier, profileManager, BASE_PROFILE.get(), dataHolder);
  }

  public InspectionProfileImpl(@NotNull String profileName,
                               @NotNull InspectionToolsSupplier toolSupplier,
                               @NotNull BaseInspectionProfileManager profileManager,
                               @Nullable InspectionProfileImpl baseProfile,
                               @Nullable SchemeDataHolder<? super InspectionProfileImpl> dataHolder) {
    super(profileName);
    myProfileManager = profileManager;
    myToolSupplier = toolSupplier;
    myBaseProfile = baseProfile;
    myDataHolder = dataHolder;
    if (dataHolder != null) {
      mySchemeState = SchemeState.UNCHANGED;
    }
  }

  private @Nullable Project getDefaultProject() {
    return myProfileManager instanceof ProjectBasedInspectionProfileManager pm ? pm.getProject() : null;
  }

  public boolean wasInitialized() {
    return myInitialized;
  }

  public void initInspectionTools() {
    initInspectionTools(null);
  }

  public void initInspectionTools(@Nullable Project project) {
    if (!myInitialized && forceInitInspectionTools()) {
      if (project == null) project = getDefaultProject();
      synchronized (myLock) {
        if (!myInitialized) {
          initialize(project);
        }
      }
    }
  }

  @SuppressWarnings("TestOnlyProblems")
  protected boolean forceInitInspectionTools() {
    return !ApplicationManager.getApplication().isUnitTestMode() || INIT_INSPECTIONS;
  }

  public final void copyFrom(@NotNull InspectionProfileImpl profile) {
    Element element = profile.writeScheme();
    if ("component".equals(element.getName())) {
      element = element.getChild("profile");
    }
    readExternal(element);
  }

  @Transient
  public final @NotNull BaseInspectionProfileManager getProfileManager() {
    return myProfileManager;
  }

  public final void setProfileManager(@NotNull BaseInspectionProfileManager profileManager) {
    myProfileManager = profileManager;
  }

  @Transient
  public final boolean isProjectLevel() {
    return myProjectLevel;
  }

  public final void setProjectLevel(boolean projectLevel) {
    myProjectLevel = projectLevel;
  }

  public static @NotNull InspectionToolWrapper<?, ?> copyToolSettings(@NotNull InspectionToolWrapper<?, ?> toolWrapper) {
    InspectionToolWrapper<?, ?> inspectionTool = toolWrapper.createCopy();
    if (toolWrapper.isInitialized()) {
      Element config = new Element("config");
      ScopeToolState.tryWriteSettings(toolWrapper.getTool(), config);
      ScopeToolState.tryReadSettings(inspectionTool.getTool(), config);
    }
    return inspectionTool;
  }

  @Override
  public @NotNull HighlightDisplayLevel getErrorLevel(@NotNull HighlightDisplayKey inspectionToolKey,
                                                      @Nullable PsiElement element) {
    Project project = element == null ? null : element.getProject();
    ToolsImpl tools = getToolsOrNull(inspectionToolKey.getShortName(), project);
    HighlightDisplayLevel level = tools != null ? tools.getLevel(element) : HighlightDisplayLevel.WARNING;
    if (!myProfileManager.getSeverityRegistrar().isSeverityValid(level.getSeverity().getName())) {
      level = HighlightDisplayLevel.WARNING;
      if (tools != null) {
        setErrorLevel(inspectionToolKey, level, project);
      }
    }
    return level;
  }

  public void readExternal(@NotNull Element element) {
    readExternal(element, null);
  }

  /**
   * Reads the stored profile. A profile with no version names each tool by its display name, and {@code suppliedTools}
   * gives the short names. The profile creates the tools itself when {@code suppliedTools} is null.
   */
  private void readExternal(@NotNull Element element, @Nullable List<InspectionToolWrapper<?, ?>> suppliedTools) {
    mySerializer.readExternal(this, element);

    Element highlightElement = element.getChild(USED_LEVELS);
    if (highlightElement != null) {
      // from old profiles
      myProfileManager.getSeverityRegistrar().readExternal(highlightElement);
    }

    String version = element.getAttributeValue(VERSION_TAG);
    if (!VALID_VERSION.equals(version)) {
      List<InspectionToolWrapper<?, ?>> tools = suppliedTools != null ? suppliedTools : getInspectionTools(null);
      for (Element toolElement : element.getChildren("inspection_tool")) {
        String toolClassName = toolElement.getAttributeValue(CLASS_TAG);
        String shortName = convertToShortName(toolClassName, tools);
        if (shortName == null) {
          continue;
        }
        toolElement.setAttribute(CLASS_TAG, shortName);
        myUninitializedSettings.put(shortName, JDOMUtil.internElement(toolElement));
      }
    }
    else {
      for (Element toolElement : element.getChildren(INSPECTION_TOOL_TAG)) {
        myUninitializedSettings.put(toolElement.getAttributeValue(CLASS_TAG), JDOMUtil.internElement(toolElement));
      }
    }
  }

  private static @Nullable String convertToShortName(@Nullable String displayName,
                                                     @NotNull List<? extends InspectionToolWrapper<?, ?>> tools) {
    if (displayName == null) return null;
    for (InspectionToolWrapper<?, ?> tool : tools) {
      if (displayName.equals(tool.getDisplayName())) {
        return tool.getShortName();
      }
    }
    return null;
  }

  public @NotNull Set<HighlightSeverity> getUsedSeverities() {
    LOG.assertTrue(myInitialized);
    Set<HighlightSeverity> result = new HashSet<>();
    for (Tools tools : myTools.values()) {
      for (ScopeToolState state : tools.getTools()) {
        result.add(state.getLevel().getSeverity());
      }
    }
    return result;
  }

  @Override
  public @NotNull Element writeScheme() {
    if (myDataHolder != null) {
      return myDataHolder.read();
    }

    Element element = new Element(PROFILE);
    writeExternal(element);
    if (myProjectLevel) {
      element.setAttribute("version", "1.0");
    }
    if (myProjectLevel && ProjectKt.isDirectoryBased(((ProjectBasedInspectionProfileManager)myProfileManager).getProject())) {
      return new Element("component").setAttribute("name", "InspectionProjectProfileManager").addContent(element);
    }

    mySchemeState = SchemeState.UNCHANGED;
    return element;
  }

  @Override
  public @Nullable SchemeState getSchemeState() {
    return mySchemeState;
  }

  public void writeExternal(@NotNull Element element) {
    // must be first - compatibility
    writeVersion(element);

    mySerializer.writeExternal(this, element);

    synchronized (myLock) {
      if (!myInitialized) {
        for (Element el : myUninitializedSettings.values()) {
          element.addContent(el.clone());
        }
        return;
      }
    }

    Set<String> changedToolNames = getChangedToolNames();
    if (changedToolNames == null) {
      return;
    }

    List<String> allToolNames = new ArrayList<>(myTools.keySet());
    allToolNames.addAll(myUninitializedSettings.keySet());
    allToolNames.sort(null);
    for (String toolName : allToolNames) {
      Element toolElement = myUninitializedSettings.get(toolName);
      if (toolElement != null) {
        element.addContent(toolElement.clone());
        continue;
      }

      ToolsImpl toolList = myTools.get(toolName);
      LOG.assertTrue(toolList != null);
      writeToolSettings(toolName, toolList, changedToolNames.contains(toolName), element);
    }
    getPathMacroManager().collapsePaths(element);
  }

  /**
   * Adds to {@code element} what the profile saves for {@code toolList}: its settings, or the marker of a merge.
   * Adds nothing when a load restores the settings without them. {@code isChanged} tells that the settings differ from the base profile.
   * So a locked profile writes no tool that its file does not list and that keeps the state of such a tool.
   */
  private void writeToolSettings(@NotNull String toolName, @NotNull ToolsImpl toolList, boolean isChanged, @NotNull Element element) {
    var unchangedSettings = toolList.getUnchangedSettings();
    if (unchangedSettings != null) {
      element.addContent(unchangedSettings.clone());
      return;
    }

    if (myLockedProfile && isDefaultOfLockedProfile(toolList)) {
      return;
    }

    if (!myLockedProfile && !isChanged) {
      markSettingsMerged(toolName, element);
      return;
    }

    Element inspectionElement = new Element(INSPECTION_TOOL_TAG);
    inspectionElement.setAttribute(CLASS_TAG, toolName);
    try {
      toolList.writeExternal(inspectionElement);
    }
    catch (WriteExternalException e) {
      LOG.error(e);
      return;
    }

    if (!areSettingsMerged(toolName, inspectionElement)) {
      element.addContent(inspectionElement);
    }
  }

  protected static void writeVersion(@NotNull Element element) {
    element.setAttribute(VERSION_TAG, VALID_VERSION);
  }

  private void markSettingsMerged(@NotNull String toolName, @NotNull Element element) {
    //add marker if already merged, but the result is now default (-> empty node)
    String mergedName = InspectionElementsMergerBase.getMergedMarkerName(toolName);
    if (!myUninitializedSettings.containsKey(mergedName)) {
      InspectionElementsMergerBase merger = getMerger(toolName);
      if (merger != null && merger.markSettingsMerged(myUninitializedSettings)) {
        element.addContent(new Element(INSPECTION_TOOL_TAG).setAttribute(CLASS_TAG, mergedName));
      }
    }
  }

  private boolean areSettingsMerged(@NotNull String toolName, @NotNull Element inspectionElement) {
    //skip merged settings as they could be restored from already provided data
    InspectionElementsMergerBase merger = getMerger(toolName);
    return merger != null && merger.areSettingsMerged(myUninitializedSettings, inspectionElement);
  }

  private @NotNull PathMacroManager getPathMacroManager() {
    return PathMacroManager.getInstance(
      myProfileManager instanceof ProjectBasedInspectionProfileManager pm ? pm.getProject() : ApplicationManager.getApplication());
  }

  public void collectDependentInspections(@NotNull InspectionToolWrapper<?, ?> toolWrapper,
                                          @NotNull Set<? super InspectionToolWrapper<?, ?>> dependentEntries,
                                          @Nullable Project project) {
    String mainToolId = toolWrapper.getMainToolId();

    if (mainToolId != null) {
      InspectionToolWrapper<?, ?> dependentEntryWrapper = getInspectionTool(mainToolId, project);
      if (dependentEntryWrapper == null) {
        LOG.error("Can't find main tool: '" + mainToolId + "' which was specified in " + toolWrapper);
        return;
      }
      if (!dependentEntries.add(dependentEntryWrapper)) {
        collectDependentInspections(dependentEntryWrapper, dependentEntries, project);
      }
    }
  }

  @Override
  public @Nullable InspectionToolWrapper<?, ?> getInspectionTool(@NotNull String shortName, @Nullable PsiElement element) {
    Tools toolList = getToolsOrNull(shortName, element == null ? null : element.getProject());
    return toolList == null ? null : toolList.getInspectionTool(element);
  }

  @Override
  public @Nullable InspectionProfileEntry getUnwrappedTool(@NotNull String shortName, @NotNull PsiElement element) {
    InspectionToolWrapper<?, ?> tool = getInspectionTool(shortName, element);
    return tool == null ? null : tool.getTool();
  }

  @Override
  public <T extends InspectionProfileEntry> T getUnwrappedTool(@NotNull Key<T> shortNameKey, @NotNull PsiElement element) {
    //noinspection unchecked
    return (T)getUnwrappedTool(shortNameKey.toString(), element);
  }

  public void modifyProfile(@NotNull Consumer<? super InspectionProfileModifiableModel> modelConsumer) {
    InspectionProfileModifiableModelKt.edit(this, it -> {
      modelConsumer.consume(it);
      return Unit.INSTANCE;
    });
  }

  @Override
  public <T extends InspectionProfileEntry> void modifyToolSettings(@NotNull Key<T> shortNameKey,
                                                                    @NotNull PsiElement psiElement,
                                                                    @NotNull Consumer<? super T> toolConsumer) {
    modifyProfile(model -> {
      //noinspection unchecked
      T tool = (T)model.getUnwrappedTool(shortNameKey.toString(), psiElement);
      toolConsumer.consume(tool);
    });
  }

  /**
   * Warning: Usage of this method is discouraged, as if separate tool options are defined for different scopes, it just returns
   * the options for the first scope which may lead to unexpected results. Consider using {@link #getInspectionTool(String, PsiElement)} instead.
   *
   * @param shortName an inspection short name
   * @param project   a project
   * @return an InspectionToolWrapper associated with this tool.
   */
  @Override
  public @Nullable InspectionToolWrapper<?, ?> getInspectionTool(@NotNull String shortName, @Nullable Project project) {
    ToolsImpl tools = getToolsOrNull(shortName, project);
    return tools == null ? null : tools.getTool();
  }

  public InspectionToolWrapper<?, ?> getToolById(@NotNull String id, @NotNull PsiElement element) {
    initInspectionTools();
    Project filterProject = getReadFilterProject(element.getProject());
    for (Tools toolList : myTools.values()) {
      InspectionToolWrapper<?, ?> tool = toolList.getInspectionTool(element);
      if (id.equals(tool.getID()) && (filterProject == null || isApplicableToProject(tool, filterProject))) return tool;
    }
    return null;
  }

  public @Unmodifiable @NotNull List<InspectionToolWrapper<?, ?>> findToolsById(@NotNull String id, @NotNull PsiElement element) {
    initInspectionTools();
    Project filterProject = getReadFilterProject(element.getProject());
    List<InspectionToolWrapper<?, ?>> result = null;
    for (Tools toolList : myTools.values()) {
      InspectionToolWrapper<?, ?> tool = toolList.getInspectionTool(element);
      if (id.equals(tool.getID()) && (filterProject == null || isApplicableToProject(tool, filterProject))) {
        if (result == null) {
          result = new ArrayList<>();
        }
        result.add(tool);
      }
    }
    return ContainerUtil.notNullize(result);
  }

  @Override
  public @Nullable String getSingleTool() {
    return myToolShortName;
  }

  public void setSingleTool(@NotNull String toolShortName) {
    myToolShortName = toolShortName;
  }

  @Override
  @SuppressWarnings("HardCodedStringLiteral")
  public @NotNull String getDisplayName() {
    return getName();
  }

  public void scopesChanged() {
    if (!myInitialized) {
      return;
    }

    for (ToolsImpl tools : myTools.values()) {
      tools.scopesChanged();
    }

    myProfileManager.fireProfileChanged(this);
  }

  @Transient
  public boolean isProfileLocked() {
    return myLockedProfile;
  }

  public void lockProfile(boolean isLocked) {
    myLockedProfile = isLocked;
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public @NotNull InspectionToolsSupplier getInspectionToolsSupplier() {
    return myToolSupplier;
  }

  @Override
  public @NotNull List<InspectionToolWrapper<?, ?>> getInspectionTools(@Nullable PsiElement element) {
    initInspectionTools();
    Project filterProject = getReadFilterProject(element == null ? null : element.getProject());
    List<InspectionToolWrapper<?, ?>> result = new ArrayList<>(myTools.size());
    for (Tools toolList : myTools.values()) {
      InspectionToolWrapper<?, ?> tool = toolList.getInspectionTool(element);
      if (filterProject == null || isApplicableToProject(tool, filterProject)) {
        result.add(tool);
      }
    }
    return result;
  }

  @Override
  public @NotNull List<Tools> getAllEnabledInspectionTools(@Nullable Project project) {
    initInspectionTools();

    List<Tools> result = new ArrayList<>();
    Project filterProject = getReadFilterProject(project);

    for (ToolsImpl toolList : myTools.values()) {
      if (toolList.isEnabled()) {
        InspectionToolWrapper<?, ?> toolWrapper = toolList.getTool();
        if (filterProject != null && !isApplicableToProject(toolWrapper, filterProject)) {
          continue;
        }

        result.add(toolList);
      }
    }
    return result;
  }

  public void disableToolByDefault(@NotNull Collection<String> toolShortNames, @Nullable Project project) {
    for (String toolId : toolShortNames) {
      getTools(toolId, project).setDefaultEnabled(false);
    }
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public @NotNull ScopeToolState getToolDefaultState(@NotNull String toolShortName, @Nullable Project project) {
    return getTools(toolShortName, project).getDefaultState();
  }

  public void enableToolsByDefault(@NotNull List<String> toolShortNames, @Nullable Project project) {
    for (String shortName : toolShortNames) {
      getTools(shortName, project).setDefaultEnabled(true);
    }
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  protected @NotNull List<InspectionToolWrapper<?, ?>> createTools(@Nullable Project project) {
    return myToolSupplier.createTools();
  }

  private void initialize(@Nullable Project project) {
    SchemeDataHolder<? super InspectionProfileImpl> dataHolder = myDataHolder;
    try {
      doInitialize(project, dataHolder);
    }
    finally {
      if (!myInitialized && dataHolder != null) {
        // the next initialization reads the data again and updates the digest, for example after a cancellation
        myDataHolder = dataHolder;
      }
    }
  }

  private void doInitialize(@Nullable Project project, @Nullable SchemeDataHolder<? super InspectionProfileImpl> dataHolder) {
    List<InspectionToolWrapper<?, ?>> tools;
    try {
      tools = createTools(project);
    }
    catch (ProcessCanceledException ignored) {
      return;
    }

    if (dataHolder != null) {
      // the created tools give the names of an old profile, so the read starts no nested initialization
      myDataHolder = null;
      Element element = dataHolder.read();
      if (element.getName().equals("component")) {
        element = element.getChild("profile");
      }
      assert element != null;
      readExternal(element, tools);
    }

    if (myBaseProfile != null) {
      myBaseProfile.initInspectionTools();
    }
    // The inspections are application-level extensions, applicable to a project when the project has their techs enabled.
    // A profile of one project holds only the applicable tools. A shared profile holds every tool, see `getReadFilterProject`.
    Project ownerProject = getDefaultProject();
    if (ownerProject != null && !TechnologyFilter.getInstance().isEveryModuleApplicable(ownerProject)) {
      tools = ContainerUtil.filter(tools, tool -> isApplicableToProject(tool, ownerProject));
    }

    Map<String, List<String>> dependencies = new HashMap<>();
    for (InspectionToolWrapper<?, ?> toolWrapper : tools) {
      addTool(project, toolWrapper, dependencies);
      addDynamicGroupChildren(project, toolWrapper, tools, dependencies);
    }

    // initialize is invoked in synchronized block, so we can publish the new value of myDisposable here
    myDisposable = project != null ? Disposer.newDisposable(project, "[" + getClass().getSimpleName() + "] " + getName()) : null;
    myToolSupplier.addListener(new InspectionToolsSupplier.Listener() {
      @Override
      public void toolAdded(@NotNull InspectionToolWrapper<?, ?> inspectionTool) {
        if (ownerProject != null && !isApplicableToProject(inspectionTool, ownerProject)) return;
        addTool(project, inspectionTool, null);
        myProfileManager.fireProfileChanged(InspectionProfileImpl.this);
      }

      @Override
      public void toolRemoved(@NotNull InspectionToolWrapper<?, ?> inspectionTool) {
        removeTool(inspectionTool);
        myProfileManager.fireProfileChanged(InspectionProfileImpl.this);
      }
    }, myDisposable);
    if (ownerProject != null) {
      // recompute only on a technology change of this project; a plugin load or unload (changedProject == null)
      // already comes through toolAdded and toolRemoved of the supplier, and TechnologyFilter.TOPIC fires
      // with the project when a plugin changes the technologies
      TechnologyAwareExtensionPointName.ApplicableExtensionsListener listener = changedProject -> {
        if (changedProject == ownerProject) {
          applyApplicableToolsChange(ownerProject);
        }
      };
      LOCAL_INSPECTIONS.addChangeListener(myDisposable, listener);
      GLOBAL_INSPECTIONS.addChangeListener(myDisposable, listener);
    }

    copyToolsConfigurations(project);

    myInitialized = true;
    if (dataHolder != null) {
      // the digest must cover what a save writes, so set myInitialized before the update
      dataHolder.updateDigest(this);
    }
  }

  protected void copyToolsConfigurations(@Nullable Project project) {
  }

  /**
   * Whether the inspection of {@code toolWrapper} is applicable to {@code project}: the module that registered the tool applies there,
   * see {@link TechnologyFilter}. The module is the one of the extension of the tool, or the one of its {@code inspectionToolProvider}.
   * A tool that code registered, for example a test, is applicable.
   */
  private static boolean isApplicableToProject(@NotNull InspectionToolWrapper<?, ?> toolWrapper, @NotNull Project project) {
    PluginDescriptor module = toolWrapper.getRegistrantModule();
    return module == null || TechnologyFilter.getInstance().isApplicable(module, project);
  }

  /**
   * The project whose techs filter a read of this profile, or {@code null} when the read takes every tool of the profile.
   * A profile of one project holds only the applicable tools, so its reads do not filter.
   * A shared profile serves many projects and holds every tool, so each read for a restricted {@code project} filters.
   */
  private @Nullable Project getReadFilterProject(@Nullable Project project) {
    if (project == null || getDefaultProject() != null) return null;
    return TechnologyFilter.getInstance().isEveryModuleApplicable(project) ? null : project;
  }

  /** Whether {@code toolWrapper} is a {@link DynamicGroupTool} that can have children. */
  private static boolean isDynamicGroup(@NotNull InspectionToolWrapper<?, ?> toolWrapper) {
    return toolWrapper instanceof LocalInspectionToolWrapper local && local.isDynamicGroup() &&
           // some settings were read for the tool, so it must be initialized, otherwise no dynamic tools are expected
           toolWrapper.isInitialized();
  }

  /**
   * The children that the profile holds together with their {@link DynamicGroupTool}.
   * Empty when {@code toolWrapper} is no group tool, or when {@code suppliedTools} has a child, because the child then has its own entry.
   */
  private static @NotNull List<LocalInspectionToolWrapper> getDynamicGroupChildren(
    @NotNull InspectionToolWrapper<?, ?> toolWrapper,
    @NotNull List<InspectionToolWrapper<?, ?>> suppliedTools
  ) {
    if (!isDynamicGroup(toolWrapper)) return List.of();
    List<LocalInspectionToolWrapper> children = ((DynamicGroupTool)toolWrapper.getTool()).getChildren();
    Set<@NotNull String> childNames = ContainerUtil.map2Set(children, wrapper -> wrapper.getShortName());
    return ContainerUtil.all(suppliedTools, tool -> !childNames.contains(tool.getShortName())) ? children : List.of();
  }

  /** Adds the children of {@code toolWrapper} when it is an enabled {@link DynamicGroupTool} of the profile. */
  private void addDynamicGroupChildren(@Nullable Project project,
                                       @NotNull InspectionToolWrapper<?, ?> toolWrapper,
                                       @NotNull List<InspectionToolWrapper<?, ?>> suppliedTools,
                                       @Nullable Map<? super String, List<String>> dependencies) {
    if (!isDynamicGroup(toolWrapper)) return;
    ToolsImpl group = myTools.get(toolWrapper.getShortName());
    if (group == null || !group.isEnabled()) return;
    List<LocalInspectionToolWrapper> children = getDynamicGroupChildren(toolWrapper, suppliedTools);
    if (children.isEmpty()) return;
    boolean isLocked = myLockedProfile;
    myLockedProfile = false;
    for (LocalInspectionToolWrapper wrapper : children) {
      addTool(project, wrapper, dependencies);
      String shortName = wrapper.getShortName();
      if (InspectionElementsMerger.getMerger(shortName) == null) {
        InspectionElementsMerger.addMerger(shortName, new MyInspectionElementsMerger(shortName, wrapper));
      }
    }
    myLockedProfile = isLocked;
  }

  /** Removes the children of {@code group} when it is a {@link DynamicGroupTool}, and keeps their settings. */
  private void removeDynamicGroupChildren(@NotNull ToolsImpl group, @NotNull List<InspectionToolWrapper<?, ?>> suppliedTools) {
    for (LocalInspectionToolWrapper child : getDynamicGroupChildren(group.getTool(), suppliedTools)) {
      String shortName = child.getShortName();
      ToolsImpl existing = myTools.get(shortName);
      if (existing != null) {
        keepSettingsOfRemovedTool(shortName, existing);
        removeTool(existing.getTool());
      }
    }
  }

  /**
   * Adds the tools that became applicable to {@code project} and removes the ones that stopped being applicable: the difference
   * between the tools the supplier gives now and the ones of the profile. The supplier reports a dynamically loaded or unloaded tool
   * on its own too, and this recompute finds nothing left to do then.
   * The children of a {@link DynamicGroupTool} follow their group tool, as in {@link #initialize}.
   */
  private synchronized void applyApplicableToolsChange(@NotNull Project project) {
    List<InspectionToolWrapper<?, ?>> suppliedTools = myToolSupplier.createTools();
    boolean changed = false;
    for (InspectionToolWrapper<?, ?> toolWrapper : suppliedTools) {
      boolean isApplicable = isApplicableToProject(toolWrapper, project);
      String shortName = toolWrapper.getShortName();
      ToolsImpl existing = myTools.get(shortName);
      if (isApplicable && existing == null) {
        addTool(project, toolWrapper, null);
        addDynamicGroupChildren(project, toolWrapper, suppliedTools, null);
        changed = true;
      }
      else if (!isApplicable && existing != null) {
        removeDynamicGroupChildren(existing, suppliedTools);
        keepSettingsOfRemovedTool(shortName, existing);
        removeTool(existing.getTool());
        changed = true;
      }
    }
    if (changed) {
      myChangedToolNames = null;
      myProfileManager.fireProfileChanged(this);
    }
  }

  /**
   * Puts what {@link #writeExternal} writes for {@code tools} into {@link #myUninitializedSettings}.
   * Then the profile keeps the settings without the tool, and {@link #addTool} restores them.
   * A tool with the settings of the base profile leaves no settings.
   */
  private void keepSettingsOfRemovedTool(@NotNull String shortName, @NotNull ToolsImpl tools) {
    if (myBaseProfile == null) return;
    var written = new Element(PROFILE);
    writeToolSettings(shortName, tools, !Comparing.equal(myBaseProfile.myTools.get(shortName), tools), written);
    getPathMacroManager().collapsePaths(written);
    for (Element toolElement : written.getChildren(INSPECTION_TOOL_TAG)) {
      myUninitializedSettings.put(toolElement.getAttributeValue(CLASS_TAG), JDOMUtil.internElement(toolElement));
    }
  }

  /** The tools of {@code toolWrapper} before the profile reads their settings. The base profile gives the defaults. */
  private @NotNull ToolsImpl createDefaultTools(@NotNull InspectionToolWrapper<?, ?> toolWrapper) {
    // the base profile gives the defaults of the tool, whatever the techs of the project
    ToolsImpl baseTools = myBaseProfile != null ? myBaseProfile.getToolsOrNull(toolWrapper.getShortName(), null) : null;
    HighlightDisplayLevel baseLevel = baseTools != null ? baseTools.getLevel() : HighlightDisplayLevel.DO_NOT_SHOW;
    HighlightDisplayLevel defaultLevel = toolWrapper.getDefaultLevel();
    HighlightDisplayLevel level = baseLevel.getSeverity().compareTo(defaultLevel.getSeverity()) > 0 ? baseLevel : defaultLevel;
    boolean enabled = baseTools != null ? baseTools.isEnabled(null) : toolWrapper.isEnabledByDefault();
    return new ToolsImpl(toolWrapper, level, !myLockedProfile && enabled, enabled, null);
  }

  /** Disables a tool that the stored locked profile does not list, see IDEA-158936. The mark tells that the file does not list it. */
  private static void disableInLockedProfile(@NotNull ToolsImpl tools) {
    tools.setEnabled(false);
    if (tools.getNonDefaultTools() == null) {
      tools.getDefaultState().setEnabled(false);
    }
    tools.markUnlistedInLockedProfile();
  }

  /**
   * Whether a locked profile can leave {@code tools} out of its file. Only the load marks a tool that the file does not list,
   * and the tool must still have the state that the mark goes with. Each other load, for example of a merge
   * or of a child of a dynamic group tool, leaves no mark, so the profile keeps the entry of the tool.
   */
  private boolean isDefaultOfLockedProfile(@NotNull ToolsImpl tools) {
    if (!tools.isUnlistedInLockedProfile()) return false;
    ToolsImpl defaultTools = createDefaultTools(tools.getTool().createCopy());
    disableInLockedProfile(defaultTools);
    return tools.equals(defaultTools);
  }

  public final void addTool(@Nullable Project project,
                            @NotNull InspectionToolWrapper<?, ?> toolWrapper,
                            @Nullable Map<? super String, List<String>> dependencies) {
    String shortName = toolWrapper.getShortName();
    HighlightDisplayKey key = getHighlightDisplayKey(toolWrapper, shortName);
    if (key == null) {
      return;
    }

    ToolsImpl toolsList = createDefaultTools(toolWrapper);
    Element element = myUninitializedSettings.remove(shortName);
    try {
      if (element != null) {
        element = element.clone();
        getPathMacroManager().expandPaths(element);
        toolsList.readExternal(element, myProfileManager, dependencies);
        toolsList.rememberOriginalSettings(element);
      }
      else if (!isMarkedMerged(shortName)) {
        Element merged = mergeSettings(shortName);
        if (merged != null) {
          getPathMacroManager().expandPaths(merged);
          toolsList.readExternal(merged, myProfileManager, dependencies);
        }
        else if (isProfileLocked()) {
          disableInLockedProfile(toolsList);
        }
      }
    }
    catch (InvalidDataException e) {
      LOG.error("Can't read settings for " + toolWrapper, e);
    }
    myTools.put(shortName, toolsList);
  }

  /** Whether the stored profile has the marker that the settings of the tool were merged before. */
  private boolean isMarkedMerged(@NotNull String shortName) {
    return myUninitializedSettings.containsKey(InspectionElementsMergerBase.getMergedMarkerName(shortName));
  }

  /** The settings of the tool that its merger makes from the settings of the old tools, or null. */
  private @Nullable Element mergeSettings(@NotNull String shortName) {
    InspectionElementsMergerBase merger = getMerger(shortName);
    return merger == null ? null : merger.merge(myUninitializedSettings);
  }

  private static @Nullable HighlightDisplayKey getHighlightDisplayKey(@NotNull InspectionToolWrapper<?, ?> toolWrapper, @NotNull String shortName) {
    HighlightDisplayKey key = HighlightDisplayKey.find(shortName);
    if (key == null) {
      // `find` and `register` are a check-then-act pair on a global registry, so they must be atomic.
      // Without the lock a concurrent registrant makes `register` log an error and return null, and the profile loses the tool.
      // The lock holds no other monitor. `myBaseProfile` is read after it, because that read can take the lock of the base profile.
      synchronized (ourKeyRegistrationLock) {
        key = HighlightDisplayKey.find(shortName);
        if (key == null) {
          Computable<String> computable = () -> toolWrapper.getDisplayName();
          if (toolWrapper instanceof LocalInspectionToolWrapper local) {
            key = HighlightDisplayKey.register(shortName, computable, toolWrapper.getID(), local.getAlternativeID(), toolWrapper);
          }
          else {
            key = HighlightDisplayKey.register(shortName, computable, shortName, null, toolWrapper);
          }
        }
      }
      if (key == null) {
        // an outside caller registered the short name, and `register` should have logged that error
        key = HighlightDisplayKey.find(shortName);
      }
      // an outside caller seems to have both registered and unregistered the key
    }
    return key;
  }

  public void removeTool(@NotNull InspectionToolWrapper<?, ?> inspectionTool) {
    String shortName = inspectionTool.getShortName();
    myTools.remove(shortName);
  }

  private static @Nullable InspectionElementsMergerBase getMerger(@NotNull String shortName) {
    InspectionElementsMerger merger = InspectionElementsMerger.getMerger(shortName);
    if (merger instanceof InspectionElementsMergerBase base) {
      return base;
    }
    return merger == null ? null : new InspectionElementsMergerBase() {
      @Override
      public @NotNull String getMergedToolName() {
        return merger.getMergedToolName();
      }

      @Override
      public String @NotNull [] getSourceToolNames() {
        return merger.getSourceToolNames();
      }
    };
  }

  public @NotNull List<String> getScopesOrder() {
    return myScopeOrder;
  }

  public void setScopesOrder(@NotNull List<String> scopeOrder) {
    myScopeOrder = scopeOrder;
    mySchemeState = SchemeState.POSSIBLY_CHANGED;

    for (ToolsImpl tools : myTools.values()) {
      tools.changeToolsOrder(myScopeOrder);
    }
  }

  @TestOnly
  public @NotNull InspectionProfileModifiableModel getModifiableModel() {
    return new InspectionProfileModifiableModel(this);
  }

  public void cleanup(@Nullable Project project) {
    if (!myInitialized) {
      return;
    }

    if (myDisposable != null) {
      Disposer.dispose(myDisposable);
    }

    if (project != null) {
      for (ToolsImpl toolList : myTools.values()) {
        if (toolList.isEnabled()) {
          toolList.cleanupTools(project);
        }
      }
    }
  }

  public void enableTool(@NotNull String toolShortName, @Nullable Project project) {
    setToolEnabled(toolShortName, true, project);
  }

  public void enableTool(@NotNull String toolShortName, @NotNull NamedScope namedScope, @NotNull Project project) {
    getTools(toolShortName, project).enableTool(namedScope, project);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void enableTools(@NotNull List<String> toolShortNames, @NotNull NamedScope namedScope, @NotNull Project project) {
    for (String toolShortName : toolShortNames) {
      enableTool(toolShortName, namedScope, project);
    }
  }

  public void disableTools(@NotNull List<String> toolShortNames, @NotNull NamedScope namedScope, @NotNull Project project) {
    for (String toolShortName : toolShortNames) {
      getTools(toolShortName, project).disableTool(namedScope, project);
    }
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void setErrorLevel(@NotNull HighlightDisplayKey key, @NotNull HighlightDisplayLevel level, @Nullable Project project) {
    getTools(key.getShortName(), project).setLevel(level);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  @Override
  public boolean isToolEnabled(@Nullable HighlightDisplayKey key, @Nullable PsiElement element) {
    if (key == null) {
      return false;
    }
    Tools toolState = getToolsOrNull(key.getShortName(), element == null ? null : element.getProject());
    return toolState != null && toolState.isEnabled(element);
  }

  @Override
  public @Nullable TextAttributesKey getEditorAttributes(@NotNull String shortName, @Nullable PsiElement element) {
    ToolsImpl tools = getToolsOrNull(shortName, element != null ? element.getProject() : null);
    return tools != null ? tools.getAttributesKey(element) : null;
  }

  public void setEditorAttributesKey(@NotNull String shortName, @Nullable String keyName, @Nullable String scopeName, @Nullable Project project) {
    final ToolsImpl tools = getTools(shortName, project);
    final HighlightDisplayLevel level = tools.getLevel(scopeName, project);
    if (keyName == null) {
      keyName = SeverityRegistrar.getSeverityRegistrar(project).getHighlightInfoTypeBySeverity(level.getSeverity()).getAttributesKey()
        .getExternalName();
    }
    String attributes = tools.getDefaultState().getTool().getDefaultEditorAttributes();
    tools.setEditorAttributesKey(Objects.equals(attributes, keyName) ? null : keyName, scopeName);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  @Override
  public boolean isExecutable(@Nullable Project project) {
    initInspectionTools();
    Project filterProject = getReadFilterProject(project);
    for (ToolsImpl tools : myTools.values()) {
      if (tools.isEnabled() && (filterProject == null || isApplicableToProject(tools.getTool(), filterProject))) return true;
    }
    return false;
  }

  @Tag
  public @NlsContexts.DetailedDescription String getDescription() {
    return myDescription;
  }

  public void setDescription(@NlsContexts.DetailedDescription @Nullable String description) {
    myDescription = Strings.nullize(description);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void resetToBase(@NotNull String toolId, @Nullable NamedScope scope, @NotNull Project project) {
    ToolsImpl tools = myBaseProfile.getToolsOrNull(toolId, project);
    if (tools == null) return;
    InspectionToolWrapper<?, ?> baseDefaultWrapper = tools.getDefaultState().getTool();
    ScopeToolState state = ContainerUtil.find(myTools.get(toolId).getTools(), s -> scope == s.getScope(project));
    if (state == null) {
      throw new IllegalStateException();
    }
    state.setTool(copyToolSettings(baseDefaultWrapper));
    myTools.get(toolId).resetOriginalSettings();
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void convert(@NotNull Element element, @NotNull Project project) {
    Element scopes = element.getChild("scopes");
    if (scopes == null) return;

    initInspectionTools();

    for (Element scopeElement : scopes.getChildren(SCOPE)) {
      String profile = scopeElement.getAttributeValue(PROFILE);
      InspectionProfileImpl inspectionProfile = profile == null ? null : myProfileManager.getProfile(profile);
      NamedScope scope = null;
      if (inspectionProfile != null) {
        NamedScopesHolder scopesManager = myProfileManager.getScopesManager();
        if (scopesManager != null) {
          scope = scopesManager.getScope(scopeElement.getAttributeValue(NAME));
        }
      }
      if (scope == null) {
        continue;
      }

      for (InspectionToolWrapper<?, ?> toolWrapper : inspectionProfile.getInspectionTools(null)) {
        HighlightDisplayKey key = HighlightDisplayKey.find(toolWrapper.getShortName());
        try {
          // this profile has no tool that the techs of the project hide
          ToolsImpl tools = getToolsOrNull(toolWrapper.getShortName(), project);
          if (tools == null) continue;
          InspectionToolWrapper<?, ?> toolWrapperCopy = copyToolSettings(toolWrapper);
          HighlightDisplayLevel errorLevel = inspectionProfile.getErrorLevel(Objects.requireNonNull(key), null, project);
          tools.addTool(scope, toolWrapperCopy, inspectionProfile.isToolEnabled(key), errorLevel);
        }
        catch (Exception e) {
          LOG.error(e);
        }
      }
    }

    reduceConvertedScopes();
  }

  private void reduceConvertedScopes() {
    for (ToolsImpl tools : myTools.values()) {
      ScopeToolState toolState = tools.getDefaultState();
      List<ScopeToolState> nonDefaultTools = tools.getNonDefaultTools();
      if (nonDefaultTools != null) {
        boolean equal = true;
        boolean isEnabled = toolState.isEnabled();
        for (ScopeToolState state : nonDefaultTools) {
          isEnabled |= state.isEnabled();
          if (!state.equalTo(toolState)) {
            equal = false;
          }
        }
        tools.setEnabled(isEnabled);
        if (equal) {
          tools.removeAllScopes();
        }
      }
    }
  }

  public @NotNull List<ScopeToolState> getAllTools() {
    initInspectionTools();

    List<ScopeToolState> result = new NotNullList<>();
    for (Tools tools : myTools.values()) {
      tools.collectTools(result);
    }
    return result;
  }

  public @NotNull List<ScopeToolState> getDefaultStates(@Nullable Project project) {
    initInspectionTools();
    Project filterProject = getReadFilterProject(project);
    List<ScopeToolState> result = new ArrayList<>();
    for (Tools tools : myTools.values()) {
      ScopeToolState state = tools.getDefaultState();
      if (filterProject == null || isApplicableToProject(state.getTool(), filterProject)) {
        result.add(state);
      }
    }
    return result;
  }

  public @NotNull List<ScopeToolState> getNonDefaultTools(@NotNull String shortName, @Nullable Project project) {
    List<ScopeToolState> result = new ArrayList<>();
    List<ScopeToolState> nonDefaultTools = getTools(shortName, project).getNonDefaultTools();
    if (nonDefaultTools != null) {
      result.addAll(nonDefaultTools);
    }
    return result;
  }

  public boolean isToolEnabled(@NotNull HighlightDisplayKey key, @Nullable NamedScope namedScope, @NotNull Project project) {
    return getTools(key.getShortName(), project).isEnabled(namedScope, project);
  }

  public void removeScope(@NotNull String toolShortName, @NotNull String scopeName, @NotNull Project project) {
    getTools(toolShortName, project).removeScope(scopeName);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void removeScopes(@NotNull List<String> shortNames, @NotNull String scopeName, @NotNull Project project) {
    for (String shortName : shortNames) {
      removeScope(shortName, scopeName, project);
    }
  }

  /**
   * @return null if it has no base profile
   */
  private @Nullable Set<String> getChangedToolNames() {
    if (myBaseProfile == null) {
      return null;
    }
    if (myChangedToolNames == null) {
      synchronized (myLock) {
        if (myChangedToolNames == null) {
          initInspectionTools(null);
          Set<String> names = myTools.keySet();
          Set<String> map = new HashSet<>(names.size());
          for (String toolId : names) {
            Tools toolList1 = myBaseProfile.myTools.get(toolId);
            Tools toolList2 = myTools.get(toolId);
            if (!Comparing.equal(toolList1, toolList2)) {
              map.add(toolId);
            }
          }
          myChangedToolNames = map;
          return map;
        }
      }
    }
    return myChangedToolNames;
  }

  public void profileChanged() {
    myChangedToolNames = null;
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  @Internal
  public boolean normalizeRemovedSeverities(@NotNull @Unmodifiable Set<String> removedSeverityNames) {
    if (!myInitialized || removedSeverityNames.isEmpty()) {
      return false;
    }

    SeverityRegistrar severityRegistrar = getProfileManager().getSeverityRegistrar();
    boolean changed = false;
    for (ToolsImpl tools : myTools.values()) {
      changed |= tools.normalizeRemovedSeverities(removedSeverityNames, severityRegistrar);
    }
    if (changed) {
      profileChanged();
    }
    return changed;
  }

  @Transient
  public @NotNull HighlightDisplayLevel getErrorLevel(@NotNull HighlightDisplayKey key,
                                                      @Nullable NamedScope scope,
                                                      @NotNull Project project) {
    ToolsImpl tools = getToolsOrNull(key.getShortName(), project);
    return tools != null ? tools.getLevel(scope, project) : HighlightDisplayLevel.WARNING;
  }

  @Transient
  public @Nullable TextAttributesKey getEditorAttributesKey(@NotNull HighlightDisplayKey key,
                                                            @Nullable NamedScope scope,
                                                            @NotNull Project project) {
    ToolsImpl tools = getToolsOrNull(key.getShortName(), project);
    return tools != null ? tools.getEditorAttributesKey(scope, project) : null;
  }

  public @NotNull ScopeToolState addScope(@NotNull InspectionToolWrapper<?, ?> toolWrapper,
                                 @NotNull NamedScope scope,
                                 @NotNull HighlightDisplayLevel level,
                                 boolean enabled,
                                 @Nullable Project project) {
    return getTools(toolWrapper.getShortName(), project).prependTool(scope, toolWrapper, enabled, level);
  }

  public void setErrorLevel(@NotNull HighlightDisplayKey key,
                            @NotNull HighlightDisplayLevel level,
                            @Nullable String scopeName,
                            @NotNull Project project) {
    getTools(key.getShortName(), project).setLevel(level, scopeName, project);
    mySchemeState = SchemeState.POSSIBLY_CHANGED;
  }

  public void setErrorLevel(@NotNull List<? extends HighlightDisplayKey> keys,
                            @NotNull HighlightDisplayLevel level,
                            @Nullable String scopeName,
                            @NotNull Project project) {
    for (HighlightDisplayKey key : keys) {
      setErrorLevel(key, level, scopeName, project);
    }
  }

  @Internal
  public void setEditorAttributesKey(@NotNull List<HighlightDisplayKey> keys,
                                     @Nullable TextAttributesKey attributesKey,
                                     @Nullable String scopeName,
                                     @NotNull Project project) {
    for (HighlightDisplayKey key : keys) {
      setEditorAttributesKey(key.getShortName(), attributesKey == null ? null : attributesKey.getExternalName(), scopeName, project);
    }
  }

  public @NotNull ToolsImpl getTools(@NotNull String name, @Nullable Project project) {
    return Objects.requireNonNull(
      getToolsOrNull(name, project),
      () -> "Can't find tools for \"" + name + "\" in the profile \"" + getName() + "\"");
  }

  /**
   * The tools of the profile for the short name {@code name}.
   * {@code null} when the profile has no such tool, or when the techs of {@code project} hide the tool of a shared profile.
   */
  public @Nullable ToolsImpl getToolsOrNull(@NotNull String name, @Nullable Project project) {
    initInspectionTools();
    ToolsImpl tools = myTools.get(name);
    if (tools == null) return null;
    Project filterProject = getReadFilterProject(project);
    return filterProject == null || isApplicableToProject(tools.getTool(), filterProject) ? tools : null;
  }

  public @NotNull Collection<ToolsImpl> getTools() {
    initInspectionTools();
    return myTools.values();
  }

  /** Enables every tool of the profile, also a tool that the techs of {@code project} hide. */
  public void enableAllTools(@SuppressWarnings("unused") @NotNull Project project) {
    for (InspectionToolWrapper<?, ?> entry : getInspectionTools(null)) {
      setToolEnabled(entry.getShortName(), true);
    }
  }

  /** Disables every tool of the profile, also a tool that the techs of {@code project} hide. */
  public void disableAllTools(@SuppressWarnings("unused") @NotNull Project project) {
    for (InspectionToolWrapper<?, ?> entry : getInspectionTools(null)) {
      setToolEnabled(entry.getShortName(), false);
    }
  }

  /** See {@link #setToolEnabled(String, boolean, Project, boolean)} */
  public final void setToolEnabled(@NotNull String toolShortName, boolean enabled) {
    setToolEnabled(toolShortName, enabled, null, true);
  }

  /** See {@link #setToolEnabled(String, boolean, Project, boolean)} */
  public final void setToolEnabled(@NotNull String toolShortName, boolean enabled, @Nullable Project project) {
    setToolEnabled(toolShortName, enabled, project, true);
  }

  /**
   * If you need to enable multiple tools, please use {@link #modifyProfile}.
   */
  public final void setToolEnabled(@NotNull String toolShortName, boolean enabled, @Nullable Project project, boolean fireEvents) {
    ToolsImpl tool = getTools(toolShortName, project != null ? project : getDefaultProject());

    if (enabled && tool.isEnabled() && tool.getDefaultState().isEnabled()) {
      return;
    }

    if (enabled) {
      tool.setEnabled(true);
      tool.getDefaultState().setEnabled(true);
    }
    else {
      tool.setEnabled(false);
      if (tool.getNonDefaultTools() == null) {
        tool.getDefaultState().setEnabled(false);
      }
    }

    mySchemeState = SchemeState.POSSIBLY_CHANGED;

    if (fireEvents) {
      myProfileManager.fireProfileChanged(this);
    }
  }

  @Override
  public String toString() {
    return getName();
  }

  @Override
  public boolean equals(@Nullable Object other) {
    return super.equals(other) && ((InspectionProfileImpl)other).myProfileManager == myProfileManager;
  }

  @Override
  public int hashCode() {
    return 31 * super.hashCode() + myProfileManager.hashCode();
  }

  public static void setToolEnabled(boolean newState,
                                    @NotNull InspectionProfileImpl profile,
                                    @NotNull String shortName,
                                    @NotNull Project project) {
    setToolEnabled(newState, profile, shortName, false, project);
  }

  public static void setToolEnabled(boolean newState,
                                    @NotNull InspectionProfileImpl profile,
                                    @NotNull String shortName,
                                    boolean fireEvents,
                                    @NotNull Project project) {
    profile.setToolEnabled(shortName, newState, project, fireEvents);
    for (ScopeToolState scopeToolState : profile.getTools(shortName, project).getTools()) {
      scopeToolState.setEnabled(newState);
    }
  }

  public @NotNull OptionController controllerFor(@NotNull PsiElement element) {
    return OptionController.empty().onPrefixes(toolId -> containerForTool(toolId, element));
  }

  private @Nullable OptionController containerForTool(@NotNull String toolShortName, @NotNull PsiElement element) {
    InspectionProfileModifiableModel model = new InspectionProfileModifiableModel(this);
    ToolsImpl toolList = model.getToolsOrNull(toolShortName, element.getProject());
    if (toolList == null) return null;
    return OptionController.empty()
      .onPrefix("options", toolList.getInspectionTool(element).getTool().getOptionController())
      .onValueSet((_, _) -> {
        model.commit();
        getProfileManager().fireProfileChanged(this);
      });
  }

  private static final class MyInspectionElementsMerger extends InspectionElementsMergerBase {
    private final String myShortName;
    private final LocalInspectionToolWrapper myWrapper;

    private MyInspectionElementsMerger(@NotNull String shortName, @NotNull LocalInspectionToolWrapper wrapper) {
      myShortName = shortName;
      myWrapper = wrapper;
    }

    @Override
    public @NotNull String getMergedToolName() {
      return myShortName;
    }

    @Override
    public String @NotNull [] getSourceToolNames() {
      return ArrayUtil.EMPTY_STRING_ARRAY;
    }

    @Override
    protected boolean areSettingsMerged(@NotNull Map<String, Element> settings, @NotNull Element element) {
      // returns true when settings are default, so defaults will not be saved in profile
      boolean enabled = myWrapper.isEnabledByDefault();
      return Boolean.parseBoolean(element.getAttributeValue(ToolsImpl.ENABLED_ATTRIBUTE)) == enabled &&
             Boolean.parseBoolean(element.getAttributeValue(ToolsImpl.ENABLED_BY_DEFAULT_ATTRIBUTE)) == enabled &&
             myWrapper.getDefaultLevel().getName().equals(element.getAttributeValue(ToolsImpl.LEVEL_ATTRIBUTE)) &&
             element.getChildren("scope").isEmpty();
    }
  }
}
