// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.testing;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.jetbrains.python.project.PyProject;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.jetbrains.python.packaging.management.PythonPackageManager;
import com.jetbrains.python.packaging.management.PythonPackageManagerExt;
import com.jetbrains.python.packaging.setupPy.SetupPyHelpers;
import com.jetbrains.python.psi.PyCallExpression;
import com.jetbrains.python.psi.PyExpression;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyImportElement;
import com.jetbrains.python.psi.PyStringLiteralExpression;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Arrays;
import java.util.Collection;
import java.util.List;

/** Finds the test runner of a Python project from its files and its interpreter. */
final class TestRunnerDetector {
  private static final Logger LOG = Logger.getInstance(TestRunnerDetector.class);

  /** The test runner of {@code pyProject}, or {@code null} when nothing shows it. {@code pyFiles} are the Python files of the project. */
  @Nullable TestRunnerService.ServiceState detect(@NotNull PyProject pyProject, @NotNull Collection<VirtualFile> pyFiles) {
    if (!pyProject.isValid()) {
      return null;
    }
    ApplicationManager.getApplication().assertIsNonDispatchThread();
    //  //check setup.py
    String testRunner = ReadAction.compute(() -> detectTestRunnerFromSetupPy(pyProject));
    assert testRunner != null : "detectTestRunnerFromSetupPy can't return null";
    if (!testRunner.isEmpty()) {
      LOG.debug("Test runner '" + testRunner + "' was discovered from setup.py in the project '" + pyProject.getName() + "'");
      return new TestRunnerService.ServiceState(testRunner);
    }


    for (VirtualFile file : pyFiles) {
      if (file.getName().startsWith("test")) {
        //find test runner import
        testRunner = ReadAction.compute(() -> checkImports(file, pyProject));
        if (!testRunner.isEmpty()) {
          LOG.debug("Test runner '" + testRunner + "' was detected from imports in the file '" + file.getPath() + "'");
          return new TestRunnerService.ServiceState(testRunner);
        }
      }
    }
    //check if installed in sdk
    final PythonInterpreter interpreter = EvoPyProjectModelKt.getInterpreterIfReady(pyProject);
    if (interpreter != null) {
      PythonPackageManager packageManager = PythonPackageManager.Companion.forPythonInterpreter(interpreter);
      PythonPackageManagerExt.waitInitBlocking(packageManager);
      var factories = PythonTestConfigurationType.getInstance().getTypedFactories();
      var factory = factories.stream().filter(o -> o.isFrameworkInstalled(pyProject.getProject(), interpreter)).findFirst();
      if (factory.isPresent()) {
        testRunner = factory.get().getId();
      }
    }
    if (!testRunner.isEmpty()) {
      LOG.debug("Test runner '" + testRunner + "' was detected from the interpreter " + interpreter);
      return new TestRunnerService.ServiceState(testRunner);
    }
    return null;
  }

  private static @NotNull String checkImports(@NotNull VirtualFile file, @NotNull PyProject pyProject) {
    ApplicationManager.getApplication().assertReadAccessAllowed();
    final PsiFile psiFile = PsiManager.getInstance(pyProject.getProject()).findFile(file);
    if (psiFile instanceof PyFile) {
      final List<PyImportElement> importTargets = ((PyFile)psiFile).getImportTargets();
      for (PyImportElement importElement : importTargets) {
        String name = importElement.getVisibleName();
        if (name != null) {
          @NonNls String runnerId = findSdkByPackage(name);
          if (runnerId != null) return runnerId;
        }
      }
    }
    return "";
  }

  private static @Nullable @NonNls String findSdkByPackage(@NotNull String packageToFind) {
    for (var factory : PythonTestConfigurationType.getInstance().getTypedFactories()) {
      var marker = factory.getPackageSpec();
      if (marker != null && marker.getPackageName().equals(packageToFind)) {
        return factory.getId();
      }
    }
    return null;
  }

  private static @NotNull String detectTestRunnerFromSetupPy(@NotNull PyProject pyProject) {
    final PyCallExpression setupCall = SetupPyHelpers.findSetupCall(pyProject);
    if (setupCall == null) return "";
    for (String argumentName : Arrays.asList("test_loader", "test_suite")) {
      final PyExpression argumentValue = setupCall.getKeywordArgument(argumentName);
      if (argumentValue instanceof PyStringLiteralExpression) {
        final String stringValue = ((PyStringLiteralExpression)argumentValue).getStringValue();
        @NonNls String runnerId = findSdkByPackage(stringValue);
        if (runnerId != null) return runnerId;
      }
    }
    return "";
  }
}
