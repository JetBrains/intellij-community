// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.config;

import com.google.common.annotations.VisibleForTesting;
import com.intellij.execution.configurations.PathEnvironmentVariableUtil;
import com.intellij.execution.wsl.WSLDistribution;
import com.intellij.execution.wsl.WSLUtil;
import com.intellij.execution.wsl.WslDistributionManager;
import com.intellij.execution.wsl.WslPath;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.Experiments;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.eel.EelDescriptor;
import com.intellij.platform.eel.EelOsFamily;
import com.intellij.platform.eel.provider.EelNioBridgeServiceKt;
import com.intellij.platform.util.annotations.paths.NioPath;
import com.intellij.util.ArrayUtil;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.system.OS;
import git4idea.i18n.GitBundle;
import git4idea.repo.GitConfigurationCache;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static git4idea.config.GitExecutableManager.runUnderProgressIfNeeded;

/**
 * Tries to detect the path to Git executable.
 */
public class GitExecutableDetector {

  private static final Logger LOG = Logger.getInstance(GitExecutableDetector.class);
  private static final @NonNls String[] UNIX_PATHS = {
    "/usr/local/bin",
    "/opt/local/bin",
    "/usr/bin",
    "/opt/bin",
    "/usr/local/git/bin"};

  private static final @NonNls String[] APPLEGIT_PATHS = {
    "/usr/bin/git"
  };
  private static final @NonNls String[] APPLEGIT_DEPENDENCY_PATHS = {
    "/Library/Developer/CommandLineTools/usr/bin/git",
    "/Library/Preferences/com.apple.dt.Xcode"
  };

  private static final List<String> WIN_BIN_DIRS = Arrays.asList("cmd", "bin");

  private static final @NonNls String UNIX_EXECUTABLE = "git";
  private static final @NonNls String WIN_EXECUTABLE = "git.exe";

  private static final int WSL_DETECTION_TIMEOUT_MS = 10000;
  private final ScheduledExecutorService myWslExecutor =
    AppExecutorUtil.createBoundedScheduledExecutorService("GitExecutableDetector WSL thread", 1);

  private final @NotNull Object DETECTED_EXECUTABLE_LOCK = new Object();
  private final @NotNull AtomicReference<DetectionResult> myEnvExecutable = new AtomicReference<>();
  private final @NotNull AtomicReference<DetectionResult> mySystemExecutable = new AtomicReference<>();
  private final @NotNull Map<WSLDistribution, DetectionResult> myWslExecutables = new ConcurrentHashMap<>();
  private volatile boolean myWslDistributionsProcessed;

  /**
   * Default choice if detection failed - just an executable name to be resolved by $PATH.
   */
  public static @NotNull String getDefaultExecutable() {
    return SystemInfo.isWindows ? WIN_EXECUTABLE : UNIX_EXECUTABLE;
  }

  /**
   * Picks the environment source of the obsolete methods that take a nullable project and a nullable directory.
   * The order is: the directory, then a project that is not the default project, then the local machine.
   */
  static <T> T chooseEnvironmentSource(@Nullable Project project,
                                       @Nullable Path gitDirectory,
                                       @NotNull Function<Path, T> forDirectory,
                                       @NotNull Function<Project, T> forProject,
                                       @NotNull Supplier<T> forLocal) {
    if (gitDirectory != null) return forDirectory.apply(gitDirectory);
    if (project != null && !project.isDefault()) return forProject.apply(project);
    return forLocal.get();
  }

  /**
   * @param pathToGit two kinds of string flow here. The first kind is an absolute path that {@link Path#of} accepts on the IDE machine.
   * The second kind is each other string, for example a bare name such as {@code git},
   * or a path in the native format of the environment.
   * {@link GitEelExecutableDetectionHelper.Companion#createEelExecutable} tells them apart with {@link Path#isAbsolute()}.
   * @param gitDirectory the directory of the Git command. The method uses its Eel environment to name the executable environment.
   * The method does not read the directory. It does not check that the directory holds a Git repository.
   * If {@code pathToGit} is an absolute path on another machine than the directory, Git does not run through Eel.
   */
  static @NotNull GitExecutable getGitExecutableForDirectory(@NotNull String pathToGit, @NotNull Path gitDirectory) {
    GitExecutable eelExecutable = GitEelExecutableDetectionHelper.tryGetEelExecutableForDirectory(pathToGit, gitDirectory);
    return eelExecutable != null ? eelExecutable : getNonEelGitExecutable(pathToGit);
  }

