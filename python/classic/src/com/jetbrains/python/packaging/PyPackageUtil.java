// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.packaging;

import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.ProjectFileIndex;
import com.intellij.openapi.roots.ProjectRootManager;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileVisitor;
import com.intellij.psi.PsiManager;
import com.intellij.python.requirements.parser.PyRequirementParser;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.jetbrains.python.PyNames;
import com.jetbrains.python.packaging.requirementsTxt.PythonRequirementTxtSdkUtils;
import com.jetbrains.python.packaging.setupPy.SetupPyHelpers;
import com.jetbrains.python.project.PyProject;
import com.jetbrains.python.project.PyProjectKt;
import com.jetbrains.python.project.PyProjectRootsKt;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyFile;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;

import static com.jetbrains.python.packaging.setupPy.SetupPyHelpers.SETUP_PY;

@ApiStatus.Internal
public final class PyPackageUtil {
  public static final String SETUPTOOLS = PyPackageNames.SETUPTOOLS;
  public static final String PIP = PyPackageNames.PIP;

  private PyPackageUtil() {
  }

  @RequiresReadLock
  public static boolean hasSetupPy(@NotNull PyProject pyProject) {
    return findSetupPy(pyProject) != null;
  }

  @RequiresReadLock
  public static @Nullable PyFile findSetupPy(@NotNull PyProject pyProject) {
    for (VirtualFile root : PyProjectRootsKt.getContentRoots(pyProject)) {
      VirtualFile setupPy = root.findChild(SETUP_PY);
      if (setupPy != null) {
        return PsiManager.getInstance(PyProjectKt.getProject(pyProject)).findFile(setupPy) instanceof PyFile pyFile ? pyFile : null;
      }
    }
    return null;
  }

  public static boolean hasRequirementsTxt(@NotNull PyProject pyProject) {
    return findRequirementsTxt(pyProject) != null;
  }

  public static @Nullable VirtualFile findRequirementsTxt(@NotNull PyProject pyProject) {
    PythonInterpreter interpreter = EvoPyProjectModelKt.getInterpreterIfReady(pyProject);
    if (interpreter != null) {
      VirtualFile stored = PythonRequirementTxtSdkUtils.INSTANCE.resolvePersistedRequirementsFile(interpreter);
      if (stored != null) {
        return stored;
      }
    }
    return PythonRequirementTxtSdkUtils.detectRequirementsTxt(pyProject);
  }

  @RequiresReadLock(generateAssertion = false)
  public static @Nullable List<PyRequirement> getRequirementsFromTxt(@NotNull PyProject pyProject) {
    VirtualFile requirementsFile = findRequirementsTxt(pyProject);
    if (requirementsFile == null) return null;
    List<PyRequirement> requirements = ReadAction.compute(() -> PyRequirementParser.fromFile(requirementsFile));
    return requirements;
  }

  @RequiresReadLock
  public static @NotNull List<String> getPackageNames(@NotNull PyProject pyProject) {
    // TODO: Cache found module packages, clear cache on module updates
    final List<String> packageNames = new ArrayList<>();
    final Project project = PyProjectKt.getProject(pyProject);
    List<VirtualFile> roots = PyProjectRootsKt.sourceRoots(pyProject, true);
    if (roots.isEmpty()) {
      roots = PyProjectRootsKt.getContentRoots(pyProject);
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
  public static @Nullable PyCallExpression findSetupCall(@NotNull PyProject pyProject) {
    PyFile pyFile = findSetupPy(pyProject);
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
}
