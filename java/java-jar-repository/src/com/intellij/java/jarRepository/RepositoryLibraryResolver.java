// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.jarRepository;

import com.intellij.jarRepository.JarRepositoryAuthenticationDataProvider;
import com.intellij.jarRepository.RemoteRepositoriesConfiguration;
import com.intellij.jarRepository.RemoteRepositoryDescription;
import com.intellij.java.JavaBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.components.PathMacroManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProcessCanceledException;
import com.intellij.openapi.progress.ProgressIndicator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.AnnotationOrderRootType;
import com.intellij.openapi.roots.JavadocOrderRootType;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.libraries.ui.OrderRoot;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.platform.eel.EelMachine;
import com.intellij.platform.eel.provider.EelProviderUtil;
import com.intellij.util.SlowOperations;
import com.intellij.util.SystemProperties;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.io.PlatformNioHelper;
import org.eclipse.aether.artifact.Artifact;
import org.eclipse.aether.repository.RemoteRepository;
import org.eclipse.aether.transfer.RepositoryOfflineException;
import org.eclipse.aether.transfer.TransferCancelledException;
import org.eclipse.aether.version.Version;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.idea.maven.aether.ArtifactKind;
import org.jetbrains.idea.maven.aether.ArtifactRepositoryManager;
import org.jetbrains.idea.maven.aether.ProgressConsumer;
import org.jetbrains.idea.maven.utils.library.RepositoryLibraryDescription;
import org.jetbrains.idea.maven.utils.library.RepositoryLibraryProperties;
import org.jetbrains.jps.model.library.JpsMavenRepositoryLibraryDescriptor;
import org.slf4j.LoggerFactory;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Function;

/**
 * Resolves a repository library in the Maven repositories and returns the roots of the downloaded files.
 * This class shows no UI.
 */
@ApiStatus.Internal
public final class RepositoryLibraryResolver {
  private static final Logger LOG = Logger.getInstance(RepositoryLibraryResolver.class);

  /**
   * * @deprecated Do not use it. See description for getLocalRepositoryPath
   */
  @ApiStatus.Obsolete
  public static final String MAVEN_REPOSITORY_MACRO = "$MAVEN_REPOSITORY$";

  private static final String DEFAULT_REPOSITORY_PATH = ".m2/repository";

  // slf4j logger handles format strings with a throwable in the end
  private static final org.slf4j.Logger slf4jLogger = LoggerFactory.getLogger(RepositoryLibraryResolver.class);

  // used in integration tests
  private static final boolean DO_REFRESH = SystemProperties.getBooleanProperty("idea.do.refresh.after.jps.library.downloaded", true);

  /**
   * this method is quickfix until we planning to support compilation with JPS, avoid to use it
   */
  public static @NotNull Path getJPSLocalMavenRepositoryForIdeaProject(@NotNull Project project) {
    String expanded = PathMacroManager.getInstance(project).expandPath(MAVEN_REPOSITORY_MACRO);
    if (!MAVEN_REPOSITORY_MACRO.equals(expanded) && !expanded.isEmpty()) {
      slf4jLogger.debug("RepositoryPath: return expanded macros: " + expanded);
      return Path.of(expanded);
    }

    return getLocalRepositoryPath().toPath();
  }

  /**
   * @deprecated Do not use it. See description for getLocalRepositoryPath
   */
  @Deprecated
  private static volatile File ourLocalRepositoryPath;

