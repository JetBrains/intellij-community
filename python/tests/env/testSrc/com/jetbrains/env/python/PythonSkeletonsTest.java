/*
 * Copyright 2000-2016 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.jetbrains.env.python;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleUtilCore;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.psi.PsiFile;
import com.intellij.python.junit5Tests.framework.env.RequiresPyEnvConfiguration;
import com.intellij.python.junit5Tests.framework.env.RunOnEnvironments;
import com.intellij.python.sdk.backend.PythonInterpreter;
import com.intellij.python.pyproject.model.evolution.EvoPyProjectModelKt;
import com.intellij.python.sdk.backend.evolution.EvoPyProject;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.env.PyExecutionFixtureTestTask;
import com.jetbrains.env.PyTaskRunner;
import com.jetbrains.env.PyTestTask;
import com.jetbrains.python.codeInsight.typing.PyTypeShed;
import com.jetbrains.python.inspections.unresolvedReference.PyUnresolvedReferencesInspection;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.impl.PyBuiltinCache;
import com.jetbrains.python.psi.resolve.PythonSdkPathCache;
import com.jetbrains.python.pyi.PyiFile;
import com.jetbrains.python.sdk.SdkExtKt;
import com.jetbrains.python.tools.sdkTools.SdkCreationType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static com.intellij.python.test.env.common.PredefinedPyEnvironments.VENV_3_8_FULL;
import static com.jetbrains.env.PyTaskRunnerFixtureKt.pyTaskRunnerFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Heavyweight integration tests of skeletons of Python binary modules.
 * <p/>
 * An environment test environment must have a 'skeletons' tag in order to be compatible with this test case. No specific packages are
 * required currently. Both Python 2 and Python 3 are OK. All platforms are OK. At least one Python 2.6+ environment is required.
 *
 */
@RequiresPyEnvConfiguration
@RunOnEnvironments(envs = VENV_3_8_FULL)
public class PythonSkeletonsTest {
  private final TestFixture<PyTaskRunner> runner = pyTaskRunnerFixture();

  @Test
  public void testBuiltins() {
    runTest(new SkeletonsTask() {
      @Override
      public void runTestOn(@NotNull Sdk sdk) {
        // The bundled typeshed stubs cover the standard library, so the generator skips the builtins
        final Project project = myFixture.getProject();
        ApplicationManager.getApplication().runReadAction(() -> {
          final PyFile builtins = PyBuiltinCache.getBuiltinsForSdk(project, sdk);
          assertInstanceOf(PyiFile.class, builtins);
          assertTrue(PyTypeShed.INSTANCE.isInside(builtins.getVirtualFile()));
          final Path skeletonsPath = SdkExtKt.getSkeletonsPath(sdk);
          assertNotNull(skeletonsPath);
          assertFalse(Files.exists(skeletonsPath.resolve(PyBuiltinCache.getBuiltinsFileName(builtins.getLanguageLevel()))));
        });

        // Run inspections on a file that uses builtins
        EdtTestUtil.runInEdtAndWait((() -> myFixture.configureByFile(runner.get().getTestName() + ".py")));

        ApplicationManager.getApplication().runReadAction(() -> {
          PsiFile expr = myFixture.getFile();

          final Module module = ModuleUtilCore.findModuleForPsiElement(expr);

          final EvoPyProject evoPyProject = EvoPyProjectModelKt.findEvoPyProjectIfReady(module);
          assertNotNull(evoPyProject);
          final PythonInterpreter interpreter = evoPyProject.getInterpreter();
          assertNotNull(interpreter);

          final PythonInterpreter interpreterFromPsi = PyBuiltinCache.findInterpreterForFile(expr.getContainingFile());
          assertEquals(interpreter, interpreterFromPsi);
          final PyFile builtinsFromSdkCache = PythonSdkPathCache.getInstance(project, interpreterFromPsi).getBuiltins().getBuiltinsFile();
          assertNotNull(builtinsFromSdkCache);
          final PyFile builtins = PyBuiltinCache.getBuiltinsForInterpreter(project, interpreter);
          assertNotNull(builtins);
          assertEquals(builtins, builtinsFromSdkCache);

          final PyFile builtinsFromPsi = PyBuiltinCache.getInstance(expr).getBuiltinsFile();
          assertNotNull(builtinsFromPsi);
          assertEquals(builtins, builtinsFromPsi);
        });

        myFixture.enableInspections(PyUnresolvedReferencesInspection.class);
        EdtTestUtil.runInEdtAndWait((() -> myFixture.checkHighlighting(true, false, false)));
      }
    });
  }

  // PY-17282
  @Test
  public void testBinaryStandardModule() {
    runTest(new SkeletonsTask() {
      @Override
      protected void runTestOn(@NotNull Sdk sdk) {
        EdtTestUtil.runInEdtAndWait((() -> myFixture.configureByFile(runner.get().getTestName() + ".py")));
        myFixture.enableInspections(PyUnresolvedReferencesInspection.class);

        EdtTestUtil.runInEdtAndWait((() -> myFixture.checkHighlighting(true, false, false)));
      }
    });
  }


  private void runTest(@NotNull PyTestTask task) {
    runner.get().run(task);
  }


  private abstract static class SkeletonsTask extends PyExecutionFixtureTestTask {
    SkeletonsTask() {
      super("/skeletons/");
    }


    @Override
    public void runTestOn(@NotNull String sdkHome, @Nullable PythonInterpreter envInterpreter) throws Exception {
      final Sdk sdk = createTempSdk(sdkHome, SdkCreationType.SDK_PACKAGES_AND_SKELETONS);
      runTestOn(sdk);
    }

    protected abstract void runTestOn(@NotNull Sdk sdk);
  }
}
