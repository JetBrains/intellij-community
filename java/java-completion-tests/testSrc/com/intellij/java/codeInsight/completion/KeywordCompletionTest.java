// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.completion.LightCompletionTestFixture;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.pom.java.JavaFeature;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.PsiMethod;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Objects;
import java.util.Set;

import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestFixture;
import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
@IndexingModeTemplate
public class KeywordCompletionTest {
  private static final String BASE_PATH = "/codeInsight/completion/keywords/";

  private static final String[] CLASS_SCOPE_KEYWORDS = {
    "public", "private", "protected", "import", "final", "class", "interface", "abstract", "enum", "default", "record", "sealed", "non-sealed", null};
  private static final String[] CLASS_SCOPE_KEYWORDS_2 = {
    "package", "public", "private", "protected", "transient", "volatile", "static", "import", "final", "class", "interface", "abstract", "default", "record"};
  private static final String[] INTERFACE_SCOPE_KEYWORDS = {
    "package", "public", "private", "protected", "transient", "volatile", "static", "import", "final", "class", "interface", "abstract", "default"};

  private static final TestFixture<LightJavaProject> projectFixture = lightCompletionTestProjectFixture();
  private final TestFixture<LightCompletionTestFixture> completion =
    lightCompletionTestFixture(projectFixture, JavaTestUtil.getJavaTestDataPath());

  @Test
  public void testFileScopeWithoutPackage() {
    completion.get().setLanguageLevel(JavaFeature.IMPLICIT_CLASSES.getStandardLevel());
    doTest(16, "package", "public", "import", "final", "class", "interface", "abstract", "enum",
           "transient", "static", "private", "protected", "volatile", "synchronized", "sealed", "non-sealed");
    completion.get().assertNotContainItems("default", "strictfp");
  }

