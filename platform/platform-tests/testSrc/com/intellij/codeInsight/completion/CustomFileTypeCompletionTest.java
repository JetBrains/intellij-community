/*
 * Copyright 2000-2017 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.codeInsight.completion;

import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.fileTypes.MockLanguageFileType;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.testFramework.TestDataPath;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Maxim.Mossienko
 */
@TestApplication
@TestDataPath("$PROJECT_ROOT/community/platform/platform-tests/testData/codeInsight/completion/customFileType")
public class CustomFileTypeCompletionTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);

  @Test
  public void testKeyWordCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("1.cs");
    myFixture.complete(CompletionType.BASIC);
    myFixture.checkResultByFile("1_after.cs");

    myFixture.configureByFile("2.cs");
    myFixture.complete(CompletionType.BASIC);
    myFixture.checkResultByFile("2_after.cs");
  }

  @Test
  public void testWordCompletion() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("WordCompletion.cs");
    myFixture.complete(CompletionType.BASIC);
    myFixture.assertPreferredCompletionItems(0, "while", "whiwhiwhi");
  }

  @Test
  public void testComment() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile("foo.cs");
    myFixture.complete(CompletionType.BASIC);
    assertThat(myFixture.getLookupElements()).isEmpty();
  }

  @Test
  public void testEmptyFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText("a.cs", "<caret>");
    myFixture.complete(CompletionType.BASIC);
    assertTrue(myFixture.getLookupElementStrings().contains("abstract"));
    assertFalse(myFixture.getLookupElementStrings().contains("x"));
  }

  @Test
  public void testPlainTextSubstitution() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = ReadAction.computeBlocking(() -> PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText("a.xxx", MockLanguageFileType.INSTANCE, "aaa a<caret>", 0, true));
    myFixture.configureFromExistingVirtualFile(file.getViewProvider().getVirtualFile());
    myFixture.complete(CompletionType.BASIC);
    myFixture.checkResult("aaa aaa<caret>");
  }

}