  /**
   * @param pathToGit two kinds of string flow here. The first kind is an absolute path that {@link Path#of} accepts on the IDE machine.
   * The second kind is each other string, for example a bare name such as {@code git},
   * or a path in the native format of the environment.
   * {@link GitEelExecutableDetectionHelper.Companion#createEelExecutable} tells them apart with {@link Path#isAbsolute()}.
   * @param project the project that names the environment of the executable. It must not be the default project.
   */
  static @NotNull GitExecutable getGitExecutableForProject(@NotNull String pathToGit, @NotNull Project project) {
    GitExecutable eelExecutable = GitEelExecutableDetectionHelper.tryGetEelExecutableForProject(pathToGit, project);
    return eelExecutable != null ? eelExecutable : getNonEelGitExecutable(pathToGit);
  }

  /**
   * The local source: an absolute {@code pathToGit} names its own environment, else the local machine does.
   * The registry gates of the environment apply.
   *
   * @param pathToGit two kinds of string flow here. The first kind is an absolute path that {@link Path#of} accepts on the IDE machine.
   * The second kind is each other string, for example a bare name such as {@code git},
   * or a path in the native format of the environment.
   * {@link GitEelExecutableDetectionHelper.Companion#createEelExecutable} tells them apart with {@link Path#isAbsolute()}.
   */
  static @NotNull GitExecutable getLocalGitExecutable(@NotNull String pathToGit) {
    Path pathToGitParsed = Path.of(pathToGit);
    if (pathToGitParsed.isAbsolute()) return getGitExecutableForDirectory(pathToGit, pathToGitParsed);
    GitExecutable eelExecutable = GitEelExecutableDetectionHelper.tryGetEelExecutableForLocal(pathToGit);
    return eelExecutable != null ? eelExecutable : getNonEelGitExecutable(pathToGit);
  }

  private static @NotNull GitExecutable getNonEelGitExecutable(@NotNull String pathToGit) {
    WslPath wslPath = WslPath.parseWindowsUncPath(pathToGit);
    if (wslPath != null) {
      return new GitExecutable.Wsl(wslPath.getLinuxPath(), wslPath.getDistribution());
    }

    return new GitExecutable.Local(pathToGit);
  }

  /**
   * Gives the executable for the Git path {@code pathToGit}.
   * A project that is not the default project names the environment. Without it, an absolute {@code pathToGit} names the environment.
   * An absolute path is the last source: the Git path in the settings of a container project can be an absolute path on its machine.
   */
  public static @NotNull GitExecutable getGitExecutable(@Nullable Project project, @NotNull String pathToGit) {
    if (project != null && !project.isDefault()) return getGitExecutableForProject(pathToGit, project);
    return getLocalGitExecutable(pathToGit);
  }

  /**
   * Use {@link #getGitExecutableForDirectory}, {@link #getGitExecutableForProject} or {@link #getLocalGitExecutable}.
   * A real {@code gitDirectory} names the environment first. Then the rules of {@link #getGitExecutable(Project, String)} apply.
   *
   * @param gitDirectory a directory that identifies the target machine. Use this for a candidate repository root.
   * For example, probe it before the project opens.
   * The method does not read the directory. It does not check that the directory holds a Git repository.
   */
  @ApiStatus.Obsolete
  public static @NotNull GitExecutable getGitExecutable(@Nullable Project project, @NotNull String pathToGit, @Nullable Path gitDirectory) {
    if (gitDirectory != null) return getGitExecutableForDirectory(pathToGit, gitDirectory);
    return getGitExecutable(project, pathToGit);
  }

