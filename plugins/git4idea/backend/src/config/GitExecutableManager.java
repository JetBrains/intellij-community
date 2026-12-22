// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package git4idea.config;

import com.intellij.ide.trustedProjects.TrustedProjects;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.ThrowableComputable;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresEdt;
import com.intellij.util.messages.Topic;
import git4idea.i18n.GitBundle;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.CalledInAny;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

import static git4idea.config.GitExecutableProblemHandlersKt.showUnsupportedVersionError;

/**
 * Manager for "current git executable".
 * Allows to get a path to git executable and executable version.
 */
public class GitExecutableManager {
  public static GitExecutableManager getInstance() {
    return ApplicationManager.getApplication().getService(GitExecutableManager.class);
  }

  private static final Logger LOG = Logger.getInstance(GitExecutableManager.class);

  private final @NotNull GitExecutableDetector myExecutableDetector = new GitExecutableDetector();
  private final @NotNull GitExecutableFileTester myVersionCache;

  @Topic.AppLevel
  public static final Topic<GitExecutableListener> TOPIC = new Topic<>(GitExecutableListener.class, Topic.BroadcastDirection.NONE);

  public GitExecutableManager() {
    myVersionCache = new GitExecutableFileTester();
  }

  /**
   * The Git path for the local machine, without a project.
   */
  public @NotNull String getPathToGit() {
    return pathOrDefault(getPathToGitLocal(null, true));
  }

  /**
   * Use {@link #getPathToGit()} for the local machine, or {@link #getPathToGitForProject}.
   * The order of the sources is: a non-default {@code project}, then the local machine.
   */
  @ApiStatus.Obsolete
  public @NotNull String getPathToGit(@Nullable Project project) {
    return pathOrDefault(getPathToGit(project, null, true));
  }

  /**
   * @param pathToGit a typed path, a detected path, or {@code null}. See {@link #getPathToGitForProject(Project)} for the kinds.
   * @return {@code pathToGit}, or a bare name such as {@code git} if {@code pathToGit} is {@code null}.
   */
  private static @NotNull String pathOrDefault(@Nullable String pathToGit) {
    return pathToGit != null ? pathToGit : GitExecutableDetector.getDefaultExecutable();
  }

  /**
   * The one place where the order of the sources applies to a path.
   */
  private @Nullable String getPathToGit(@Nullable Project project, @Nullable Path gitDirectory, boolean detectIfNeeded) {
    return GitExecutableDetector.chooseEnvironmentSource(
      project, gitDirectory,
      directory -> getPathToGitForDirectory(project, directory, detectIfNeeded),
      nonDefaultProject -> getPathToGitForProject(nonDefaultProject, detectIfNeeded),
      () -> getPathToGitLocal(project, detectIfNeeded));
  }

  /**
   * @param gitDirectory the directory of the Git command. The method uses its Eel environment. The method does not read the directory.
   * @return the path that the user typed, if any. Otherwise the method returns the detected path or, if the detection found no Git,
   * a bare name such as {@code git}. The typed path has no known format.
   * The detected path is an absolute string that {@link Path#of} accepts. A string that is not absolute is a bare name.
   * {@code null} means the detection is not finished.
   */
  private @Nullable String getPathToGitForDirectory(@Nullable Project settingsProject, @NotNull Path gitDirectory, boolean detectIfNeeded) {
    boolean isNonLocalEnvironment = GitEelExecutableDetectionHelper.isNonLocalEelEnvironmentOfDirectory(gitDirectory);
    boolean isProjectEnvironment =
      settingsProject != null && GitEelExecutableDetectionHelper.isInEnvironmentOfProject(gitDirectory, settingsProject);
    String path = getConfiguredPathToGit(isProjectEnvironment ? settingsProject : null, isNonLocalEnvironment);
    return path != null ? path : myExecutableDetector.getExecutablePathForDirectory(gitDirectory, detectIfNeeded);
  }

  /**
   * @return the path that the user typed, if any. Otherwise the method returns the detected path or, if the detection found no Git,
   * a bare name such as {@code git}. The typed path has no known format.
   * The detected path is an absolute string that {@link Path#of} accepts. A string that is not absolute is a bare name.
   * {@code null} means the detection is not finished.
   */
  private @Nullable String getPathToGitForProject(@NotNull Project project, boolean detectIfNeeded) {
    String path = getConfiguredPathToGit(project, GitEelExecutableDetectionHelper.isNonLocalEelEnvironmentOfProject(project));
    return path != null ? path : myExecutableDetector.getExecutablePathForProject(project, detectIfNeeded);
  }

