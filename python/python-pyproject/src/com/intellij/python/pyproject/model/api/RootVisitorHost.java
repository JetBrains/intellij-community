// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.python.pyproject.model.api;

import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.sdk.backend.PythonInterpreterExtKt;
import com.intellij.python.sdk.backend.PyInterpreterLibraryKt;
import com.intellij.ide.scratch.ScratchUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ModuleOrderEntry;
import com.intellij.openapi.roots.ModuleRootModel;
import com.intellij.openapi.roots.ModuleSourceOrderEntry;
import com.intellij.openapi.roots.OrderEntry;
import com.intellij.openapi.roots.OrderEnumerator;
import com.intellij.openapi.roots.OrderRootType;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.sdk.backend.evolution.EvoPyProject;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.project.PyProjectRootsKt;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;


@ApiStatus.Internal
public final class RootVisitorHost {
  public static void visitRoots(final @NotNull PsiElement elt, final @NotNull RootVisitor visitor) {
    // real search
    final Module module = ModuleUtilCore.findModuleForPsiElement(elt);
    if (module != null) {
      visitRoots(module, false, visitor);
    }
    else {
      if (ScratchUtil.isScratch(PsiUtilCore.getVirtualFile(elt))) {
        visitRootsInAllModules(elt.getProject(), visitor);
      }
      final PsiFile containingFile = elt.getContainingFile();
      if (containingFile != null) {
        visitSdkRoots(containingFile, visitor);
      }
    }
  }

  public static void visitRootsInAllModules(@NotNull Project project, @NotNull RootVisitor visitor) {
    for (PyProject pyProject : PyProjectKt.getPyProjects(project)) {
      Module module = pyProject.getPlatformModule();
      if (module != null) {
        visitRoots(module, true, false, visitor);
      }
      else {
        visitRootsWithoutModule(pyProject, visitor);
      }
    }
  }

  /** Visits the roots of [pyProject] that has no module of the platform, and so no order entries. */
  private static void visitRootsWithoutModule(@NotNull PyProject pyProject, @NotNull RootVisitor visitor) {
    Set<VirtualFile> roots = ReadAction.computeBlocking(() -> new LinkedHashSet<>(PyProjectRootsKt.getSourceAndContentRoots(pyProject)));
    for (VirtualFile root : roots) {
      if (!visitor.visitRoot(root, null, true)) return;
    }
  }

  public static void visitRoots(@NotNull Module module, final boolean skipSdk, final RootVisitor visitor) {
    visitRoots(module, skipSdk, true, visitor);
  }

  private static void visitRoots(@NotNull Module module, final boolean skipSdk, boolean processModuleDeps,
                                 final RootVisitor visitor) {
    OrderEnumerator enumerator = OrderEnumerator.orderEntries(module);
    if (processModuleDeps) {
      enumerator = enumerator.recursively();
    }
    if (skipSdk) {
      // The interpreter library of a module carries its interpreter as the SDK does, so it is skipped with it.
      enumerator = enumerator.withoutSdk().satisfying(entry -> !PyInterpreterLibraryKt.isPyInterpreterLibrary(entry));
    }
    else {
      // A module names its interpreter by one carrier, and the platform loads the other too. See isIgnoredInterpreterEntry.
      enumerator = enumerator.satisfying(entry -> !PyInterpreterLibraryKt.isIgnoredInterpreterEntry(entry) &&
                                                  !isInterpreterLibraryOfDependencyModule(entry, module));
    }
    Set<VirtualFile> visitedRoots = new HashSet<>();
    boolean[] stopped = {false};
    RootVisitor recordingVisitor = (root, rootModule, isModuleSource) -> {
      visitedRoots.add(root);
      stopped[0] = !visitor.visitRoot(root, rootModule, isModuleSource);
      return !stopped[0];
    };
    enumerator.forEach(orderEntry -> {
      if (orderEntry instanceof ModuleSourceOrderEntry) {
        return visitModuleContentEntries(((ModuleSourceOrderEntry)orderEntry).getRootModel(), recordingVisitor);
      }
      return visitOrderEntryRoots(recordingVisitor, orderEntry);
    });
    if (processModuleDeps && !stopped[0]) {
      visitPyProjectDependencies(module, visitedRoots, visitor);
    }
  }

