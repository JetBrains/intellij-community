// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.search;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.LibraryOrSdkOrderEntry;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.GlobalSearchScopesCore;
import com.intellij.psi.util.QualifiedName;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.intellij.python.sdk.backend.PyInterpreterLibraryFlowKt;
import com.intellij.python.sdk.backend.PyInterpreterLibraryKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.jetbrains.python.psi.resolve.MainPythonSdkKt;
import com.jetbrains.python.psi.resolve.QualifiedNameFinder;
import com.jetbrains.python.sdk.ModuleOrProject;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Constructs an instance of {@link GlobalSearchScope} for a Python SDK, allowing to exclude some standard synthetic roots and
 * sources not intended for direct use.
 */
@ApiStatus.Experimental
public final class PySearchScopeBuilder {
  private static final Set<String> STDLIB_TEST_DIRS = Set.of(
    "bsddb/test",
    "ctypes/test",
    "distutils/tests",
    "email/test",
    "idlelib/idle_test",
    "importlib/test",
    "json/tests",
    "lib-tk/test",
    "lib2to3/tests",
    "sqlite3/test",
    "test",
    "tkinter/test",
    "unittest/test"
  );
  private static final Set<String> TEST_ROOT_NAMES = Set.of("test", "tests");
  private static final Set<String> BUNDLED_DEPS_ROOT_NAMES = Set.of("_vendor", "vendor", "vendored", "_vendored_packages");
  private static final Set<String> THIRD_PARTY_PACKAGE_ROOT_NAMES = Set.of(PyNames.SITE_PACKAGES, PyNames.DIST_PACKAGES);

  private boolean myExcludeStdlibTests = false;
  private boolean myExcludeThirdPartyBundledDeps = false;
  private boolean myExcludeThirdPartyTests = false;
  private final @NotNull ModuleOrProject myModuleOrProject;
  private final @NotNull Collection<PythonInterpreter> myEffectiveInterpreters;

  /**
   * Creates a new builder for the given Python SDK.
   */
  public static @NotNull PySearchScopeBuilder forProject(@NotNull Project project) {
    return new PySearchScopeBuilder(new ModuleOrProject.ProjectOnly(project));
  }

  /**
   * Creates a new builder, deducing Python SDK from the given element.
   * <p>
   * The element's own module answers first, then {@link MainPythonSdkKt#mainPythonInterpreter}.
   */
  public static @NotNull PySearchScopeBuilder forModuleOf(@NotNull PsiElement element) {
    Module module = ModuleUtilCore.findModuleForPsiElement(element);
    return new PySearchScopeBuilder(
      module != null ?
      new ModuleOrProject.ModuleAndProject(module) :
      new ModuleOrProject.ProjectOnly(element.getProject())
    );
  }

  private PySearchScopeBuilder(@NotNull ModuleOrProject moduleOrProject) {
    myModuleOrProject = moduleOrProject;
    myEffectiveInterpreters = findEffectiveInterpreters(moduleOrProject);
  }

  /**
   * Excludes tests of the standard library from the resulting scope, e.g. "ctypes/test" or "tkinter/test".
   */
  public @NotNull PySearchScopeBuilder excludeStandardLibraryTests() {
    myExcludeStdlibTests = true;
    return this;
  }

  /**
   * Excludes "vendored" dependencies bundled with third-party packages from the resulting scope, e.g. the content of "pip/_vendor".
   */
  public @NotNull PySearchScopeBuilder excludeThirdPartyPackageBundledDependencies() {
    myExcludeThirdPartyBundledDeps = true;
    return this;
  }

  /**
   * Excludes tests bundled with third-party packages from the resulting scope, e.g. "numpy/tests" or "scipy/stats/tests".
   */
  public @NotNull PySearchScopeBuilder excludeThirdPartyPackageTests() {
    myExcludeThirdPartyTests = true;
    return this;
  }