  /**
   * @deprecated Do not use it. There is no such thing like Local repository path without a project.
   * Actually, there is no such thing even for idea project, should be per-linked project
   * use getJPSLocalMavenRepositoryForIdeaProject
   */
  @Deprecated
  public static @NotNull File getLocalRepositoryPath() {
    File repoPath = ourLocalRepositoryPath;
    if (repoPath != null) {
      slf4jLogger.debug("RepositoryPath: return cached application-wide repo: " + repoPath );
      return repoPath;
    }
    final String expanded = PathMacroManager.getInstance(ApplicationManager.getApplication()).expandPath(MAVEN_REPOSITORY_MACRO);
    if (!MAVEN_REPOSITORY_MACRO.equals(expanded) && !expanded.isEmpty()) {
      repoPath = new File(expanded);
      if (repoPath.exists()) {
        try {
          repoPath = repoPath.getCanonicalFile();
        }
        catch (IOException ignored) {
        }
      }
      ourLocalRepositoryPath = repoPath;
      slf4jLogger.debug("RepositoryPath: return expanded application-wide repo: " + repoPath );
      return repoPath;
    }


    ourLocalRepositoryPath = getDefaultMavenLocalRepositoryPathNoRespectToSettings();
    slf4jLogger.debug("RepositoryPath: return default application-wide repo: " + repoPath );
    return ourLocalRepositoryPath;
  }

  private static File getDefaultMavenLocalRepositoryPathNoRespectToSettings() {
    final String userHome = System.getProperty("user.home", null);
    return userHome != null ? new File(userHome, DEFAULT_REPOSITORY_PATH) : new File(DEFAULT_REPOSITORY_PATH);
  }

  /**
   * @deprecated Do not use it. See description for getLocalRepositoryPath
   */
  @TestOnly
  @Deprecated
  public static void setLocalRepositoryPath(File localRepo) {
    ourLocalRepositoryPath = localRepo;
  }

  /**
   * Load dependencies within the caller thread with the progress being tracked by the directly provided {@code progressIndicator}.
   */
  public static @NotNull Collection<OrderRoot> loadDependenciesSync(@NotNull Project project,
                                                                    @NotNull RepositoryLibraryProperties libraryProps,
                                                                    boolean loadSources,
                                                                    boolean loadJavadoc,
                                                                    @Nullable String copyTo,
                                                                    @Nullable Collection<RemoteRepositoryDescription> repositories,
                                                                    @NotNull ProgressIndicator progressIndicator) {
    ApplicationManager.getApplication().assertIsNonDispatchThread();
    final JpsMavenRepositoryLibraryDescriptor libDescriptor = libraryProps.getRepositoryLibraryDescriptor();
    if (libDescriptor.getMavenId() != null) {
      EnumSet<ArtifactKind> kinds = ArtifactKind.kindsOf(loadSources, loadJavadoc, libraryProps.getPackaging());
      Collection<RemoteRepositoryDescription> effectiveRepos = selectRemoteRepositories(project, libDescriptor, repositories);
      return newOrderRootResolveJob(project, libDescriptor, kinds, effectiveRepos, copyTo).apply(progressIndicator);
    }
    return Collections.emptyList();
  }

  /**
   * Get a list of remote repositories meeting the priority:
   * <ol>
   * <li>from {@code repositories} param if not null and not empty</li>
   * <li>from {@code desc} library descriptor found by {@link JpsMavenRepositoryLibraryDescriptor#getJarRepositoryId} if present</li>
   * <li>from {@link RemoteRepositoriesConfiguration#getRepositories()}</li>
   * </ol>
   *
   * @param project      Project instance
   * @param desc         Library descriptor
   * @param repositories Repositories to override any other values
   * @return Collection of remote repositories chosen from params.
   */
  public static List<RemoteRepositoryDescription> selectRemoteRepositories(@NotNull Project project,
                                                                    @Nullable JpsMavenRepositoryLibraryDescriptor desc,
                                                                    @Nullable Collection<RemoteRepositoryDescription> repositories) {
    if (repositories != null && !repositories.isEmpty()) {
      return repositories.stream().toList();
    }

    RemoteRepositoryDescription repositoryFromDescriptor = getRemoteRepositoryFromLibrary(project, desc);
    if (repositoryFromDescriptor != null) {
      return List.of(repositoryFromDescriptor);
    }

    return RemoteRepositoriesConfiguration.getInstance(project).getRepositories();
  }

