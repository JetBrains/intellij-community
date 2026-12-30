// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.run;

import com.intellij.diagnostic.logging.LogConfigurationPanel;
import com.intellij.python.community.common.PythonTechnology;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.execution.ExecutionBundle;
import com.intellij.execution.configuration.AbstractRunConfiguration;
import com.intellij.execution.configuration.EnvironmentVariablesComponent;
import com.intellij.execution.configurations.ConfigurationFactory;
import com.intellij.execution.configurations.GeneralCommandLine;
import com.intellij.execution.configurations.ParamsGroup;
import com.intellij.execution.configurations.RunProfileWithCompileBeforeLaunchOption;
import com.intellij.execution.configurations.RuntimeConfigurationError;
import com.intellij.execution.configurations.RuntimeConfigurationException;
import com.intellij.execution.testframework.sm.runner.GeneralIdBasedToSMTRunnerEventsConvertor;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.options.SettingsEditor;
import com.intellij.openapi.options.SettingsEditorGroup;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.util.InvalidDataException;
import com.intellij.openapi.util.JDOMExternalizerUtil;
import com.intellij.openapi.util.WriteExternalException;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.PathMappingSettings;
import com.intellij.util.PlatformUtils;
import com.intellij.util.xmlb.annotations.Transient;
import com.jetbrains.python.PyBundle;
import com.jetbrains.python.module.PyModuleServiceKt;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.pyproject.model.evolution.PyRunConfigurationInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.python.sdk.backend.PythonInterpreterSdkBoundaryKt;
import com.intellij.python.sdk.backend.evolution.EvoPyProject;
import com.jetbrains.python.configuration.PyModuleInterpreterReader;
import com.jetbrains.python.debugger.settings.PyDebuggerSettings;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.jetbrains.python.run.features.PyRunToolData;
import com.jetbrains.python.sdk.PythonEnvUtil;
import com.jetbrains.python.sdk.PythonSdkType;
import org.jdom.Element;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static com.jetbrains.python.run.PythonScriptCommandLineState.getExpandedWorkingDir;
import static com.jetbrains.python.run.features.PyRunToolExtKt.activeRunToolData;

/**
 * @author Leonid Shalupov
 */