  /**
   * Visits the source roots of the Python projects that [module] depends on, also through other projects. The
   * pyproject.toml model writes no module dependency by default, so the order entries miss these projects. A root that
   * the order entries gave is not visited again.
   */
  private static void visitPyProjectDependencies(@NotNull Module module, @NotNull Set<VirtualFile> visitedRoots, @NotNull RootVisitor visitor) {
    PyProject pyProject = PyProjectRootsKt.getPyProject(module);
    if (pyProject == null) return;
    for (PyProject dependency : PyProjectRootsKt.getAllDependencies(pyProject)) {
      for (VirtualFile root : PyProjectRootsKt.sourceRoots(dependency, false)) {
        if (visitedRoots.add(root) && !visitor.visitRoot(root, null, false)) return;
      }
    }
  }

  /**
   * Whether [entry] is the interpreter library of a module that [module] depends on. A module resolves in its own
   * interpreter only. The platform skips the SDK of a dependency module, and it does not skip a library of that module.
   */
  private static boolean isInterpreterLibraryOfDependencyModule(@NotNull OrderEntry entry, @NotNull Module module) {
    return PyInterpreterLibraryKt.isPyInterpreterLibrary(entry) && !module.equals(entry.getOwnerModule());
  }

  public static void visitSdkRoots(PsiFile file, RootVisitor visitor) {
    // formality
    final VirtualFile elt_vfile = file.getOriginalFile().getVirtualFile();
    List<OrderEntry> orderEntries = null;
    if (elt_vfile != null) { // reality TODO: check this reality
      final ProjectFileIndex fileIndex = ProjectRootManager.getInstance(file.getProject()).getFileIndex();
      orderEntries = fileIndex.getOrderEntriesForFile(elt_vfile);
      if (!orderEntries.isEmpty()) {
        for (OrderEntry entry : orderEntries) {
          if (!visitOrderEntryRoots(visitor, entry)) break;
        }
      }
      else {
        orderEntries = null;
      }
    }

    // out-of-project file or non-file(e.g. console) - use roots of the main PyProject's interpreter
    if (orderEntries == null) {
      final EvoPyProject mainPyProject = EvoPyProjectModelKt.findMainEvoPyProjectIfReady(file.getProject());
      final PythonInterpreter interpreter = mainPyProject != null ? mainPyProject.getInterpreter() : null;
      if (interpreter != null) {
        visitInterpreterRoots(file.getProject(), interpreter, visitor);
      }
    }
  }

  /** Visits the class roots of [interpreter] in [project]. Returns whether the visitor stopped. */
  public static boolean visitInterpreterRoots(@NotNull Project project, @NotNull PythonInterpreter interpreter, @NotNull RootVisitor visitor) {
    for (VirtualFile root : PythonInterpreterExtKt.getClassRoots(interpreter)) {
      if (!visitor.visitRoot(root, null, false)) {
        return true;
      }
    }
    return false;
  }

  private static boolean visitModuleContentEntries(ModuleRootModel rootModel, RootVisitor visitor) {
    // look in module sources
    for (ContentEntry entry : rootModel.getContentEntries()) {
      VirtualFile rootFile = entry.getFile();

      if (rootFile != null && !visitor.visitRoot(rootFile, null, true)) return false;
      for (VirtualFile folder : entry.getSourceFolderFiles()) {
        if (!visitor.visitRoot(folder, rootModel.getModule(), true)) return false;
      }
    }
    return true;
  }

  private static boolean visitOrderEntryRoots(RootVisitor visitor, OrderEntry entry) {
    Set<VirtualFile> allRoots = new LinkedHashSet<>();
    Collections.addAll(allRoots, entry.getFiles(OrderRootType.SOURCES));
    Collections.addAll(allRoots, entry.getFiles(OrderRootType.CLASSES));
    Module module = entry instanceof ModuleOrderEntry ? ((ModuleOrderEntry)entry).getModule() : null;
    for (VirtualFile root : allRoots) {
      if (!visitor.visitRoot(root, module, false)) {
        return false;
      }
    }
    return true;
  }
}
