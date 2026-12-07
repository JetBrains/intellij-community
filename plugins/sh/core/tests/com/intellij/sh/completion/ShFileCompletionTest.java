// Copyright 2000-2019 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.sh.completion;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.lookup.Lookup;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.CaretModel;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.SystemInfo;
import com.intellij.openapi.util.io.FileUtilRt;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.sh.ShStringUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.EnvironmentUtil;
import com.intellij.util.SystemProperties;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@TestApplication
public class ShFileCompletionTest {
  private static final String FOLDER_NAME = "example";
  private static final String FIRST_FILE_NAME = "simple1.txt";
  private static final String SECOND_FILE_NAME = "simple2.txt";
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);
  @TempDir
  File myTempDirectory;

  @Test
  public void testSimple() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    assertTrue(new File(myTempDirectory, FIRST_FILE_NAME).createNewFile());
    assertTrue(new File(myTempDirectory, SECOND_FILE_NAME).createNewFile());

    String path = myTempDirectory.getCanonicalPath();
    myFixture.configureByText("a.sh", path + "/<caret>");
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FIRST_FILE_NAME, SECOND_FILE_NAME);
  }

  @Test
  public void testFolderCompletion() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    File folder = new File(myTempDirectory, FOLDER_NAME);
    assertTrue(folder.mkdir());
    assertTrue(new File(folder, FIRST_FILE_NAME).createNewFile());
    assertTrue(new File(folder, SECOND_FILE_NAME).createNewFile());

    String path = myTempDirectory.getCanonicalPath();
    myFixture.configureByText("a.sh", path + "/<caret>");
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FOLDER_NAME);

    myFixture.type(Lookup.NORMAL_SELECT_CHAR);
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FIRST_FILE_NAME, SECOND_FILE_NAME);
  }

  @Test
  public void testFileNameEncoding() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    String folderName = " '\"#$=,[]!<>|;{}()*?^&`";
    assertTrue(new File(myTempDirectory, folderName).mkdir());

    String path = myTempDirectory.getCanonicalPath();
    myFixture.configureByText("a.sh", path + "/<caret>");
    String quotedName = ShStringUtil.quote(folderName);
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, quotedName);

    myFixture.type(Lookup.NORMAL_SELECT_CHAR);
    assertEquals(path + "/" + quotedName + "/", ReadAction.computeBlocking(() -> myFixture.getFile().getText()));
  }

  @Test
  public void testHomeDirCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    myFixture.configureByText("a.sh", "~/<caret>");

    LookupElement[] lookupElements = myFixture.completeBasic();
    assertNotNull(lookupElements);
  }

  @Test
  public void testEnvVariablesCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    String envVar = "HOME";
    assumeTrue(System.getenv(envVar) != null);
    // Bazel can set user.home to a temporary directory while HOME still points to the real home.
    // Override HOME only in EnvironmentUtil so $HOME and ~ completion use the same directory.
    // The test restores the original environment during teardown. System.getenv() remains unchanged.
    var originalEnvironment = EnvironmentUtil.getEnvironmentMap();
    var testEnvironment = new HashMap<>(originalEnvironment);
    testEnvironment.put(envVar, SystemProperties.getUserHome());
    var environment = Map.copyOf(testEnvironment);
    Disposer.register(myFixture.getTestRootDisposable(), () -> EnvironmentUtil.setEnvironmentLoader(() -> originalEnvironment));
    EnvironmentUtil.setEnvironmentLoader(() -> environment);

    myFixture.configureByText("a.sh", "/<caret>");
    LookupElement[] rootLookupElements = myFixture.completeBasic();

    myFixture.configureByText("a.sh", "\"Text example $" + envVar + "\"/<caret>");
    LookupElement[] quotedWithWhitespaceLookupElements = myFixture.completeBasic();
    assertThat(quotedWithWhitespaceLookupElements).containsExactlyInAnyOrder(rootLookupElements);

    myFixture.configureByText("a.sh", "\"$" + envVar + "\"/<caret>");
    LookupElement[] quotedEnvVarLookupElements = myFixture.completeBasic();

    myFixture.configureByText("a.sh", "$" + envVar + "/<caret>");
    LookupElement[] envVarLookupElements = myFixture.completeBasic();
    assertThat(envVarLookupElements).containsExactlyInAnyOrder(quotedEnvVarLookupElements);

    myFixture.configureByText("a.sh", "~/<caret>");
    LookupElement[] homeDirLookupElements = myFixture.completeBasic();

    assertThat(homeDirLookupElements).containsExactlyInAnyOrder(envVarLookupElements);
  }

  @Test
  public void testCompletionWithPrefixMatch() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    assertTrue(new File(myTempDirectory, FIRST_FILE_NAME).createNewFile());
    assertTrue(new File(myTempDirectory, SECOND_FILE_NAME).createNewFile());

    String path = myTempDirectory.getCanonicalPath();
    myFixture.configureByText("a.sh", path + "/<caret>");
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FIRST_FILE_NAME, SECOND_FILE_NAME);

    myFixture.type(Lookup.NORMAL_SELECT_CHAR);
    assertNull(myFixture.completeBasic());

    //To check prefix match caret should be here simple<caret>1.txt
    CaretModel caret = myFixture.getEditor().getCaretModel();
    EdtTestUtil.runInEdtAndWait(() -> caret.moveToOffset(caret.getOffset() - FileUtilRt.getExtension(FIRST_FILE_NAME).length() - 2));

    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FIRST_FILE_NAME, SECOND_FILE_NAME);
  }

  @Test
  public void testReplacement() throws Exception {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    if (SystemInfo.isWindows) return; // "Tests shouldn't run on Windows OS",
    assertTrue(new File(myTempDirectory, FOLDER_NAME).mkdir());
    assertTrue(new File(myTempDirectory, FIRST_FILE_NAME).createNewFile());
    assertTrue(new File(myTempDirectory, SECOND_FILE_NAME).createNewFile());

    String path = myTempDirectory.getCanonicalPath();
    myFixture.configureByText("a.sh", path + "/<caret>");
    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FOLDER_NAME, FIRST_FILE_NAME, SECOND_FILE_NAME);

    myFixture.type(Lookup.NORMAL_SELECT_CHAR);
    CaretModel caret = myFixture.getEditor().getCaretModel();
    EdtTestUtil.runInEdtAndWait(() -> caret.moveToOffset(caret.getOffset() - FOLDER_NAME.length() - 1));

    doTestVariantsInner(CompletionType.BASIC, 1, CheckType.EQUALS, FOLDER_NAME, FIRST_FILE_NAME, SECOND_FILE_NAME);

    myFixture.type(FIRST_FILE_NAME.charAt(0));
    myFixture.type(Lookup.REPLACE_SELECT_CHAR);
    assertEquals(path + "/" + FIRST_FILE_NAME + "/", ReadAction.computeBlocking(() -> myFixture.getFile().getText()));
  }

  private void doTestVariantsInner(@NotNull CompletionType type, int count, CheckType checkType, String... variants) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.complete(type, count);
    LookupElement[] elements = myFixture.getLookupElements();
    List<String> stringList = elements == null
        ? null
        : ContainerUtil.map(elements, ShFileCompletionTest::getLookupString);

    assertNotNull(stringList, "\nPossibly the single variant has been completed.\nFile after:\n" + ReadAction.computeBlocking(() -> myFixture
        .getFile().getText()));
    Collection<String> varList = new ArrayList<>(List.of(variants));
    if (checkType == CheckType.ORDERED_EQUALS) {
      assertThat(stringList).containsExactly(variants);
    }
    else if (checkType == CheckType.EQUALS) {
      assertThat(stringList).containsExactlyInAnyOrder(variants);
    }
    else if (checkType == CheckType.INCLUDES) {
      varList.removeAll(stringList);
      assertTrue(varList.isEmpty(), "Missing variants: " + varList);
    }
    else if (checkType == CheckType.EXCLUDES) {
      varList.retainAll(stringList);
      assertTrue(varList.isEmpty(), "Unexpected variants: " + varList);
    }
  }

  private enum CheckType {EQUALS, EXCLUDES, INCLUDES, ORDERED_EQUALS}

  private static String getLookupString(@NotNull LookupElement e) {
    return StringUtil.defaultIfEmpty(e.getLookupString(),
        e.getAllLookupStrings().stream().filter(s -> !s.isEmpty()).collect(Collectors.joining(", ")));
  }
}
