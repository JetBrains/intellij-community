// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.compiler.CompilerReferenceService;
import com.intellij.compiler.chainsSearch.ChainRelevance;
import com.intellij.compiler.chainsSearch.ChainSearchMagicConstants;
import com.intellij.compiler.chainsSearch.completion.MethodChainCompletionContributor;
import com.intellij.compiler.chainsSearch.completion.lookup.JavaRelevantChainLookupElement;
import com.intellij.openapi.project.Project;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.IdeaTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.SkipSlowTestLocally;
import com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixture;
import com.intellij.testFramework.fixtures.JavaCodeInsightTestFixture;
import com.intellij.testFramework.junit5.RegistryKey;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.SmartList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;

import java.util.List;

import static com.intellij.testFramework.fixtures.CompilerAwareCodeInsightFixtureKt.compilerAwareCodeInsightFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

@SkipSlowTestLocally
@TestApplication
@IndexingModeTemplate
@RegistryKey(key = MethodChainCompletionContributor.REGISTRY_KEY, value = "true")
@NeedsIndex.Full
public class MethodChainsCompletionTest {
  private final static String TEST_INDEX_FILE_NAME = "TestIndex.java";
  private final static String TEST_COMPLETION_FILE_NAME = "TestCompletion.java";
  private final static String BEFORE_COMPLETION_FILE = "BeforeCompletion.java";
  private final static String AFTER_COMPLETION_FILE = "AfterCompletion.java";
  private final TestFixture<CompilerAwareCodeInsightFixture> compiler =
    compilerAwareCodeInsightFixture(JavaTestUtil.getJavaTestDataPath() + "/codeInsight/completion/methodChains/");
  private boolean myDefaultAutoCompleteOnCodeCompletion;
  private String testName;

  @BeforeEach
  void setUp(TestInfo testInfo) {
    testName = testInfo.getTestMethod().orElseThrow().getName();
    compiler.get().installCompiler();
    myDefaultAutoCompleteOnCodeCompletion = CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_CODE_COMPLETION;
    CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_SMART_TYPE_COMPLETION = false;
    Project project = compiler.get().getFixture().getProject();
    IdeaTestUtil.setProjectLanguageLevel(project, LanguageLevel.JDK_1_8);
    CompilerReferenceService.getInstanceIfEnabled(project);
  }

  @AfterEach
  void tearDown() {
    CodeInsightSettings.getInstance().AUTOCOMPLETE_ON_SMART_TYPE_COMPLETION = myDefaultAutoCompleteOnCodeCompletion;
  }

