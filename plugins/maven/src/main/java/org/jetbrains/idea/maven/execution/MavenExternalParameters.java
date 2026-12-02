// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.idea.maven.execution;

import com.intellij.execution.ExecutionException;
import com.intellij.execution.RunManager;
import com.intellij.execution.configurations.JavaParameters;
import com.intellij.execution.configurations.ParametersList;
import com.intellij.execution.impl.EditConfigurationsDialog;
import com.intellij.execution.impl.RunManagerImpl;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationListener;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.externalSystem.service.execution.ExternalSystemJdkUtil;
import com.intellij.openapi.externalSystem.util.environment.Environment;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.options.ShowSettingsUtil;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.JavaSdk;
import com.intellij.openapi.projectRoots.JavaSdkType;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.impl.JavaAwareProjectJdkTableImpl;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.roots.ui.configuration.ProjectSettingsService;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.NlsSafe;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.io.NioPathUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.encoding.EncodingManager;
import com.intellij.openapi.vfs.encoding.EncodingProjectManager;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.platform.eel.provider.LocalEelDescriptor;
import com.intellij.util.PathUtil;
import com.intellij.util.io.Compressor;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.VisibleForTesting;
import org.jetbrains.idea.maven.artifactResolver.MavenArtifactResolvedM31RtMarker;
import org.jetbrains.idea.maven.artifactResolver.common.MavenModuleMap;
import org.jetbrains.idea.maven.config.MavenArgs;
import org.jetbrains.idea.maven.model.MavenConstants;
import org.jetbrains.idea.maven.project.MavenGeneralSettings;
import org.jetbrains.idea.maven.project.MavenHomeType;
import org.jetbrains.idea.maven.project.MavenProject;
import org.jetbrains.idea.maven.project.MavenProjectBundle;
import org.jetbrains.idea.maven.project.MavenProjectsManager;
import org.jetbrains.idea.maven.project.MavenWrapper;
import org.jetbrains.idea.maven.project.StaticResolvedMavenHomeType;
import org.jetbrains.idea.maven.server.MavenDistribution;
import org.jetbrains.idea.maven.server.MavenDistributionsCache;
import org.jetbrains.idea.maven.server.MavenServerUtil;
import org.jetbrains.idea.maven.utils.MavenLog;
import org.jetbrains.idea.maven.utils.MavenUtil;

import javax.swing.event.HyperlinkEvent;
import javax.swing.event.HyperlinkListener;
import java.io.BufferedOutputStream;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.Scanner;

import static com.intellij.execution.util.ProgramParametersUtil.expandPathAndMacros;
import static org.jetbrains.idea.maven.utils.MavenUtil.verifyMavenSdkRequirements;

public final class MavenExternalParameters {

  private static final Logger LOG = Logger.getInstance(MavenExternalParameters.class);

  public static final String MAVEN_LAUNCHER_CLASS = "org.codehaus.classworlds.Launcher";

  public static final @NonNls String MAVEN_OPTS = "MAVEN_OPTS";