public abstract class AbstractPythonRunConfiguration<T extends AbstractPythonRunConfiguration<T>> extends AbstractRunConfiguration
  implements AbstractPythonRunConfigurationParams, CommandLinePatcher, RunProfileWithCompileBeforeLaunchOption {
  private static final String RUN_TOOL = "RUN_TOOL";
  private static final String RUN_AS_SCRIPT = "RUN_AS_SCRIPT";
  /** The interpreter, as {@link PyRunConfigurationInterpreter#interpreterTextOf} states it. An older build ignores it. */
  private static final String INTERPRETER = "INTERPRETER";
  private @Nullable Boolean useRunTool = null;
  private @Nullable Boolean runAsScript = null;
  private String myInterpreterOptions = "";
  private String myWorkingDirectory = "";
  /** The stored {@code SDK_HOME} field of an older build. */
  private String mySdkHome = "";
  /**
   * The interpreter of this run configuration, as {@link PyRunConfigurationInterpreter#interpreterTextOf} states it. It is
   * resolved each time the interpreter is needed, because the registry is not ready when the configuration loads.
   */
  private @Nullable String myInterpreterText = null;
  /** The stored {@code SDK_NAME} field of an older build. */
  private @Nullable String myLegacySdkName = null;
  /**
   * The interpreter that the stored fields name, resolved once. It is not saved: the fields are. A {@code null} value is
   * not kept, so a configuration read before the registry is ready resolves later.
   */
  private @Nullable PythonInterpreter myPythonInterpreter = null;
  private boolean myUseModuleSdk;
  private boolean myAddContentRoots = true;
  private boolean myAddSourceRoots = true;

  protected PathMappingSettings myMappingSettings;
  /**
   * To prevent "double module saving" child may enable this flag
   * and no module info would be saved
   */
  protected boolean mySkipModuleSerialization;

  public AbstractPythonRunConfiguration(@NotNull Project project, @NotNull ConfigurationFactory factory) {
    super(project, factory);
    getConfigurationModule().setModuleToAnyFirstIfNotSpecified();
  }

  @Override
  public List<Module> getValidModules() {
    return getValidModules(getProject());
  }

  @Override
  public PathMappingSettings getMappingSettings() {
    return myMappingSettings;
  }

  @Override
  public void setMappingSettings(@Nullable PathMappingSettings mappingSettings) {
    myMappingSettings = mappingSettings;
  }

  /**
   * @return if config uses {@link GeneralIdBasedToSMTRunnerEventsConvertor} or not
   */
  public boolean isIdTestBased() {
    return false;
  }

  public static List<Module> getValidModules(Project project) {
    List<Module> result = new ArrayList<>();
    for (PyProject pyProject : PyProjectKt.getPyProjects(project)) {
      Module module = pyProject.getPlatformModule();
      if (PyModuleInterpreterReader.findModuleInterpreterIfReady(module) != null) {
        result.add(module);
      }
    }
    return result;
  }

  public PyCommonOptionsFormData getCommonOptionsFormData() {
    return new PyCommonOptionsFormData() {
      @Override
      public Project getProject() {
        return AbstractPythonRunConfiguration.this.getProject();
      }

      @Override
      public List<Module> getValidModules() {
        return AbstractPythonRunConfiguration.this.getValidModules();
      }

      @Override
      public boolean showConfigureInterpretersLink() {
        return false;
      }
    };
  }

  @Override
  public final @NotNull SettingsEditor<T> getConfigurationEditor() {
    if (Registry.is("python.new.run.config", false) && isNewUiSupported()) {
      // TODO: actually, we should return result of `PythonExtendedConfigurationEditor.create()` call, but it produces side effects
      // investigation needed PY-17716
      return createConfigurationEditor();
    }
    final SettingsEditor<T> runConfigurationEditor = PythonExtendedConfigurationEditor.create(createConfigurationEditor());

    final SettingsEditorGroup<T> group = new SettingsEditorGroup<>();

    // run configuration settings tab:
    group.addEditor(ExecutionBundle.message("run.configuration.configuration.tab.title"), runConfigurationEditor);

    // tabs provided by extensions:
    PythonRunConfigurationExtensionsManager.Companion.getInstance().appendEditors(this, group);
    group.addEditor(ExecutionBundle.message("logs.tab.title"), new LogConfigurationPanel<>());

    return group;
  }

  protected boolean isNewUiSupported() {
    return false;
  }

  protected abstract SettingsEditor<T> createConfigurationEditor();

  /**
   * <strong>Always call super</strong> when overwriting this method
   */
  @Override
  public void checkConfiguration() throws RuntimeConfigurationException {
    super.checkConfiguration();

    if (!PythonTechnology.isEnabled(getProject())) {
      throw new RuntimeConfigurationError(PyBundle.message("runcfg.error.python.technology.disabled"));
    }

    checkSdk();

    if (!StringUtil.isEmptyOrSpaces(myWorkingDirectory)) {
      PythonRunPaths.checkRunPath(getExpandedWorkingDir(this), getPythonInterpreter());
    }

    checkExtensions();
  }

  private void checkExtensions() throws RuntimeConfigurationException {
    try {
      PythonRunConfigurationExtensionsManager.Companion.getInstance().validateConfiguration(this, false);
    }
    catch (RuntimeConfigurationException e) {
      throw e;
    }
    catch (Exception ee) {
      throw new RuntimeConfigurationException(ee.getMessage());
    }
  }

  private void checkSdk() throws RuntimeConfigurationError {
    if (PlatformUtils.isPyCharm()) {
      final String path = getInterpreterPath();
      if (StringUtil.isEmptyOrSpaces(path)) {
        throw new RuntimeConfigurationError(PyBundle.message("runcfg.unittest.no_valid_sdk"));
      }
    }
    else {
      if (!myUseModuleSdk) {
        if (!hasStoredInterpreter()) {
          // No interpreter and no module interpreter: an interpreter belongs to a Python project, so there is nothing to run.
          throw new RuntimeConfigurationError(PyBundle.message("runcfg.unittest.no_sdk"));
        }
        // Only that the interpreter resolves. Whether it actually runs is not asked here: this method runs on every
        // validation pass of the run configuration editor, and answering it launches a process. A broken interpreter fails
        // at launch instead, with the error the launch itself reports.
        else if (getPythonInterpreter() == null) {
          throw new RuntimeConfigurationError(PyBundle.message("runcfg.unittest.no_valid_sdk"));
        }
      }
      else {
        if (findPyProjectInterpreter() == null) {
          if (getModule() == null && PyRunConfigurationInterpreter.findRunConfigurationPyProject(getProject(), myWorkingDirectory) != null) {
            throw new RuntimeConfigurationError(PyBundle.message("runcfg.unittest.no_valid_sdk"));
          }
          throw new RuntimeConfigurationError(PyBundle.message("runcfg.unittest.no_module_sdk"));
        }
      }
    }
  }

  /** The path of the Python binary of {@link #getPythonInterpreter()}, or {@code null} without an interpreter. */
  public @Nullable String getInterpreterPath() {
    final PythonInterpreter interpreter = getPythonInterpreter();
    return interpreter != null ? PythonInterpreterExtKt.getBinaryPathString(interpreter) : null;
  }

  /**
   * The interpreter of the module when {@link #isUseModuleSdk()} is set, and otherwise the interpreter that this run
   * configuration names itself, see {@link #getStoredInterpreter}. Without that, the interpreter of the module.
   */
  @Override
  @Transient
  @ApiStatus.Internal
  public @Nullable PythonInterpreter getPythonInterpreter() {
    if (myUseModuleSdk || !hasStoredInterpreter()) {
      return findPyProjectInterpreter();
    }
    return getStoredInterpreter();
  }

  /** The interpreter of the module. Without a module, the interpreter of the Python project that light mode finds for the working directory. */
  private @Nullable PythonInterpreter findPyProjectInterpreter() {
    final Module module = getModule();
    if (module != null) return PyModuleInterpreterReader.findModuleInterpreterIfReady(module);
    final PyProject pyProject = PyRunConfigurationInterpreter.findRunConfigurationPyProject(getProject(), myWorkingDirectory);
    final EvoPyProject evoPyProject = pyProject != null ? EvoPyProjectModelKt.getEvoPyProjectIfReady(pyProject) : null;
    return evoPyProject != null ? evoPyProject.getInterpreter() : null;
  }

  /** Whether the stored fields name an interpreter, also one that does not resolve yet. */
  private boolean hasStoredInterpreter() {
    return myPythonInterpreter != null || !StringUtil.isEmpty(myInterpreterText) || !StringUtil.isEmpty(myLegacySdkName) ||
           !StringUtil.isEmptyOrSpaces(mySdkHome);
  }

  /**
   * The interpreter that this run configuration names itself, without the module: the stored {@code INTERPRETER} field,
   * or the legacy {@code SDK_NAME} and {@code SDK_HOME} fields of an older build. {@code null} before the registry is
   * ready.
   */
  private @Nullable PythonInterpreter getStoredInterpreter() {
    if (myPythonInterpreter == null) {
      myPythonInterpreter = PyRunConfigurationInterpreter.findRunConfigurationInterpreterIfReady(
        getProject(), getModule(), myInterpreterText, myLegacySdkName, mySdkHome);
    }
    return myPythonInterpreter;
  }

  private @NotNull List<String> myEnvFiles = Collections.emptyList();

  @Override
  public @NotNull List<String> getEnvFilePaths() {
    return myEnvFiles;
  }

  @Override
  public void setEnvFilePaths(@NotNull List<String> envFiles) {
    myEnvFiles = envFiles;
  }

  @Override
  public void readExternal(@NotNull Element element) throws InvalidDataException {
    super.readExternal(element);
    myInterpreterOptions = JDOMExternalizerUtil.readField(element, "INTERPRETER_OPTIONS", "");
    readEnvs(element);
    mySdkHome = JDOMExternalizerUtil.readField(element, "SDK_HOME");

    myInterpreterText = JDOMExternalizerUtil.readField(element, INTERPRETER);
    myLegacySdkName = JDOMExternalizerUtil.readField(element, "SDK_NAME");
    myPythonInterpreter = null;

    var output = JDOMExternalizerUtil.readField(element, "ENV_FILES");
    myEnvFiles = output != null ? StringUtil.split(output, File.pathSeparator) : Collections.emptyList();

    myWorkingDirectory = JDOMExternalizerUtil.readField(element, "WORKING_DIRECTORY");
    myUseModuleSdk = Boolean.parseBoolean(JDOMExternalizerUtil.readField(element, "IS_MODULE_SDK"));
    final String addContentRoots = JDOMExternalizerUtil.readField(element, "ADD_CONTENT_ROOTS");
    myAddContentRoots = addContentRoots == null || Boolean.parseBoolean(addContentRoots);
    final String addSourceRoots = JDOMExternalizerUtil.readField(element, "ADD_SOURCE_ROOTS");
    myAddSourceRoots = addSourceRoots == null || Boolean.parseBoolean(addSourceRoots);

    if (!mySkipModuleSerialization) {
      getConfigurationModule().readExternal(element);
    }

    setMappingSettings(PathMappingSettings.readExternal(element));
    // extension settings:
    PythonRunConfigurationExtensionsManager.Companion.getInstance().readExternal(this, element);
    String runToolValue = JDOMExternalizerUtil.readField(element, RUN_TOOL);
    useRunTool = StringUtil.isEmpty(runToolValue) ? null : Boolean.parseBoolean(runToolValue);
    String runAsScriptValue = JDOMExternalizerUtil.readField(element, RUN_AS_SCRIPT);
    runAsScript = StringUtil.isEmpty(runAsScriptValue) ? null : Boolean.parseBoolean(runAsScriptValue);
  }

  protected void readEnvs(Element element) {
    final String parentEnvs = JDOMExternalizerUtil.readField(element, "PARENT_ENVS");
    if (parentEnvs != null) {
      setPassParentEnvs(Boolean.parseBoolean(parentEnvs));
    }
    EnvironmentVariablesComponent.readExternal(element, getEnvs());
  }

  @Override
  public void writeExternal(@NotNull Element element) throws WriteExternalException {
    super.writeExternal(element);
    JDOMExternalizerUtil.writeField(element, "ENV_FILES", String.join(File.pathSeparator, myEnvFiles));
    JDOMExternalizerUtil.writeField(element, "INTERPRETER_OPTIONS", myInterpreterOptions);
    writeEnvs(element);
    // A configuration of an older build has no text yet. It gets the text of the interpreter that its legacy fields name.
    // A configuration that uses the interpreter of its module names none, so its shared file does not change.
    final PythonInterpreter interpreter = myInterpreterText == null && !myUseModuleSdk ? getStoredInterpreter() : null;
    final String interpreterText = interpreter != null ? PyRunConfigurationInterpreter.interpreterTextOf(getProject(), interpreter)
                                                       : myInterpreterText;
    if (!StringUtil.isEmpty(interpreterText)) {
      JDOMExternalizerUtil.writeField(element, INTERPRETER, interpreterText);
    }
    // An older build reads the SDK by these fields. The legacy flow writes the SDK it holds, and an interpreter that does
    // not resolve yet keeps the values that were read. The interpreter library flow writes back only what it read, so an
    // older build keeps its interpreter and this build reads the INTERPRETER field.
    final PythonInterpreter legacyInterpreter = PyRunConfigurationInterpreter.isLegacySdkWriteEnabled() ? getStoredInterpreter() : null;
    final String sdkHome = legacyInterpreter != null ? PythonInterpreterExtKt.getLegacyTableSdkHome(legacyInterpreter) : null;
    final String storedSdkHome = sdkHome != null ? sdkHome : mySdkHome;
    if (!StringUtil.isEmpty(storedSdkHome)) {
      JDOMExternalizerUtil.writeField(element, "SDK_HOME", storedSdkHome);
    }
    final String sdkName = legacyInterpreter != null ? PythonInterpreterExtKt.getLegacyTableSdkName(legacyInterpreter) : myLegacySdkName;
    if (sdkName != null) {
      JDOMExternalizerUtil.writeField(element, "SDK_NAME", sdkName);
    }
    JDOMExternalizerUtil.writeField(element, "WORKING_DIRECTORY", myWorkingDirectory);
    JDOMExternalizerUtil.writeField(element, "IS_MODULE_SDK", Boolean.toString(myUseModuleSdk));
    JDOMExternalizerUtil.writeField(element, "ADD_CONTENT_ROOTS", Boolean.toString(myAddContentRoots));
    JDOMExternalizerUtil.writeField(element, "ADD_SOURCE_ROOTS", Boolean.toString(myAddSourceRoots));
    if (!mySkipModuleSerialization) {
      getConfigurationModule().writeExternal(element);
    }

    // extension settings:
    PythonRunConfigurationExtensionsManager.Companion.getInstance().writeExternal(this, element);

    PathMappingSettings.writeExternal(element, getMappingSettings());
    JDOMExternalizerUtil.writeField(element, RUN_TOOL, useRunTool == null ? null : Boolean.toString(useRunTool));
    JDOMExternalizerUtil.writeField(element, RUN_AS_SCRIPT, runAsScript == null ? null : Boolean.toString(runAsScript));
  }

  protected void writeEnvs(Element element) {
    JDOMExternalizerUtil.writeField(element, "PARENT_ENVS", Boolean.toString(isPassParentEnvs()));
    EnvironmentVariablesComponent.writeExternal(element, getEnvs());
  }

  @Override
  public @NotNull String getInterpreterOptions() {
    return myInterpreterOptions;
  }

  @Override
  public void setInterpreterOptions(@Nullable String interpreterOptions) {
    myInterpreterOptions = StringUtil.notNullize(interpreterOptions);
  }

  @Override
  public String getWorkingDirectory() {
    return myWorkingDirectory;
  }

  @Override
  public void setWorkingDirectory(String workingDirectory) {
    myWorkingDirectory = workingDirectory;
  }

  @Override
  @Transient
  public void setSdk(@Nullable Sdk sdk) {
    setPythonInterpreter(sdk != null ? PythonInterpreterSdkBoundaryKt.findPythonInterpreterIfReady(getProject(), sdk) : null);
  }

  /**
   * Makes {@code sdkName} the legacy {@code SDK_NAME} field, for a converter of an older run configuration that names
   * its SDK. The interpreter is looked up from it as from the field of an older build, see {@link #getStoredInterpreter}.
   */
  @ApiStatus.Internal
  public void setLegacySdkName(@Nullable String sdkName) {
    myLegacySdkName = sdkName;
    myPythonInterpreter = null;
  }

  /**
   * Makes {@code interpreter} the interpreter that this run configuration names itself, see {@link #getStoredInterpreter}.
   * The value that {@link #getStoredInterpreter} has now changes nothing. An editor gives that value back, and before the
   * registry is ready it is {@code null}, which must not clear the stored fields.
   */
  @Override
  @ApiStatus.Internal
  public void setPythonInterpreter(@Nullable PythonInterpreter interpreter) {
    if (Objects.equals(interpreter, getStoredInterpreter())) return;
    myPythonInterpreter = interpreter;
    myInterpreterText = interpreter != null ? PyRunConfigurationInterpreter.interpreterTextOf(getProject(), interpreter) : null;
    // The interpreter library flow keeps the legacy fields for an older build, see writeExternal.
    if (PyRunConfigurationInterpreter.isLegacySdkWriteEnabled()) {
      myLegacySdkName = null;
      mySdkHome = "";
    }
  }

  @Override
  @Transient
  public @Nullable Module getModule() {
    return getConfigurationModule().getModule();
  }

  @Override
  public boolean isUseModuleSdk() {
    return myUseModuleSdk;
  }

  @Override
  public void setUseModuleSdk(boolean useModuleSdk) {
    myUseModuleSdk = useModuleSdk;
  }

  @Override
  public boolean shouldAddContentRoots() {
    return myAddContentRoots;
  }

  @Override
  public boolean shouldAddSourceRoots() {
    return myAddSourceRoots;
  }

  @Override
  public void setAddSourceRoots(boolean flag) {
    myAddSourceRoots = flag;
  }

  @Override
  public void setAddContentRoots(boolean flag) {
    myAddContentRoots = flag;
  }

  public static void copyParams(AbstractPythonRunConfigurationParams source, AbstractPythonRunConfigurationParams target) {
    target.setEnvFilePaths(source.getEnvFilePaths());
    target.setEnvs(new LinkedHashMap<>(source.getEnvs()));
    target.setInterpreterOptions(source.getInterpreterOptions());
    target.setPassParentEnvs(source.isPassParentEnvs());
    target.setPythonInterpreter(source.getPythonInterpreter());
    target.setWorkingDirectory(source.getWorkingDirectory());
    target.setModule(source.getModule());
    target.setUseModuleSdk(source.isUseModuleSdk());
    target.setMappingSettings(source.getMappingSettings());
    target.setAddContentRoots(source.shouldAddContentRoots());
    target.setAddSourceRoots(source.shouldAddSourceRoots());
    target.setUseRunTool(source.getUseRunTool());
    target.setRunAsScript(source.getRunAsScript());
  }

  /**
   * Some setups (e.g. virtualenv) provide a script that alters environment variables before running a python interpreter or other tools.
   * Such settings are not directly stored but applied right before running using this method.
   *
   * @param commandLine what to patch
   */
  @Override
  @ApiStatus.Internal
  public void patchCommandLine(GeneralCommandLine commandLine) {
    final String interpreterPath = getInterpreterPath();
    PythonInterpreter interpreter = getPythonInterpreter();
    if (interpreter != null && interpreterPath != null) {
      patchCommandLineFirst(commandLine, interpreterPath);
      patchCommandLineForVirtualenv(commandLine, interpreter);
    }
  }

  /**
   * Patches command line before virtualenv patchers.
   * Default implementation does nothing.
   */
  @ApiStatus.Internal
  protected void patchCommandLineFirst(GeneralCommandLine commandLine, String sdkHome) {
    // override
  }

  /**
   * Alters PATH so that a virtualenv is activated, if present.
   */
  @ApiStatus.Internal
  protected void patchCommandLineForVirtualenv(@NotNull GeneralCommandLine commandLine, @NotNull PythonInterpreter interpreter) {
    PythonSdkType.applyActivationEnvironment(commandLine.getEnvironment(),
                                             PythonInterpreterExtKt.activationEnvironmentBlocking(interpreter).getSuccessOrNull());
  }

  protected void setUnbufferedEnv() {
    Map<String, String> envs = getEnvs();
    // unbuffered I/O is easier for IDE to handle
    PythonEnvUtil.setPythonUnbuffered(envs);
  }

  @Override
  public boolean isExcludeCompileBeforeLaunchOption() {
    final Module module = getModule();
    return module == null || PyModuleServiceKt.isPythonModule(module);
  }

  public boolean canRunWithCoverage() {
    return true;
  }


  /**
   * Note to inheritors: Always check {@link #getWorkingDirectory()} first. You should return it, if it is not empty since
   * user should be able to set dir explicitly. Then, do your guess and return super as last resort.
   *
   * @return working directory to run, never null, does its best to guess which dir to use.
   * Unlike {@link #getWorkingDirectory()} it does not simply take directory from config.
   */
  public @NotNull String getWorkingDirectorySafe() {
    final String result = StringUtil.isEmpty(myWorkingDirectory) ? getProject().getBasePath() : getExpandedWorkingDir(this);
    if (result != null) {
      return result;
    }

    final String firstModuleRoot = getFirstModuleRoot();
    if (firstModuleRoot != null) {
      return firstModuleRoot;
    }
    return new File(".").getAbsolutePath();
  }

  private @Nullable String getFirstModuleRoot() {
    final Module module = getModule();
    if (module == null) {
      return null;
    }
    final PyProject pyProject = PyProjectRootsKt.getPyProject(module);
    if (pyProject == null) {
      return null;
    }
    final List<VirtualFile> roots = PyProjectRootsKt.getContentRoots(pyProject);
    return !roots.isEmpty() ? roots.getFirst().getPath() : null;
  }

  @Override
  public String getModuleName() {
    Module module = getModule();
    return module != null ? module.getName() : null;
  }

  @ApiStatus.Internal
  @Override
  public final @Nullable Boolean getUseRunTool() {
    return useRunTool;
  }

  @ApiStatus.Internal
  @Override
  public final void setUseRunTool(@Nullable Boolean useRunTool) {
    this.useRunTool = useRunTool;
  }

  /**
   * Names the tool this configuration will run with, so that the list of configurations says how each one runs.
   */
  @ApiStatus.Internal
  @Override
  public @Nullable @Nls String getSecondaryLabel() {
    PyRunToolData runTool = activeRunToolData(this);
    return runTool == null ? null : runTool.getLabel();
  }

  /**
   * This configuration seen as one that runs a single script file, or {@code null} when it runs something else: a
   * module target or a test runner has no script to carry a PEP 723 metadata block.
   */
  @ApiStatus.Internal
  public @Nullable PyBareScriptConfiguration asBareScriptConfiguration() {
    return null;
  }

  @ApiStatus.Internal
  @Override
  public final @Nullable Boolean getRunAsScript() {
    return runAsScript;
  }

  @ApiStatus.Internal
  @Override
  public final void setRunAsScript(@Nullable Boolean runAsScript) {
    this.runAsScript = runAsScript;
  }

  @Override
  public boolean isBuildBeforeLaunchAddedByDefault() {
    return false;
  }

  @Override
  @ApiStatus.Internal
  public boolean shouldDebugJustMyCode() {
    return PyDebuggerSettings.getInstance().isLibrariesFilterEnabled();
  }

  @Override
  @ApiStatus.Internal
  public void setDebugJustMyCode(boolean debugJustMyCode) {
    PyDebuggerSettings.getInstance().setLibrariesFilterEnabled(debugJustMyCode);
  }


  /**
   * Adds test specs (like method, class, script, etc) to list of runner parameters.
   * <p>
   * To be deprecated.
   * <p>
   * The part of the legacy implementation based on {@link GeneralCommandLine}.
   */
  public void addTestSpecsAsParameters(final @NotNull ParamsGroup paramsGroup, final @NotNull List<String> testSpecs) {
    // By default we simply add them as arguments
    paramsGroup.addParameters(testSpecs);
  }
}
