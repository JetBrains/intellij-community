// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.compiler;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.compiler.CompilerReferenceService;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiField;
import com.intellij.psi.PsiMember;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.Arrays;
import java.util.function.Predicate;

import static com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixtureKt.compilerAwareCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.fail;

@SkipSlowTestLocally
@TestApplication
public class CompilerReferenceDataInCompletionTest {
  private static final String TEST_DATA_PATH = JavaTestUtil.getJavaTestDataPath() + "/compiler/completionOrdering/";
  private final TestFixture<CompilerAwareCodeInsightFixture> compiler = compilerAwareCodeInsightFixture(TEST_DATA_PATH);

  @BeforeEach
  void setUp(TestInfo testInfo) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    CompilerReferenceService.getInstance(myFixture.getProject());
    myFixture.setTestDataPath(TEST_DATA_PATH + testInfo.getTestMethod().orElseThrow().getName());
    compiler.get().installCompiler();
  }

  @Test
  public void testSimpleMethods() {
    doTestMemberCompletionOrdering(new String[] {"Bar.java", "Foo.java"}, "qwe(0)", "asd(0)", "zxc(0)");
  }

  @Test
  public void testSimpleMembers() {
    doTestMemberCompletionOrdering(new String[] {"Bar.java", "Foo.java"}, "qwe", "zxc(0)", "asd(0)");
  }

  //public void testOverloads() {
  //  doTestMemberCompletionOrdering(new String[] {"Bar.java", "Foo.java"}, "asd(3)", "asd(0)");
  //}

  public void _testConstructor() {
    doTestConstructorCompletionOrdering(new String[] {"Foo.java"}, "List l = new ", "LinkedList", "ArrayList");
  }

  @Test
  public void testConstructorSumOccurrences() {
    doTestConstructorCompletionOrdering(new String[] {"Foo.java"}, "A a = new ", "B", "C");
  }

  @Test
  public void testConstructorSumOccurrences2() {
    doTestConstructorCompletionOrdering(new String[] {"Foo.java"}, "A a = new ", "B", "C");
  }

  public void _testAnonymous() {
    doTestConstructorCompletionOrdering(new String[] {"Foo.java"}, "List l = new ", "AbstractList", "ArrayList");
  }

  @Test
  public void testHelperMethodIsNotAffected() {
    doTestStaticMemberCompletionOrdering(new String[] {"Foo.java"}, "someMethod2(1)", "someMethod1(0)", "nonNull(1)", "m(0)");
  }

  @Test
  public void testExpectedByTypeAreFirst() {
    doTestCompletion(new String[] {"Foo.java"}, "String s = ", new String[] {"someMethod2(1)", "someMethod1(0)", "someMethod3(0)", "m(0)", "mm(1)"}, m -> {
      PsiClass aClass = m.getContainingClass();
      return aClass != null && "Foo".equals(aClass.getName());
    });
  }

  private void doTestConstructorCompletionOrdering(String @NotNull [] files,
                                                   @NotNull String phraseToComplete,
                                                   String... expectedOrder) {
    doTestCompletion(files, phraseToComplete, expectedOrder, m -> m instanceof PsiClass && ArrayUtil.contains(m.getName(), expectedOrder));
  }

  private void doTestMemberCompletionOrdering(String @NotNull [] files, String... expectedOrder) {
    doTestCompletion(files, "foo.", expectedOrder, m -> "Foo".equals(m.getContainingClass().getName()));
  }

  private void doTestStaticMemberCompletionOrdering(String @NotNull [] files, String... expectedOrder) {
    doTestCompletion(files, "", expectedOrder, (PsiMember m) -> {
      PsiClass aClass = m.getContainingClass();
      return aClass != null && "Foo".equals(aClass.getName());
    });
  }

  private void doTestCompletion(String @NotNull [] files,
                                @NotNull String phraseToComplete,
                                String @NotNull [] expectedOrder,
                                @NotNull Predicate<PsiMember> resultFilter) {
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles(files);
    myFixture.type(phraseToComplete);
    final int offset = ReadAction.computeBlocking(() -> myFixture.getCaretOffset());
    final LookupElement[] completionVariantsBeforeCompilation = myFixture.complete(CompletionType.BASIC);
    WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> myFixture.getDocument(myFixture.getFile()).deleteString(offset - phraseToComplete.length(), offset));
    compiler.get().rebuildProject();
    myFixture.type(phraseToComplete);
    final LookupElement[] completionVariantsAfterCompilation = myFixture.complete(CompletionType.BASIC);

    assertNotEquals(Arrays.toString(completionVariantsBeforeCompilation), Arrays.toString(completionVariantsAfterCompilation),
                    "Seems the test doesn't test anything: compiler indices doesn't affect on sorting");

    final String[] orderedMethods = ReadAction.computeBlocking(() -> Arrays.stream(completionVariantsAfterCompilation)
      .map(l -> l.getObject())
      .filter(o -> o instanceof PsiMember)
      .map(o -> ((PsiMember)o))
      .filter(resultFilter)
      .map(CompilerReferenceDataInCompletionTest::getPresentation)
      .toArray(String[]::new));

    assertThat(orderedMethods).containsExactly(expectedOrder);
  }

  private static String getPresentation(PsiMember member) {
    if (member instanceof PsiMethod) {
      return member.getName() + "(" + ((PsiMethod)member).getParameterList().getParametersCount() + ")";
    }
    else if (member instanceof PsiField || member instanceof PsiClass) {
      return member.getName();
    }
    fail("Unexpected member = " + member + " type = " + member.getClass());
    return null;
  }
}