  /**
   * @param runConfiguration used to creation fix if maven home not found
   * @deprecated use maven script running instead
   */
  @Deprecated
  public static JavaParameters createJavaParameters(final @NotNull Project project,
                                                    final @NotNull MavenRunnerParameters parameters,
                                                    @Nullable MavenGeneralSettings coreSettings,
                                                    @Nullable MavenRunnerSettings runnerSettings,
                                                    @Nullable MavenRunConfiguration runConfiguration) throws ExecutionException {
    final JavaParameters params = new JavaParameters();


    if (coreSettings == null) {
      coreSettings = MavenProjectsManager.getInstance(project).getGeneralSettings();
    }
    final String mavenHome = resolveMavenHome(coreSettings, project, parameters.getWorkingDirPath(), runConfiguration);
    final String mavenVersion = MavenUtil.getMavenVersion(mavenHome);
    if (mavenVersion == null) {
      throw new ExecutionException(MavenProjectBundle.message("dialog.message.maven.home.directory.invalid", mavenHome));
    }

    if (runnerSettings == null) {
      runnerSettings = MavenRunner.getInstance(project).getState();
    }
    params.getProgramParametersList().patchMacroWithEnvs(runnerSettings.getEnvironmentProperties());

    params.setWorkingDirectory(expandPathAndMacros(parameters.getWorkingDirPath(), null, project));


    String jreName = runnerSettings.getJreName();
    boolean isGlobalRunnerSettings = MavenRunner.getInstance(project).getState() == runnerSettings;
    Sdk jdk = ReadAction.compute(() -> getJdk(project, jreName, isGlobalRunnerSettings));
    params.setJdk(jdk);

    if (!verifyMavenSdkRequirements(jdk, mavenVersion)) {
      throw new ExecutionException(RunnerBundle.message("maven.3.3.1.bad.jdk"));
    }

    params.getProgramParametersList().addProperty("idea.version", MavenUtil.getIdeaVersionToPassToMavenProcess());

    String mavenMultimoduleDir;
    if (!StringUtil.isEmptyOrSpaces(parameters.getMultimoduleDir())) {
      mavenMultimoduleDir = expandPathAndMacros(parameters.getMultimoduleDir(), null, project);
    }
    else {
      mavenMultimoduleDir = MavenServerUtil.findMavenBasedir(parameters.getWorkingDirFile()).getPath();
    }

    if (StringUtil.compareVersionNumbers(mavenVersion, "3.3") >= 0) {
      params.getVMParametersList().addProperty("maven.multiModuleProjectDirectory", mavenMultimoduleDir);
    }

    if (StringUtil.compareVersionNumbers(mavenVersion, "3.5") >= 0) {
      params.getVMParametersList().addProperty("jansi.passthrough", "true");
    }

    if (StringUtil.compareVersionNumbers(mavenVersion, "4") >= 0) {
      String currentWorkingDirectory = mavenMultimoduleDir;
      params.getVMParametersList().addProperty("user.dir", currentWorkingDirectory);
      params.getVMParametersList().addProperty("maven.mainClass", "org.apache.maven.cling.MavenCling");
    }

    String vmOptions = getRunVmOptions(runnerSettings, project, parameters.getWorkingDirPath());
    vmOptions = expandPathAndMacros(vmOptions, null, project);
    addVMParameters(params.getVMParametersList(), mavenHome, vmOptions);

    Path confFile = MavenUtil.getMavenConfFilePath(Path.of(mavenHome));
    if (Files.isDirectory(confFile)) {
      throw new ExecutionException(
        MavenProjectBundle.message("dialog.message.configuration.file.not.exists.in.maven.home", confFile.toAbsolutePath()));
    }

    if (parameters.isResolveToWorkspace()) {
      try {
        String resolverJar = getArtifactResolverJar();
        confFile = patchConfFile(confFile, resolverJar);

        File modulesPathsFile = dumpModulesPaths(project);
        params.getVMParametersList().addProperty(MavenModuleMap.PATHS_FILE_PROPERTY, modulesPathsFile.getAbsolutePath());
      }
      catch (IOException e) {
        LOG.error(e);
        throw new ExecutionException(MavenProjectBundle.message("dialog.message.failed.to.run.maven.configuration"), e);
      }
    }

    params.getVMParametersList().addProperty("classworlds.conf", confFile.toString());

    for (String path : getMavenClasspathEntries(mavenHome)) {
      params.getClassPath().add(path);
    }

    params.setEnv(new HashMap<>(runnerSettings.getEnvironmentProperties()));
    params.setPassParentEnvs(runnerSettings.isPassParentEnv());

    params.setMainClass(MAVEN_LAUNCHER_CLASS);
    EncodingManager encodingManager = EncodingProjectManager.getInstance(project);
    params.setCharset(encodingManager.getDefaultCharset());

    addMavenArgs(project, params.getProgramParametersList(), runnerSettings, mavenVersion);
    addMavenParameters(project, params.getProgramParametersList(), mavenHome, coreSettings, runnerSettings, parameters);
    MavenUtil.addEventListener(mavenVersion, params);

    return params;
  }

