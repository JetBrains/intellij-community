// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.AnnotationUtil;
import com.intellij.codeInsight.NullableNotNullManager;
import com.intellij.codeInsight.daemon.impl.HighlightInfo;
import com.intellij.codeInsight.hint.ParameterInfoComponent;
import com.intellij.codeInsight.hint.api.impls.MethodParameterInfoHandler;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupElementPresentation;
import com.intellij.ide.highlighter.JavaFileType;
import com.intellij.java.codeInspection.DataFlowInspectionFixture;
import com.intellij.lang.annotation.HighlightSeverity;
import com.intellij.lang.parameterInfo.CreateParameterInfoContext;
import com.intellij.lang.parameterInfo.LanguageParameterInfo;
import com.intellij.lang.parameterInfo.ParameterInfoHandler;
import com.intellij.lang.parameterInfo.ParameterInfoHandlerWithColoredSyntax.ParameterInfoHandlerWithColoredSyntaxData;
import com.intellij.lang.parameterInfo.ParameterInfoUIContext;
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext;
import com.intellij.openapi.fileTypes.PlainTextFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeArgumentsProvider;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.JavaResolveResult;
import com.intellij.psi.LambdaUtil;
import com.intellij.psi.PsiAnnotation;
import com.intellij.psi.PsiCall;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiExpressionList;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiSubstitutor;
import com.intellij.psi.PsiType;
import com.intellij.psi.infos.MethodCandidateInfo;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.TestIndexingModeSupporter.IndexingMode;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.JavaIndexingModeCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.JavaLightProjectDescriptors;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.fixtures.impl.CodeInsightTestFixtureImpl;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.testFramework.utils.parameterInfo.MockCreateParameterInfoContext;
import com.intellij.testFramework.utils.parameterInfo.MockParameterInfoUIContext;
import com.intellij.testFramework.utils.parameterInfo.MockUpdateParameterInfoContext;
import com.intellij.util.indexing.DumbModeAccessType;
import com.intellij.util.indexing.FileBasedIndex;
import org.intellij.lang.annotations.Language;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;

import java.util.List;

