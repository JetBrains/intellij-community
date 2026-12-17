// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging;

import com.google.common.collect.Sets;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.AsyncFileListener;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VFileProperty;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent;
import com.intellij.psi.PsiManager;
import com.intellij.python.requirements.parser.PyRequirementParser;
import com.intellij.serviceContainer.AlreadyDisposedException;
import com.intellij.util.ObjectUtils;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.codeInsight.typing.PyTypeShed;
import com.jetbrains.python.packaging.requirementsTxt.PythonRequirementTxtSdkUtils;
import com.jetbrains.python.packaging.requirementsTxt.RequirementsTxtManipulationHelper;
import com.jetbrains.python.packaging.setupPy.SetupPyHelpers;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.remote.PyCredentialsContribution;
import com.jetbrains.python.run.PythonInterpreterTargetEnvironmentFactory;
import com.jetbrains.python.sdk.CredentialsTypeExChecker;
import com.jetbrains.python.sdk.PySdkExtKt;
import com.jetbrains.python.sdk.PythonSdkAdditionalData;
import com.jetbrains.python.sdk.SdkExtKt;
import com.jetbrains.python.sdk.flavors.conda.CondaEnvSdkFlavor;
import com.jetbrains.python.sdk.legacy.PythonSdkUtil;
import com.jetbrains.python.target.PyTargetAwareAdditionalData;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static com.jetbrains.python.packaging.setupPy.SetupPyHelpers.SETUP_PY;

@ApiStatus.Internal
public final class PyPackageUtil {
  public static final String SETUPTOOLS = "setuptools";
  public static final String PIP = "pip";
  public static final String DISTRIBUTE = "distribute";
  private static final Logger LOG = Logger.getInstance(PyPackageUtil.class);

  private static class InterpreterChangeEvents {
    private static final Logger LOG = Logger.getInstance(InterpreterChangeEvents.class);
  }

  private PyPackageUtil() {
  }

  @RequiresReadLock
  public static boolean hasSetupPy(@NotNull Module module) {
    return findSetupPy(module) != null;
  }

  @ApiStatus.Internal
  public static @Nullable VirtualFile findSetupPyFile(@NotNull Module module) {
    var contentRoots = ModuleRootManager.getInstance(module).getContentRoots();
    for (VirtualFile root : contentRoots) {
      if (!root.isValid()) continue;
      VirtualFile setupPy = VfsUtil.findRelativeFile(root, SETUP_PY);
      if (setupPy != null) {
        return setupPy;
      }
    }
    return null;
  }

  @RequiresReadLock
  public static @Nullable PyFile findSetupPy(@NotNull Module module) {
    Sdk sdk = PythonSdkUtil.findPythonSdk(module);
    if (sdk == null) {
      return SetupPyHelpers.detectSetupPyInModule(module);
    }
    else {
      return findSetupPyPsiFileForSdk(module);
    }
  }

  public static boolean hasRequirementsTxt(@NotNull Module module) {
    return findRequirementsTxt(module) != null;
  }

  @SuppressWarnings("unused")
  public static @Nullable VirtualFile findRequirementsTxt(@NotNull Module module) {
    Sdk sdk = PythonSdkUtil.findPythonSdk(module);
    if (sdk != null) {
      VirtualFile stored = PythonRequirementTxtSdkUtils.resolvePersistedRequirementsFile(sdk);
      if (stored != null) {
        return stored;
      }
    }
    return PythonRequirementTxtSdkUtils.detectRequirementsTxtInModule(module);
  }

  @RequiresReadLock(generateAssertion = false)
  public static @Nullable List<PyRequirement> getRequirementsFromTxt(@NotNull Module module) {
    VirtualFile requirementsFile = findRequirementsTxt(module);
    if (requirementsFile == null) return null;
    List<PyRequirement> requirements = ReadAction.compute(() -> PyRequirementParser.fromFile(requirementsFile));
    return requirements;
  }

  @RequiresReadLock
  public static @Nullable List<PyRequirement> findSetupPyRequires(@NotNull Module module) {
    PyFile pyFile = findSetupPyPsiFileForSdk(module);
    if (pyFile == null) return null;
    return SetupPyHelpers.parseSetupPy(pyFile);
  }

  @RequiresReadLock
  public static @Nullable Map<String, List<PyRequirement>> findSetupPyExtrasRequire(@NotNull Module module) {
    PyFile pyFile = findSetupPyPsiFileForSdk(module);
    if (pyFile == null) return null;
    return SetupPyHelpers.findSetupPyExtrasRequire(pyFile);
  }

