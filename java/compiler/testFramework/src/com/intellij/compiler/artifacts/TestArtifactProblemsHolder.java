// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.compiler.artifacts;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.packaging.elements.PackagingElement;
import com.intellij.packaging.impl.ui.ArtifactProblemsHolderBase;
import com.intellij.packaging.ui.ArtifactProblemQuickFix;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Collects the messages of the artifact validation. It records a warning as an error.
 */
@TestOnly
public class TestArtifactProblemsHolder extends ArtifactProblemsHolderBase {
  private final List<String> myProblems = new ArrayList<>();

  public TestArtifactProblemsHolder(@NotNull Project project) {
    super(new TestPackagingEditorContext(new TestArtifactsStructureConfigurableContext(project), null));
  }

  @Override
  public void registerError(@NotNull @Nls(capitalization = Nls.Capitalization.Sentence) String message,
                            @NotNull String problemTypeId,
                            @Nullable List<PackagingElement<?>> pathToPlace,
                            ArtifactProblemQuickFix @NotNull ... quickFixes) {
    myProblems.add(message);
  }

  @Override
  public void registerWarning(@NotNull @Nls(capitalization = Nls.Capitalization.Sentence) String message,
                              @NotNull String problemTypeId, @Nullable List<PackagingElement<?>> pathToPlace,
                              ArtifactProblemQuickFix @NotNull ... quickFixes) {
    registerError(message, problemTypeId, pathToPlace, quickFixes);
  }

  public void assertNoProblems() {
    assertProblems();
  }

  /**
   * Checks that each problem contains one of {@code expectedMessages}, and that each expected message occurs in a problem.
   */
  public void assertProblems(String... expectedMessages) {
    Set<String> expected = ContainerUtil.newHashSet(expectedMessages);
    outer:
    for (String problem : myProblems) {
      for (String message : expected) {
        if (problem.contains(message)) {
          expected.remove(message);
          continue outer;
        }
      }
      throw new AssertionError("Unexpected problem: " + problem);
    }
    if (!expected.isEmpty()) {
      throw new AssertionError("The following problems are not reported: " + StringUtil.join(expected, "; "));
    }
  }
}