  /**
   * Use {@link #getExecutablePathForDirectory}, {@link #getExecutablePathForProject} or {@link #getLocalExecutablePath}.
   */
  @ApiStatus.Obsolete
  public @Nullable String getExecutable(@Nullable Project project, @Nullable Path gitDirectory, boolean detectIfNeeded) {
    return chooseEnvironmentSource(
      project, gitDirectory,
      directory -> getExecutablePathForDirectory(directory, detectIfNeeded),
      nonDefaultProject -> getExecutablePathForProject(nonDefaultProject, detectIfNeeded),
      () -> getLocalExecutablePath(detectIfNeeded));
  }

  /**
   * @param gitDirectory the directory of the Git command. The method uses its Eel environment. The method does not read the directory.
   * @return a path from the detection, or the bare name from {@link #getDefaultExecutable()} if the detection found no Git.
   * The path is an absolute string that {@link Path#of} accepts. A bare name is not absolute.
   * {@code null} means the detection is not finished.
   */
  public @Nullable String getExecutablePathForDirectory(@NotNull Path gitDirectory, boolean detectIfNeeded) {
    var eelDescriptor = GitEelExecutableDetectionHelper.tryGetEelDescriptorForDirectory(gitDirectory);
    if (eelDescriptor != null) {
      return getExecutablePath(List.of(new EelBasedDetector(eelDescriptor)), detectIfNeeded);
    }
    return getExecutablePath(collectNonEelDetectors(WslPath.getDistributionByWindowsUncPath(gitDirectory.toString())), detectIfNeeded);
  }

  /**
   * @param project the project that names the environment of the executable. It must not be the default project.
   * @return a path from the detection, or the bare name from {@link #getDefaultExecutable()} if the detection found no Git.
   * The path is an absolute string that {@link Path#of} accepts. A bare name is not absolute.
   * {@code null} means the detection is not finished.
   */
  @Nullable String getExecutablePathForProject(@NotNull Project project, boolean detectIfNeeded) {
    var eelDescriptor = GitEelExecutableDetectionHelper.tryGetEelDescriptorForProject(project);
    if (eelDescriptor != null) {
      return getExecutablePath(List.of(new EelBasedDetector(eelDescriptor)), detectIfNeeded);
    }
    String basePath = project.getBasePath();
    WSLDistribution projectWslDistribution = basePath != null ? WslPath.getDistributionByWindowsUncPath(basePath) : null;
    return getExecutablePath(collectNonEelDetectors(projectWslDistribution), detectIfNeeded);
  }

  /**
   * @return a path from the detection, or the bare name from {@link #getDefaultExecutable()} if the detection found no Git.
   * The path is an absolute string that {@link Path#of} accepts. A bare name is not absolute.
   * {@code null} means the detection is not finished.
   */
  @Nullable String getLocalExecutablePath(boolean detectIfNeeded) {
    var eelDescriptor = GitEelExecutableDetectionHelper.tryGetEelDescriptorForLocal();
    if (eelDescriptor != null) {
      return getExecutablePath(List.of(new EelBasedDetector(eelDescriptor)), detectIfNeeded);
    }
    return getExecutablePath(collectNonEelDetectors(null), detectIfNeeded);
  }

  private @Nullable String getExecutablePath(@NotNull List<Detector> detectors, boolean detectIfNeeded) {
    String detectedPath = getExecutable(detectors);
    if (detectedPath != null || !detectIfNeeded) {
      return detectedPath;
    }
    else {
      return runUnderProgressIfNeeded(null, GitBundle.message("git.executable.detect.progress.title"),
                                      () -> detectExecutable(detectors));
    }
  }