  @RequiresReadLock
  @RequiresBackgroundThread(generateAssertion = false)
  private static @Nullable PyFile findSetupPyPsiFileForSdk(@NotNull Module module) {
    Sdk sdk = PythonSdkUtil.findPythonSdk(module);
    if (sdk == null) return null;

    VirtualFile setupPyVFile = findSetupPyFile(module);
    if (setupPyVFile == null) return null;

    Project project = module.getProject();
    return ReadAction.compute(() -> {
      if (!setupPyVFile.isValid()) return null;
      var psiFile = PsiManager.getInstance(project).findFile(setupPyVFile);
      return (psiFile instanceof PyFile pyFile) ? pyFile : null;
    });
  }

  @RequiresReadLock
  public static @NotNull List<String> getPackageNames(@NotNull Module module) {
    // TODO: Cache found module packages, clear cache on module updates
    final List<String> packageNames = new ArrayList<>();
    final Project project = module.getProject();
    VirtualFile[] roots = ModuleRootManager.getInstance(module).getSourceRoots();
    if (roots.length == 0) {
      roots = ModuleRootManager.getInstance(module).getContentRoots();
    }
    for (VirtualFile root : roots) {
      collectPackageNames(project, root, packageNames);
    }
    return packageNames;
  }

  public static @NotNull String requirementsToString(@NotNull List<? extends PyRequirement> requirements) {
    return StringUtil.join(requirements, requirement -> String.format("'%s'", requirement.getPresentableText()), ", ");
  }


  @RequiresReadLock
  public static @Nullable PyCallExpression findSetupCall(@NotNull Module module) {
    PyFile pyFile = findSetupPy(module);
    if (pyFile == null) {
      return null;
    }
    return SetupPyHelpers.findSetupCall(pyFile);
  }

  private static void collectPackageNames(final @NotNull Project project,
                                          final @NotNull VirtualFile root,
                                          final @NotNull List<String> results) {
    final ProjectFileIndex fileIndex = ProjectRootManager.getInstance(project).getFileIndex();
    VfsUtilCore.visitChildrenRecursively(root, new VirtualFileVisitor<Void>() {
      @Override
      public boolean visitFile(@NotNull VirtualFile file) {
        if (file.equals(root)) {
          return true;
        }
        if (!fileIndex.isExcluded(file) && file.isDirectory() && file.findChild(PyNames.INIT_DOT_PY) != null) {
          results.add(VfsUtilCore.getRelativePath(file, root, '.'));
          return true;
        }
        return false;
      }
    });
  }

  /**
   * @param newUi                set only for new toolwindow
   * @param calledFromInspection when so, we can't change anything, and if sdk lacks of additional data we do not add it.
   *                             See {@link SdkExtKt#getOrCreateAdditionalData(Sdk)}
   */
  public static boolean packageManagementEnabled(@Nullable Sdk sdk, boolean newUi, boolean calledFromInspection) {
    if (sdk == null) {
      return false;
    }
    // Temporary fix because old UI doesn't support non-local conda
    var data = calledFromInspection
               ? (ObjectUtils.tryCast(sdk.getSdkAdditionalData(), PythonSdkAdditionalData.class))
               : PySdkExtKt.getOrCreateAdditionalData(sdk);
    if (!calledFromInspection
        && !newUi
        && data.getFlavor() instanceof CondaEnvSdkFlavor
        && SdkExtKt.getTargetEnvConfiguration(sdk) != null) {
      LOG.warn("Remote Conda package manager is disabled");
      return false;
    }
    Boolean supported = PythonInterpreterTargetEnvironmentFactory.isPackageManagementSupported(sdk);
    if (supported != null) {
      return supported;
    }
    if (!PythonSdkUtil.isRemote(sdk)) {
      return true;
    }
    return new CredentialsTypeExChecker() {
      @Override
      protected boolean checkLanguageContribution(PyCredentialsContribution languageContribution) {
        return languageContribution.isPackageManagementEnabled();
      }
    }.check(sdk);
  }