  /**
   * @return the path that the user typed, if any. Otherwise the method returns the detected path or, if the detection found no Git,
   * a bare name such as {@code git}. The typed path has no known format.
   * The detected path is an absolute string that {@link Path#of} accepts. A string that is not absolute is a bare name.
   * {@code null} means the detection is not finished.
   */
  private @Nullable String getPathToGitLocal(@Nullable Project settingsProject, boolean detectIfNeeded) {
    String path = getConfiguredPathToGit(settingsProject, false);
    return path != null ? path : myExecutableDetector.getLocalExecutablePath(detectIfNeeded);
  }

  /**
   * The project supplies the Git path from its settings. For a directory, only a project of the environment of that directory does.
   * The saved Git path of the application names a path on the local machine.
   *
   * @return the string that the user typed, or {@code null} if there is none. The string has no known format.
   */
  private static @Nullable String getConfiguredPathToGit(@Nullable Project settingsProject, boolean isNonLocalEnvironment) {
    String path = null;
    if (settingsProject != null && (settingsProject.isDefault() || TrustedProjects.isProjectTrusted(settingsProject))) {
      path = GitVcsSettings.getInstance(settingsProject).getPathToGit();
    }
    if (path == null && !isNonLocalEnvironment) {
      path = GitVcsApplicationSettings.getInstance().getSavedPathToGit();
    }
    return path;
  }

  /**
   * Gives the executable for a command that runs in {@code gitDirectory}. The directory names the Eel environment.
   *
   * @param settingsProject the project that supplies the Git path from its settings, or {@code null} for no project settings.
   */
  public @NotNull GitExecutable getExecutableForDirectory(@Nullable Project settingsProject, @NotNull Path gitDirectory) {
    String path = pathOrDefault(getPathToGitForDirectory(settingsProject, gitDirectory, true));
    return GitExecutableDetector.getGitExecutableForDirectory(path, gitDirectory);
  }

  /**
   * Gives the executable for a command that has no directory. The project names the Eel environment.
   * The {@code project} must not be the default project.
   * A host project of a workspace has no tooling of its own. Use {@link #getExecutableForDirectory} with a directory there.
   */
  public @NotNull GitExecutable getExecutableForProject(@NotNull Project project) {
    String path = pathOrDefault(getPathToGitForProject(project, true));
    return GitExecutableDetector.getGitExecutableForProject(path, project);
  }

  /**
   * Gives the executable for the local machine.
   */
  public @NotNull GitExecutable getLocalExecutable() {
    return getLocalExecutableWithSettings(null);
  }

  private @NotNull GitExecutable getLocalExecutableWithSettings(@Nullable Project settingsProject) {
    String path = pathOrDefault(getPathToGitLocal(settingsProject, true));
    return GitExecutableDetector.getLocalGitExecutable(path);
  }

  private @NotNull GitExecutable getExecutableOfProjectOrLocal(@NotNull Project project) {
    return project.isDefault() ? getLocalExecutableWithSettings(project) : getExecutableForProject(project);
  }

  /**
   * Use {@link #getExecutableForProject}, or {@link #getLocalExecutable} when there is no project.
   * The order of the sources is: a non-default {@code project}, then the local machine.
   */
  @ApiStatus.Obsolete
  public @NotNull GitExecutable getExecutable(@Nullable Project project) {
    return getExecutable(project, (Path)null);
  }

  /**
   * Use {@link #getExecutableForDirectory}, {@link #getExecutableForProject} or {@link #getLocalExecutable}.
   * The order of the sources is: the {@code gitDirectory}, then a non-default {@code project}, then the local machine.
   * The {@code project} also supplies the Git path from its settings.
   */
  @ApiStatus.Obsolete
  public @NotNull GitExecutable getExecutable(@Nullable Project project, @Nullable Path gitDirectory) {
    return GitExecutableDetector.chooseEnvironmentSource(
      project, gitDirectory,
      directory -> getExecutableForDirectory(project, directory),
      nonDefaultProject -> getExecutableForProject(nonDefaultProject),
      () -> getLocalExecutableWithSettings(project));
  }

  // not to be confused with getExecutable(Project, Path)
  public @NotNull GitExecutable getExecutable(@Nullable Project project, @NotNull String pathToGit) {
    return GitExecutableDetector.getGitExecutable(project, pathToGit);
  }

