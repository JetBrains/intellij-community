// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package org.jetbrains.yaml.search;

import com.intellij.ide.actions.searcheverywhere.ContributorSearchResult;
import com.intellij.mock.MockProgressIndicator;
import com.intellij.openapi.application.ex.PathManagerEx;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.yaml.YAMLUtil;
import org.jetbrains.yaml.navigation.YAMLKeyNavigationItem;
import org.jetbrains.yaml.navigation.YAMLKeysSearchEverywhereContributor;
import org.jetbrains.yaml.psi.YAMLPsiElement;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class YAMLSearchEverywhereTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @BeforeEach
  void setUp() {
    codeInsightFixture.get().setTestDataPath(getTestDataPath());
  }

  private static String getTestDataPath() {
    return PathManagerEx.getCommunityHomePath() + "/plugins/yaml/backend/testData/org/jetbrains/yaml/search/data/";
  }

  @Test
  public void testSearch() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("test.yml");
    List<String> requests = FileUtil.loadLines(getTestDataPath() + "requests.txt");
    YAMLKeysSearchEverywhereContributor contributor = new YAMLKeysSearchEverywhereContributor(myFixture.getProject());

    String searchResults = collectSearchResults(requests, contributor);
    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + "result.txt", searchResults);
  }

  @Test
  public void testDumbMode() throws IOException {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("test.yml");
    List<String> requests = FileUtil.loadLines(getTestDataPath() + "requests.txt");
    YAMLKeysSearchEverywhereContributor contributor = new YAMLKeysSearchEverywhereContributor(myFixture.getProject());

    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
      String searchResults = collectSearchResults(requests, contributor);

      StringBuilder builder = new StringBuilder();
      for (String request : requests) {
        addRequestToResult(builder, request);
      }
      assertEquals(StringUtil.convertLineSeparators(builder.toString().trim()), StringUtil.convertLineSeparators(searchResults.trim()));
    });
  }

  @NotNull
  private String collectSearchResults(@NotNull List<String> requests, @NotNull YAMLKeysSearchEverywhereContributor contributor) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    StringBuilder builder = new StringBuilder();
    for (String request : requests) {
      addRequestToResult(builder, request);
      ContributorSearchResult<YAMLKeyNavigationItem> result = contributor.search(request, new MockProgressIndicator(), 15);
      ContributorSearchResult<YAMLKeyNavigationItem> result2 = contributor.search(request, new MockProgressIndicator(), 15);
      assertEquals(result2.getItems(), result.getItems());
      for (YAMLKeyNavigationItem item : result.getItems()) {
        String fullName = EdtTestUtil.runInEdtAndGet(() -> {
          item.navigate(true);
          PsiElement element = myFixture.getElementAtCaret();
          assert(element instanceof YAMLPsiElement);

          return YAMLUtil.getConfigFullName((YAMLPsiElement)element);
        });
        builder.append(fullName);
        builder.append('\n');
      }
    }
    return builder.toString();
  }

  private static void addRequestToResult(@NotNull StringBuilder builder, @NotNull String request) {
    builder.append("--- ");
    builder.append(request);
    builder.append(" ---\n");
  }
}
