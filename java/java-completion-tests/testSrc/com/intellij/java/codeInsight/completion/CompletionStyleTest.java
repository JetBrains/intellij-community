// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.java.codeInsight.completion;

import com.intellij.JavaTestUtil;
import com.intellij.application.options.CodeStyle;
import com.intellij.codeInsight.completion.CodeCompletionHandlerBase;
import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.completion.LightCompletionTestFixture;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.lookup.LookupManager;
import com.intellij.codeInsight.lookup.impl.LookupManagerImpl;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.platform.testFramework.junit5.codeInsight.indexing.IndexingModeTemplate;
import com.intellij.pom.java.LanguageLevel;
import com.intellij.psi.codeStyle.CommonCodeStyleSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.NeedsIndex;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestFixture;
import static com.intellij.codeInsight.completion.LightCompletionTestFixtureKt.lightCompletionTestProjectFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaTestDescriptor;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
@IndexingModeTemplate
@TestDataPath("$CONTENT_ROOT/testData")
public class CompletionStyleTest {
  private static final String BASE_PATH = "/codeInsight/completion/style";

  private static final TestFixture<LightJavaProject> projectFixture =
    lightCompletionTestProjectFixture(lightJavaTestDescriptor(LanguageLevel.JDK_1_6));
  private final TestFixture<LightCompletionTestFixture> completion =
    lightCompletionTestFixture(projectFixture, JavaTestUtil.getJavaTestDataPath());