  @RequiresBackgroundThread
  private @NotNull String detectExecutable(@NotNull List<Detector> detectors) {
    String path = null;
    boolean fireEvent = false;
    synchronized (DETECTED_EXECUTABLE_LOCK) {
      for (Detector detector : detectors) {
        DetectionResult detectionResult = detector.getPath();
        if (detectionResult == null) {
          detector.runDetection();

          detectionResult = detector.getPath();
          if (detectionResult != null) {
            fireEvent = true;
          }
        }

        if (detectionResult != null && detectionResult.detectedPath != null) {
          path = detectionResult.detectedPath;
          break;
        }
      }
    }

    if (fireEvent) {
      fireExecutableChanged();
    }

    if (path != null) return path;
    return getDefaultExecutable();
  }

  @RequiresBackgroundThread
  public void clear() {
    synchronized (DETECTED_EXECUTABLE_LOCK) {
      myEnvExecutable.set(null);
      mySystemExecutable.set(null);
      myWslExecutables.clear();
      GitEelExecutableDetectionHelper.getInstance().dropCache();
      myWslDistributionsProcessed = false;
    }
    fireExecutableChanged();
  }

  static void fireExecutableChanged() {
    GitConfigurationCache.getInstance().clearCache();
    ApplicationManager.getApplication().getMessageBus().syncPublisher(GitExecutableManager.TOPIC).executableChanged();
  }

  /**
   * @return 'null' if detection was not finished yet. Otherwise, return our best guess.
   */
  private static @Nullable String getExecutable(@NotNull List<Detector> detectors) {
    for (Detector detector : detectors) {
      DetectionResult path = detector.getPath();
      if (path == null) return null; // not detected yet
      if (path.detectedPath != null) return path.detectedPath;
    }
    return getDefaultExecutable();
  }

  private static boolean supportWslExecutable() {
    return WSLUtil.isSystemCompatible() && Experiments.getInstance().isFeatureEnabled("wsl.p9.show.roots.in.file.chooser");
  }

  private @NotNull List<Detector> collectNonEelDetectors(@Nullable WSLDistribution projectWslDistribution) {
    List<Detector> detectors = new ArrayList<>();

    if (projectWslDistribution != null && supportWslExecutable()) {
      detectors.add(new WslDetector(projectWslDistribution));
    }

    detectors.add(new EnvDetector());
    if (SystemInfo.isWindows) {
      detectors.add(new WinSystemPathDetector());
    }
    else {
      detectors.add(new UnixSystemPathDetector());
    }

    if (projectWslDistribution == null && supportWslExecutable() && Registry.is("git.detect.wsl.executables")) {
      detectors.add(new GlobalWslDetector());
    }

    return detectors;
  }

  private interface Detector {
    /**
     * @return 'null' if detection was not completed yet.
     */
    @Nullable DetectionResult getPath();

    void runDetection();
  }

  private static class EelBasedDetector implements Detector {
    private final EelDescriptor myEelDescriptor;

    EelBasedDetector(@NotNull final EelDescriptor eelDescriptor) {
      myEelDescriptor = eelDescriptor;
    }

    @Override
    public @Nullable DetectionResult getPath() {
      String detectedPath = GitEelExecutableDetectionHelper.getInstance().getExecutablePathIfReady(myEelDescriptor);
      if (detectedPath == null) return null;
      return new DetectionResult(detectedPath);
    }

    @Override
    public void runDetection() {
      // start computing and wait
      GitEelExecutableDetectionHelper.getInstance().getExecutablePathBlocking(myEelDescriptor);
    }
  }

  private class EnvDetector implements Detector {
    @Override
    public @Nullable DetectionResult getPath() {
      return myEnvExecutable.get();
    }

    @Override
    public void runDetection() {
      var executableName = OS.CURRENT == OS.Windows ? WIN_EXECUTABLE : UNIX_EXECUTABLE;
      var executableFromEnv = PathEnvironmentVariableUtil.findFirst(executableName, getPathEnv());
      var path = executableFromEnv != null ? executableFromEnv.toString() : null;
      myEnvExecutable.set(new DetectionResult(path));
    }
  }

  private class UnixSystemPathDetector implements Detector {
    @Override
    public @Nullable DetectionResult getPath() {
      return mySystemExecutable.get();
    }