  @Test
  public void testFileScopeWithoutPackage2() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_1_8);
    doTest(9, "package", "public", "import", "final", "class", "interface", "abstract", "enum", "strictfp");
    completion.get().assertNotContainItems("default", "transient", "static", "private", "protected", "volatile", "synchronized", "sealed", "non-sealed");
  }

  @Test
  public void testFileScopeAfterComment() { doTest(4, "package", "class", "import", "public"); }
  @Test
  public void testFileScopeAfterJavaDoc() { doTest(4, "package", "class", "import", "public"); }
  @Test
  public void testFileScopeAfterJavaDocInsideModifierList() { doTest(2, "class", "public"); }
  @Test
  public void testFileScopeWithPackage() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_1_8);
    doTest(7, "public", "import", "final", "class", "interface", "abstract", "enum", "record");
    completion.get().assertNotContainItems("default", "transient", "static", "private", "protected", "volatile", "synchronized", "sealed", "non-sealed");
  }
  @Test
  public void testFileScopeWithPackage2() {
    completion.get().setLanguageLevel(JavaFeature.IMPLICIT_CLASSES.getStandardLevel());
    doTest(10, "public", "import", "final", "class", "interface", "abstract", "enum", "record", "sealed", "non-sealed");
    completion.get().assertNotContainItems("default", "transient", "static", "private", "protected", "volatile", "synchronized");
  }
  @Test
  public void testClassScope1() { doTestContains("final", "class", "interface", "abstract", "enum", "record", "sealed", "non-sealed"); }
  @Test
  public void testClassScope2() {
    completion.get().setLanguageLevel(JavaFeature.SEALED_CLASSES.getMinimumLevel());
    doTestContains("public", "class", "interface", "enum", "record", "sealed", "non-sealed");
    completion.get().assertNotContainItems("default", "transient", "static", "private", "protected", "volatile", "synchronized");
  }
  @Test
  public void testClassScope3() { doTest(0, CLASS_SCOPE_KEYWORDS); }
  @Test
  public void testClassScope4() { doTest(11, CLASS_SCOPE_KEYWORDS_2); }
  @Test
  public void testClassScope5() {
    completion.get().setLanguageLevel(JavaFeature.ALWAYS_STRICTFP.getMinimumLevel());
    doTestContains("class", "interface", "enum", "record", "sealed", "non-sealed");
    completion.get().assertNotContainItems("default", "transient", "static", "private", "protected", "volatile", "synchronized", "strictfp");
  }
  @Test
  public void testClassScope5WithStrictfp() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_1_8);
    doTestContains("class", "interface", "enum", "strictfp");
  }
  @Test
  public void testInnerClassScope() {
    doTest(11, CLASS_SCOPE_KEYWORDS_2); 
  }
  @Test
  public void testInterfaceScope() { completion.get().setLanguageLevel(LanguageLevel.JDK_1_8); doTest(8, INTERFACE_SCOPE_KEYWORDS); }
  @Test
  public void testAfterAnnotations() { doTest(9, "public", "final", "class", "interface", "abstract", "enum", "record", "non-sealed", "sealed"); }
  @Test
  public void testAfterAnnotationsWithParams() { doTest(9, "public", "final", "class", "interface", "abstract", "enum", "record", "non-sealed", "sealed"); }
  @Test
  public void testAfterAnnotationsWithParamsInClass() { doTest(7, "public", "private", "final", "class", "interface", "abstract", "enum"); }
  @Test
  public void testExtends1() { doTest(3, "extends", "implements", "permits", null); }
  @Test
  public void testExtends2() { doTest(1, "extends", "implements", "AAA", "BBB", "instanceof"); }
  @Test
  public void testExtends3() { doTest(2, "extends", "implements", "AAA", "BBB", "CCC", "instanceof"); }
  @Test
  public void testExtends4() { doTest(2, "extends", "implements", "AAA", "BBB", "CCC", "instanceof"); }
  @Test
  public void testExtends5() { doTest(1, "extends", "implements", "AAA", "BBB", "CCC", "instanceof"); }
  @Test
  public void testExtends6() { doTest(1, "extends", "implements", "AAA", "BBB", "CCC", "instanceof"); }
  @Test
  public void testExtends7() { doTest(); }
  @Test
  public void testExtends8() { doTest(); }
  @Test
  public void testExtends9() { doTest(); }
  @Test
  public void testExtends10() { doTest(); }
  @Test
  public void testExtends11() { doTest(); }
  @Test
  public void testExtends12() { doTest(); }
  @Test
  public void testExtends13() { doTest(); }
  @Test
  public void testExtendsAfterClassGenerics() { doTest(2, "extends", "implements"); }
  @Test
  public void testSynchronized1() { doTest(); }

  @Test
  public void testSynchronized2() {
    CodeStyle.getSettings(completion.get().getProject()).getCommonSettings(JavaLanguage.INSTANCE).SPACE_BEFORE_SYNCHRONIZED_PARENTHESES = false;
    doTest();
  }

  @Test
  public void testMethodScope1() { doTest(1, "throws"); }
  @Test
  public void testMethodScope2() { doTest(1, "final", "public", "static", "volatile", "abstract"); }
  @Test
  public void testMethodScope3() { doTest(1, "final", "public", "static", "volatile", "abstract", "throws", "instanceof"); }
  @Test
  public void testMethodScope4() { doTest(6, "final", "try", "for", "while", "return", "throw"); }
  @Test
  public void testMethodScope5() { doTest(); }
  @Test
  public void testElseAfterSemicolon() { doTest(1, "else"); }
  @Test
  public void testElseAfterRBrace() { doTest(); }
  @Test
  public void testExtraBracketAfterFinally1() { doTest(); }
  @Test
  public void testExtraBracketAfterFinally2() { doTest(); }
  @Test
  public void testExtendsInCastTypeParameters() { doTest(); }
  @Test
  public void testExtendsInCastTypeParameters2() { doTest(2, "extends", "super"); }
  @Test
  public void testExtendsWithRightContextInClassTypeParameters() { doTest(); }
  @Test
  public void testTrueInVariableDeclaration() { doTest(); }
  @Test
  public void testNullInIf() { doTest(); }
  @Test
  public void testNullInReturn() { doTest(); }
  @Test
  public void testExtendsInMethodParameters() { doTest(); }
  @Test
  public void testInstanceOf1() { doTest(); }
  @Test
  public void testInstanceOf2() { doTest(); }
  @Test
  public void testInstanceOf3() { doTest(); }
  @Test
  public void testCatchFinally() { doTest(2, "catch", "finally"); }
  @Test
  public void testSecondCatch() { doTest(2, "catch", "finally"); }
  @Test
  public void testSuperParen() {
    completion.get().configureFromFileText("Test.java", """
      class X {
        X() {
          s<caret>
        }
      }
      """);
    completion.get().complete();
    completion.get().type('(');
    completion.get().checkResultByText("""
      class X {
        X() {
          super();
        }
      }
      """);
  }
  @Test
  public void testIfParen() {
    doTestKeywordWithParen("if", "if (<caret>)");
  }

  @Test
  public void testForParen() {
    doTestKeywordWithParen("for", "for (<caret>)");
  }

  @Test
  public void testIfParenNoSpace() {
    CodeStyle.getSettings(completion.get().getProject()).getCommonSettings(JavaLanguage.INSTANCE).SPACE_BEFORE_IF_PARENTHESES = false;
    doTestKeywordWithParen("if", "if(<caret>)");
  }

  private void doTestKeywordWithParen(String keyword, String expected) {
    completion.get().configureFromFileText("Test.java", """
      class X {
        void test() {
          %s<caret>
        }
      }
      """.formatted(keyword.charAt(0)));
    completion.get().complete();
    LookupElement item = ContainerUtil.find(completion.get().getItems(), e -> e.getLookupString().equals(keyword));
    assertNotNull(item);
    completion.get().selectItem(item, '(');
    completion.get().checkResultByText("""
      class X {
        void test() {
          %s
        }
      }
      """.formatted(expected));
  }

  @Test
  public void testSuper1() { doTest(1, "super"); }
  @Test
  public void testSuper2() { doTest(0, "super"); }
  @Test
  public void testSuper3() { doTest(); }
  @Test
  public void testSuper4() { doTest(0, "class"); }
  @Test
  public void testContinue() { doTest(); }
  @Test
  public void testThrowsOnSeparateLine() { doTest(); }
  @Test
  public void testDefaultInAnno() { doTest(); }
  @Test
  public void testNullInMethodCall() { doTest(); }
  @Test
  public void testNullInMethodCall2() { doTest(); }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testNewInMethodRefs() {
    doTest(1, "new", "null", "true", "false");
    LookupElementPresentation presentation = NormalCompletionFixture.renderElement(completion.get().getItems()[0]);
    assertEquals("new", presentation.getItemText());
    assertTrue(StringUtil.isEmpty(presentation.getTailText()), presentation.getTailText());
    completion.get().selectItem(completion.get().getItems()[0]);
    checkResultByTestName();
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testNewInMethodRefsArray() {
    doTest(1, "new", "null", "true", "false");
    assertEquals("Object", assertInstanceOf(PsiMethod.class, completion.get().getItems()[0].getPsiElement()).getName());
    completion.get().selectItem(completion.get().getItems()[0]);
    checkResultByTestName();
  }

  @Test
  public void testNewInCast() { doTest(2, "new", "null", "true", "false"); }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testNewInNegation() {
    doTest(1, "new", "null", "true", "false");
  }

  @Test
  public void testSpaceAfterInstanceof() { doTest(); }
  @Test
  public void testInstanceofAfterUnresolved() { doTest(1, "instanceof"); }
  @Test
  public void testInstanceofAfterStatementStart() { doTest(1, "instanceof"); }
  @Test
  public void testNoInstanceofInAnnotation() { doTest(0, "instanceof"); }

  @Test
  public void testInstanceofNegated() { doTest(); }
  @Test
  public void testInstanceofNegation() {
    configureByTestName();
    completion.get().selectItem(completion.get().getItems()[0], '!');
    checkResultByTestName();
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testNoExtraArrowMultiCaret() { doTest(); }

  @Test
  public void testNoPrimitivesInBooleanAnnotationAttribute() { doTest(1, "true", "int", "boolean"); }
  @Test
  public void testNoPrimitivesInIntAnnotationValueAttribute() { doTest(0, "true", "int", "boolean"); }
  @Test
  public void testNoPrimitivesInEnumAnnotationAttribute() { doTest(0, "true", "int", "boolean"); }
  @NeedsIndex.ForStandardLibrary
  @Test
  public void testPrimitivesInClassAnnotationValueAttribute() { doTest(2, "true", "int", "boolean"); }
  @NeedsIndex.ForStandardLibrary
  @Test
  public void testPrimitivesInClassAnnotationAttribute() { doTest(3, "true", "int", "boolean"); }
  @Test
  public void testPrimitivesInMethodReturningArray() { doTest(2, "true", "byte", "boolean"); }
  @Test
  public void testPrimitivesInMethodReturningClass() { doTest(3, "byte", "boolean", "void"); }
  @Test
  public void testPrimitivesInRecordHeader() {completion.get().setLanguageLevel(LanguageLevel.JDK_16); doTest(2, "byte", "boolean"); }

  @Test
  public void testNoClassKeywordsInLocalArrayInitializer() { doTest(0, "class", "interface", "enum"); }
  @Test
  public void testNoClassKeywordsInFieldArrayInitializer() { doTest(0, "class", "interface", "enum"); }

  @Test
  public void testImportStatic() { doTest(1, "static"); }

  @Test
  public void testImportModule() {
    completion.get().setLanguageLevel(JavaFeature.MODULE_IMPORT_DECLARATIONS.getStandardLevel());
    doTest(2, "static", "module");
  }
  @Test
  public void testAbstractInInterface() { doTest(1, "abstract"); }
  @Test
  public void testCharInAnnotatedParameter() { doTest(1, "char"); }
  @Test
  public void testReturnInTernary() { doTest(1, "return"); }
  @Test
  public void testReturnInRussian() { doTest(1, "return"); }
  @Test
  public void testReturnWithTypo() { doTest(1, "return"); }
  @Test
  public void testFinalAfterParameterAnno() { doTest(2, "final", "float", "class"); }
  @Test
  public void testFinalAfterParameterAnno2() { doTest(2, "final", "float", "class"); }
  @Test
  public void testFinalAfterCase() { doTest(3, "final", "float", "class"); }
  @Test
  public void testNoCaseInsideWhileInSwitch() { doTest(0, "case", "default"); }
  @Test
  public void testIndentDefaultInSwitch() { doTest(); }
  @Test
  public void testFinalInCatch() { doTest(1, "final"); }
  @Test
  public void testFinalInIncompleteCatch() { doTest(1, "final"); }
  @Test
  public void testFinalInCompleteCatch() { doTest(1, "final"); }
  @Test
  public void testFinalInTryWithResources() { doTest(1, "final", "class"); }
  @Test
  public void testFinalInCompleteTryWithResources() { doTest(1, "final", "float", "class"); }
  @Test
  public void testFinalInLambda() { doTest(2, "final", "float"); }
  @Test
  public void testNoFinalAfterTryBody() { doTest(1, "final", "finally"); }
  @Test
  public void testClassInMethod() { doTest(2, "class", "char"); }
  @Test
  public void testClassInMethodOvertype() { doTest(2, "class", "char"); }
  @Test
  public void testIntInClassArray() { doTest(2, "int", "char", "final"); }
  @Test
  public void testIntInClassArray2() { doTest(2, "int", "char", "final"); }
  @Test
  public void testIntInClassArray3() { doTest(2, "int", "char", "final"); }
  @Test
  public void testArrayClass() { doTest(1, "class", "interface"); }
  @Test
  public void testIntInGenerics() { doTest(2, "int", "char", "final"); }
  @Test
  public void testIntInGenerics2() { doTest(2, "int", "char", "final"); }
  @Test
  public void testBreakInLabeledBlock() { doTest(1, "break label", "continue"); }
  @Test
  public void testPrimitiveInForLoop() { doTest(1, "int"); }
  @Test
  public void testPrimitiveInEnumConstructorCast() { doTest(1, "int"); }
  @Test
  public void testNoStatementInForLoopCondition() { doTest(0, "synchronized", "if"); }
  @Test
  public void testNoStatementInForLoopUpdate() { doTest(0, "synchronized", "if"); }
  @Test
  public void testSuggestModifiersAfterUnfinishedMethod() { doTest(1, "public"); }
  @Test
  public void testPrivateInJava9Interface() { completion.get().setLanguageLevel(LanguageLevel.JDK_1_9); doTest(); }
  @Test
  public void testQualifiedNew() { doTest(1, "new"); }
  @Test
  public void testRecord() {completion.get().setLanguageLevel(LanguageLevel.JDK_16);  doTest(); }
  @Test
  public void testRecordInFileScope() {completion.get().setLanguageLevel(LanguageLevel.JDK_16);  doTest(1, "record"); }
  @Test
  public void testNoLocalInterfaceAt15() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_15);  doTest(0);
  }
  @Test
  public void testLocalInterface() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_16);  doTest();
  }
  @Test
  public void testLocalEnum() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_16);  doTest();
  }
  @Test
  public void testSealedModifier() {completion.get().setLanguageLevel(LanguageLevel.JDK_17);  doTest(1, "sealed"); }
  @Test
  public void testNoSealedModifier() {completion.get().setLanguageLevel(LanguageLevel.JDK_16);  doTest(1, "final"); }
  @Test
  public void testPermitsList() {completion.get().setLanguageLevel(LanguageLevel.JDK_17);  doTest(1, "permits"); }
  @Test
  public void testPermitsListFinal() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_17);
    configureByTestName();
    completion.get().testByCount(0, "permits");
    completion.get().complete(2);
    completion.get().testByCount(1, "permits");
  }
  @Test
  public void testPermitsListNoSealed() { completion.get().setLanguageLevel(LanguageLevel.JDK_17); doTest(); }
  @Test
  public void testEnumPermitsList() {completion.get().setLanguageLevel(LanguageLevel.JDK_17);  doTest(0, "permits"); }
  @Test
  public void testInnerClassSealedModifier() {completion.get().setLanguageLevel(LanguageLevel.JDK_17);  doTest(1, "sealed");}
  @Test
  public void testInterfaceInnerClassSealedModifier() {completion.get().setLanguageLevel(LanguageLevel.JDK_17);  doTest(1, "sealed");}
  
  @Test
  public void testModuleKeyword() {
    completion.get().configureFromFileText("module-info.java", "m<caret>odule hello;");
    completion.get().complete();
    completion.get().assertContainsItems("module");
  }

  @Test
  public void testImportKeywordModuleFile() {
    completion.get().configureFromFileText("module-info.java", "im<caret>port something");
    completion.get().complete();
    completion.get().assertContainsItems("import");
  }

  @Test
  public void testOverwriteCatch() {
    configureByTestName();
    completion.get().selectItem(completion.get().getItems()[0], Lookup.REPLACE_SELECT_CHAR);
    checkResultByTestName();
  }

  @Test
  public void testFinalAfterAnnotationAttributes() { doTest(); }
  
  @Test
  public void testAbstractLocalClass() { doTest(); }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testTryInExpression() {
    configureByTestName();
    assertEquals(Set.of("toString", "this"), Set.of(completion.get().getItems()[0].getLookupString(), completion.get().getItems()[1].getLookupString()));
  }

  @Test
  public void testAfterPackageAnnotation() {
    completion.get().configureFromFileText("package-info.java", "@Anno <caret>");
    completion.get().complete();
    completion.get().testByCount(1, "package");
  }

  @Test
  public void testAfterWildcard() {
    configureByTestName();
    completion.get().assertStringItems("extends", "super");
  }

  @Test
  public void testImportKeyword() {
    completion.get().configureFromFileText("Test.java", """
      import java.util.*;
      <caret>import java.util.stream.Stream;
      
      class Main {}""");
    completion.get().complete();
    completion.get().assertContainsItems("import");
  }

  @Test
  public void testNoInstanceOfAfterUnknownVariable() {
    completion.get().configureFromFileText("Test.java", """
      class Main {
        void test() {
          FooBar ins<caret>
        }
      }""");
    completion.get().complete();
    completion.get().checkResultByText("""
      class Main {
        void test() {
          FooBar ins
        }
      }""");
  }

  @Test
  public void testInstanceOfAfterKnownVariable() {
    completion.get().configureFromFileText("Test.java", """
      class Main {
        void test(Object fooBar) {
          fooBar ins<caret>
        }
      }""");
    completion.get().complete();
    completion.get().checkResultByText("""
      class Main {
        void test(Object fooBar) {
          fooBar instanceof <caret>
        }
      }""");
  }

  @Test
  public void testNoSecondSpaceAfterKeyword() {
    completion.get().configureFromFileText("Test.java", """
      class X {
        void test(f<caret>)
      }
      """);
    completion.get().complete();
    assertNotNull(completion.get().getLookup());
    completion.get().type(' ');
    completion.get().checkResultByText("""
      class X {
        void test(final <caret>)
      }
      """);
  }

  @Test
  public void testPackageKeyword() {
    completion.get().configureFromFileText("Test.java", """
      pa<caret>ckage hello.world;
      """);
    completion.get().complete();
    completion.get().assertContainsItems("package");
  }

  @Test
  public void testPackageKeywordNotInClass() {
    completion.get().configureFromFileText("Test.java", """
      class Test {
        <caret>
      }
      """);
    completion.get().complete();
    completion.get().assertNotContainItems("package");
  }

  @Test
  public void testVoidAtBeginningImplicitClass() {
    IdeaTestUtil.withLevel(completion.get().getFixture().getModule(), JavaFeature.IMPLICIT_CLASSES.getStandardLevel(), ()->{
      completion.get().configureFromFileText("Test.java", """
      vo<caret>""");
      completion.get().complete();
      completion.get().assertContainsItems("void");
    });
  }

  @Test
  public void testNoVoidWithPackageStatement() {
    IdeaTestUtil.withLevel(completion.get().getFixture().getModule(), JavaFeature.IMPLICIT_CLASSES.getStandardLevel(), ()->{
      completion.get().configureFromFileText("Test.java", """
      package a;
      vo<caret>""");
      completion.get().complete();
      completion.get().assertNotContainItems("void");
    });
  }
  @Test
  public void testNoPrimitivesAfterExpressions() { doTest(); }

  @Test
  public void testNoPrimitivesAfterExpressions2() { doTest(); }

  @Test
  public void testNoPrimitivesAfterExpressions3() { doTest(); }

  @Test
  public void testNoPrimitivesAfterExpressions4() { doTest(); }
  
  @NeedsIndex.SmartMode(reason = "Smart is necessary for injection")
  @Test
  public void testInInjection() {
    doTest();
  }

  private void doTest() {
    configureByTestName();
    checkResultByTestName();
  }

  void configureByTestName() {
    completion.get().configureByFile(BASE_PATH + completion.get().getTestName(true) + ".java");
  }

  void checkResultByTestName() {
    completion.get().checkResultByFile(BASE_PATH + completion.get().getTestName(true) + "_after.java");
  }

  // todo: check included/excluded variants separately
  protected void doTest(int finalCount, String... values) {
    configureByTestName();
    completion.get().testByCount(finalCount, values);
  }

  protected void doTestContains(String... values) {
    configureByTestName();
    completion.get().assertContainsItems(Arrays.stream(values).filter(Objects::nonNull).toArray(String[]::new));
  }
}