  /**
   * Adds the arguments of the {@code MAVEN_ARGS} environment variable before the arguments of the IDE.
   * The {@code mvn} script of Maven 3.9.0 and later does the same, and this runner starts Maven without the script.
   * The environment of the IDE applies only to a project on the local machine.
   */
  private static void addMavenArgs(@NotNull Project project,
                                   ParametersList parametersList,
                                   MavenRunnerSettings runnerSettings,
                                   String mavenVersion) {
    if (!MavenArgs.isSupportedBy(mavenVersion)) return;

    String mavenArgs = runnerSettings.getEnvironmentProperties().get(MavenArgs.VARIABLE_NAME);
    if (mavenArgs == null && runnerSettings.isPassParentEnv() && EelProviderUtil.getEelDescriptor(project) instanceof LocalEelDescriptor) {
      mavenArgs = Environment.getVariable(MavenArgs.VARIABLE_NAME);
    }
    parametersList.addAll(MavenArgs.split(mavenArgs));
  }

  @VisibleForTesting
  @ApiStatus.Internal
  public static @Nullable String getRunVmOptions(@Nullable MavenRunnerSettings runnerSettings,
                                                 @Nullable Project project,
                                                 @NotNull String workingDirPath) {
    if (runnerSettings != null && !StringUtil.isEmptyOrSpaces(runnerSettings.getVmOptions())) return runnerSettings.getVmOptions();
    if (project == null) return null;
    return readJvmConfigOptions(workingDirPath);
  }

  public static @NotNull String readJvmConfigOptions(@NotNull String workingDirPath) {
    return Optional.ofNullable(getJvmConfig(workingDirPath))
      .map(jdkOpts -> toVmString(jdkOpts))
      .orElse("");
  }

  public static @Nullable VirtualFile getJvmConfig(@NotNull String workingDirPath) {
    return Optional.ofNullable(StandardFileSystems.local().findFileByPath(workingDirPath))
      .map(baseDir -> baseDir.findChild(".mvn"))
      .map(mvn -> mvn.findChild("jvm.config"))
      .orElse(null);
  }

  private static String toVmString(VirtualFile jdkOpts) {
    try {
      return new String(jdkOpts.contentsToByteArray(true), jdkOpts.getCharset());
    }
    catch (IOException e) {
      MavenLog.LOG.warn(e);
      return null;
    }
  }

  private static Path patchConfFile(Path conf, String library) throws IOException {
    // TODO: how we should create temp file usung eel?
    Path tmpConf = FileUtil.createTempFile("idea-", "-mvn.conf").toPath();
    patchConfFile(conf, tmpConf, library);

    return tmpConf;
  }

  public static void patchConfFile(Path originalConf, Path dest, String library) throws IOException {

    try (Scanner sc = new Scanner(originalConf, StandardCharsets.UTF_8);
         BufferedWriter out = new BufferedWriter(new OutputStreamWriter(Files.newOutputStream(dest), StandardCharsets.UTF_8))) {
      boolean patched = false;

      while (sc.hasNextLine()) {
        String line = sc.nextLine();

        out.append(line);
        out.newLine();

        if (!patched && "[plexus.core]".equals(line)) {
          out.append("load ").append(library);
          out.newLine();

          patched = true;
        }
      }
    }
  }


  public static String getArtifactResolverJar() throws IOException {
    Class<?> marker = MavenArtifactResolvedM31RtMarker.class;

    File classDirOrJar = new File(PathUtil.getJarPathForClass(marker));

    if (!classDirOrJar.isDirectory()) {
      return classDirOrJar.getAbsolutePath(); // it's a jar in IDEA installation.
    }

    // it's a classes directory, we are in development mode.
    File tempFile = FileUtil.createTempFile("idea-", "-artifactResolver.jar", true);

    try (Compressor zip = new Compressor.Zip(tempFile)) {
      zip.addDirectory(classDirOrJar);

      String m2Module = PathUtil.getJarPathForClass(MavenModuleMap.class);
      String commonClassesPath = MavenModuleMap.class.getPackage().getName().replace('.', '/');
      zip.addDirectory(commonClassesPath, new File(m2Module, commonClassesPath));
    }

    return tempFile.getAbsolutePath();
  }

