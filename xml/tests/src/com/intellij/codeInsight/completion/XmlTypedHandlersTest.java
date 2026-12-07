/*
 * Copyright 2000-2014 JetBrains s.r.o.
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

import com.intellij.application.options.CodeStyle;
import com.intellij.application.options.editor.WebEditorOptions;
import com.intellij.codeInsight.CodeInsightSettings;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleSettings;
import com.intellij.psi.formatter.xml.HtmlCodeStyleSettings;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;

/**
 * @author Dmitry Avdeev
 */
@TestApplication
public class XmlTypedHandlersTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  private static void runTest(Runnable testRunnable) {
    EdtTestUtil.runInEdtAndWait(() -> CodeInsightSettings.<Void, RuntimeException>runWithTemporarySettings(settings -> {
      testRunnable.run();
      return null;
    }));
  }

  @Test
  public void testClosingTag() {
    runTest(() -> {
      doTest("<foo><<caret>", '/', "<foo></foo>");
    });
  }

  @Test
  public void testValueQuotesWithMultiCarets() {
    runTest(() -> {
      doTest("<foo bar<caret>><foo bar<caret>>", '=', "<foo bar=\"<caret>\"><foo bar=\"<caret>\">");
    });
  }

  @Test
  public void testValueQuotesWithMultiCaretsMultiline() {
    runTest(() -> {
      doTest("<foo bar<caret>\n<foo bar<caret>", '=', "<foo bar=\"<caret>\"\n<foo bar=\"<caret>\"");
    });
  }

  @Test
  public void testValueQuotesWithMultiCaretsWithDifferentContexts() {
    runTest(() -> {
      doTest("<foo bar <caret>><foo bar<caret>>", '=', "<foo bar =<caret>><foo bar=\"<caret>\">");
    });
  }

  @Test
  public void testCloseTagOnSlashWithMultiCarets() {
    runTest(() -> {
      doTest("""
               <bar>
               <foo><<caret>
               <foo><<caret>
               </bar>""", '/', """
               <bar>
                   <foo></foo><caret>
                   <foo></foo><caret>
               </bar>""");
    });
  }

  @Test
  public void testCloseTagOnGtWithMultiCarets() {
    runTest(() -> {
      doTest("""
               <bar>
               <foo<caret>
               <foo<caret>
               </bar>""", '>', """
               <bar>
               <foo><caret></foo>
               <foo><caret></foo>
               </bar>""");
    });
  }

  @Test
  public void testCloseTagOnSlashWithMultiCaretsInDifferentContexts() {
    runTest(() -> {
      doTest("""
               <bar>
               <foo><<caret>
               <fiz><<caret>
               </bar>""", '/', """
               <bar>
                   <foo></foo><caret>
                   <fiz></fiz><caret>
               </bar>""");
    });
  }

  @Test
  public void testCloseTagOnGtWithMultiCaretsInDifferentContexts() {
    runTest(() -> {
      doTest("""
               <bar>
               <foo<caret>
               <fiz<caret>
               </bar>""", '>', """
               <bar>
               <foo><caret></foo>
               <fiz><caret></fiz>
               </bar>""");
    });
  }

  @Test
  public void testGreedyClosing() {
    runTest(() -> {
      doTest("<foo><<caret>foo>", '/', "<foo></foo>");
    });
  }

  @Test
  public void testValueQuotas() {
    runTest(() -> {
      doTest("<foo bar<caret>", '=', "<foo bar=\"<caret>\"");
      WebEditorOptions.getInstance().setInsertQuotesForAttributeValue(false);
      try {
        doTest("<foo bar<caret>", '=', "<foo bar=<caret>");
      }
      finally {
        WebEditorOptions.getInstance().setInsertQuotesForAttributeValue(true);
      }
    });
  }

  @Test
  public void testSingleQuotes() {
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final HtmlCodeStyleSettings settings = getHtmlSettings();
      final CodeStyleSettings.QuoteStyle quote = settings.HTML_QUOTE_STYLE;
      try {
        settings.HTML_QUOTE_STYLE = CodeStyleSettings.QuoteStyle.Single;
        myFixture.configureByText(HtmlFileType.INSTANCE, "<foo bar<caret>");
        myFixture.type('=');
        myFixture.checkResult("<foo bar='<caret>'");
      } finally {
        settings.HTML_QUOTE_STYLE = quote;
      }
    });
  }

  @Test
  public void testNoneQuotes() {
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      final HtmlCodeStyleSettings settings = getHtmlSettings();
      final CodeStyleSettings.QuoteStyle quote = settings.HTML_QUOTE_STYLE;
      try {
        settings.HTML_QUOTE_STYLE = CodeStyleSettings.QuoteStyle.None;
        myFixture.configureByText(HtmlFileType.INSTANCE, "<foo bar<caret>>text");
        myFixture.type('=');
        myFixture.checkResult("<foo bar=<caret>>text");
      } finally {
        settings.HTML_QUOTE_STYLE = quote;
      }
    });
  }

  @Test
  public void testFooBar() {
    runTest(() -> {
      doTest("""
               <foo>
                 <bar<caret></bar>
               </foo>""",
             '>',
             """
               <foo>
                 <bar></bar>
               </foo>""");
    });
  }

  @Test
  public void testWeb13982() {
    runTest(() -> {
      doTest(
        "<a foo=\"1\"\n" +
        "   bar=\"2\"><caret></a>",

        '\n',

        """
          <a foo="1"
             bar="2">
              <caret>
          </a>"""
      );
    });
  }

  @Test
  public void testWeb392() {
    runTest(() -> {
      doTest(
        "<h1>Title</h1>\n" +
        "<p>body text</p><caret>",

        '\n',

        """
          <h1>Title</h1>
          <p>body text</p>
          <caret>"""
      );
    });
  }

  @Test
  public void testPi() {
    runTest(() -> {
      doTest("<<caret>", '?', "<?<caret> ?>");
      doTest("<caret>", '?', "?");
      doTest("<<caret> ?>", '?', "<?<caret> ?>");
    });
  }

  @Test
  public void testAutoindentEndTag() {
    runTest(() -> {
      doTest(
        """
          <div>
              <p>
                  Some text
              </p>
              <<caret>""",

        '/',

        """
          <div>
              <p>
                  Some text
              </p>
          </div><caret>"""
      );
    });
  }

  @Test
  public void testSelectionBraces() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<selection><div></div></selection>",
               '(',
               "(<div></div>)");
    });
  }

  @Test
  public void testSelectionBracesInner() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<div><selection><div></div></selection></div>",
               '(',
               "<div>(<div></div>)</div>");
    });
  }

  @Test
  public void testSelectionBracesStart() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<selection><div></selection></div>",
               '(',
               "(<div>)</div>");
    });
  }

  @Test
  public void testSelectionBracesEnd() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<div><selection></div></selection>",
               '(',
               "<div>(</div>)");
    });
  }

  @Test
  public void testSelectionBracesShort() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<selection><div/></selection>",
               '(',
               "(<div/>)");
    });
  }

  @Test
  public void testSelectionBracesShortInner() {
    runTest(() -> {
        CodeInsightSettings.getInstance().SURROUND_SELECTION_ON_QUOTE_TYPED = true;
        doTest("<div><selection><div/></selection></div>",
               '(',
               "<div>(<div/>)</div>");
    });
  }

  @Test
  public void testTagClosing() {
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText("test.html", "<div><caret></div>");
      myFixture.type("</");
      myFixture.checkResult("<div></></div>");
    });
  }

  @Test
  public void testTagClosing2() {
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText("test.html", "<div><caret></div>");
      myFixture.type("<>aa</");
      myFixture.checkResult("<div><>aa</></div>");
    });
  }

  @Test
  public void testAttributeValueQuoteEatXml(){
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText("test.xml", "<foo attr<caret>><bar attr<caret>></bar></foo>");
      myFixture.type("=\"foo\" a2='");
      myFixture.checkResult("<foo attr=\"foo\" a2=\"'\"><bar attr=\"foo\" a2=\"'\"></bar></foo>");
    });
  }

  @Test
  public void testAttributeValueQuoteEatHtml(){
    runTest(() -> {
      CodeInsightTestFixture myFixture = codeInsightFixture.get();
      myFixture.configureByText("test.html", "<div attr<caret>><div attr<caret>></div></div>");
      myFixture.type("=\"foo\" a2='bar");
      myFixture.checkResult("<div attr=\"foo\" a2=\"bar\"><div attr=\"foo\" a2=\"bar\"></div></div>");
    });
  }

  private void doTest(String text, char c, String result) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByText(XmlFileType.INSTANCE, text);
    myFixture.type(c);
    myFixture.checkResult(result);
  }

  private HtmlCodeStyleSettings getHtmlSettings() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    return CodeStyle.getSettings(myFixture.getProject())
                    .getCustomSettings(HtmlCodeStyleSettings.class);
  }
}