  @RequiresBackgroundThread(generateAssertion = false)
  public static void addRequirementToTxtOrSetupPy(@NotNull Module module,
                                                  @NotNull String requirementName,
                                                  @NotNull LanguageLevel languageLevel) {
    VirtualFile requirementsFile = findRequirementsTxt(module);
    if (requirementsFile != null) {
      RequirementsTxtManipulationHelper.addToRequirementsTxt(
        module.getProject(), requirementsFile, requirementName);
      return;
    }

    PyFile setupPyFile = ReadAction.compute(() -> findSetupPy(module));
    if (setupPyFile != null) {
      SetupPyHelpers.addRequirementsToSetupPy(setupPyFile, requirementName, languageLevel);
    }
  }


  /**
   * Execute the given executable on a pooled thread whenever there is a VFS event happening under some of the roots of the SDK.
   *
   * @param sdk              SDK those roots need to be watched. It must be disposed not later than "parentDisposable"
   * @param parentDisposable disposable for the registered event listeners. It must not outlive sdk
   * @param runnable         executable that's going to be executed
   */
  public static void runOnChangeUnderInterpreterPaths(@NotNull Sdk sdk,
                                                      @NotNull Disposable parentDisposable,
                                                      @NotNull Runnable runnable) {
    final Application app = ApplicationManager.getApplication();
    // The mapping of a target SDK can run a process, such as `wsl.exe` for the mount root of WSL. The listener runs in the
    // read action of a VFS refresh, so the mapping is computed on a pooled thread and kept, see computeRemoteSourceToVfsMapping.
    final AtomicReference<Map<VirtualFile, VirtualFile>> remoteMapping = new AtomicReference<>(Collections.emptyMap());
    final Runnable updateRemoteMapping = () -> {
      if (sdk instanceof Disposable && Disposer.isDisposed((Disposable)sdk)) return;
      remoteMapping.set(computeRemoteSourceToVfsMapping(sdk));
    };
    app.executeOnPooledThread(updateRemoteMapping);
    VirtualFileManager.getInstance().addAsyncFileListener(new AsyncFileListener() {
      @Override
      public @Nullable ChangeApplier prepareChange(@NotNull List<? extends @NotNull VFileEvent> events) {
        if (sdk instanceof Disposable && Disposer.isDisposed((Disposable)sdk)) {
          throw new AlreadyDisposedException("SDK " + sdk + " (" + sdk.getClass() + ") is already disposed");
        }
        final Set<VirtualFile> roots = getPackagingAwareSdkRoots(sdk, remoteMapping.get());
        if (roots.isEmpty()) return null;
        for (VFileEvent event : events) {
          VirtualFile parent = parentOfChangedChild(event);
          if (parent != null && roots.contains(parent)) {
            InterpreterChangeEvents.LOG.debug("Interpreter change in " + parent + " indicated by " + event +
                                              " (all events: " + events + ")");
            // A change of the interpreter paths can change the path mappings too.
            app.executeOnPooledThread(() -> {
              updateRemoteMapping.run();
              runnable.run();
            });
            return null;
          }
        }
        // The refresh reports the change under the root itself, and that event runs the runnable.
        List<VirtualFile> linked = rootsChangedThroughLink(events, roots);
        if (!linked.isEmpty()) VfsUtil.markDirtyAndRefresh(true, true, true, linked.toArray(VirtualFile.EMPTY_ARRAY));
        // No continuation in write action is needed
        return null;
      }
    }, parentDisposable);
  }

  /**
   * The directory whose children {@code event} changes, or {@code null}. A change of the content or of a property changes
   * no children.
   */
  private static @Nullable VirtualFile parentOfChangedChild(@NotNull VFileEvent event) {
    if (event instanceof VFileContentChangeEvent || event instanceof VFilePropertyChangeEvent) return null;
    // A create event has no file yet, only its parent.
    if (event instanceof VFileCreateEvent createEvent) return createEvent.getParent();
    VirtualFile file = event.getFile();
    return file != null ? file.getParent() : null;
  }

