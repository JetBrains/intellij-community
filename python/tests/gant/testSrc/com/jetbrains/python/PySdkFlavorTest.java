/*
 * Copyright 2000-2014 JetBrains s.r.o.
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
package com.jetbrains.python;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.projectRoots.ProjectJdkTable;
import com.intellij.openapi.projectRoots.Sdk;
import com.intellij.openapi.projectRoots.SdkModificator;
import com.intellij.openapi.util.Disposer;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.jetbrains.python.allure.Layers;
import com.jetbrains.python.allure.Subsystems;
import com.jetbrains.python.fixtures.PyTestFixture;
import com.jetbrains.python.psi.LanguageLevel;
import com.jetbrains.python.sdk.PythonSdkAdditionalData;
import com.jetbrains.python.sdk.PythonSdkType;
import com.jetbrains.python.sdk.flavors.PyFlavorAndData;
import com.jetbrains.python.sdk.flavors.PyFlavorData;
import com.jetbrains.python.sdk.flavors.PythonSdkFlavor;
import com.jetbrains.python.sdk.flavors.UnixPythonSdkFlavor;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestModuleFixture;
import static com.jetbrains.python.fixtures.PyTestFixtures.pyTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@TestDataPath("$PROJECT_ROOT/community/python/testData")
@Subsystems.Interpreters
@Layers.Functional
public class PySdkFlavorTest {
  private static final TestFixture<Project> projectFixture = pyTestProjectFixture();
  private static final TestFixture<Module> moduleFixture = pyTestModuleFixture(projectFixture);
  private final TestFixture<PyTestFixture> py = pyTestFixture(moduleFixture);

  @Test
  public void testPython27VersionString() {
    testVersionAndFlavor("Python 2.7.6\n", "Python 2.7.6", LanguageLevel.PYTHON27);
  }

  @Test
  public void testPython34VersionString() {
    testVersionAndFlavor("Python 3.4.0\n", "Python 3.4.0", LanguageLevel.PYTHON34);
  }

  @Test
  public void testGraalPyVersionString() {
    testVersionAndFlavor("GraalPy 3.12.8 (Interpreted JVM Development Build)\n", "GraalPy 3.12.8", LanguageLevel.PYTHON312);
  }

  private void testVersionAndFlavor(
    @NotNull String versionOutput, @NotNull String expectedVersionString, @NotNull LanguageLevel expectedLanguageLevel
  ) {
    final PythonSdkFlavor<PyFlavorData.Empty> flavor = UnixPythonSdkFlavor.getInstance();
    final PyFlavorAndData<?, ?> flavorAndData = new PyFlavorAndData<>(PyFlavorData.Empty.INSTANCE, flavor);
    final Sdk mockSdk = createMockSdk(flavorAndData, versionOutput);
    assertEquals(expectedVersionString, mockSdk.getVersionString());
    assertEquals(expectedLanguageLevel, flavor.getLanguageLevel(mockSdk));
  }


  // TODO: Add tests for MayaPy and IronPython SDK flavors

  @NotNull
  private Sdk createMockSdk(@NotNull PyFlavorAndData<?, ?> flavorAndData, @NotNull String versionOutput) {
    final String versionString = PythonSdkFlavor.getVersionStringFromOutput(versionOutput);
    final Sdk sdk = ProjectJdkTable.getInstance().createSdk("Test", PythonSdkType.getInstance());
    SdkModificator sdkModificator = sdk.getSdkModificator();
    sdkModificator.setHomePath("/path/to/sdk");
    sdkModificator.setVersionString(versionString);
    sdkModificator.setSdkAdditionalData(new PythonSdkAdditionalData(flavorAndData, Path.of("/workingDir")));
    ApplicationManager.getApplication().runWriteAction(() -> {
      sdkModificator.commitChanges();
    });

    if (sdk instanceof Disposable disposableSdk) {
      Disposer.register(py.get().getTestRootDisposable(), disposableSdk);
    }
    return sdk;
  }
}
