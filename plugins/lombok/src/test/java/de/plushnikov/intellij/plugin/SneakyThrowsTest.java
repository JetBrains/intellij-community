// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin;

import com.intellij.codeInsight.ExceptionUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiClassType;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiTryStatement;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.LocalTimeCounter;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;


/**
 * Based on logic from com.intellij.codeInsight.ExceptionCheckingTest
 */
@TestApplication
public class SneakyThrowsTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(lightJavaTestDescriptor());

  private LanguageLevel myOldLanguageLevel;

  @BeforeEach
  void setUpLanguageLevel() {
    EdtTestUtil.runInEdtAndWait(() -> {
      myOldLanguageLevel = IdeaTestUtil.setProjectLanguageLevel(projectFixture.get().getProject(), LanguageLevel.HIGHEST);
    });
  }

  @AfterEach
  void restoreLanguageLevel() {
    EdtTestUtil.runInEdtAndWait(() -> {
      IdeaTestUtil.setProjectLanguageLevel(projectFixture.get().getProject(), myOldLanguageLevel);
    });
  }

  @Test
  public void testCatchAllException() {
    PsiMethodCallExpression methodCall = createCall("@lombok.SneakyThrows void foo() {  throwsMyException(); }");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertTrue(exceptions.isEmpty());
  }

  @Test
  public void testCatchSpecificException() {
    PsiMethodCallExpression methodCall = createCall("@lombok.SneakyThrows(MyException.class) void foo() {  throwsMyException(); }");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertTrue(exceptions.isEmpty());
  }

  @Test
  public void testCatchGeneralException() {
    PsiMethodCallExpression methodCall = createCall("@lombok.SneakyThrows(Exception.class) void foo() {  throwsMyException(); }");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertTrue(exceptions.isEmpty());
  }

  @Test
  public void testNotCatchException() {
    PsiMethodCallExpression methodCall = createCall("@lombok.SneakyThrows(SomeException.class) void foo() {  throwsMyException(); }");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertEquals(1, exceptions.size());
    assertEquals("Test.MyException", ReadAction.computeBlocking(() -> exceptions.get(0).getCanonicalText()));
  }

  @Test
  public void testLambdaSneakyThrowsWrongCatch() {
    PsiFile file = createTestFile("""
                                    @lombok.SneakyThrows    public void m1() {
                                            Runnable runnable = () -> {
                                                throwsMyException();        };
                                        }
                                    """);
    PsiMethodCallExpression methodCall = findMethodCall(file);
    assertNotNull(methodCall);

    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertEquals(1, exceptions.size());
    assertEquals("Test.MyException", ReadAction.computeBlocking(() -> exceptions.get(0).getCanonicalText()));
  }

  @Test
  public void testAnonymousClassCorrectCatch() {
    PsiFile file = createTestFile("""
                                    @lombok.SneakyThrows    public void m1() {
                                            Runnable runnable = new Runnable() {
                                               public void run() { throwsMyException(); }        };
                                        }
                                    """);
    PsiMethodCallExpression methodCall = findMethodCall(file);
    assertNotNull(methodCall);

    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertEquals(1, exceptions.size());
    assertEquals("Test.MyException", ReadAction.computeBlocking(() -> exceptions.get(0).getCanonicalText()));
  }

  @Test
  public void testTryCatchThatCatchAnotherException() {
    PsiFile file = createTestFile("""
                                    @lombok.SneakyThrows
                                        public void m() {
                                            try {
                                                throwsMyException();            throwsSomeException();        } catch (Test.SomeException e) {
                                            }
                                        }""");

    PsiMethodCallExpression methodCall = findMethodCall(file);
    assertNotNull(methodCall);

    PsiTryStatement tryStatement = findFirstChild(file, PsiTryStatement.class);
    assertNotNull(tryStatement);

    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, tryStatement));
    assertThat(exceptions).hasSize(0);
  }

  @Test
  public void testTryCatchThatCatchAnotherExceptionWithNullTopElement() {
    PsiMethodCallExpression methodCall = createCall("""
                                                      @lombok.SneakyThrows
                                                          public void m() {
                                                              try {
                                                                  throwsMyException();            throwsSomeException();        } catch (Test.SomeException e) {
                                                              }
                                                          }""");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertThat(exceptions).hasSize(0);
  }

  @Test
  public void testTryCatchThatCatchAnotherExceptionHierarchy() {
    PsiFile file = createTestFile("""
                                    @lombok.SneakyThrows
                                        public void m() {
                                            try {
                                                try {                throwsMyException();
                                                    throwsSomeException();                throwsAnotherException();            } catch (Test.SomeException e) {}
                                            } catch (Test.AnotherException e) {}
                                        }""");

    PsiMethodCallExpression methodCall = findMethodCall(file);
    assertNotNull(methodCall);

    PsiTryStatement tryStatement = findFirstChild(file, PsiTryStatement.class);
    assertNotNull(tryStatement);

    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertThat(exceptions).hasSize(0);
  }

  /**
   * to avoid catching all exceptions by default by accident
   */
  @Test
  public void testRegularThrows() {
    PsiMethodCallExpression methodCall = createCall("void foo() {  throwsMyException(); }");
    List<PsiClassType> exceptions = ReadAction.computeBlocking(() -> ExceptionUtil.getUnhandledExceptions(methodCall, null));
    assertEquals(1, exceptions.size());
    assertEquals("Test.MyException", ReadAction.computeBlocking(() -> exceptions.get(0).getCanonicalText()));
  }



  private PsiMethodCallExpression createCall(@NonNls @Language("JAVA") final String body) {
    final PsiFile file = createTestFile(body);
    PsiMethodCallExpression methodCall = findMethodCall(file);
    assertNotNull(methodCall);
    return methodCall;
  }

  @NotNull
  private PsiFile createTestFile(@NonNls @Language("JAVA") String body) {
    return createFile("test.java", "class Test { " + body +
      "void throwsAnotherException() throws AnotherException {}" +
      "void throwsMyException() throws MyException {}" +
      "void throwsSomeException() throws SomeException {}" +
      "static class MyException extends Exception {}" +
      "static class SomeException extends Exception {}" +
      "static class AnotherException extends Exception {}" +
      "static class Exception{}" +
      "}");
  }

  private static @NotNull PsiFile createFile(@NonNls @NotNull String fileName, @NonNls @NotNull String text) {
    FileType fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName);
    return PsiFileFactory.getInstance(projectFixture.get().getProject())
      .createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false);
  }

  @Nullable
  private static PsiMethodCallExpression findMethodCall(@NotNull PsiElement element) {
    return findFirstChild(element, PsiMethodCallExpression.class);
  }

  @Nullable
  private static <T extends PsiElement> T findFirstChild(@NotNull PsiElement element, Class<T> aClass) {
    return ReadAction.computeBlocking(() -> findFirstChildInReadAction(element, aClass));
  }

  @Nullable
  private static <T extends PsiElement> T findFirstChildInReadAction(@NotNull PsiElement element, Class<T> aClass) {
    if (aClass.isInstance(element)) {
      return (T) element;
    }

    for (PsiElement child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
      final T call = findFirstChildInReadAction(child, aClass);
      if (call != null) {
        return call;
      }
    }

    return null;
  }
}