  /**
   * The roots of {@code roots} whose children {@code events} change through a symlink: the parent of the changed child is
   * another path of the root. The file watcher of WSL can report a change with a path through a link, such as
   * {@code lib64 -> lib} of a Linux virtual environment. The VFS then refreshes only that path, and the root stays stale.
   */
  private static @NotNull List<VirtualFile> rootsChangedThroughLink(@NotNull List<? extends VFileEvent> events,
                                                                    @NotNull Set<VirtualFile> roots) {
    Set<String> rootNames = new HashSet<>();
    for (VirtualFile root : roots) rootNames.add(root.getName());
    // A root can be under a link itself, such as /var -> /private/var on macOS, so both sides compare without links.
    Map<VirtualFile, VirtualFile> rootsByCanonical = null;
    List<VirtualFile> result = new ArrayList<>();
    for (VFileEvent event : events) {
      VirtualFile parent = parentOfChangedChild(event);
      // A path through a link to a directory keeps the name of the root, unless the link is the parent itself. So any
      // other event costs one lookup, and only these resolve their links.
      if (parent == null || (!rootNames.contains(parent.getName()) && !parent.is(VFileProperty.SYMLINK))) continue;
      VirtualFile canonicalParent = parent.getCanonicalFile();
      if (canonicalParent == null) continue;
      if (rootsByCanonical == null) {
        rootsByCanonical = new HashMap<>();
        for (VirtualFile root : roots) {
          VirtualFile canonicalRoot = root.getCanonicalFile();
          rootsByCanonical.put(canonicalRoot != null ? canonicalRoot : root, root);
        }
      }
      VirtualFile root = rootsByCanonical.get(canonicalParent);
      if (root != null && !root.equals(parent) && !result.contains(root)) result.add(root);
    }
    return result;
  }

  /**
   * The class roots of {@code sdk}, and for a target that maps its FS to the VFS, the VFS roots of the mapped ones, from
   * {@code remoteMapping}. It runs no process, so it can run in a read action.
   */
  private static @NotNull Set<VirtualFile> getPackagingAwareSdkRoots(@NotNull Sdk sdk,
                                                                    @NotNull Map<VirtualFile, VirtualFile> remoteMapping) {
    final Set<VirtualFile> result = Sets.newHashSet(sdk.getRootProvider().getFiles(OrderRootType.CLASSES));
    // For targets that support VFS we are interested not only in local dirs, but also for VFS on target
    // When user changes something on WSL FS for example, we still need to trigger path updates
    for (var remoteSourceToVfs : remoteMapping.entrySet()) {
      if (result.contains(remoteSourceToVfs.getKey())) {
        result.add(remoteSourceToVfs.getValue());
      }
    }
    final String skeletonsPath = PythonSdkUtil.getSkeletonsPath(PathManager.getSystemPath(), sdk.getHomePath());
    final VirtualFile skeletonsRoot = StandardFileSystems.local().findFileByPath(skeletonsPath);
    result.removeIf(vf -> vf.equals(skeletonsRoot) || PyTypeShed.INSTANCE.isInside(vf));
    return result;
  }

  /**
   * The mapping of {@code sdk}, see {@link #getRemoteSourceToVfsMapping}, or an empty map for an SDK that is not on a
   * target. It can run a process, so call it on a pooled thread, never in a read action.
   */
  private static @NotNull Map<VirtualFile, VirtualFile> computeRemoteSourceToVfsMapping(@NotNull Sdk sdk) {
    var targetAdditionalData = SdkExtKt.getTargetAdditionalData(sdk);
    return targetAdditionalData != null ? getRemoteSourceToVfsMapping(targetAdditionalData) : Collections.emptyMap();
  }

  /**
   * If target provides access to its FS using VFS, rerun all mappings in format [path-to-"remote_sources" -> vfs-on-target]
   * i.e: "c:\remote_sources -> \\wsl$\..."
   */
  private static @NotNull Map<@NotNull VirtualFile, @NotNull VirtualFile> getRemoteSourceToVfsMapping(@NotNull PyTargetAwareAdditionalData additionalData) {
    var configuration = additionalData.getTargetEnvironmentConfiguration();
    if (configuration == null) return Collections.emptyMap();
    var vfsMapper = PythonInterpreterTargetEnvironmentFactory.getTargetWithMappedLocalVfs(configuration);
    if (vfsMapper == null) return Collections.emptyMap();
    var vfs = StandardFileSystems.local();
    var result = new HashMap<@NotNull VirtualFile, @NotNull VirtualFile>();
    for (var remoteSourceAndVfs : ContainerUtil.map(additionalData.getPathMappings().getPathMappings(),
                                                    m -> Pair.create(
                                                      vfs.findFileByPath(m.getLocalRoot()),
                                                      vfsMapper.getVfsFromTargetPath(m.getRemoteRoot())))) {
      var remoteSourceDir = remoteSourceAndVfs.first;
      var vfsDir = remoteSourceAndVfs.second;
      if (remoteSourceDir != null && vfsDir != null) {
        result.put(remoteSourceDir, vfsDir);
      }
    }
    return result;
  }
}