  public static File dumpModulesPaths(@NotNull Project project) throws IOException {
    ApplicationManager.getApplication().assertReadAccessAllowed();

    Properties res = getProjectModuleMap(project);

    File file = new File(PathManager.getSystemPath(), "Maven/idea-projects-state-" + project.getLocationHash() + ".properties");
    FileUtil.ensureExists(file.getParentFile());

    try (OutputStream out = new BufferedOutputStream(new FileOutputStream(file))) {
      res.store(out, null);
    }

    return file;
  }

  public static @NotNull Properties getProjectModuleMap(@NotNull Project project) {
    Properties res = new Properties();

    MavenProjectsManager manager = MavenProjectsManager.getInstance(project);

    for (MavenProject mavenProject : manager.getProjects()) {
      if (!manager.isIgnored(mavenProject)) {
        res.setProperty(mavenProject.getMavenId().getGroupId()
                        + ':' + mavenProject.getMavenId().getArtifactId()
                        + ":pom"
                        + ':' + mavenProject.getMavenId().getVersion(),
                        mavenProject.getFile().getPath());

        if ("pom".equals(mavenProject.getPackaging())) {
          continue;
        }
        res.setProperty(mavenProject.getMavenId().getGroupId()
                        + ':' + mavenProject.getMavenId().getArtifactId()
                        + ':' + mavenProject.getPackaging()
                        + ':' + mavenProject.getMavenId().getVersion(),
                        mavenProject.getOutputDirectory());

        res.setProperty(mavenProject.getMavenId().getGroupId()
                        + ':' + mavenProject.getMavenId().getArtifactId()
                        + ":test-jar"
                        + ':' + mavenProject.getMavenId().getVersion(),
                        mavenProject.getTestOutputDirectory());

        addArtifactFileMapping(res, mavenProject, "sources");
        addArtifactFileMapping(res, mavenProject, "test-sources");
        addArtifactFileMapping(res, mavenProject, "javadoc");
        addArtifactFileMapping(res, mavenProject, "test-javadoc");
      }
    }
    return res;
  }

  private static void addArtifactFileMapping(@NotNull Properties res, @NotNull MavenProject mavenProject, @NotNull String classifier) {
    File file = new File(mavenProject.getBuildDirectory(), mavenProject.getFinalName() + '-' + classifier + ".jar");
    if (file.exists()) {
      res.setProperty(mavenProject.getMavenId().getGroupId()
                      + ':' + mavenProject.getMavenId().getArtifactId()
                      + ':' + classifier
                      + ':' + mavenProject.getMavenId().getVersion(),
                      file.getPath());
    }
  }