    @Override
    public void runDetection() {
      String executable = detectForUnix();
      mySystemExecutable.set(new DetectionResult(executable));
    }

    private static @Nullable String detectForUnix() {
      for (String p : UNIX_PATHS) {
        File f = new File(p, UNIX_EXECUTABLE);
        if (f.exists()) {
          return f.getPath();
        }
      }
      return null;
    }
  }

  private class WinSystemPathDetector implements Detector {
    @Override
    public @Nullable DetectionResult getPath() {
      return mySystemExecutable.get();
    }

    @Override
    public void runDetection() {
      String executable = detectForWindows();
      mySystemExecutable.set(new DetectionResult(executable));
    }

    private @Nullable String detectForWindows() {
      String exec = checkProgramFiles();
      if (exec != null) {
        return exec;
      }

      exec = checkAppLocal();
      if (exec != null) {
        return exec;
      }

      exec = checkCygwin();
      if (exec != null) {
        return exec;
      }

      return null;
    }

    private @Nullable String checkProgramFiles() {
      File winRootInTests = getWinRootInTests();
      File winRoot = ObjectUtils.chooseNotNull(winRootInTests, new File("C:\\"));

      String programFiles = System.getenv("PROGRAMFILES");
      String programFilesX86 = System.getenv("PROGRAMFILES(X86)");

      File programFilesFile = !StringUtil.isEmpty(programFiles) && winRootInTests == null ?
                              new File(programFiles) :
                              new File(winRoot, "Program Files");

      File programFilesX86File = !StringUtil.isEmpty(programFilesX86) && winRootInTests == null ?
                                 new File(programFilesX86) :
                                 new File(winRoot, "Program Files (x86)");

      List<File> dirsToCheck = List.of(programFilesFile, programFilesX86File);

      // collecting all potential msys distributives
      List<File> distrs = new ArrayList<>();
      for (File dir : dirsToCheck) {
        distrs.addAll(findGitDistrsIn(dir));
      }

      return getPreferredDistrExecutablePath(distrs);
    }

    private static @Nullable String checkAppLocal() {
      String appLocal = System.getenv("LocalAppData");
      if (StringUtil.isEmpty(appLocal)) return null;

      File appLocalFile = new File(appLocal + "\\Programs");
      List<File> dirsToCheck = List.of(appLocalFile);

      // collecting all potential msys distributives
      List<File> distrs = new ArrayList<>();
      for (File dir : dirsToCheck) {
        distrs.addAll(findGitDistrsIn(dir));
      }

      return getPreferredDistrExecutablePath(distrs);
    }

    private @Nullable String checkCygwin() {
      File winRootInTests = getWinRootInTests();
      File winRoot = ObjectUtils.chooseNotNull(winRootInTests, new File("C:\\"));

      File defaultCygwinExe = new File(winRoot, "cygwin/bin/git.exe");

      List<File> exeToCheck = List.of(defaultCygwinExe);

      for (File file : exeToCheck) {
        if (file.exists()) {
          return file.getPath();
        }
      }
      return null;
    }

    private static @NotNull List<File> findGitDistrsIn(@NotNull File dir) {
      File[] children = dir.listFiles(pathname -> pathname.isDirectory() && StringUtil.toLowerCase(pathname.getName()).startsWith("git"));
      if (!dir.exists() || children == null) {
        return Collections.emptyList();
      }
      return Arrays.asList(children);
    }

    private static @Nullable String getPreferredDistrExecutablePath(@NotNull List<File> distrs) {
      // greater is better => sorting in the descending order to match the best version first, when iterating
      distrs.sort(Collections.reverseOrder(new VersionDirsComparator()));

      for (File distr : distrs) {
        String exec = getDistrExecutablePath(distr);
        if (exec != null) {
          return exec;
        }
      }
      return null;
    }

