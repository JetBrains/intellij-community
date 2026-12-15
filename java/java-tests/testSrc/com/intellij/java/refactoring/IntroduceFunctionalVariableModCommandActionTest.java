// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.modcommand.ActionContext;
import com.intellij.modcommand.ModChooseAction;
import com.intellij.modcommand.ModCommand;
import com.intellij.modcommand.ModCommandAction;
import com.intellij.modcommand.ModCommandExecutor;
import com.intellij.modcommand.ModShowConflicts;
import com.intellij.openapi.util.TextRange;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.refactoring.introduceVariable.IntroduceFunctionalVariableModCommandAction;
import com.intellij.refactoring.introduceVariable.IntroduceFunctionalVariableModCommandAction.Parameter;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

@TestDataPath("$CONTENT_ROOT/testData")
@TestApplication
public class IntroduceFunctionalVariableModCommandActionTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor(LanguageLevel.JDK_1_8));
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture =
    lightJavaCodeInsightFixture(projectFixture, "/java/java-tests/testData");

  private static final List<Parameter> NOT_PASSED = List.of(new Parameter("a", "a", false), new Parameter("b", "b", false));

  private static final String BEFORE = """
    class A {
        void f(int a, int b) {
            int sum = <selection>a + b</selection>;
        }
    }
    """;

  @Test
  public void testGivenInterfaceAndAnswers() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.runInCommand(() -> {
      fixture.configureByText("A.java", BEFORE);
      IntroduceFunctionalVariableModCommandAction action = createAction(fixture, "java.util.function.IntSupplier");
      ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile());
      ModCommandExecutor.getInstance().executeInteractively(context, action.perform(context), fixture.getEditor());
      fixture.checkResult("""
                            import java.util.function.IntSupplier;

                            class A {
                                void f(int a, int b) {
                                    IntSupplier intSupplier = () -> a + b;
                                    int sum = intSupplier.getAsInt();
                                }
                            }
                            """);
    });
  }

  @Test
  public void testSeveralInterfacesAreOfferedByTheirNames() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.runInCommand(() -> {
      fixture.configureByText("A.java", BEFORE);
      IntroduceFunctionalVariableModCommandAction action = createAction(fixture, null);
      ActionContext context = ActionContext.from(fixture.getEditor(), fixture.getFile());
      ModCommand command = action.perform(context);
      List<String> names = ContainerUtil.map(assertInstanceOf(ModChooseAction.class, command).actions(),
                                             (ModCommandAction offered) -> offered.getPresentation(context).name());
      assertEquals(List.of("IntSupplier (java.util.function)", "Supplier (java.util.function)"), names);
    });
  }

  /** The lambda captures {@code a}, which is not passed and not effectively final: the conflict of the dialog is shown at {@code a}. */
  @Test
  public void testCapturedVariableThatIsNotEffectivelyFinalIsAConflict() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.runInCommand(() -> {
      fixture.configureByText("A.java", """
        class A {
            void f(int a) {
                a++;
                int r = <selection>a + 1</selection>;
            }
        }
        """);
      TextRange selection = new TextRange(fixture.getEditor().getSelectionModel().getSelectionStart(),
                                          fixture.getEditor().getSelectionModel().getSelectionEnd());
      IntroduceFunctionalVariableModCommandAction action =
        new IntroduceFunctionalVariableModCommandAction(selection, false, List.of(new Parameter("a", "a", false)), null);
      ModCommand command = action.perform(ActionContext.from(fixture.getEditor(), fixture.getFile()));
      ModShowConflicts conflicts = assertInstanceOf(ModShowConflicts.class, command.unpack().getFirst());
      Map<String, List<String>> messagesByPlace = new LinkedHashMap<>();
      conflicts.conflicts().forEach((element, conflict) -> messagesByPlace.put(element.getText(), conflict.messages()));
      assertEquals(Map.of("int a", List.of("Variable a is not effectively final and won't be accessible inside functional expression")),
                   messagesByPlace);
    });
  }

  private static IntroduceFunctionalVariableModCommandAction createAction(LightJavaCodeInsightTestFixture fixture, String interfaceType) {
    TextRange selection = new TextRange(fixture.getEditor().getSelectionModel().getSelectionStart(),
                                        fixture.getEditor().getSelectionModel().getSelectionEnd());
    return new IntroduceFunctionalVariableModCommandAction(selection, false, NOT_PASSED, interfaceType);
  }
}