  private static @Nullable RemoteRepositoryDescription getRemoteRepositoryFromLibrary(@NotNull Project project,
                                                                                      @Nullable JpsMavenRepositoryLibraryDescriptor desc) {
    if (desc == null) {
      return null;
    }

    String repositoryId = desc.getJarRepositoryId();
    if (repositoryId == null) {
      return null;
    }

    return ContainerUtil.find(RemoteRepositoriesConfiguration.getInstance(project).getRepositories(),
                              it -> it.getId().equals(repositoryId));
  }

  public static @NotNull @Unmodifiable Collection<String> lookupVersionsImpl(String groupId,
                                                                             String artifactId,
                                                                             @NotNull ArtifactRepositoryManager manager) throws Exception {
    try {
      List<Version> versions = new ArrayList<>(manager.getAvailableVersions(groupId, artifactId, "[0,)", ArtifactKind.ARTIFACT));
      return ContainerUtil.map(versions.reversed(), Version::toString);
    }
    catch (TransferCancelledException e) {
      throw new ProcessCanceledException(e);
    }
  }

  public abstract static class AetherJob<T> implements Function<ProgressIndicator, T> {
    @NotNull private final Project myProject;
    private final @NotNull Collection<RemoteRepositoryDescription> myRepositories;

    protected AetherJob(@NotNull Project project, @NotNull Collection<RemoteRepositoryDescription> repositories) {
      myProject = project;
      myRepositories = repositories;
    }

    protected boolean canStart() {
      return !myRepositories.isEmpty();
    }

    @Override
    public final T apply(ProgressIndicator indicator) {
      if (canStart()) {
        indicator.setText(getProgressText());
        indicator.setIndeterminate(true);

        List<RemoteRepository> remotes = createRemoteRepositories(myRepositories);
        try {
          return perform(indicator, new ArtifactRepositoryManager(getJPSLocalMavenRepositoryForIdeaProject(myProject).toFile(), remotes,
                                                                  new ProgressConsumer() {
                                                                    @Override
                                                                    public void consume(@NlsContexts.ProgressText String message) {
                                                                      indicator.setText(message);
                                                                    }

                                                                    @Override
                                                                    public boolean isCanceled() {
                                                                      return indicator.isCanceled();
                                                                    }
                                                                  }));
        }
        catch (ProcessCanceledException e) {
          throw e;
        }
        catch (Exception e) {
          LOG.info(e);
        }
      }
      return getDefaultResult();
    }

    private static List<RemoteRepository> createRemoteRepositories(Collection<RemoteRepositoryDescription> repositoryDescriptions) {
      ArrayList<RemoteRepository> remotes = new ArrayList<>();
      for (RemoteRepositoryDescription repository : repositoryDescriptions) {
        ArtifactRepositoryManager.ArtifactAuthenticationData authData = obtainAuthenticationData(repository);
        remotes.add(
          ArtifactRepositoryManager.createRemoteRepository(repository.getId(), repository.getUrl(), authData, repository.isAllowSnapshots())
        );
      }
      return remotes;
    }

    private static @Nullable ArtifactRepositoryManager.ArtifactAuthenticationData obtainAuthenticationData(
      @NotNull RemoteRepositoryDescription description
    ) {
      // Sync call of resolver on EDT is not allowed
      SlowOperations.assertSlowOperationsAreAllowed();

      for (JarRepositoryAuthenticationDataProvider extension : JarRepositoryAuthenticationDataProvider.KEY.getExtensionList()) {
        JarRepositoryAuthenticationDataProvider.AuthenticationData authData = extension.provideAuthenticationData(description);
        if (authData != null) {
          return new ArtifactRepositoryManager.ArtifactAuthenticationData(authData.getUserName(), authData.getPassword());
        }
      }
      return null;
    }

    protected abstract @NlsContexts.ProgressText String getProgressText();