  public static @NotNull Sdk getJdk(@Nullable Project project, String jreName, boolean isGlobalRunnerSettings)
    throws ExecutionException {
    if (jreName.equals(MavenRunnerSettings.USE_INTERNAL_JAVA)) {
      return JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk();
    }

    if (jreName.equals(MavenRunnerSettings.USE_PROJECT_JDK)) {
      if (project != null) {
        Sdk res = ProjectRootManager.getInstance(project).getProjectSdk();
        if (res != null) {
          return res;
        }
        Module[] modules = ModuleManager.getInstance(project).getModules();
        for (Module module : modules) {
          Sdk sdk = ModuleRootManager.getInstance(module).getSdk();
          if (sdk != null && sdk.getSdkType() instanceof JavaSdkType) {
            return sdk;
          }
        }
      }

      if (project == null) {
        Sdk recent = ProjectJdkTable.getInstance().findMostRecentSdkOfType(JavaSdk.getInstance());
        if (recent != null) return recent;
        return JavaAwareProjectJdkTableImpl.getInstanceEx().getInternalJdk();
      }

      throw new ProjectJdkSettingsOpenerExecutionException(
        RunnerBundle.message("dialog.message.project.jdk.not.specified.href.configure"), project);
    }

    if (jreName.equals(MavenRunnerSettings.USE_JAVA_HOME)) {
      final String javaHome = ExternalSystemJdkUtil.getJavaHome();
      if (StringUtil.isEmptyOrSpaces(javaHome)) {
        throw new ExecutionException(RunnerBundle.message("maven.java.home.undefined"));
      }
      return JavaSdk.getInstance().createJdk("", javaHome);
    }

    for (Sdk projectJdk : ProjectJdkTable.getInstance().getAllJdks()) {
      if (projectJdk.getName().equals(jreName)) {
        return projectJdk;
      }
    }

    if (isGlobalRunnerSettings) {
      throw new ExecutionException(RunnerBundle.message("maven.java.not.found.default.config", jreName));
    }
    else {
      throw new ExecutionException(RunnerBundle.message("maven.java.not.found", jreName));
    }
  }

  public static void addVMParameters(ParametersList parametersList, String mavenHome, String vmOptionsSettings) {
    parametersList.addParametersString(System.getenv(MAVEN_OPTS));

    parametersList.addParametersString(vmOptionsSettings);

    parametersList.addProperty(MavenConstants.HOME_PROPERTY, mavenHome);
  }

  private static void addMavenParameters(@NotNull Project project,
                                         ParametersList parametersList,
                                         String mavenHome,
                                         MavenGeneralSettings coreSettings,
                                         MavenRunnerSettings runnerSettings,
                                         MavenRunnerParameters parameters) {
    encodeCoreAndRunnerSettings(project, coreSettings, mavenHome, parametersList);

    if (runnerSettings.isSkipTests()) {
      for (String property : MavenRunnerSettings.SKIP_TESTS_PROPERTIES) {
        parametersList.addProperty(property, "true");
      }
    }

    for (Map.Entry<String, String> entry : runnerSettings.getMavenProperties().entrySet()) {
      if (!entry.getKey().isEmpty()) {
        parametersList.addProperty(entry.getKey(), entry.getValue());
      }
    }

    for (String goal : parameters.getGoals()) {
      parametersList.add(goal);
    }

    for (var cmdOption : parameters.getOptions()) {
      parametersList.add(cmdOption);
    }

    if (parameters.getPomFileName() != null && !FileUtil.namesEqual(MavenConstants.POM_XML, parameters.getPomFileName())) {
      parametersList.add("-f");
      parametersList.add(parameters.getPomFileName());
    }

    addOption(parametersList, "P", encodeProfiles(parameters.getProfilesMap(), MavenUtil.getMavenVersion(mavenHome)));
  }

  private static void addOption(ParametersList cmdList, @NonNls String key, @NonNls String value) {
    if (!StringUtil.isEmptyOrSpaces(value)) {
      cmdList.add("-" + key);
      cmdList.add(value);
    }
  }

