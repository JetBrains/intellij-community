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

import com.intellij.execution.Location;
import com.intellij.execution.testframework.AbstractTestProxy;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.search.GlobalSearchScope;
import com.jetbrains.env.ut.PyScriptTestProcessRunner;
import com.jetbrains.python.psi.PyFunction;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Assertions;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Checks tests are resolved when launched from subfolder
 */
abstract class PyTestsInSubFolderRunner<T extends PyScriptTestProcessRunner<?>> extends PyTestsFunctionBasedRunner<T> {

  /**
   * @param functionsToCheck name of functions that should be found in test tree and resolved
   */
  PyTestsInSubFolderRunner(final String @NotNull ... functionsToCheck) {
    super(functionsToCheck);
  }


  @Override
  protected void checkMethod(@NotNull final AbstractTestProxy method, @NotNull final String functionName) {

    final Location<?> methodLocation = method.getLocation(getProject(), GlobalSearchScope.moduleScope(myFixture.getModule()));

    Assertions.assertNotNull(methodLocation, "Failed to resolve method location " + method);
    final PsiElement methodPsiElement = methodLocation.getPsiElement();
    Assertions.assertNotNull(methodPsiElement, "Failed to get PSI for method location");
    assertThat(methodPsiElement).describedAs("Wrong test returned").isInstanceOf(PyFunction.class);
    Assertions.assertEquals(functionName, ((PsiNamedElement)methodPsiElement).getName(), "Wrong method name");
  }
}