  /**
   * Builds a {@link GlobalSearchScope} instance for the specified SDK according to the configuration.
   */
  public @NotNull GlobalSearchScope build() {
    Project project = myModuleOrProject.getProject();
    GlobalSearchScope scope;
    if (myModuleOrProject instanceof ModuleOrProject.ModuleAndProject moduleAndProject) {
      Module module = moduleAndProject.getModule();
      scope = GlobalSearchScope.moduleWithDependenciesAndLibrariesScope(module)
        .union(module.getModuleContentWithDependenciesScope());
      PyProject pyProject = PyProjectRootsKt.getPyProject(module);
      if (pyProject != null) {
        // The pyproject.toml model writes no module dependency by default, so the module scopes miss its dependencies.
        for (PyProject dependency : PyProjectRootsKt.getAllDependencies(pyProject)) {
          VirtualFile[] roots = PyProjectRootsKt.getContentRoots(dependency).toArray(VirtualFile.EMPTY_ARRAY);
          scope = scope.union(GlobalSearchScopesCore.directoriesScope(project, true, roots));
        }
      }
    }
    else {
      scope = GlobalSearchScope.allScope(project);
    }
    if (PyInterpreterLibraryFlowKt.isInterpreterLibraryFlowEnabled()) {
      scope = scope.intersectWith(GlobalSearchScope.notScope(new IgnoredInterpreterEntryScope(project)));
    }
    if (myExcludeStdlibTests) {
      scope = scope.intersectWith(GlobalSearchScope.notScope(buildStdlibTestsScope()));
    }
    if (myExcludeThirdPartyTests || myExcludeThirdPartyBundledDeps) {
      scope = scope.intersectWith(GlobalSearchScope.notScope(new QualifiedNameFinder.QualifiedNameBasedScope(project) {
        @Override
        protected boolean containsQualifiedNameInRoot(@NotNull VirtualFile root, @NotNull QualifiedName qName) {
          if (THIRD_PARTY_PACKAGE_ROOT_NAMES.contains(root.getName())) {
            List<String> internalQNameComponents = qName.removeHead(1).getComponents();
            if (myExcludeThirdPartyTests && ContainerUtil.exists(internalQNameComponents, TEST_ROOT_NAMES::contains)) {
              return true;
            }
            if (myExcludeThirdPartyBundledDeps && ContainerUtil.exists(internalQNameComponents, BUNDLED_DEPS_ROOT_NAMES::contains)) {
              return true;
            }
          }
          return false;
        }
      }));
    }
    return scope;
  }

  private @NotNull GlobalSearchScope buildStdlibTestsScope() {
    return StreamEx.of(myEffectiveInterpreters)
      .map(interpreter -> PythonInterpreterExtKt.stdlibLibDirectory(interpreter))
      .nonNull()
      .flatMap(libDir -> StreamEx.of(STDLIB_TEST_DIRS)
        .map(relPath -> libDir.findFileByRelativePath(relPath))
        .nonNull()
        .map(dir -> GlobalSearchScopesCore.directoryScope(myModuleOrProject.getProject(), dir, true))
      )
      .reduce(GlobalSearchScope.EMPTY_SCOPE, GlobalSearchScope::union);
  }

  private static @NotNull Collection<PythonInterpreter> findEffectiveInterpreters(@NotNull ModuleOrProject moduleOrProject) {
    if (moduleOrProject instanceof ModuleOrProject.ModuleAndProject moduleAndProject) {
      PythonInterpreter interpreter = MainPythonSdkKt.pythonInterpreterIfReady(moduleAndProject.getModule());
      if (interpreter != null) {
        return List.of(interpreter);
      }
    }
    else {
      // If there is no "active" Module for the scope, exclude stdlib tests for all configured project SDKs
      Set<PythonInterpreter> interpreters = EvoPyProjectModelKt.pythonInterpretersIfReady(moduleOrProject.getProject());
      if (interpreters != null) {
        return interpreters;
      }
    }
    PythonInterpreter mainInterpreter = MainPythonSdkKt.mainPythonInterpreter(moduleOrProject.getProject());
    return mainInterpreter != null ? List.of(mainInterpreter) : List.of();
  }

  /**
   * The library files that only an ignored interpreter entry of a module brings, see
   * {@link PyInterpreterLibraryKt#isIgnoredInterpreterEntry}: the files of a Python SDK that an `.iml` keeps for an older
   * build. The platform indexes them, but no interpreter of this flow has them, so a search does not offer them. A file
   * that the interpreter library of a module also brings stays (PY-95160).
   */
  private static final class IgnoredInterpreterEntryScope extends GlobalSearchScope {
    private final ProjectFileIndex myFileIndex;

    private IgnoredInterpreterEntryScope(@NotNull Project project) {
      super(project);
      myFileIndex = ProjectFileIndex.getInstance(project);
    }

    @Override
    public boolean contains(@NotNull VirtualFile file) {
      if (!myFileIndex.isInLibrary(file) || myFileIndex.isInContent(file)) return false;
      boolean ignored = false;
      for (OrderEntry entry : myFileIndex.getOrderEntriesForFile(file)) {
        if (!(entry instanceof LibraryOrSdkOrderEntry)) continue;
        if (!PyInterpreterLibraryKt.isIgnoredInterpreterEntry(entry)) return false;
        ignored = true;
      }
      return ignored;
    }

    @Override
    public boolean isSearchInModuleContent(@NotNull Module aModule) {
      return false;
    }

    @Override
    public boolean isSearchInLibraries() {
      return true;
    }
  }
}
