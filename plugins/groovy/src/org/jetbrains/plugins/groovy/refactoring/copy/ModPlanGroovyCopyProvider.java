// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.groovy.refactoring.copy;

import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiCompiledElement;
import com.intellij.psi.PsiFile;
import com.intellij.refactoring.copy.ModPlanJavaCopyProvider;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.plugins.groovy.lang.psi.GroovyFile;
import org.jetbrains.plugins.groovy.refactoring.GroovyModPlanImportOptimizerListener;

/**
 * The copy of Groovy files and classes on the ModPlan engine: the steps of the Java provider, as the legacy copy of classes copies a Groovy
 * class as a Java one. A script is copied as a file and gets only its new package.
 */
@ApiStatus.Internal
public final class ModPlanGroovyCopyProvider extends ModPlanJavaCopyProvider {
  @Override
  public boolean isOwner(@NotNull PsiFile file) {
    return file instanceof GroovyFile && !(file instanceof PsiCompiledElement);
  }

  /** The listeners of the plan, such as {@link GroovyModPlanImportOptimizerListener}, do not run on a file that the copy creates. */
  @Override
  protected void removeUnusedImports(@NotNull PsiClassOwner copy) {
    if (copy instanceof GroovyFile groovyFile) {
      GroovyModPlanImportOptimizerListener.removeUnusedImports(groovyFile);
    }
  }
}