import static com.intellij.java.codeInsight.ParameterInfoFixtureKt.parameterInfoFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class ParameterInfoTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(JavaLightProjectDescriptors.JAVA_8);
  private final TestFixture<ParameterInfoFixture> parameterInfo =
    parameterInfoFixture(projectFixture, JavaTestUtil.getJavaTestDataPath() + "/codeInsight/parameterInfo/");
  private ParameterInfoFixture info;
  private JavaCodeInsightTestFixture myFixture;

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testPrivateMethodOfEnclosingClass(IndexingMode mode) { runInMode(mode, () -> doTest()); }
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testNotAccessible(IndexingMode mode) { runInMode(mode, () -> doTest()); }

  private void doTest() {
    myFixture.configureByFile(info.getTestName(false) + ".java");

    MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
    CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
    PsiExpressionList list = handler.findElementForParameterInfo(context);
    assertNotNull(list);
    Object[] itemsToShow = context.getItemsToShow();
    assertNotNull(itemsToShow);
    assertTrue(itemsToShow.length > 0);
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterInfoDoesNotShowInternalJetBrainsAnnotations(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("x.java", "class X { void f(@org.intellij.lang.annotations.Flow int i) { f(<caret>0); }}");

      CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
      PsiMethod method = PsiTreeUtil.getParentOfType(myFixture.getFile().findElementAt(context.getOffset()), PsiMethod.class);
      assertNotNull(method);
      MockParameterInfoUIContext<PsiMethod> uiContext = new MockParameterInfoUIContext<>(method);
      String list = MethodParameterInfoHandler.updateMethodPresentation(method, PsiSubstitutor.EMPTY, uiContext);
      assertEquals("int i", list);
      PsiAnnotation[] annotations = AnnotationUtil.getAllAnnotations(method.getParameterList().getParameters()[0], false, null);
      assertEquals(1, annotations.length);
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testWhenInferenceIsBoundedByEqualsBound(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("x.java",
                                """
                                  import java.util.function.Function;
                                  import java.util.function.Supplier;
                                  class X {
                                      public <K> void foo(Supplier<K> extractKey, Function<String, K> right) {}
                                      public void bar(Function<String, Integer> right) {
                                          foo(<caret>() -> 1, right);
                                      }
                                  }
                                  """);

      assertEquals("<b>Supplier&lt;Integer&gt; extractKey,</b> Function&lt;String, Integer&gt; right", myFixture.getParameterInfoAtCaret());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testSelectionWithGenerics(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithVarargs(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithVarargsMultipleArgs(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithVarargsSingleArg(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithOneIncompatibleVarargs(IndexingMode mode) {
    runInMode(mode, () -> {
      assertNotNull(doTest2CandidatesWithPreselection().getHighlightedParameter());
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithErrorOnTheTopLevel(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
      PsiElement elementAtCaret = myFixture.getFile().findElementAt(myFixture.getEditor().getCaretModel().getOffset());
      PsiCall call = LambdaUtil.treeWalkUp(elementAtCaret);
      assertNotNull(call);
      //cache the type of first argument: if type is calculated by cached session of first (wrong) overload, then applicability check would fail
      //applicability check itself takes into account only child constraints and thus won't see cached elements on top level, thus explicit type calculation
      PsiType type = call.getArgumentList().getExpressions()[1].getType();
      assertNotNull(type);
      JavaResolveResult result = call.resolveMethodGenerics();
      assertInstanceOf(MethodCandidateInfo.class, result);
      assertTrue(((MethodCandidateInfo)result).isApplicable());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadWithVarargsArray(IndexingMode mode) {
    runInMode(mode, () -> {
      doTest2CandidatesWithPreselection();
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testSuperConstructorCalls(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("x.java",
                                """
                                  class A {
                                         public A(String s, int... p) {}
                                     }
                                     class B extends A {
                                         public B() {
                                             super(<caret>"a", 1);
                                         }
                                     }""");
      assertEquals("<b>String s,</b> int... p", myFixture.getParameterInfoAtCaret());
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testCompletionPolicyWithLowerBounds(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("x.java",
                                """
                                  class B {
                                    static <T> T[] foo(T[] args, int l) {
                                      return null;
                                    }
                                    void f(String[] args) {
                                      String[] a = foo(args, args.len<caret>gth);
                                    }
                                  }""");
      assertEquals("String[] args, <b>int l</b>", myFixture.getParameterInfoAtCaret());
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testPreselectionOfCandidatesInNestedMethod(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByFile(info.getTestName(false) + ".java");

      MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
      CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
      PsiExpressionList list = handler.findElementForParameterInfo(context);
      assertNotNull(list);
      Object[] itemsToShow = context.getItemsToShow();
      assertNotNull(itemsToShow);
      assertEquals(3, itemsToShow.length);
      ParameterInfoComponent.createContext(itemsToShow, myFixture.getEditor(), handler, -1);
      MockUpdateParameterInfoContext updateParameterInfoContext = updateParameterInfo(handler, list, itemsToShow);
      assertTrue(updateParameterInfoContext.isUIComponentEnabled(0) ||
                  updateParameterInfoContext.isUIComponentEnabled(1) ||
                  updateParameterInfoContext.isUIComponentEnabled(2));
    });
  }

  private MockUpdateParameterInfoContext doTest2CandidatesWithPreselection() {
    myFixture.configureByFile(info.getTestName(false) + ".java");

    MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
    CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
    PsiExpressionList list = handler.findElementForParameterInfo(context);
    assertNotNull(list);
    Object[] itemsToShow = context.getItemsToShow();
    assertNotNull(itemsToShow);
    assertEquals(2, itemsToShow.length);
    MethodParameterInfoHandler.getMethodFromCandidate(itemsToShow[0]);
    ParameterInfoComponent.createContext(itemsToShow, myFixture.getEditor(), handler, -1);
    MockUpdateParameterInfoContext updateParameterInfoContext = updateParameterInfo(handler, list, itemsToShow);
    assertTrue(updateParameterInfoContext.isUIComponentEnabled(0) || updateParameterInfoContext.isUIComponentEnabled(1));
    return updateParameterInfoContext;
  }

  @NotNull
  private MockUpdateParameterInfoContext updateParameterInfo(MethodParameterInfoHandler handler,
                                                             PsiExpressionList list,
                                                             Object[] itemsToShow) {
    MockUpdateParameterInfoContext updateParameterInfoContext = new MockUpdateParameterInfoContext(myFixture.getEditor(), myFixture.getFile(), itemsToShow);
    updateParameterInfoContext.setParameterOwner(list);
    handler.updateParameterInfo(list, updateParameterInfoContext);
    return updateParameterInfoContext;
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testStopAtAccessibleStaticCorrectCandidate(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByFile(info.getTestName(false) + ".java");

      MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
      CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
      PsiExpressionList list = handler.findElementForParameterInfo(context);
      assertNotNull(list);
      Object[] itemsToShow = context.getItemsToShow();
      assertNotNull(itemsToShow);
      assertEquals(1, itemsToShow.length);
      assertEquals(0, MethodParameterInfoHandler.getMethodFromCandidate(itemsToShow[0]).getParameterList().getParametersCount());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testAfterGenericsInsideCall(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByFile(info.getTestName(false) + ".java");

      MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
      CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
      PsiExpressionList list = handler.findElementForParameterInfo(context);
      assertNotNull(list);
      Object[] itemsToShow = context.getItemsToShow();
      assertNotNull(itemsToShow);
      assertEquals(2, itemsToShow.length);
      updateParameterInfo(handler, list, itemsToShow);
      assertEquals("Class&lt;T&gt; type, <b>boolean tags</b>", renderPresentation(handler, itemsToShow[0], list));
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testNoParams(IndexingMode mode) { runInMode(mode, () -> doTestPresentation("&lt;no parameters&gt;")); }
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testGenericsInsideCall(IndexingMode mode) { runInMode(mode, () -> doTestPresentation("<b>List&lt;String&gt; param</b>")); }
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testGenericsOutsideCall(IndexingMode mode) { runInMode(mode, () -> doTestPresentation("List&lt;String&gt; param")); }
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testIgnoreVarargs(IndexingMode mode) { runInMode(mode, () -> doTestPresentation("Class&lt;T&gt; a, <b>Class&lt;? extends CharSequence&gt;... stopAt</b>")); }

  private void doTestPresentation(String expectedString) {
    myFixture.configureByFile(info.getTestName(false) + ".java");
    assertEquals(expectedString, parameterPresentation());
  }

  private String parameterPresentation() {
    return parameterPresentation(0);
  }

  /// Renders the signature at [lineIndex] for the caret position.
  private String parameterPresentation(int lineIndex) {
    MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
    CreateParameterInfoContext context = createContext();
    PsiExpressionList list = handler.findElementForParameterInfo(context);
    assertNotNull(list);
    Object[] itemsToShow = context.getItemsToShow();
    assertNotNull(itemsToShow);
    updateParameterInfo(handler, list, itemsToShow);
    return renderPresentation(handler, itemsToShow[lineIndex], list);
  }

  /// Renders [item] with the plain markup of [ParameterInfoUIContext#setupSignatureHtmlPresentation], without the colors.
  private static String renderPresentation(MethodParameterInfoHandler handler, Object item, PsiElement owner) {
    MockParameterInfoUIContext<PsiElement> uiContext = new MockParameterInfoUIContext<>(owner);
    uiContext.setUIComponentEnabled(true);
    handler.updateUI((ParameterInfoHandlerWithColoredSyntaxData)item, uiContext);
    return uiContext.getText().replaceAll("</?span[^>]*>", "").replace("&nbsp;", " ");
  }

  private CreateParameterInfoContext createContext() {
    int caretOffset = myFixture.getEditor().getCaretModel().getOffset();
    PsiExpressionList argList = PsiTreeUtil.findElementOfClassAtOffset(myFixture.getFile(), caretOffset, PsiExpressionList.class, false);
    return new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile()) {
      @Override
      public int getParameterListStart() {
        return argList == null ? caretOffset : argList.getTextRange().getStartOffset();
      }
    };
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testAnnotationWithGenerics(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByFile(info.getTestName(false) + ".java");
      info.showParameterInfo();
      // Class<A> does not match Class<List<String[]>>, but only a resolved class can tell it.
      info.checkHintContents(mode == IndexingMode.DUMB_EMPTY_INDEX
                             ? "<html><b>Class&lt;List&lt;String[]&gt;&gt; value</b></html>"
                             : "<html><mismatched><b>Class&lt;List&lt;String[]&gt;&gt; value</b></mismatched></html>");
    });
  }

  @NeedsIndex.SmartMode(reason = "The type check of an attribute value needs the index")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testAnnotationAttributes(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      @interface Info {
                        String name();
                        int count() default 1;
                        @Deprecated String old() default "";
                        Class<? extends Number>[] types() default {};
                      }
                      @Info(count = "x", name = <caret>"a")
                      class C {}""");
      info.showParameterInfo();
      info.checkHintContents(
        "<html><mismatched>int count = 1,</mismatched> <b>String name,</b> <strike>String old</strike> = \"\", " +
        "Class&lt;? extends Number&gt;[] types = {}</html>");
    });
  }

  @NeedsIndex.SmartMode(reason = "The bound check of a type argument needs the index")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testTypeArguments(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      class Box<T extends Number, U> {}
                      class C {
                        Box<String, <caret>Integer> box;
                      }""");
      info.showParameterInfo();
      info.checkHintContents("<html><mismatched>T extends Number,</mismatched> <b>U extends Object</b></html>");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterAnnotation(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.addClass("import java.lang.annotation.*;\n@Documented @Target({ElementType.PARAMETER}) @interface TA { }");
      myFixture.configureByText("a.java", "class C {\n void m(@TA String s) { }\n void t() { m(<caret>\"test\"); }\n}");
      assertEquals(removeAnnotationsIfDumb("<b>@TA String s</b>"), parameterPresentation());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterUndocumentedAnnotation(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.addClass("import java.lang.annotation.*;\n@Target({ElementType.PARAMETER}) @interface TA { }");
      myFixture.configureByText("a.java", "class C {\n void m(@TA String s) { }\n void t() { m(<caret>\"test\"); }\n}");
      assertEquals("<b>String s</b>", parameterPresentation());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterTypeAnnotation(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.addClass("import java.lang.annotation.*;\n@Documented @Target({ElementType.PARAMETER, ElementType.TYPE_USE}) @interface TA { }");
      myFixture.configureByText("a.java", "class C {\n void m(@TA String s) { }\n void t() { m(<caret>\"test\"); }\n}");
      assertEquals(removeAnnotationsIfDumb("<b>@TA String s</b>"), parameterPresentation());
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testInferredParametersInNestedCallsNoOverloads(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("a.java", """
        import java.util.function.Consumer;
        class A {
                interface Context<T> {
                }
                static <A> Context<A> withProvider(Consumer<A> consumer) {
                    return null;
                }
                static <T> Context<T> withContext(Class<T> clazz, Context<T> context) {
                    return null;
                }
                public static void testInference() {
                    withContext(String.class, withProvider(<caret>));
                }
        }""");
      assertEquals("<b>Consumer&lt;String&gt; consumer</b>", parameterPresentation());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterUndocumentedTypeAnnotation(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.addClass("import java.lang.annotation.*;\n@Target({ElementType.PARAMETER, ElementType.TYPE_USE}) @interface TA { }");
      myFixture.configureByText("a.java", "class C {\n void m(@TA String s) { }\n void t() { m(<caret>\"test\"); }\n}");
      assertEquals("<b>String s</b>", parameterPresentation());
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testHighlightMethodJustChosenInCompletion(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText("a.java", "class Foo {" +
                                          "{ bar<caret> }" +
                                          "void bar(boolean a);" +
                                          "void bar(String a);" +
                                          "void bar(int a);" +
                                          "void bar2(int a);" +
                                          "}");
      LookupElement[] elements = myFixture.completeBasic();
      assertEquals("(String a)", LookupElementPresentation.renderElement(elements[1]).getTailText());
      myFixture.getLookup().setCurrentItem(elements[1]);
      myFixture.type('\n');

      assertEquals("<b>boolean a</b>", parameterPresentation(0));
      assertEquals("<b>String a</b>", parameterPresentation(1));
      assertEquals("<b>int a</b>", parameterPresentation(2));

      checkHighlighted(1);
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testHighlightConstructorJustChosenInCompletion(IndexingMode mode) {
    runInMode(mode, () -> {
      Registry.get("java.completion.show.constructors").setValue(true);
      Disposer.register(myFixture.getTestRootDisposable(), () -> Registry.get("java.completion.show.constructors").setValue(false));

      myFixture.addClass("class Bar {" +
                         "Bar(boolean a);" +
                         "Bar(String a);" +
                         "Bar(int a);" +
                         "} " +
                         "class Bar2 {}");
      myFixture.configureByText("a.java", "class Foo {{ new Bar<caret> }}");
      LookupElement[] elements = myFixture.completeBasic();
      assertEquals("(boolean a) default package", LookupElementPresentation.renderElement(elements[2]).getTailText());
      myFixture.getLookup().setCurrentItem(elements[2]);
      myFixture.type('\n');
      myFixture.checkResult("class Foo {{ new Bar(<caret>) }}");

      assertEquals("<b>boolean a</b>", parameterPresentation(0));
      assertEquals("<b>String a</b>", parameterPresentation(1));
      assertEquals("<b>int a</b>", parameterPresentation(2));

      checkHighlighted(0);
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testNoStrikeoutForSingleDeprecatedMethod(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, "class C { void m() { System.runFinalizersOnExit(true<caret>); } }");
      assertEquals("<b>boolean b</b>", parameterPresentation());
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testInferredWithVarargs(IndexingMode mode) {
    runInMode(mode, () -> {
      @Language("JAVA")
      String text =
        "import java.util.*;" +
        "class C { " +
        "  static <T> boolean addAll(Collection<? super T> c, T... elements) {" +
        "    return false;" +
        "  }" +
        "  static void m(Object objects[], List<Object> list) { " +
        "    addAll(/*caret*/list, objects);" +
        "  } " +
        "}";

      EdtTestUtil.runInEdtAndWait(() -> myFixture.configureByText(JavaFileType.INSTANCE, text.replace("/*caret*/", "<caret>")));
      if (!DumbService.isDumb(myFixture.getProject()) || Registry.is("ide.dumb.mode.check.awareness")) {
        List<HighlightInfo> errors = myFixture.doHighlighting(HighlightSeverity.ERROR);
        assertTrue(errors.isEmpty(), () -> errors.toString());
      }
      String presentation = EdtTestUtil.runInEdtAndGet(() -> parameterPresentation());
      assertEquals("<b>Collection&lt;? super Object&gt; c</b>, Object... elements", presentation);
    }, false);
  }

  private void checkHighlighted(int lineIndex) {
    MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
    CreateParameterInfoContext context = createContext();
    PsiExpressionList list = handler.findElementForParameterInfo(context);
    Object[] itemsToShow = context.getItemsToShow();
    assertEquals(itemsToShow[lineIndex], updateParameterInfo(handler, list, itemsToShow).getHighlightedParameter());
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testTypeInvalidationByCompletion(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByFile(info.getTestName(false) + ".java");

      MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
      CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
      PsiExpressionList argList = handler.findElementForParameterInfo(context);
      assertNotNull(argList);
      Object[] items = context.getItemsToShow();
      assertEquals(2, items.length);
      updateParameterInfo(handler, argList, items);

      myFixture.completeBasic();
      myFixture.type('\n');

      assertTrue(argList.isValid());
      // items now contain references to invalid PSI
      updateParameterInfo(handler, argList, items);
      assertEquals(2, context.getItemsToShow().length);

      myFixture.checkResultByFile(info.getTestName(false) + "_after.java");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testHighlightCurrentParameterAfterTypingFirstArgumentOfThree(IndexingMode mode) {
    runInMode(mode, () -> {
      EdtTestUtil.runInEdtAndWait(() -> {
        myFixture.configureByText(JavaFileType.INSTANCE, """
                        class A {
                            void foo() {}
                            void foo(int a, int b, int c) {}
                            {
                                foo(<caret>)
                            }
                        }""");
        info.showParameterInfo();
        info.checkHintContents("""
                            [<html>&lt;no parameters&gt;</html>]
                            -
                            <html><b>int a,</b> int b, int c</html>""");
        info.type("1, ");
      });
      info.waitForAllAsyncStuff();
      EdtTestUtil.runInEdtAndWait(() ->
        info.checkHintContents("""
                            <html><disabled>&lt;no parameters&gt;</disabled></html>
                            -
                            <html>int a, <b>int b,</b> int c</html>"""));
    }, false);
  }

  private String removeAnnotationsIfDumb(String s) {
    return DumbService.isDumb(myFixture.getProject()) ? s.replaceAll("\\s*@\\p{Alnum}* ", "") : s;
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testOverloadIsChangedAfterCompletion(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, "class C { void m() { System.out.pr<caret> } }");
      info.complete("print(int i)");
      info.type("'a");
      info.checkResult("class C { void m() { System.out.print('a<caret>'); } }");
      info.showParameterInfo();
      info.checkHintContents(removeAnnotationsIfDumb(
        """
          <html><mismatched><b>boolean b</b></mismatched></html>
          -
          [<html><b>char c</b></html>]
          -
          <html><b>int i</b></html>
          -
          <html><b>long l</b></html>
          -
          <html><b>float v</b></html>
          -
          <html><b>double v</b></html>
          -
          <html><mismatched><b>char @NotNull [] chars</b></mismatched></html>
          -
          <html><mismatched><b>@Nullable String s</b></mismatched></html>
          -
          <html><b>@Nullable Object o</b></html>"""
      ));
    });
  }

  @NeedsIndex.ForStandardLibrary
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testParameterInfoIsAvailableAtMethodName(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, "class C { void m() { System.ex<caret>it(0); } }");
      info.showParameterInfo();
      info.checkHintContents("<html>int i</html>");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testVarargWithArrayArgument(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      class C {
                        void some(int a) {}
                        void some(String... b) {}
                        void m(String[] c) {
                          some(c<caret>);
                        }
                      }""");
      info.showParameterInfo();
      info.checkHintContents("""
                          <html><mismatched><b>int a</b></mismatched></html>
                          -
                          [<html><b>String... b</b></html>]""");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testMismatchedParameters(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      class C {
                        static void min(int a, int b) {}
                        static void min(long a, long b) {}
                        static void min(float a, float b) {}
                        static void min(double a, double b) {}
                        static void min(String a) {}
                        void m() {
                          min(12, 12f<caret>);
                        }
                      }""");
      info.showParameterInfo();
      info.checkHintContents("""
                          <html>int a, <mismatched><b>int b</b></mismatched></html>
                          -
                          <html>long a, <mismatched><b>long b</b></mismatched></html>
                          -
                          [<html>float a, <b>float b</b></html>]
                          -
                          <html>double a, <b>double b</b></html>
                          -
                          <html><disabled><mismatched>String a</mismatched></disabled></html>""");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testMismatchedVarargs(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      class C {
                        static void log(String format, Object... args) {}
                        static void log(int level, String... args) {}
                        void m() {
                          log("a", 1, <caret>"b");
                        }
                      }""");
      info.showParameterInfo();
      info.checkHintContents("""
                          [<html>String format, <b>Object... args</b></html>]
                          -
                          <html><disabled><mismatched>int level,</mismatched> <mismatched><b>String... args</b></mismatched></disabled></html>""");
    });
  }

  @NeedsIndex.SmartMode(reason = "The inference of the type argument and the qualified class names need the index")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testLambdaArgumentIsNotMismatched(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      class C {
                        interface Task { void run(); }
                        interface Job<T> { T call(); }
                        static void submit(Task task) {}
                        static <T> void submit(Job<T> job) {}
                        static String text() { return ""; }
                        void m() {
                          submit(() -> <caret>text());
                        }
                      }""");
      info.showParameterInfo();
      info.checkHintContents("""
                          <html><b>C.Task task</b></html>
                          -
                          [<html><b>C.Job&lt;String&gt; job</b></html>]""");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testDoNotShowUnrelatedInfoOnTyping(IndexingMode mode) {
    runInMode(mode, () -> {
      EdtTestUtil.runInEdtAndWait(() -> {
        myFixture.configureByText(JavaFileType.INSTANCE, "class C { void m(String a, String b) { String s = <caret>a + b).trim(); } }");
        info.type('(');
      });
      info.waitForAllAsyncStuff();
      EdtTestUtil.runInEdtAndWait(() -> info.checkHintContents(null));
    }, false);
  }

  @NeedsIndex.SmartMode(reason = "MethodParameterInfoHandler.appendModifierList doesn't work in dumb mode")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testInferredAnnotation(IndexingMode mode) {
    runInMode(mode, () -> {
      DataFlowInspectionFixture.setupTypeUseAnnotations("tu", myFixture);
      NullableNotNullManager nnnManager = NullableNotNullManager.getInstance(myFixture.getProject());
      String defaultNotNull = nnnManager.getDefaultNotNull();
      nnnManager.setDefaultNotNull("tu.NotNull");
      try {
        myFixture.configureByText(JavaFileType.INSTANCE, """
                        class X {
                            public static void main(String[] args) {
                                System.out.println(getSomething(<caret>));
                            }
                                          
                            public static String getSomething(Something l) {
                                return l.toString();
                            }
                        }
                        """);
        info.showParameterInfo();
        info.checkHintContents("<html><b>@NotNull Something l</b></html>");
      }
      finally {
        nnnManager.setDefaultNotNull(defaultNotNull);
      }
    });
  }

  @NeedsIndex.SmartMode(reason = "MethodParameterInfoHandler.appendModifierList doesn't work in dumb mode")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testQualifierTypeUse(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(JavaFileType.INSTANCE, """
                      import java.lang.annotation.*;
                      import java.util.Map;
                      class X {
                          void foo(@NotNull Map.Entry p, @NotNull Map m, Map.Entry p1, Map.@NotNull Entry p2) {
                    
                              foo(<caret>);
                          }
                      }
                    
                      @Documented
                      @Target({ElementType.TYPE_USE, ElementType.PARAMETER})
                      @interface NotNull {}
                      """);
      info.showParameterInfo();
      info.checkHintContents("<html><b>@NotNull Map.Entry p,</b> @NotNull Map m, Map.Entry p1, @NotNull Map.Entry p2</html>");
    });
  }

  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testCustomHandlerHighlighterWithEscaping(IndexingMode mode) {
    runInMode(mode, () -> {
      myFixture.configureByText(PlainTextFileType.INSTANCE, " ");

      class CustomHandler implements ParameterInfoHandler<PsiElement, Object>, DumbAware {

        @NotNull
        @Override
        public PsiElement findElementForParameterInfo(@NotNull CreateParameterInfoContext context) {
          context.setItemsToShow(new Object[]{this});
          return context.getFile();
        }

        @Override
        public void showParameterInfo(@NotNull PsiElement element, @NotNull CreateParameterInfoContext context) {
          context.showHint(context.getFile(), context.getOffset(), this);
        }

        @NotNull
        @Override
        public PsiElement findElementForUpdatingParameterInfo(@NotNull UpdateParameterInfoContext context) {
          return context.getFile();
        }

        @Override
        public void updateParameterInfo(@NotNull PsiElement o, @NotNull UpdateParameterInfoContext context) {}

        @Override
        public void updateUI(Object p, @NotNull ParameterInfoUIContext context) {
          context.setupUIComponentPresentation("<ABC>, DEF", 7, 10, true, true, false, context.getDefaultParameterColor());
        }
      }

      LanguageParameterInfo.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, new CustomHandler(), myFixture.getTestRootDisposable());
      info.showParameterInfo();
      info.checkHintContents("<html><strike>&lt;ABC&gt;, <b>DEF</b></strike></html>");
    });
  }

  @NeedsIndex.SmartMode(reason = "Just to test with smart mode")
  @ParameterizedTest(name = "[{0}]")
  @ArgumentsSource(IndexingModeArgumentsProvider.class)
  public void testConstructorCallInsideLambda(IndexingMode mode) {
    runInMode(mode, () -> {
      IdeaTestUtil.withLevel(myFixture.getModule(), LanguageLevel.JDK_21, ()->{
        myFixture.configureByText(JavaFileType.INSTANCE, 
          """
            public class ModuleLauncher {
                interface Func {
                    void invoke();
                }
          
                static void foo(Func f) {
                    f.invoke();
                }
          
                record Test(int x, int y) {
                }
          
                static void main() {
                    foo(() -> {
                        new Test(1,<caret>);
                    });
                }
            }""");

        MethodParameterInfoHandler handler = new MethodParameterInfoHandler();
        CreateParameterInfoContext context = new MockCreateParameterInfoContext(myFixture.getEditor(), myFixture.getFile());
        PsiExpressionList list = handler.findElementForParameterInfo(context);
        assertEquals("(1,)", list.getText());
      });
    });
  }

  /**
   * Runs {@code test} on the EDT in {@code mode}, as the JUnit 3 suite of the indexing modes did.
   * In a dumb mode, the highlighting does not wait for the smart mode, and the index access in {@code test} ignores the dumb mode.
   */
  private void runInMode(IndexingMode mode, Runnable test) {
    runInMode(mode, test, true);
  }

  private void runInMode(IndexingMode mode, Runnable test, boolean writeIntent) {
    EdtTestUtil.runInEdtAndWait(() -> {
      info = parameterInfo.get();
      LightJavaCodeInsightTestFixture fixture = info.getFixture();
      myFixture = JavaIndexingModeCodeInsightTestFixture.Companion.wrapFixture(fixture, mode);
      IndexingMode.ShutdownToken token = EdtTestUtil.runInEdtAndGet(
        () -> mode.setUpTest(fixture.getProject(), fixture.getTestRootDisposable()));
      try {
        if (mode != IndexingMode.SMART) {
          CodeInsightTestFixtureImpl.mustWaitForSmartMode(false, fixture.getTestRootDisposable());
          FileBasedIndex.getInstance().ignoreDumbMode(DumbModeAccessType.RELIABLE_DATA_ONLY, () -> {
            test.run();
            return null;
          });
        }
        else {
          test.run();
        }
      }
      finally {
        EdtTestUtil.runInEdtAndWait(() -> mode.tearDownTest(fixture.getProject(), token));
      }
    }, writeIntent);
  }
}