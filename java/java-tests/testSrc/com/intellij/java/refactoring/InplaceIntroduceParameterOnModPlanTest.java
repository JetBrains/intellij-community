// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.refactoring.InplaceIntroduceTestUtil;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow;
import com.intellij.refactoring.modplan.impl.ModPlanFlowUi;
import com.intellij.refactoring.modplan.impl.ModPlanTestFlowUi;
import com.intellij.refactoring.rename.inplace.VirtualTemplateElement;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.ServiceContainerUtil;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The tests of {@link InplaceIntroduceParameterTest} on the ModPlan engine: the legacy popup draws, and the engine writes the change; a
 * fall back to the legacy processor fails the test with an {@link AssertionError}.
 */
@TestApplication
@RegistryKey(key = "refactoring.introduceParameter.modPlan", value = "true")
public class InplaceIntroduceParameterOnModPlanTest extends InplaceIntroduceParameterTest {
  @BeforeEach
  void failOnLegacyFlow(@TestDisposable Disposable disposable) {
    ModPlanIntroduceParameterFlow.failOnLegacyInTests(disposable);
  }

  /**
   * Cancel in the conflicts leaves the text as it was, without the delegate that the popup wrote: the typed name {@code p} is the name of
   * another parameter.
   */
  @Test
  void testCancelOfTheConflictsRemovesTheDelegate() {
    String text = """
      class Test {
          void foo(int p) {
              int i<caret>i = 4 + 2;
              System.out.println(ii + p);
          }
      }
      """;
    getFixture().configureByText("Test.java", text);
    List<String> shownConflicts = new ArrayList<>();
    ServiceContainerUtil.replaceService(ApplicationManager.getApplication(), ModPlanFlowUi.class, new ModPlanTestFlowUi() {
      @Override
      public boolean confirmConflicts(@NotNull Project project, @NotNull MultiMap<PsiElement, String> conflicts) {
        shownConflicts.addAll(conflicts.values());
        return false;
      }
    }, getFixture().getTestRootDisposable());

    InplaceIntroduceTestUtil.withInplaceRename(getFixture(), () -> InplaceIntroduceTestUtil.runInCommand(getProject(), () -> {
      invokeRefactoring();
      TemplateState state = Objects.requireNonNull(TemplateManagerImpl.getTemplateState(getEditor()));
      Objects.requireNonNull(VirtualTemplateElement.findInTemplate(state)).onSelect(state);
      assertEquals(2, StringUtil.getOccurrenceCount(getEditor().getDocument().getText(), "void foo("));
      type("p");
      state.gotoEnd(false);
      PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue();
    }));

    assertEquals(List.of("There is already a parameter <b><code>p</code></b>. It will conflict with the introduced parameter"), shownConflicts);
    getFixture().checkResult(text);
  }
}
