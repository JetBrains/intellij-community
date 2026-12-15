// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.refactoring;

import com.intellij.model.SymbolPointer;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterFlow;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterOptions;
import com.intellij.refactoring.introduceParameter.ModPlanIntroduceParameterRefactoring;
import com.intellij.refactoring.modplan.ModPlanChain;
import com.intellij.refactoring.modplan.ModPlanOptionValues;
import com.intellij.refactoring.modplan.ModPlanQuestion;
import com.intellij.refactoring.modplan.ModPlanRequest;
import com.intellij.refactoring.util.CommonRefactoringUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.ModPlanIntroduceParameterTestSupport;
import com.intellij.testFramework.ModPlanTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The tests of {@link IntroduceFunctionalParameterTest} on the ModPlan engine: the request has the range of the selected statements in
 * {@link ModPlanIntroduceParameterOptions#EXPRESSION} with {@link ModPlanIntroduceParameterOptions#FUNCTIONAL}, and the chain asks the
 * class of the method and the interface. The engine
 * fails the test with an {@link AssertionError} instead of running the legacy flow.
 */
@TestApplication
@RegistryKey(key = "refactoring.introduceParameter.modPlan", value = "true")
public class IntroduceFunctionalParameterOnModPlanTest extends IntroduceFunctionalParameterTest {
  @BeforeEach
  void failOnLegacyFlow(@TestDisposable Disposable disposable) {
    ModPlanIntroduceParameterFlow.failOnLegacyInTests(disposable);
  }

  /**
   * @return the request of the functional parameter of {@code selected} in {@code text}, in the first method of the file, with the name
   * {@code r} and {@code answers}
   */
  private ModPlanRequest createRequest(String text, String selected, ModPlanOptionValues answers) {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", text);
    return ReadAction.computeBlocking(() -> {
      PsiFile file = fixture.getFile();
      int start = text.indexOf(selected);
      PsiMethod method = PsiTreeUtil.getParentOfType(file.findElementAt(start), PsiMethod.class);
      ModPlanOptionValues values = answers
        .with(ModPlanIntroduceParameterOptions.FUNCTIONAL, true)
        .with(ModPlanIntroduceParameterOptions.EXPRESSION,
              ModPlanIntroduceParameterOptions.locationOf(file, TextRange.from(start, selected.length())))
        .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, false)
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "r");
      return new ModPlanRequest(fixture.getProject(), List.of(SymbolPointer.of(method)), values);
    });
  }

  /** @return {@code request} with the class at {@code range} of the file as the class of the extracted method */
  private ModPlanRequest withTargetClass(ModPlanRequest request, TextRange range) {
    String location = ModPlanIntroduceParameterOptions.locationOf(codeInsightFixture.get().getFile(), range);
    return ModPlanChain.withOptionValues(
      request, request.optionValues().with(ModPlanIntroduceParameterOptions.FUNCTIONAL_TARGET_CLASS, location));
  }

  private void checkResult(ModPlanRequest request, String expected) {
    EdtTestUtil.runInEdtAndWait(() -> {
      ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request);
      codeInsightFixture.get().checkResult(expected);
    });
  }

  @Test
  public void testTheRangeGivesTheParameter() {
    checkResult(createRequest("""
      class Test {
        void foo(int a) {
          System.out.println(a);
          System.out.println(a + 1);
        }
        void bar() { foo(1); }
      }
      """, "System.out.println(a + 1);", ModPlanOptionValues.EMPTY), """
      class Test {
        void foo(int a, Runnable r) {
            System.out.println(a);
            r.run();
        }
        void bar() { foo(1, new Runnable() {
            public void run() {
                System.out.println(1 + 1);
            }
        }); }
      }
      """);
  }

  @Test
  public void testTheInterfaceIsAnOptionValue() {
    checkResult(createRequest("""
      import java.util.function.Consumer;
      class Test {
        void foo() {
          int i = 1;
          System.out.println(i);
        }
        void bar() { foo(); }
      }
      """, "System.out.println(i);", ModPlanOptionValues.EMPTY.with(ModPlanIntroduceParameterOptions.FUNCTIONAL_INTERFACE,
                                                                     "java.util.function.Consumer<java.lang.Integer>")), """
      import java.util.function.Consumer;
      class Test {
        void foo(Consumer<Integer> r) {
            int i = 1;
            r.accept(i);
        }
        void bar() { foo(new Consumer<Integer>() {
            public void accept(Integer i) {
                System.out.println(i);
            }
        }); }
      }
      """);
  }

  @Test
  public void testTheTargetClassIsAnOptionValue() {
    String text = """
      class Test {
        Object outer = new Object() {
          int field;
          Object inner = new Object() {
            void work() {
              System.out.println(field);
            }
          };
        };
      }
      """;
    // The range of the anonymous class of outer, as the popup "Choose destination class" answers it.
    int outerStart = text.indexOf("Object() {\n    int field;");
    int outerEnd = text.lastIndexOf("};") + 1;
    checkResult(withTargetClass(createRequest(text, "System.out.println(field);", ModPlanOptionValues.EMPTY),
                                TextRange.create(outerStart, outerEnd)), """
      class Test {
        Object outer = new Object() {
          int field;
          Object inner = new Object() {
            void work(Runnable r) {
                r.run();
            }
          };
        };
      }
      """);
  }

  @Test
  public void testSeveralExitPointsAreRefused() {
    ModPlanRequest request = createRequest("""
      class Test {
        void foo(int a) {
          while (true) {
            if (a > 0) break;
            if (a < 0) continue;
            System.out.println(a);
          }
        }
      }
      """, "if (a > 0) break;\n      if (a < 0) continue;\n      System.out.println(a);", ModPlanOptionValues.EMPTY);
    CommonRefactoringUtil.RefactoringErrorHintException error = assertThrows(CommonRefactoringUtil.RefactoringErrorHintException.class, () ->
      EdtTestUtil.runInEdtAndWait(() -> ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request)));
    assertEquals("Cannot perform refactoring.\nThere are multiple exit points in the selected code fragment", error.getMessage());
  }

  /** Statements with four inputs, which no functional interface takes, are refused with the error that the handler shows. */
  @Test
  public void testNoApplicableInterfaceIsRefused() {
    ModPlanRequest request = createRequest("""
      class Test {
        void foo() {
          int a = 1;
          long b = 2;
          double c = 3;
          String d = "";
          System.out.println(a + b + c + d);
        }
      }
      """, "System.out.println(a + b + c + d);", ModPlanOptionValues.EMPTY);
    CommonRefactoringUtil.RefactoringErrorHintException error = assertThrows(CommonRefactoringUtil.RefactoringErrorHintException.class, () ->
      EdtTestUtil.runInEdtAndWait(() -> ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request)));
    assertEquals("Cannot perform refactoring.\nIntroduce Functional Parameter is not supported in current context", error.getMessage());
  }

  @Test
  public void testSeveralOutputVariablesAreRefused() {
    ModPlanRequest request = createRequest("""
      class Test {
        void foo(int a) {
          int x = a;
          int y = a + 1;
          System.out.println(x + y);
        }
      }
      """, "int x = a;\n    int y = a + 1;", ModPlanOptionValues.EMPTY);
    CommonRefactoringUtil.RefactoringErrorHintException error = assertThrows(CommonRefactoringUtil.RefactoringErrorHintException.class, () ->
      EdtTestUtil.runInEdtAndWait(() -> ModPlanIntroduceParameterTestSupport.introduceParameterOnModPlan(request)));
    assertEquals("""
                   Cannot perform refactoring.
                   There are multiple output values for the selected code fragment:
                       x : int,
                       y : int.""", error.getMessage());
  }

  /**
   * A caret with several expressions around it asks the expression, as the chooser of the handler; the chosen {@code 2 + 3}, not the first
   * {@code 3}, becomes the functional parameter.
   */
  @Test
  public void testTheCaretAsksTheExpression() {
    String text = """
      import java.util.function.IntSupplier;
      class Test {
        void foo() {
          System.out.println(2 + 3);
        }
        void bar() { foo(); }
      }
      """;
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    fixture.configureByText("Test.java", text);
    ModPlanRequest caretRequest = ReadAction.computeBlocking(() -> {
      ModPlanRequest request = ModPlanIntroduceParameterFlow.createFunctionalCaretRequest(fixture.getFile(), text.indexOf("3);"));
      ModPlanOptionValues values = request.optionValues()
        .with(ModPlanIntroduceParameterOptions.FUNCTIONAL_INTERFACE, "java.util.function.IntSupplier")
        .with(ModPlanIntroduceParameterOptions.CONVERT_TO_LAMBDA, false)
        .with(ModPlanIntroduceParameterOptions.PARAMETER_NAME, "r");
      return ModPlanChain.withOptionValues(request, values);
    });
    Ref<String> chosenRange = new Ref<>();
    PlatformTestUtil.waitForFuture(ApplicationManager.getApplication().executeOnPooledThread(() -> ReadAction.computeBlocking(() ->
      ModPlanTestUtil.runAnswering(caretRequest, new ModPlanIntroduceParameterRefactoring()::chain, (question, values) -> {
        if (question instanceof ModPlanQuestion.Chooser<?> chooser &&
            chooser.option() == ModPlanIntroduceParameterOptions.EXPRESSION) {
          ModPlanQuestion.Chooser.Answer<?> answer = ContainerUtil.find(chooser.answers(), candidate -> candidate.text().equals("2 + 3"));
          chosenRange.set((String)answer.value());
          return values.with(ModPlanIntroduceParameterOptions.EXPRESSION, chosenRange.get());
        }
        return values;
      }))));

    checkResult(ModPlanChain.withOptionValues(
      caretRequest, caretRequest.optionValues().with(ModPlanIntroduceParameterOptions.EXPRESSION, chosenRange.get())), """
      import java.util.function.IntSupplier;
      class Test {
        void foo(IntSupplier r) {
            System.out.println(r.getAsInt());
        }
        void bar() { foo(new IntSupplier() {
            public int getAsInt() {
                return 2 + 3;
            }
        }); }
      }
      """);
  }

  /** The call in another file gets the object of the interface with the code of the statements. */
  @Test
  public void testTheCallerInAnotherFileGetsTheObject() {
    LightJavaCodeInsightTestFixture fixture = codeInsightFixture.get();
    PsiFile callerFile = fixture.addFileToProject("B.java", "class B { void baz(Test t) { t.foo(5); } }");
    checkResult(createRequest("""
      class Test {
        void foo(int a) {
          System.out.println(a + 1);
        }
      }
      """, "System.out.println(a + 1);", ModPlanOptionValues.EMPTY), """
      class Test {
        void foo(Runnable r) {
            r.run();
        }
      }
      """);
    assertEquals("""
      class B { void baz(Test t) { t.foo(new Runnable() {
          public void run() {
              System.out.println(5 + 1);
          }
      }); } }""", ReadAction.computeBlocking(() -> callerFile.getText()));
  }

  /** The method goes into the chosen class, and its call in that class gets the code of the statements. */
  @Test
  public void testTheCallInTheTargetClassGetsTheObject() {
    String text = """
      class Test {
        Object outer = new Object() {
          int field;
          Object inner = new Object() {
            void work() {
              System.out.println(field);
            }
            void other() {
              work();
            }
          };
        };
      }
      """;
    int innerStart = text.indexOf("Object() {\n      void work");
    int innerEnd = text.indexOf("};\n  };") + 1;
    checkResult(withTargetClass(createRequest(text, "System.out.println(field);", ModPlanOptionValues.EMPTY),
                                TextRange.create(innerStart, innerEnd)), """
      class Test {
        Object outer = new Object() {
          int field;
          Object inner = new Object() {
            void work(Runnable r) {
                r.run();
            }
            void other() {
              work(new Runnable() {
                  public void run() {
                      System.out.println(field);
                  }
              });
            }
          };
        };
      }
      """);
  }
}
