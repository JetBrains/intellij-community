/*
 * Copyright 2000-2016 JetBrains s.r.o.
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
package com.intellij.codeInsight.daemon.quickFix;

import com.intellij.codeInsight.intention.IntentionAction;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xml.util.CheckTagEmptyBodyInspection;
import com.intellij.xml.util.CollapseTagIntention;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class CollapseTagTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testAvailable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      PsiFile file = myFixture.configureByText(XmlFileType.INSTANCE, "<a>    <caret>   </a>");
      assertTrue(new CollapseTagIntention().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
    });
  }

  @Test
  public void testNotAvailable() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      PsiFile file = myFixture.configureByText(XmlFileType.INSTANCE, "<a>    <caret>   <b/> </a>");
      assertFalse(new CollapseTagIntention().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
    });
  }

  @Test
  public void testAlreadyCollapsed() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      PsiFile file = myFixture.configureByText(XmlFileType.INSTANCE, "<a/>");
      assertFalse(new CollapseTagIntention().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
    });
  }

  @Test
  public void testCollapseInnerTag() {
    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.enableInspections(new CheckTagEmptyBodyInspection());
      PsiFile file = myFixture.configureByText(XmlFileType.INSTANCE, """
        <a>
            <b><caret></b>
        </a>""");
      assertTrue(new CollapseTagIntention().isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
      IntentionAction action = myFixture.findSingleIntention("Collapse");
      assertNotNull(action);
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> action.invoke(myFixture.getProject(), myFixture.getEditor(), file));
      myFixture.checkResult("""
                              <a>
                                  <b/>
                              </a>""");
    });
  }

  @Test
  public void testCollapseAfterUnquotedAttributeValue() {
    doCollapseTest("<input type=text value=1000><caret></input>", "<input type=text value=1000 />");
  }

  @Test
  public void testCollapseAfterQuotedAttributeValue() {
    doCollapseTest("<input type=text value=\"1000\"><caret></input>", "<input type=text value=\"1000\"/>");
  }

  private void doCollapseTest(String text, String expected) {

    EdtTestUtil.runInEdtAndWait(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      PsiFile file = myFixture.configureByText(HtmlFileType.INSTANCE, text);
      CollapseTagIntention action = new CollapseTagIntention();
      assertTrue(action.isAvailable(myFixture.getProject(), myFixture.getEditor(), file));
      WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> action.invoke(myFixture.getProject(), myFixture.getEditor(), file));
      myFixture.checkResult(expected);

    });

  }
}