  @Test
  public void testOneRelevantMethod() {
    assertAdvisorLookupElementEquals("e.getProject", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  public void testCyclingMethodsNotShowed() {
    assertThat(doCompletion()).isEmpty();
  }

  @Test
  public void testStaticMethod() {
    List<JavaRelevantChainLookupElement> elements = doCompletion();
    assertThat(elements).hasSize(2);
    assertAdvisorLookupElementEquals("getInstance", 0, 1, 0, elements.get(0));
  }

  @Test
  public void testStaticMethodAndMethod() {
    List<JavaRelevantChainLookupElement> elements = doCompletion();
    assertEquals(2, elements.size(), String.valueOf(elements));
    assertAdvisorLookupElementEquals("findClass", 1, 1, 0, elements.get(1));
    assertAdvisorLookupElementEquals("m.getContainingClass", 0, 1, 0, elements.get(0));
  }

  @Test
  public void testOneChainContainsOther() {
    assertAdvisorLookupElementEquals("p.getBaseDir", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testOneChainContainsOther2() {
    assertLookupElementStringEquals(assertThat(doCompletion()).singleElement().actual(), "psiElement.getManager");
  }

  @Test
  public void testTwoVariablesWithOneTypeOrSuperType() {
    assertAdvisorLookupElementEquals("c.getProject", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  public void testSuperClassMethodsCallings() {
    assertAdvisorLookupElementEquals("m.getProject", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  public void testMethodsWithParametersInContext() {
    assertAdvisorLookupElementEquals("getInstance().findFile().findElementAt", 1, 3, 0, doCompletion().get(0));
  }

  @Test
  public void testChainsWithIndependentCallings() {
    assertThat(doCompletion()).hasSize(2);
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testMethodReturnsSubclassOfTargetClassShowed2() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testResultsForSuperClassesShowed() {
    // if no other elements found we search by super classes
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testInnerClasses() {
    assertAdvisorLookupElementEquals("j.getEntry", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  public void testMethodsWithSameName() {
    assertAdvisorLookupElementEquals("f.createType", 1, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  public void testBigrams2() {
    List<JavaRelevantChainLookupElement> collection = doCompletion();
    assertAdvisorLookupElementEquals("e.getContainingFile().getVirtualFile", 0, 2, 0, assertThat(collection).singleElement().actual());
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testBigrams3() {
    List<JavaRelevantChainLookupElement> elements = doCompletion();
    assertThat(elements).hasSize(1);
    assertAdvisorLookupElementEquals("getInstance().findFile", 2, 2, 0, elements.get(0));
  }

  @Test
  public void testMethodWithNoQualifiedVariableInContext() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  public void testMethodIsNotRelevantForField() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  public void testNotRelevantMethodsFilteredInResult() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  public void testGetterInContext() {
    assertAdvisorLookupElementEquals("getMyElement().getProject", 0, 1, 0, assertThat(doCompletion()).singleElement().actual());
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testMethodParameterCompletion() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  public void testNoWayToObtainVariableExplicitly() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testCyclingInstancesObtaining() {
    assertThat(doCompletion()).isEmpty();
  }

  @Test
  public void testCyclingInstancesObtaining2() {
    assertThat(doCompletion()).hasSize(1);
  }

  @Test
  public void testMethodsWithSameNameWithoutSameParent() {
    assertThat(doCompletion()).hasSize(2);
  }

  @Test
  @Disabled("The method chain search does not give the expected chains")
  public void testResultQualifierNotSameWithTarget() {
    assertThat(doCompletion()).isEmpty();
  }

  @Test
  public void testPreferGetterToMethodChain() {
    compileAndComplete();
    compiler.get().getFixture().assertPreferredCompletionItems(0, "getEditor", "getInstance().getEditor");
  }

  @Test
  public void testResultOrdering() {
    List<JavaRelevantChainLookupElement> lookupElements = doCompletion();
    assertThat(lookupElements).hasSize(4);
    assertLookupElementStringEquals(lookupElements.get(0), "f.createFileFromText");
    assertLookupElementStringEquals(lookupElements.get(1), "getInstance().getPsiFile");
    assertLookupElementStringEquals(lookupElements.get(2), "getInstance().findFile");
    assertLookupElementStringEquals(lookupElements.get(3), "psiClass.getContainingClass");
  }

  @Test
  public void testResultRelevance() {
    List<JavaRelevantChainLookupElement> javaRelevantChainLookupElements = doCompletion();
    assertThat(javaRelevantChainLookupElements).hasSize(1);
    //assertEquals("e.getContainingClass", weightableChainLookupElements.get(0).getLookupString());
    assertEquals("getInstance().findClass", javaRelevantChainLookupElements.get(0).getLookupString());
  }

  @Test
  public void testResultRelevance3() {
    List<JavaRelevantChainLookupElement> javaRelevantChainLookupElements = doCompletion();
    assertThat(javaRelevantChainLookupElements).hasSize(2);
    assertEquals("e.getProject1", javaRelevantChainLookupElements.get(0).getLookupString());
    assertEquals("psiManager.getProject", javaRelevantChainLookupElements.get(1).getLookupString());
  }

  @Test
  public void testRenderingVariableInContextAndNotInContext() {
    doTestRendering();
  }

  @Test
  public void testRenderingStaticMethods() {
    doTestRendering();
  }

  @Test
  public void testRenderingIntroduceVariable() {
    doTestRendering();
  }

  @Test
  public void testMethodQualifierClass() {
    doTestRendering();
  }

  @Test
  public void testArray() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("c.getMethods", element.getLookupString());
  }

  @Test
  public void testCollection() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("c.getMethods", element.getLookupString());
  }

  @Test
  public void testReturnStatement() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("f.createClass", element.getLookupString());
  }

  @Test
  public void testMethodCallInFieldInitializer() {
    doTestRendering();
  }

  @Test
  public void testDoNotSuggestUninitializedVariable() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("psiElement.getProject", element.getLookupString());
  }

  @Test
  public void testChainWithCastOnContextVariable() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("(EditorEx)editor.getMarkupModel", element.toString());
  }

  @Test
  public void testChainWithCastOnVariableOutsideContext() {
    assertThat(doCompletion()).isEmpty();
  }

  @Test
  public void testChainWithCastOnStaticMethod() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("(InspectionManagerEx)getInstance().createContext", element.toString());
  }

  @Test
  public void testChainEndedWithCast() {
    JavaRelevantChainLookupElement element = assertThat(doCompletion()).singleElement().actual();
    assertEquals("(InspectionManagerEx)getInstance", element.toString());
  }

  @Test
  public void testLongChainWithCast() {
    assertEquals(4, ChainSearchMagicConstants.MAX_CHAIN_SIZE, "the test should be modified when MAX_CHAIN_SIZE is changed");
    assertEquals("a.getB().getC().getD", assertThat(doCompletion()).singleElement().actual().toString());
  }

  public void assertAdvisorLookupElementEquals(String lookupText,
                                               int unreachableParametersCount,
                                               int chainSize,
                                               int parameterInContext,
                                               JavaRelevantChainLookupElement actualLookupElement) {
    assertLookupElementStringEquals(actualLookupElement, lookupText);
    assertChainRelevanceEquals(actualLookupElement.getChainRelevance(), chainSize, parameterInContext, unreachableParametersCount);
  }

  private static void assertLookupElementStringEquals(LookupElement lookupElement, String lookupText) {
    assertEquals(lookupText, lookupElement.getLookupString());
  }

  private static void assertChainRelevanceEquals(ChainRelevance chainRelevance,
                                                 int chainSize,
                                                 int parametersInContext,
                                                 int unreachableParametersCount) {
    assertEquals(chainSize, chainRelevance.getChainSize());
    assertEquals(unreachableParametersCount, chainRelevance.getUnreachableParameterCount());
    assertEquals(parametersInContext, chainRelevance.getParametersInContext());
  }

  private void doTestRendering() {
    compiler.get().compileAndIndexData(TEST_INDEX_FILE_NAME);
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles(getBeforeCompletionFilePath());
    EdtTestUtil.runInEdtAndWait(() -> {
      for (LookupElement element : myFixture.complete(CompletionType.SMART)) {
        if (element instanceof JavaRelevantChainLookupElement) {
          myFixture.getLookup().setCurrentItem(element);
          myFixture.finishLookup(Lookup.AUTO_INSERT_SELECT_CHAR);
          myFixture.checkResultByFile(getAfterCompletionFilePath());
          return;
        }
      }
      fail("relevant method chain isn't found");
    });
  }

  private List<JavaRelevantChainLookupElement> doCompletion() {
    LookupElement[] allLookupElements = compileAndComplete();
    List<JavaRelevantChainLookupElement> targetLookupElements = new SmartList<>();
    for (LookupElement lookupElement : allLookupElements) {
      if (lookupElement instanceof JavaRelevantChainLookupElement) {
        targetLookupElements.add((JavaRelevantChainLookupElement)lookupElement);
      }
    }
    return targetLookupElements;
  }

  private LookupElement[] compileAndComplete() {
    compiler.get().compileAndIndexData(TEST_INDEX_FILE_NAME);
    JavaCodeInsightTestFixture myFixture = compiler.get().getFixture();
    myFixture.configureByFiles(getTestCompletionFilePath());
    LookupElement[] lookupElements = myFixture.complete(CompletionType.SMART);
    return lookupElements == null ? LookupElement.EMPTY_ARRAY : lookupElements;
  }

  private String getTestCompletionFilePath() {
    return testName + "/" + TEST_COMPLETION_FILE_NAME;
  }

  private String getBeforeCompletionFilePath() {
    return testName + "/" + BEFORE_COMPLETION_FILE;
  }

  private String getAfterCompletionFilePath() {
    return testName + "/" + AFTER_COMPLETION_FILE;
  }
}
