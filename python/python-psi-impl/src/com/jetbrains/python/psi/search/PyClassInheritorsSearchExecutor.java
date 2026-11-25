// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.search;

import com.google.common.collect.ImmutableSet;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.psi.SmartPointerManager;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.search.ProjectScope;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.util.Processor;
import com.intellij.util.QueryExecutor;
import com.jetbrains.python.psi.PyClass;
import com.jetbrains.python.psi.stubs.PySuperClassIndex;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.HashSet;
import java.util.List;
import java.util.Set;


/**
 * Walks the inheritors in short read actions: one for the candidates of a class, and one for each candidate.
 * A write action can run between two of them.
 * The consumer gets each inheritor in the read action that checked it.
 */
public final class PyClassInheritorsSearchExecutor implements QueryExecutor<PyClass, PyClassInheritorsSearch.SearchParameters> {

  /**
   * These base classes are to general to look for inheritors list.
   */
  private static final ImmutableSet<String> IGNORED_BASES = ImmutableSet.of("object", "BaseException", "Exception");

  private sealed interface CandidateResult {
    record NotAnInheritor() implements CandidateResult {}

    record Continue(@Nullable SmartPsiElementPointer<PyClass> inheritor) implements CandidateResult {}

    record Stop() implements CandidateResult {}
  }

  @Override
  public boolean execute(final @NotNull PyClassInheritorsSearch.SearchParameters queryParameters,
                         final @NotNull Processor<? super PyClass> consumer) {
    Set<PyClass> processed = new HashSet<>();
    return processDirectInheritors(queryParameters.getSuperClass(), consumer, queryParameters.isCheckDeepInheritance(), processed);
  }

  private static boolean processDirectInheritors(
    final PyClass superClass, final Processor<? super PyClass> consumer, final boolean checkDeep, final Set<PyClass> processed
  ) {
    var candidates = ReadAction.computeBlocking(() -> {
      if (!superClass.isValid()) return List.<PyClass>of();
      final String superClassName = superClass.getName();
      if (superClassName == null || IGNORED_BASES.contains(superClassName)) {
        return List.<PyClass>of();  // we don't want to look for inheritors of overly general classes
      }
      if (!processed.add(superClass)) return List.<PyClass>of();
      Project project = superClass.getProject();
      return StubIndex.getElements(PySuperClassIndex.KEY, superClassName, project, ProjectScope.getAllScope(project), PyClass.class);
    });
    for (PyClass candidate : candidates) {
      ProgressManager.checkCanceled();
      CandidateResult result = ReadAction.computeBlocking(() -> checkCandidate(candidate, superClass, consumer, checkDeep));
      switch (result) {
        case CandidateResult.NotAnInheritor ignored -> { }
        case CandidateResult.Stop ignored -> {
          return false;
        }
        case CandidateResult.Continue(var inheritor) -> {
          if (inheritor != null) {
            PyClass restored = ReadAction.computeBlocking(inheritor::getElement);
            if (restored != null && !processDirectInheritors(restored, consumer, true, processed)) return false;
          }
        }
      }
    }
    return true;
  }

  private static @NotNull CandidateResult checkCandidate(
    @NotNull PyClass candidate, @NotNull PyClass superClass, @NotNull Processor<? super PyClass> consumer, boolean checkDeep
  ) {
    if (!candidate.isValid() || !superClass.isValid() || !isDirectInheritor(candidate, superClass)) {
      return new CandidateResult.NotAnInheritor();
    }
    if (!consumer.process(candidate)) return new CandidateResult.Stop();
    // A write action before the next read action can reparse the file and make the candidate invalid.
    return new CandidateResult.Continue(
      checkDeep ? SmartPointerManager.getInstance(candidate.getProject()).createSmartPsiElementPointer(candidate) : null);
  }

  private static boolean isDirectInheritor(@NotNull PyClass candidate, @NotNull PyClass superClass) {
    for (PyClass superClassCandidate : candidate.getSuperClasses(null)) {
      if (superClassCandidate.isEquivalentTo(superClass)) return true;
    }
    return false;
  }
}