  /**
   * @param project          used to creation fix if maven home not found
   * @param runConfiguration used to creation fix if maven home not found
   */
  public static @NotNull @NlsSafe String resolveMavenHome(@NotNull MavenGeneralSettings coreSettings,
                                                          @NotNull Project project,
                                                          @NotNull String workingDir, @Nullable MavenRunConfiguration runConfiguration)
    throws ExecutionException {
    MavenHomeType type = coreSettings.getMavenHomeType();
    Path file = null;
    if (type instanceof StaticResolvedMavenHomeType st) {
      file = MavenUtil.getMavenHomePath(st);
    }
    if (type instanceof MavenWrapper) {
      MavenDistribution distribution = MavenDistributionsCache.getInstance(project).getWrapper(workingDir);
      if (distribution != null) {
        file = distribution.getMavenHome();
      }
      else {
        file = MavenDistributionsCache.resolveEmbeddedMavenHome().getMavenHome();
      }
    }

    if (file == null) {
      throw createExecutionException(RunnerBundle.message("external.maven.home.no.default"),
                                     RunnerBundle.message("external.maven.home.no.default.with.fix"),
                                     coreSettings, project, runConfiguration);
    }

    if (!Files.exists(file)) {
      throw createExecutionException(RunnerBundle.message("external.maven.home.does.not.exist", file),
                                     RunnerBundle.message("external.maven.home.does.not.exist.with.fix", file),
                                     coreSettings, project, runConfiguration);
    }

    if (!MavenUtil.isValidMavenHome(file)) {
      throw createExecutionException(RunnerBundle.message("external.maven.home.invalid", file),
                                     RunnerBundle.message("external.maven.home.invalid.with.fix", file),
                                     coreSettings, project, runConfiguration);
    }

    return NioPathUtil.toCanonicalPath(file);
  }

  private static ExecutionException createExecutionException(@NlsContexts.DialogMessage String text,
                                                             @NlsContexts.DialogMessage String textWithFix,
                                                             @NotNull MavenGeneralSettings coreSettings,
                                                             @Nullable Project project,
                                                             @Nullable MavenRunConfiguration runConfiguration) {
    Project notNullProject = project;
    if (notNullProject == null) {
      if (runConfiguration == null) return new ExecutionException(text);
      notNullProject = runConfiguration.getProject();
    }

    if (coreSettings == MavenProjectsManager.getInstance(notNullProject).getGeneralSettings()) {
      return new ProjectSettingsOpenerExecutionException(textWithFix, notNullProject);
    }

    if (runConfiguration != null) {
      Project runCfgProject = runConfiguration.getProject();
      if (((RunManagerImpl)RunManager.getInstance(runCfgProject)).getSettings(runConfiguration) != null) {
        return new RunConfigurationOpenerExecutionException(textWithFix, runConfiguration);
      }
    }

    return new ExecutionException(text);
  }

  @SuppressWarnings("HardCodedStringLiteral")
  private static List<String> getMavenClasspathEntries(final String mavenHome) {
    File mavenHomeBootAsFile = new File(new File(mavenHome, "core"), "boot");
    // if the dir "core/boot" does not exist we are using a Maven version > 2.0.5
    // in this case the classpath must be constructed from the dir "boot"
    if (!mavenHomeBootAsFile.exists()) {
      mavenHomeBootAsFile = new File(mavenHome, "boot");
    }

    List<String> classpathEntries = new ArrayList<>();

    File[] files = mavenHomeBootAsFile.listFiles();
    if (files != null) {
      for (File file : files) {
        if (file.getName().contains("classworlds")) {
          classpathEntries.add(file.getAbsolutePath());
        }
      }
    }

    return classpathEntries;
  }

  private static void encodeCoreAndRunnerSettings(@NotNull Project project, MavenGeneralSettings coreSettings, String mavenHome,
                                                  ParametersList cmdList) {
    if (coreSettings.isWorkOffline()) {
      cmdList.add("--offline");
    }

    if (coreSettings.getOutputLevel() == MavenExecutionOptions.LoggingLevel.DEBUG) {
      cmdList.add("--debug");
    }
    if (coreSettings.isNonRecursive()) {
      cmdList.add("--non-recursive");
    }
    if (coreSettings.isPrintErrorStackTraces()) {
      cmdList.add("--errors");
    }

    if (coreSettings.isAlwaysUpdateSnapshots()) {
      cmdList.add("--update-snapshots");
    }

    if (StringUtil.isNotEmpty(coreSettings.getThreads())) {
      cmdList.add("-T", coreSettings.getThreads());
    }

    addIfNotEmpty(cmdList, coreSettings.getFailureBehavior().getCommandLineOption());
    addIfNotEmpty(cmdList, coreSettings.getChecksumPolicy().getCommandLineOption());

    addOption(cmdList, "s", coreSettings.getUserSettingsFile());
    if (!StringUtil.isEmptyOrSpaces(coreSettings.getLocalRepository())) {
      cmdList.addProperty("maven.repo.local", coreSettings.getLocalRepository());
    }
  }

