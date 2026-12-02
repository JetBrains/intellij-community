/*
 * Copyright 2000-2017 JetBrains s.r.o.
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
package com.jetbrains.env.python.testing;

import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileSystem;
import com.intellij.psi.PsiDirectory;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiNamedElement;
import com.jetbrains.python.extensions.TargetWithVariantExtKt;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import com.jetbrains.python.run.targetBasedConfiguration.PyRunTargetVariant;
import com.jetbrains.python.testing.ConfigurationTarget;
import com.jetbrains.python.testing.PyAbstractTestConfiguration;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 *
 * Creates configurations for many different cases: packages, classes, files and folders. It checks then that configuration is ok.
 * @author Ilya.Kazakevich
 */
class CreateConfigurationMultipleCasesTask<T extends PyAbstractTestConfiguration> extends CreateConfigurationTestTask<T> {

  CreateConfigurationMultipleCasesTask(@NotNull final String testRunnerName,
                                       @NotNull final Class<T> expectedConfigurationType) {
    super(testRunnerName, expectedConfigurationType);
  }


  @NotNull
  @Override
  protected List<PsiElement> getPsiElementsToRightClickOn() {
    final List<PsiElement> result = new ArrayList<>();


    result.add(getDir("tests_package/package_test"));
    result.add(getFile("tests_package/package_test", "test_in_package.py"));
    result.add(getFile("/", "test_foo.py"));
    result.add(getFile("tests_package/package_test", "test_in_package.py").findTopLevelClass("TestLogic"));

    result.add(getDir("tests_folder"));
    result.add(getFile("tests_folder", "test_lonely.py"));
    result.add(getFile("tests_folder", "test_lonely.py").findTopLevelClass("TestLonely"));
    result.add(getFile("tests_folder", "test_functions.py").findTopLevelFunction("test_test"));
    result.add(getFile("tests_folder", "test_functions.py").findTopLevelFunction("foo"));

    result.add(getFile("tests_folder/test-test", "test-foo.py").findTopLevelClass("TestDash"));


    return result;
  }

  @Override
  protected void checkConfiguration(@NotNull final T configuration, @NotNull final PsiElement element) {
    // When namespace packages are supported we can run tests in for of foo.spam.Bar even if foo is plain dir
    // otherwise we need to set "foo" as working dir and run spam.Bar.


    final VirtualFileSystem fileSystem = StandardFileSystems.local();
    final ConfigurationTarget target = configuration.getTarget();
    final VirtualFile workingDirectory = fileSystem.refreshAndFindFileByPath(configuration.getWorkingDirectorySafe());
    Assertions.assertNotNull(workingDirectory, "Working directory hasn't been set");
    final VirtualFile projectRoot = myFixture.getTempDirFixture().getFile(".");
    assert projectRoot != null;

    assert element instanceof PsiNamedElement : "Unknown element " + element;
    final String elementName = ((PsiNamedElement)element).getName();
    assert elementName != null;

    if (element instanceof PyClass && elementName.endsWith("TestDash")) {
      assertThat(configuration.getTarget().getTarget()).describedAs("Bad target").endsWith("test-foo.TestDash");
      assertThat(configuration.getWorkingDirectorySafe()).describedAs("Bad directory").endsWith("test-test");
    }
    else if (element instanceof PsiDirectory && elementName.endsWith("package_test")) {
      Assertions.assertEquals(TargetWithVariantExtKt.asVirtualFile(target), workingDirectory, "Working directory for folder should be same as folder");
      assertThat(configuration.getTarget().getTarget()).describedAs("Bad target").endsWith("package_test");
    }
    else if (element instanceof PyFile && elementName.endsWith("test_in_package.py")) {
      final VirtualFile targetFile = TargetWithVariantExtKt.asVirtualFile(target);
      assert targetFile != null : "Failed to create virtual file for " + target;
      Assertions.assertEquals(targetFile.getParent(), workingDirectory, "Working directory for file should be same as file's parent");
      assertThat(configuration.getTarget().getTarget()).describedAs("Bad target").endsWith("test_in_package.py");
    }
    else if (element instanceof PyClass && elementName.endsWith("TestLogic")) {
      final PsiFile targetFile = element.getContainingFile();
      Assertions.assertEquals(targetFile.getVirtualFile().getParent(), workingDirectory, "Bad working dir for class");
      Assertions.assertEquals("test_in_package.TestLogic", target.getTarget(), "Bad configuration for class");
    }
    else if (element instanceof PsiDirectory && elementName.endsWith("tests_folder")) {
      Assertions.assertEquals(workingDirectory, TargetWithVariantExtKt.asVirtualFile(target), "Bad configuration for no package folder");
      assertThat(configuration.getTarget().getTarget()).describedAs("Bad target").endsWith("tests_folder");
    }
    else if (element instanceof PyFile && elementName.endsWith("test_lonely.py")) {
      final VirtualFile targetFile = TargetWithVariantExtKt.asVirtualFile(target);
      assert targetFile != null : "Failed to create virtual file for " + target;
      Assertions.assertEquals(targetFile.getParent(), workingDirectory, "Bad configuration for no package file");
      assertThat(configuration.getTarget().getTarget()).describedAs("Bad target").endsWith("test_lonely.py");
    }
    else if (element instanceof PyClass && elementName.endsWith("TestLonely")) {
      Assertions.assertEquals(element.getContainingFile().getVirtualFile().getParent(), workingDirectory,
                              "Bad working directory for no package class");
      Assertions.assertEquals("test_lonely.TestLonely", target.getTarget(), "Bad configuration for class no package");
    }
    else if (element instanceof PyFunction && elementName.endsWith("test_test")) {
      Assertions.assertEquals("test_functions.test_test", target.getTarget(), "Bad configuration target");
    }
    else if (element instanceof PyFunction && elementName.endsWith("foo")) {
      Assertions.assertEquals(PyRunTargetVariant.PATH, target.getTargetType(), "non-test function should lead to level-based test");
    }
    else if (element instanceof PyFile && elementName.endsWith("test_foo.py")) {
      Assertions.assertEquals(PyRunTargetVariant.PATH, target.getTargetType(), "Wrong path for file-based target");
    }
    else {
      throw new AssertionError("Unexpected configuration " + configuration);
    }
  }

  @NotNull
  private PsiDirectory getDir(@NotNull final String dirName) {
    final PsiManager psiManager = PsiManager.getInstance(myFixture.getProject());
    final VirtualFile vfsDir = myFixture.getTempDirFixture().getFile(dirName);
    assert vfsDir != null : "No vfs " + dirName;
    final PsiDirectory psiDirectory = psiManager.findDirectory(vfsDir);
    assert psiDirectory != null : "No psi " + dirName;
    return psiDirectory;
  }

  @NotNull
  private PyFile getFile(@NotNull final String dirName, @NotNull final String fileName) {
    final PsiFile psiFile = getDir(dirName).findFile(fileName);
    assert psiFile instanceof PyFile : "Bad file " + psiFile + "name: " + fileName;
    return (PyFile)psiFile;
  }
}
