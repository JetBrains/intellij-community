// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ig.fixes;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.abstraction.MagicNumberInspection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class IntroduceConstantFixTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testIntroduceConstant() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new MagicNumberInspection());
    myFixture.configureByText("Test.java",
                              """
                                class X {
                                    int foo(int x) {
                                        return x * 4<caret>2;
                                    }
                                }
                                """);
    IntentionAction action = myFixture.findSingleIntention("Introduce Constant");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.checkPreviewAndLaunchAction(action);
      myFixture.checkResult("""
                              class X {

                                  public static final int INT = 42;

                                  int foo(int x) {
                                      return x * INT;
                                  }
                              }
                              """);
    });
  }

  @Test
  public void testOuterClassWithoutEditor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new MagicNumberInspection());
    myFixture.configureByText("Test.java",
                              """
                                class X {
                                    static class Y {
                                        int foo(int x) {
                                            return x * 4<caret>2;
                                        }
                                    }
                                }
                                """);
    ModCommandAction action = myFixture.findSingleIntention("Introduce Constant").asModCommandAction();
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, action.perform(context));
      List<String> names = ContainerUtil.map(chooser.actions(), choice -> requireNonNull(choice.getPresentation(context)).name());
      assertEquals(List.of("Y in X", "X"), names);
      ModCommand command = chooser.actions().get(1).perform(context);
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> ModCommandExecutor.getInstance().executeInBatch(context, command), "", null);
      myFixture.checkResult("""
                              class X {

                                  public static final int INT = 42;

                                  static class Y {
                                      int foo(int x) {
                                          return x * INT;
                                      }
                                  }
                              }
                              """);
    });
  }

  @Test
  public void testAllOccurrencesWithoutEditor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new MagicNumberInspection());
    myFixture.configureByText("Test.java",
                              """
                                class X {
                                    int foo(int x) {
                                        return x * 4<caret>2;
                                    }

                                    int bar(int x) {
                                        return x + 42;
                                    }
                                }
                                """);
    ModCommandAction action = myFixture.findSingleIntention("Introduce Constant").asModCommandAction();
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, action.perform(context));
      List<String> names = ContainerUtil.map(chooser.actions(), choice -> requireNonNull(choice.getPresentation(context)).name());
      assertEquals(List.of("Replace this occurrence only", "Replace all 2 occurrences"), names);
      ModCommand command = chooser.actions().get(1).perform(context);
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> ModCommandExecutor.getInstance().executeInBatch(context, command), "", null);
      myFixture.checkResult("""
                              class X {

                                  public static final int INT = 42;

                                  int foo(int x) {
                                      return x * INT;
                                  }

                                  int bar(int x) {
                                      return x + INT;
                                  }
                              }
                              """);
    });
  }
}