  /**
   * Use {@link #getDetectedExecutableForProject} or {@link #getDetectedLocalExecutable}.
   * The order of the sources is: a non-default {@code project}, then the local machine.
   */
  @ApiStatus.Obsolete
  public @Nullable String getDetectedExecutable(@Nullable Project project, boolean detectIfNeeded) {
    return GitExecutableDetector.chooseEnvironmentSource(
      project, null,
      (Path directory) -> null,
      nonDefaultProject -> getDetectedExecutableForProject(nonDefaultProject, detectIfNeeded),
      () -> getDetectedLocalExecutable(detectIfNeeded));
  }

  /**
   * Gives the path to Git that the detection found for the environment of {@code project}, without the Git settings.
   * The {@code project} must not be the default project.
   *
   * @return {@code null} if the detection is not finished and {@code detectIfNeeded} is {@code false}.
   * Otherwise the method returns an absolute string that {@link Path#of} accepts,
   * or a bare name such as {@code git} if the detection found no Git.
   */
  public @Nullable String getDetectedExecutableForProject(@NotNull Project project, boolean detectIfNeeded) {
    return myExecutableDetector.getExecutablePathForProject(project, detectIfNeeded);
  }

  /**
   * Gives the path to Git that the detection found for the local machine, without the Git settings.
   *
   * @return {@code null} if the detection is not finished and {@code detectIfNeeded} is {@code false}.
   * Otherwise the method returns an absolute string that {@link Path#of} accepts,
   * or a bare name such as {@code git} if the detection found no Git.
   */
  public @Nullable String getDetectedLocalExecutable(boolean detectIfNeeded) {
    return myExecutableDetector.getLocalExecutablePath(detectIfNeeded);
  }

  /**
   * Gives the path to Git for the environment of {@code project}. The {@code project} must not be the default project.
   *
   * @return the path that the user typed, if any.
   * Otherwise the method returns the detected path, or a bare name such as {@code git} if the detection found no Git.
   * The typed path has no known format. The detected path is an absolute string that {@link Path#of} accepts.
   * A string that is not absolute is a bare name.
   */
  public @NotNull String getPathToGitForProject(@NotNull Project project) {
    return pathOrDefault(getPathToGitForProject(project, true));
  }

  @RequiresBackgroundThread
  public void dropExecutableCache() {
    myExecutableDetector.clear();
  }

  /**
   * Get version of git executable used in project
   *
   * @return actual version or {@link GitVersion#NULL} if version could not be identified or was not identified yet
   */
  @CalledInAny
  public @NotNull GitVersion getVersion(@NotNull Project project) {
    String pathToGit = getPathToGit(project, null, false);
    if (pathToGit == null) return GitVersion.NULL;

    GitExecutable executable = getExecutable(project, pathToGit);
    return getVersion(executable);
  }

  /**
   * Get version of git executable
   *
   * @return actual version or {@link GitVersion#NULL} if version could not be identified or was not identified yet
   */
  @CalledInAny
  public @NotNull GitVersion getVersion(@NotNull GitExecutable executable) {
    GitExecutableFileTester.TestResult result = myVersionCache.getCachedResultFor(executable);
    if (result == null || result.getResult() == null) {
      return GitVersion.NULL;
    }
    else {
      return result.getResult();
    }
  }