  private static void addIfNotEmpty(ParametersList parametersList, @Nullable String value) {
    if (!StringUtil.isEmptyOrSpaces(value)) {
      parametersList.add(value);
    }
  }

  @ApiStatus.Internal
  public static String encodeProfiles(Map<String, Boolean> profiles) {
    return encodeProfiles(profiles, null);
  }

  /**
   * Maven 4 fails the build when {@code -P} names a profile that is not defined in any of the built projects, which happens whenever
   * profiles are enabled in the whole reactor but the build is started on a submodule (IDEA-378318). Maven 4 marks a profile as optional
   * with a {@code ?} prefix, turning that error into a warning; Maven 3 has no such syntax and does not fail either way.
   *
   * @param mavenVersion version of the Maven distribution the command line is built for, {@code null} if unknown
   */
  @ApiStatus.Internal
  public static String encodeProfiles(Map<String, Boolean> profiles, @Nullable String mavenVersion) {
    String optionalPrefix = mavenVersion != null && mavenVersion.startsWith("4.") ? "?" : "";
    StringBuilder stringBuilder = new StringBuilder();
    for (Map.Entry<String, Boolean> entry : profiles.entrySet()) {
      if (!stringBuilder.isEmpty()) {
        stringBuilder.append(",");
      }
      if (!entry.getValue()) {
        stringBuilder.append("!");
      }
      stringBuilder.append(optionalPrefix);
      stringBuilder.append(entry.getKey());
    }
    return stringBuilder.toString();
  }

  private static class ProjectSettingsOpenerExecutionException extends WithHyperlinkExecutionException {

    private final Project myProject;

    ProjectSettingsOpenerExecutionException(final @NlsContexts.DialogMessage String s, Project project) {
      super(s);
      myProject = project;
    }

    @Override
    protected void hyperlinkClicked() {
      ShowSettingsUtil.getInstance().showSettingsDialog(myProject, MavenProjectBundle.message("configurable.MavenSettings.display.name"));
    }
  }

  private static final class ProjectJdkSettingsOpenerExecutionException extends WithHyperlinkExecutionException {

    private final Project myProject;

    ProjectJdkSettingsOpenerExecutionException(final @NlsContexts.DialogMessage String s, Project project) {
      super(s);
      myProject = project;
    }

    @Override
    protected void hyperlinkClicked() {
      ProjectSettingsService.getInstance(myProject).openProjectSettings();
    }
  }

  private static final class RunConfigurationOpenerExecutionException extends WithHyperlinkExecutionException {

    private final MavenRunConfiguration myRunConfiguration;

    RunConfigurationOpenerExecutionException(final @NlsContexts.DialogMessage String s, MavenRunConfiguration runConfiguration) {
      super(s);
      myRunConfiguration = runConfiguration;
    }

    @Override
    protected void hyperlinkClicked() {
      Project project = myRunConfiguration.getProject();
      EditConfigurationsDialog dialog = new EditConfigurationsDialog(project);
      dialog.show();
    }
  }

  private abstract static class WithHyperlinkExecutionException extends ExecutionException
    implements HyperlinkListener, NotificationListener {

    WithHyperlinkExecutionException(@NlsContexts.DialogMessage String s) {
      super(s);
    }

    protected abstract void hyperlinkClicked();

    @Override
    public final void hyperlinkUpdate(HyperlinkEvent e) {
      if (e.getEventType() == HyperlinkEvent.EventType.ACTIVATED) {
        hyperlinkClicked();
      }
    }

    @Override
    public final void hyperlinkUpdate(@NotNull Notification notification, @NotNull HyperlinkEvent event) {
      hyperlinkUpdate(event);
    }
  }
}