  @NeedsIndex.Full
  @Test
  public void testGenericParametersReplace() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before1.java");
    performSmartCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 2);
    completion.get().checkResultByFile(path + "/after1.java");
  }

  @NeedsIndex.ForStandardLibrary(reason = "String class should be resolved")
  @Test
  public void testIDEADEV5935() {
    completion.get().configureFromFileText("A.java",
                          """
                            public class A {
                              public static void foo(String param1, String param2) {
                              }

                              public static void main(String[] args) {
                                String param1 = args[0];
                                String param2 = args[1];
                                foo(<caret>);
                              }
                            }"""
    );
    performSmartCompletion();
    select(Lookup.NORMAL_SELECT_CHAR, getSelected());
    completion.get().checkResultByText(
      """
        public class A {
          public static void foo(String param1, String param2) {
          }

          public static void main(String[] args) {
            String param1 = args[0];
            String param2 = args[1];
            foo(param1, <caret>);
          }
        }"""
    );
  }

  @Test
  public void testIDEADEV2878() {
    completion.get().configureFromFileText(
      "A.java",
      """
        class Bar<T> {}
        class Foo {
        public void createFoo(Bar<?> <caret>)
        }""");
    performNormalCompletion();
    completion.get().checkResultByText(
      """
        class Bar<T> {}
        class Foo {
        public void createFoo(Bar<?> bar<caret>)
        }""");
  }

  @Test
  public void testMethodsParametersStyle1() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before3.java");
    performSmartCompletion();
    completion.get().checkResultByFile(path + "/after3.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodsParametersStyle2() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before4.java");
    performSmartCompletion();
    completion.get().checkResultByFile(path + "/after4.java");
  }

  @Test
  public void testKeywordsReplace() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before6.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after6.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testLocalVariablePreselect() {

    completion.get().configureFromTestDataFile(BASE_PATH + "/before5.java");
    performSmartCompletion();
    assertEquals("xxxx", getSelected().getLookupString());
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodCompletionInsideInlineTags() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before7.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 1);
    completion.get().checkResultByFile(path + "/after7.java");
  }

  @Test
  public void testConstantsCompletion1() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before8.java");
    performSmartCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after8.java");
  }

  @Test
  public void testConstantsCompletion2() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before9.java");
    performSmartCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after9.java");
  }

  @Test
  public void testConstantsCompletion3() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before10.java");
    performSmartCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after10.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testCaretPositionAfterCompletion1() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before11.java");
    performNormalCompletion();
    select(Lookup.NORMAL_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after11.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testCaretPositionAfterCompletion2() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before12.java");
    performSmartCompletion();
    select(Lookup.NORMAL_SELECT_CHAR, 0);
    completion.get().checkResultByFile(path + "/after12.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testParensReuse() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before13.java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/after13.java");
  }

  @Test
  public void testParensInSynchronized() {
    CommonCodeStyleSettings styleSettings = getCodeStyleSettings();
    styleSettings.SPACE_BEFORE_SYNCHRONIZED_PARENTHESES = false;
    styleSettings.SPACE_WITHIN_SYNCHRONIZED_PARENTHESES = true;
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before22.java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/after22.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodReplacementReuseParens1() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before15.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after15.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodReplacementReuseParens2() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before16.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after16.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodReplacementReuseParens3() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before17.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after17.java");
  }

  @Test
  public void testCastAfterNew1() {
    final String path = BASE_PATH;

    completion.get().configureFromTestDataFile(path + "/before21.java");
    performSmartCompletion();
    completion.get().checkResultByFile(path + "/after21.java");
  }

  @Test
  public void testCastParensStyle1() {
    final String path = BASE_PATH;

    getCodeStyleSettings().SPACE_WITHIN_CAST_PARENTHESES = true;
    getCodeStyleSettings().SPACE_AFTER_TYPE_CAST = false;
    completion.get().configureFromTestDataFile(path + "/before31.java");
    performSmartCompletion();
    completion.get().checkResultByFile(path + "/after31.java");
  }

  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodParensStyle2() {
    final String path = BASE_PATH;
    CommonCodeStyleSettings styleSettings = getCodeStyleSettings();
    final boolean space_before_method_call_parentheses = styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES;
    styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES = true;
    completion.get().configureFromTestDataFile(path + "/before32.java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/after32.java");
    styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES = space_before_method_call_parentheses;
  }

  private CommonCodeStyleSettings getCodeStyleSettings() {
    return CodeStyle.getSettings(completion.get().getProject()).getCommonSettings(JavaLanguage.INSTANCE);
  }


  @NeedsIndex.ForStandardLibrary
  @Test
  public void testMethodParensStyle3() {
    final String path = BASE_PATH;
    CommonCodeStyleSettings styleSettings = getCodeStyleSettings();
    final boolean space_before_method_call_parentheses = styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES;
    final boolean space_within_method_call_parentheses = styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES;

    styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES = true;
    styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES = true;
    completion.get().configureFromTestDataFile(path + "/before32.java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/after32-a.java");
    styleSettings.SPACE_BEFORE_METHOD_CALL_PARENTHESES = space_before_method_call_parentheses;
    styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES = space_within_method_call_parentheses;
  }

  @Test
  public void testSpaceWithinNonEmptyCallParens() {
    final String path = BASE_PATH;
    CommonCodeStyleSettings styleSettings = getCodeStyleSettings();
    final boolean space_within_method_call_parentheses = styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES;

    styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES = true;
    completion.get().configureFromTestDataFile(path + "/" + completion.get().getTestName(false) + ".java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/" + completion.get().getTestName(false) + "-out.java");
    styleSettings.SPACE_WITHIN_METHOD_CALL_PARENTHESES = space_within_method_call_parentheses;
  }

  /*public void testClassNameCompletion1() throws Exception{
    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/before34.java");
    performClassNameCompletion();
    select('<', getSelected());
    completion.get().checkResultByFile(path + "/after34.java");
  } */

  @Test
  public void testStaticsCompletion1() {
    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/before33.java");
    performSmartCompletion();
    select(Lookup.NORMAL_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after33.java");
  }

  @Test
  public void testStaticsCompletion2() {
    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/before39.java");
    performSmartCompletion();
    select(Lookup.NORMAL_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after39.java");
  }

  @Test
  public void testJavaDocLinkCompletion1() {
    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/before36.java");
    performNormalCompletion();
    select(Lookup.REPLACE_SELECT_CHAR, getSelected());
    completion.get().checkResultByFile(path + "/after36.java");
  }


  @Test
  public void testGetterNameInInterface() {
    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/before38.java");
    performNormalCompletion();
    completion.get().checkResultByFile(path + "/after38.java");
  }

  private void performSmartCompletion(){
    LightCompletionTestFixture fixture = completion.get();
    fixture.getFixture().runInCommand(
      () -> new CodeCompletionHandlerBase(CompletionType.SMART).invokeCompletion(fixture.getProject(), fixture.getEditor()));
  }

  private void performNormalCompletion(){
    LightCompletionTestFixture fixture = completion.get();
    fixture.getFixture().runInCommand(
      () -> new CodeCompletionHandlerBase(CompletionType.BASIC).invokeCompletion(fixture.getProject(), fixture.getEditor()));
  }

  private void select(char completionChar, int index){
    LightCompletionTestFixture fixture = completion.get();
    fixture.getFixture().runInCommand(
      () -> ((LookupManagerImpl)LookupManager.getInstance(fixture.getProject())).forceSelection(completionChar, index));
  }

  private void select(char completionChar, LookupElement item){
    LightCompletionTestFixture fixture = completion.get();
    fixture.getFixture().runInCommand(
      () -> ((LookupManagerImpl)LookupManager.getInstance(fixture.getProject())).forceSelection(completionChar, item));
  }

  private LookupElement getSelected(){
    return EdtTestUtil.runInEdtAndGet(() -> LookupManager.getInstance(completion.get().getProject()).getActiveLookup().getCurrentItem());
  }

  @NeedsIndex.SmartMode(reason = "For now ConstructorInsertHandler.createOverrideRunnable doesn't work in dumb mode")
  @Test
  public void testAfterNew15() {
    completion.get().setLanguageLevel(LanguageLevel.JDK_1_5);

    final String path = BASE_PATH;
    completion.get().configureFromTestDataFile(path + "/AfterNew15.java");
    performSmartCompletion();
    select('\n', getSelected());
    EdtTestUtil.runInEdtAndWait(() -> NonBlockingReadActionImpl.waitForAsyncTaskCompletion());
    completion.get().checkResultByFile(path + "/AfterNew15-out.java");
  }

}