    /**
     * @param distr folder with git distribution, "C:\Program Files\Git"
     */
    private static @Nullable String getDistrExecutablePath(@Nullable File distr) {
      if (distr == null || !distr.exists()) {
        return null;
      }

      for (String binDirName : WIN_BIN_DIRS) {
        File binDir = new File(distr, binDirName);
        if (!binDir.exists()) continue;

        File fe = new File(binDir, WIN_EXECUTABLE);
        if (fe.exists()) {
          return fe.getPath();
        }
      }

      return null;
    }
  }

  private class WslDetector implements Detector {
    private final WSLDistribution myDistribution;

    private WslDetector(@NotNull WSLDistribution distribution) {
      myDistribution = distribution;
    }

    @Override
    public @Nullable DetectionResult getPath() {
      return myWslExecutables.get(myDistribution);
    }

    @Override
    public void runDetection() {
      String result = checkWslDistributionSafe(myDistribution);
      myWslExecutables.put(myDistribution, new DetectionResult(result));
    }
  }

  private class GlobalWslDetector implements Detector {
    @Override
    public @Nullable DetectionResult getPath() {
      if (!myWslDistributionsProcessed) return null;

      List<String> knownDistros = ContainerUtil.mapNotNull(myWslExecutables.values(), it -> it.detectedPath);
      if (knownDistros.size() != 1) return new DetectionResult(null);

      String path = knownDistros.iterator().next();
      return new DetectionResult(path);
    }

    @Override
    public void runDetection() {
      List<WSLDistribution> distributions = WslDistributionManager.getInstance().getInstalledDistributions();
      for (WSLDistribution distribution : distributions) {
        String result = checkWslDistributionSafe(distribution);
        myWslExecutables.put(distribution, new DetectionResult(result));
      }
      myWslDistributionsProcessed = true;
    }
  }

  private static class DetectionResult {
    public final @Nullable String detectedPath;

    private DetectionResult(@Nullable String path) {
      detectedPath = path;
    }
  }

  private static @Nullable String checkWslDistribution(@NotNull WSLDistribution distribution) {
    Path root = distribution.getUNCRootPath();
    for (String p : UNIX_PATHS) {
      Path f = root.resolve(p).resolve(UNIX_EXECUTABLE);
      if (Files.exists(f)) {
        return f.toString();
      }
    }
    return null;
  }

  /**
   * Guard against potential lock in OS code while accessing paths under WSL distro
   */
  private String checkWslDistributionSafe(@NotNull WSLDistribution distribution) {
    Future<String> future = myWslExecutor.submit(() -> checkWslDistribution(distribution));
    try {
      return future.get(WSL_DETECTION_TIMEOUT_MS, TimeUnit.MILLISECONDS);
    }
    catch (InterruptedException | ExecutionException | TimeoutException e) {
      LOG.warn(String.format("WSL executable detection aborted for %s", distribution), e);
      future.cancel(true);
      return null;
    }
  }

  @VisibleForTesting
  protected @Nullable File getWinRootInTests() {
    return null;
  }

  @VisibleForTesting
  protected @Nullable String getPathEnv() {
    return PathEnvironmentVariableUtil.getPathVariableValue();
  }

  private static Path takeGitPathIfWindows(@Nullable Project project, @NotNull @NioPath String pathString) {
    Path path = Path.of(pathString.trim());
    EelOsFamily osFamily = EelNioBridgeServiceKt.asEelPath(path).getDescriptor().getOsFamily();
    if (osFamily != EelOsFamily.Windows) return null;
    return path;
  }

  static @Nullable @NioPath String patchExecutablePath(@NotNull Project project, @NotNull @NioPath String pathString) {
    Path path = Path.of(pathString.trim());
    EelOsFamily osFamily = EelNioBridgeServiceKt.asEelPath(path).getDescriptor().getOsFamily();
    if (osFamily != EelOsFamily.Windows) return null;

    if (path.getFileName().toString().equals("git-cmd.exe") || path.getFileName().toString().equals("git-bash.exe")) {
      final var patchedFile = path.getParent().resolve("bin/git.exe");
      if (Files.exists(patchedFile)) {
        return patchedFile.toString();
      }
    }

    return null;
  }