    protected abstract T perform(ProgressIndicator progress, @NotNull ArtifactRepositoryManager manager) throws Exception;

    protected abstract T getDefaultResult();
  }

  public static Function<ProgressIndicator, List<OrderRoot>> newOrderRootResolveJob(@NotNull Project project,
                                                                                    @NotNull JpsMavenRepositoryLibraryDescriptor desc,
                                                                                    @NotNull Set<ArtifactKind> kinds,
                                                                                    @NotNull Collection<RemoteRepositoryDescription> repositories,
                                                                                    @Nullable String copyTo) {
    return new LibraryResolveJob(project, desc, kinds, repositories).andThen(
      resolved -> resolved.isEmpty() ? Collections.emptyList() : copyAndRefreshFiles(project, resolved, copyTo));
  }

  private static List<OrderRoot> copyAndRefreshFiles(@NotNull Project project, @NotNull Collection<Artifact> artifacts, @Nullable String copyTo) {
    final List<OrderRoot> result = new ArrayList<>();
    final VirtualFileManager manager = VirtualFileManager.getInstance();
    String repositoryPath = getJPSLocalMavenRepositoryForIdeaProject(project).toString();
    final EelMachine targetRepositoryMachine = EelProviderUtil.getEelMachine(project);
    for (Artifact each : artifacts) {
      long ms = System.currentTimeMillis();
      try {
        File repoFile = each.getFile();
        File toFile = repoFile;
        if (copyTo != null) {
          toFile = new File(copyTo, repoFile.getName());
          if (repoFile.exists()) {
            FileUtil.copy(repoFile, toFile);
          }
        }
        else if (!PlatformNioHelper.isLocalPath(Path.of(each.getFile().getPath()))) {
          // if .m2 is located remotely, then we need to copy the files to the remote location
          String suffix = repoFile.getAbsolutePath().substring(repositoryPath.length());
          String actualPath = repositoryPath + suffix;
          toFile = new File(actualPath);
          if (repoFile.exists()) {
            FileUtil.copy(repoFile, toFile);
          }
        }

        if (DO_REFRESH) {
          // search for a jar file first otherwise lib root won't be found!
          manager.refreshAndFindFileByUrl(VfsUtilCore.pathToUrl(toFile.getPath()));
          final String url = VfsUtil.getUrlForLibraryRoot(toFile);
          final VirtualFile file = manager.refreshAndFindFileByUrl(url);
          if (file != null) {
            OrderRootType rootType = getRootType(each.getClassifier());

            result.add(new OrderRoot(file, rootType));
          }
        }
      }
      catch (IOException e) {
        LOG.warn(e);
      }
      finally {
        if (LOG.isTraceEnabled()) {
          LOG.trace("Artifact " + each.toString() + " refreshed in " + (System.currentTimeMillis() - ms) + "ms");
        }
      }
    }
    return result;
  }

  private static @NotNull OrderRootType getRootType(@Nullable String classifier) {
    if (ArtifactKind.JAVADOC.getClassifier().equals(classifier)) {
      return JavadocOrderRootType.getInstance();
    }
    if (ArtifactKind.SOURCES.getClassifier().equals(classifier)) {
      return OrderRootType.SOURCES;
    }
    if (ArtifactKind.ANNOTATIONS.getClassifier().equals(classifier)) {
      return AnnotationOrderRootType.getInstance();
    }
    return OrderRootType.CLASSES;
  }

  private static class LibraryResolveJob extends AetherJob<Collection<Artifact>> {
    private final @NotNull JpsMavenRepositoryLibraryDescriptor myDesc;
    private final @NotNull Set<ArtifactKind> myKinds;

    LibraryResolveJob(@NotNull Project project,
                      @NotNull JpsMavenRepositoryLibraryDescriptor desc,
                      @NotNull Set<ArtifactKind> kinds,
                      @NotNull Collection<RemoteRepositoryDescription> repositories) {
      super(project, repositories);
      myDesc = desc;
      myKinds = kinds;
    }