  /**
   * Get version of git executable used in project or tell user that it cannot be obtained and cancel the operation
   * Version identification is done under progress because it can hang in rare cases
   * Usually this takes milliseconds because version is cached
   */
  @RequiresEdt
  public @NotNull GitVersion getVersionUnderModalProgressOrCancel(@NotNull Project project) throws ProcessCanceledException {
    return ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
      GitExecutable executable = getExecutableOfProjectOrLocal(project);
      GitVersion version;
      try {
        version = identifyVersion(project, executable);
      }
      catch (GitVersionIdentificationException e) {
        throw new ProcessCanceledException();
      }
      return version;
    }, GitBundle.message("git.executable.version.progress.title"), true, project);
  }

  @CalledInAny
  public @Nullable GitVersion tryGetVersion(@NotNull Project project) {
    return runUnderProgressIfNeeded(project, GitBundle.message("git.executable.version.progress.title"), () -> {
      try {
        GitExecutable executable = getExecutableOfProjectOrLocal(project);
        return identifyVersion(project, executable);
      }
      catch (ProcessCanceledException | GitVersionIdentificationException e) {
        return null;
      }
    });
  }

  @CalledInAny
  public @Nullable GitVersion tryGetVersion(@Nullable Project project, @NotNull GitExecutable executable) {
    return runUnderProgressIfNeeded(project, GitBundle.message("git.executable.version.progress.title"), () -> {
      try {
        return identifyVersion(project, executable);
      }
      catch (ProcessCanceledException | GitVersionIdentificationException e) {
        return null;
      }
    });
  }

  static <T> T runUnderProgressIfNeeded(@Nullable Project project,
                                        @NotNull @NlsContexts.ProgressTitle String title,
                                        @NotNull ThrowableComputable<T, RuntimeException> task) {
    if (ApplicationManager.getApplication().isDispatchThread()) {
      return ProgressManager.getInstance().runProcessWithProgressSynchronously(task, title, true, project);
    }
    else {
      return task.compute();
    }
  }

  /**
   * Try get configured {@link #getVersion(Project)},
   * if it's {@link GitVersion#NULL} then call {@link #identifyVersion(GitExecutable)}
   */
  @RequiresBackgroundThread(generateAssertion = false)
  public @NotNull GitVersion getVersionOrIdentifyIfNeeded(@NotNull Project project) {
    var version = getVersion(project);
    if (version.isNull()) {
      version = tryGetVersion(project);
    }

    return version != null ? version : GitVersion.NULL;
  }

  /**
   * @deprecated use {@link #identifyVersion(Project, String)} instead
   */
  @Deprecated
  @RequiresBackgroundThread(generateAssertion = false)
  public @NotNull GitVersion identifyVersion(@NotNull String pathToGit) throws GitVersionIdentificationException {
    return identifyVersion(null, getExecutable(null, pathToGit));
  }

  @RequiresBackgroundThread(generateAssertion = false)
  public @NotNull GitVersion identifyVersion(@Nullable Project project, @NotNull String pathToGit)
    throws GitVersionIdentificationException {
    return identifyVersion(project, getExecutable(project, pathToGit));
  }

  /**
   * Try to identify version of git executable
   *
   * @throws GitVersionIdentificationException if there is a problem running executable or parsing version output
   */
  @RequiresBackgroundThread(generateAssertion = false)
  public @NotNull GitVersion identifyVersion(@Nullable Project project, @NotNull GitExecutable executable)
    throws GitVersionIdentificationException {
    GitExecutableFileTester.TestResult result = myVersionCache.getResultFor(executable);
    if (result.getResult() == null) {
      Exception e = result.getException();
      if (e instanceof NoSuchFileException &&
          (!executable.isLocal() || executable.getExePath().equals(GitExecutableDetector.getDefaultExecutable()))) {
        throw new GitNotInstalledException(GitBundle.message("executable.error.git.not.installed"), e);
      }
      throw new GitVersionIdentificationException(
        GitBundle.message("git.executable.validation.cant.identify.executable.message", executable), e);
    }
    else {
      return result.getResult();
    }
  }

  public void dropVersionCache(@NotNull GitExecutable executable) {
    myVersionCache.dropCache(executable);
  }

  public void dropVersionCache() {
    myVersionCache.dropCache();
  }

  /**
   * Check is executable used for project is valid, notify if it is not
   *
   * @return {@code true} is executable is valid, {@code false} otherwise
   */
  @RequiresBackgroundThread
  public boolean testGitExecutableVersionValid(@NotNull Project project) {
    GitExecutable executable = getExecutableOfProjectOrLocal(project);
    GitVersion version = identifyVersionOrDisplayError(project, executable);
    if (version == null) return false;

    GitExecutableProblemsNotifier executableProblemsNotifier = GitExecutableProblemsNotifier.getInstance(project);
    if (version.isSupported()) {
      executableProblemsNotifier.expireNotifications();
      return true;
    }
    else {
      showUnsupportedVersionError(project, version, new NotificationErrorNotifier(project));
      return false;
    }
  }

  @RequiresBackgroundThread
  private @Nullable GitVersion identifyVersionOrDisplayError(@NotNull Project project, @NotNull GitExecutable executable) {
    try {
      return identifyVersion(project, executable);
    }
    catch (GitVersionIdentificationException e) {
      GitExecutableProblemsNotifier.getInstance(project).notifyExecutionError(e);
      return null;
    }
  }
}
