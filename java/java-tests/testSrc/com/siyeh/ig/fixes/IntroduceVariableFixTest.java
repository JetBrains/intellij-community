// Copyright 2000-2022 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ig.fixes;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.j2me.MethodCallInLoopConditionInspection;
import com.siyeh.ig.style.ChainedMethodCallInspection;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static java.util.Objects.requireNonNull;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class IntroduceVariableFixTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_8);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);

  @Test
  public void testIntentionPreview() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new ChainedMethodCallInspection());
    myFixture.configureByText("Test.java",
                              """
                                import java.io.File;

                                class X {
                                    int foo(File f) {
                                        return f.getName().lengt<caret>h();
                                    }
                                }
                                """);
    IntentionAction action = myFixture.findSingleIntention("Introduce variable");
    EdtTestUtil.runInEdtAndWait(() -> {
      myFixture.checkPreviewAndLaunchAction(action);
      myFixture.checkResult("""
                              import java.io.File;

                              class X {
                                  int foo(File f) {
                                      String name = f.getName();
                                      return name.length();
                                  }
                              }
                              """);
    });
  }

  @Test
  public void testAllOccurrencesWithoutEditor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new ChainedMethodCallInspection());
    myFixture.configureByText("Test.java",
                              """
                                import java.io.File;

                                class X {
                                    int foo(File f) {
                                        System.out.println(f.getName());
                                        return f.getName().lengt<caret>h();
                                    }
                                }
                                """);
    ModCommandAction action = myFixture.findSingleIntention("Introduce variable").asModCommandAction();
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
                              import java.io.File;

                              class X {
                                  int foo(File f) {
                                      String name = f.getName();
                                      System.out.println(name);
                                      return name.length();
                                  }
                              }
                              """);
    });
  }

  @Test
  public void testChainStepWithoutEditor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new ChainedMethodCallInspection());
    myFixture.configureByText("Test.java",
                              """
                                import java.io.File;
                                import java.util.List;
                                import java.util.stream.Collectors;

                                class X {
                                    List<Integer> foo(List<File> files) {
                                        return files.stream().map(f -> f.getName().lengt<caret>h()).collect(Collectors.toList());
                                    }
                                }
                                """);
    ModCommandAction action = myFixture.findSingleIntention("Introduce variable").asModCommandAction();
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      ModChooseAction chooser = assertInstanceOf(ModChooseAction.class, action.perform(context));
      assertEquals("Lambda chain detected", chooser.title());
      List<String> names = ContainerUtil.map(chooser.actions(), choice -> requireNonNull(choice.getPresentation(context)).name());
      assertEquals(List.of("Create variable inside current lambda", "Extract as 'map' operation"), names);
      ModCommand command = chooser.actions().get(1).perform(context);
      CommandProcessor.getInstance().executeCommand(
        myFixture.getProject(), () -> ModCommandExecutor.getInstance().executeInBatch(context, command), "", null);
      myFixture.checkResult("""
                              import java.io.File;
                              import java.util.List;
                              import java.util.stream.Collectors;

                              class X {
                                  List<Integer> foo(List<File> files) {
                                      return files.stream().map(File::getName).map(name -> name.length()).collect(Collectors.toList());
                                  }
                              }
                              """);
    });
  }

  @Test
  public void testVariableModifiedInLoopWithoutEditor() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new MethodCallInLoopConditionInspection());
    myFixture.configureByText("Test.java",
                              """
                                class X {
                                    interface Reader {
                                        int read(int i);
                                    }

                                    void foo(Reader reader, int n) {
                                        int i = 0;
                                        for (; i < n && reader.re<caret>ad(i) > 0; i++) {
                                            System.out.println(i);
                                        }
                                    }
                                }
                                """);
    ModCommandAction action = myFixture.findSingleIntention("Introduce variable (may change semantics)").asModCommandAction();
    assertNotNull(action);
    EdtTestUtil.runInEdtAndWait(() -> {
      ActionContext context = ActionContext.from(null, myFixture.getFile());
      assertEquals(ModCommand.error("Introducing variable may break code logic<br>Local variable <b><code>i</code></b> is modified in loop body"),
                   action.perform(context));
    });
  }

  @Test
  public void testNotInFixAll() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.enableInspections(new ChainedMethodCallInspection());
    myFixture.configureByText("Test.java",
                              """
                                import java.io.File;

                                class X {
                                    int foo(File f, File g) {
                                        System.out.println(g.getName().length());
                                        return f.getName().lengt<caret>h();
                                    }
                                }
                                """);
    myFixture.findSingleIntention("Introduce variable");
    assertEquals(List.of(), myFixture.filterAvailableIntentions("Fix all 'Chained method calls' problems in file"));
  }
}