    @Override
    protected boolean canStart() {
      return super.canStart() && myDesc.getMavenId() != null;
    }

    @Override
    protected String getProgressText() {
      return JavaBundle.message("jar.repository.manager.library.resolve.progress.text",
                                RepositoryLibraryDescription.findDescription(myDesc).getDisplayName());
    }

    @Override
    protected Collection<Artifact> getDefaultResult() {
      return Collections.emptyList();
    }

    @Override
    protected Collection<Artifact> perform(ProgressIndicator progress, @NotNull ArtifactRepositoryManager manager) throws Exception {
      var startTime = Instant.now();

      slf4jLogger.debug("LibraryResolveJob({}) #{} started", myDesc.getMavenId(), Thread.currentThread().threadId());

      final String version = myDesc.getVersion();
      try {
        Collection<Artifact> artifacts = manager.resolveDependencyAsArtifact(myDesc.getGroupId(), myDesc.getArtifactId(), version, myKinds,
                                                                             myDesc.isIncludeTransitiveDependencies(),
                                                                             myDesc.getExcludedDependencies());

        slf4jLogger.debug("LibraryResolveJob({}) #{} successfully finished in {}ms with {} artifacts", myDesc.getMavenId(),
                          Thread.currentThread().threadId(), Duration.between(startTime, Instant.now()).toMillis(),
                          artifacts.size());

        return artifacts;
      }
      catch (TransferCancelledException e) {
        slf4jLogger.debug("LibraryResolveJob({}) #{} failed in {}ms", myDesc.getMavenId(), Thread.currentThread().threadId(),
                          Duration.between(startTime, Instant.now()).toMillis(), e);

        throw new ProcessCanceledException(e);
      }
      catch (RepositoryOfflineException e) {
        slf4jLogger.debug("LibraryResolveJob({}) #{} failed in {}ms", myDesc.getMavenId(), Thread.currentThread().threadId(),
                          Duration.between(startTime, Instant.now()).toMillis(), e);

        throw e;
      }
      catch (Exception e) {
        slf4jLogger.warn("LibraryResolveJob({}) #{} failed in {}ms", myDesc.getMavenId(), Thread.currentThread().threadId(),
                         Duration.between(startTime, Instant.now()).toMillis(), e);

        final String resolvedVersion = resolveVersion(manager, version);
        if (Objects.equals(version, resolvedVersion)) { // no changes
          throw e;
        }
        try {
          return manager.resolveDependencyAsArtifact(myDesc.getGroupId(), myDesc.getArtifactId(), resolvedVersion, myKinds,
                                                     myDesc.isIncludeTransitiveDependencies(), myDesc.getExcludedDependencies());
        }
        catch (TransferCancelledException e1) {
          throw new ProcessCanceledException(e1);
        }
      }
      finally {
        if (LOG.isTraceEnabled()) {
          LOG.trace("Artifact " + myDesc + " resolved in " + Duration.between(startTime, Instant.now()).toMillis() + "ms");
        }
      }
    }

    private @Nullable String resolveVersion(final ArtifactRepositoryManager manager, final String version) throws Exception {
      final boolean isLatest = RepositoryLibraryDescription.LatestVersionId.equals(version);
      final boolean isRelease = RepositoryLibraryDescription.ReleaseVersionId.equals(version);
      if (isLatest || isRelease) {
        try {
          for (String ver : lookupVersionsImpl(myDesc.getGroupId(), myDesc.getArtifactId(), manager)) {
            if (!isRelease || !ver.endsWith(RepositoryLibraryDescription.SnapshotVersionSuffix)) {
              return ver;
            }
          }
        }
        catch (InterruptedException | ExecutionException e) {
          LOG.error("Got unexpected exception while resolving artifact versions", e);
        }
      }
      return version;
    }
  }
}