  public static @Nullable String getBashExecutablePath(@Nullable Project project, @NotNull String gitExecutable) {
    Path gitFile = Path.of(gitExecutable.trim());
    EelOsFamily osFamily = EelNioBridgeServiceKt.asEelPath(gitFile).getDescriptor().getOsFamily();
    if (osFamily != EelOsFamily.Windows) return null;

    final var gitDirFile = gitFile.getParent();
    if (gitDirFile != null && WIN_BIN_DIRS.contains(gitDirFile.getFileName().toString())) {
      final var bashFile = gitDirFile.getParent().resolve("bin/bash.exe");
      if (Files.exists(bashFile)) {
        return bashFile.toString();
      }
    }

    return null;
  }

  static @NotNull List<String> getDependencyPaths(@NotNull String executablePath, @NotNull Boolean isMac) {
    if (isMac && ArrayUtil.contains(executablePath, APPLEGIT_PATHS)) {
      return Arrays.stream(APPLEGIT_DEPENDENCY_PATHS).toList();
    }
    return Collections.emptyList();
  }

  // Compare strategy: greater is better (if v1 > v2, then v1 is a better candidate for the Git executable)
  private static class VersionDirsComparator implements Comparator<File> {

    @Override
    public int compare(File f1, File f2) {
      String name1 = StringUtil.toLowerCase(f1.getName());
      String name2 = StringUtil.toLowerCase(f2.getName());

      // C:\Program Files\Git is better candidate for _default_ than C:\Program Files\Git_1.8.0
      if (name1.equals("git")) {
        return name2.equals("git") ? fallback(f1, f2) : 1;
      }
      else if (name2.equals("git")) {
        return -1;
      }

      final Pattern GIT_WITH_VERSION = Pattern.compile("^git[ _]*([\\d\\.]*).*$");
      Matcher m1 = GIT_WITH_VERSION.matcher(name1);
      Matcher m2 = GIT_WITH_VERSION.matcher(name2);
      if (m1.matches() && m2.matches()) {
        GitVersion v1 = parseGitVersion(m1.group(1));
        GitVersion v2 = parseGitVersion(m2.group(1));
        if (v1 == null || v2 == null) {
          return fallback(f1, f2);
        }
        int compareVersions = v1.compareTo(v2);
        return compareVersions == 0 ? fallback(f1, f2) : compareVersions;
      }
      return fallback(f1, f2);
    }

    private static int fallback(@NotNull File f1, @NotNull File f2) {
      // "Program Files" is preferable over "Program Files (x86)"
      int compareParents = f1.getParentFile().getName().compareTo(f2.getParentFile().getName());
      if (compareParents != 0) {
        return -compareParents; // greater is better => reversing
      }

      // probably some unrecognized format of Git directory naming => just compare lexicographically
      String name1 = StringUtil.toLowerCase(f1.getName());
      String name2 = StringUtil.toLowerCase(f2.getName());
      return name1.compareTo(name2);
    }

    // not using GitVersion#parse(), because it requires at least 3 items in the version (1.7.3),
    // and parses the `git version` command output, not just the version string.
    private static @Nullable GitVersion parseGitVersion(@Nullable String name) {
      if (name == null) {
        return null;
      }
      final Pattern VERSION = Pattern.compile("(\\d+)(?:\\.(\\d+))?(?:\\.(\\d+))?(?:\\.(\\d+))?.*");
      Matcher m = VERSION.matcher(name);
      if (!m.matches()) {
        return null;
      }
      try {
        int major = Integer.parseInt(m.group(1));
        return new GitVersion(major, parseOrNull(m.group(2)), parseOrNull(m.group(3)), parseOrNull(m.group(4)));
      }
      catch (NumberFormatException e) {
        LOG.info("Unexpected NFE when parsing [" + name + "]", e);
        return null;
      }
    }

    private static int parseOrNull(String group) {
      return group == null ? 0 : Integer.parseInt(group);
    }
  }
}
