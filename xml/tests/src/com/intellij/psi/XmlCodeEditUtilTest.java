// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi;

import com.intellij.application.options.CodeStyle;
import com.intellij.ide.highlighter.HtmlFileType;
import com.intellij.ide.highlighter.XHtmlFileType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.project.Project;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.formatter.xml.XmlCodeStyleSettings;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.psi.xml.XmlTagChild;
import com.intellij.psi.xml.XmlText;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.LocalTimeCounter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class XmlCodeEditUtilTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @BeforeEach
  void setUp() {
    CodeStyle.setTemporarySettings(projectFixture.get(), CodeStyle.createTestSettings());
  }

  @AfterEach
  void tearDown() {
    CodeStyle.dropTemporarySettings(projectFixture.get());
  }

  @Test
  public void testXHTML() {
    XmlFile file1 = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText("a.xhtml", XHtmlFileType.INSTANCE,
                          """
                            <a>
                                <b/>










                            </a>"""));

    XmlTag rootTag = ReadAction.computeBlocking(() -> file1.getDocument().getRootTag());
    XmlTag finalRootTag = rootTag;
    WriteCommandAction.runWriteCommandAction(null, () -> finalRootTag.getSubTags()[0].delete());

    ReadAction.runBlocking(() -> assertEquals("""
                   <a>










                   </a>""",
                 file1.getText()));

    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText("a.xhtml", XHtmlFileType.INSTANCE, "<html><body><div>text</div></body></html>"));
    rootTag = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    XmlTag finalRootTag1 = rootTag;
    WriteCommandAction.runWriteCommandAction(null, () -> {
      finalRootTag1.getSubTags()[0].getSubTags()[0].setAttribute("a", "");
    });

    ReadAction.runBlocking(() -> assertEquals("<html><body><div a=\"\">text</div></body></html>", file.getText()));
  }

  @Test
  public void testAddLayoutSubTag() {
    ReadAction.runBlocking(() -> {
      XmlTag tag = XmlElementFactory.getInstance(projectFixture.get())
        .createTagFromText("""
                             <fabrique-element element="wpd" name="Index">
                                 <wpd/>
                             </fabrique-element>""");

      tag.add(tag.createChildTag("layout", "",
                                 """
                                   <?xml version="1.0" encoding="UTF-8"?>
                                   <!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0  Transitional//EN" "http://www.w3.org/TR/xhtml1/DTD/xhtml1-transitional.dtd">
                                   <fabrique:inheritorLayout/>""", false));
    });
  }

  @Test
  public void testAddTag() {
    Project ideaProject = projectFixture.get();
    PsiManager psiManager = PsiManager.getInstance(ideaProject);
    XmlFile fileFromText = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(psiManager.getProject())
      .createFileFromText("sample.xhtml", XHtmlFileType.INSTANCE, "<html><body><p/></body></html>", LocalTimeCounter.currentTime(), true));
    XmlTag htmlTag = ReadAction.computeBlocking(() -> fileFromText.getDocument().getRootTag());
    XmlTag bodyTag = ReadAction.computeBlocking(() -> htmlTag.getSubTags()[0]);
    XmlTag tagP = ReadAction.computeBlocking(() -> bodyTag.getSubTags()[0]);
    //do not remove: to hold the reference
    //noinspection unused
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(ideaProject).getDocument(htmlTag.getContainingFile()));

    execute(() -> CodeStyleManager.getInstance(ideaProject).performActionWithFormatterDisabled((Runnable)() -> {
      try {
        XmlTag childTag = XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<p/>");
        bodyTag.addAfter(childTag, tagP);
      }
      catch (IncorrectOperationException ignored) {
      }
    }));
    ReadAction.runBlocking(() -> assertEquals("<html><body><p/><p/></body></html>", htmlTag.getText()));
  }

  private static void execute(Runnable runnable) {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance()
      .executeCommand(projectFixture.get(), runnable, "", null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)));
  }

  @Test
  public void testKuralenok_DeleteTagKeepingContent() {
    XmlTag aTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a>a <b>123 <z/> ff</b> c</a>"));
    XmlTag bTag = ReadAction.computeBlocking(() -> aTag.findFirstSubTag("b"));

    CodeStyle.getSettings(projectFixture.get()).getCustomSettings(XmlCodeStyleSettings.class).XML_KEEP_WHITESPACES = true;

    ReadAction.runBlocking(() -> {
      XmlTagChild[] valueChildren = bTag.getValue().getChildren();
      aTag.addRangeBefore(valueChildren[0], valueChildren[valueChildren.length - 1], bTag);
    });

    WriteCommandAction.runWriteCommandAction(null, () -> bTag.delete());

    ReadAction.runBlocking(() -> assertEquals("<a>a 123 <z/> ff c</a>", aTag.getText()));
  }

  @Test
  public void testSCR1542() {
    ReadAction.runBlocking(() -> {
      String html = "<html><head /><body><hr /></body>\n</html>";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.html", HtmlFileType.INSTANCE, html);
      XmlTag body = file.getDocument().getRootTag().findFirstSubTag("body");
      XmlTag hr = body.getSubTags()[0];

      XmlText text = XmlElementFactory.getInstance(projectFixture.get()).createDisplayText("p");
      PsiElement element = body.addAfter(text, hr);
      assertEquals(body, element.getParent());
    });
  }

  @Test
  public void testDeleteTable() {
    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.xhtml",
                                                                                        XHtmlFileType.INSTANCE,
                                                                                        """
                                                                                          <html>
                                                                                          <body xmlns:fabrique="https://www.jetbrains.com/schemas/fabrique/page-template"><p>
                                                                                           ujhgjhgjhg<table style="width: 82px; height: 84px"><tr><td>&nbsp;</td><td>&nbsp;</td></tr><tr><td>&nbsp;</td><td>&nbsp;</td></tr></table>
                                                                                           jhgjhgjhgjhgjhg</p>
                                                                                          </body>
                                                                                          </html>"""));
    XmlTag html = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    XmlTag table = ReadAction.computeBlocking(() -> html.findFirstSubTag("body").findFirstSubTag("p").findFirstSubTag("table"));
    ReadAction.runBlocking(() -> assertEquals("table", table.getName()));

    WriteCommandAction.runWriteCommandAction(null, () -> table.delete());

    ReadAction.runBlocking(() -> assertEquals("""
                   <html>
                   <body xmlns:fabrique="https://www.jetbrains.com/schemas/fabrique/page-template"><p>
                    ujhgjhgjhg
                    jhgjhgjhgjhgjhg</p>
                   </body>
                   </html>""", file.getText()));
  }

  @Test
  public void testReplaceTag() {
    String html = """
      <html>
      <head />
      <body xmlns:fabrique="https://www.jetbrains.com/schemas/fabrique/page-template">
          <div style="border: 1px solid green; margin: 2px; padding: 2px;"><p><span style="color: red"><span
                  style="font-size: 15pt">12345678</span></span></p></div>

      </body>
      </html>""";

    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("a.xhtml", XHtmlFileType.INSTANCE, html));
    XmlTag body = ReadAction.computeBlocking(() -> file.getDocument().getRootTag().findFirstSubTag("body"));
    XmlTag span = ReadAction.computeBlocking(() -> body.findFirstSubTag("div").findFirstSubTag("p").findFirstSubTag("span").findFirstSubTag("span"));

    String text = "<span\n        style=\"font-size:15pt\">1234</span>";
    XmlTag[] tag = {ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText(text))};

    WriteCommandAction.runWriteCommandAction(null, () -> {
      tag[0] = (XmlTag)span.replace(tag[0]);
    });
    ReadAction.runBlocking(() -> assertEquals(text, tag[0].getText()));
  }
}
