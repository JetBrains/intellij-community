/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.codeInsight;

import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.CommandProcessor;
import com.intellij.openapi.command.UndoConfirmationPolicy;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.fileTypes.FileType;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.openapi.util.io.FileUtil;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.PsiLanguageInjectionHost;
import com.intellij.psi.PsiManager;
import com.intellij.psi.XmlElementFactory;
import com.intellij.psi.codeStyle.CodeStyleManager;
import com.intellij.psi.xml.XmlAttribute;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.psi.xml.XmlTagChild;
import com.intellij.psi.xml.XmlText;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.ArrayUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.LocalTimeCounter;
import com.intellij.xml.util.XmlTagUtil;
import org.jetbrains.annotations.NonNls;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.net.MalformedURLException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SuppressWarnings({"ConstantConditions", "EmptyCatchBlock"})
@TestApplication
public class XmlTagTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  private static XmlTag createTag(String value) throws IncorrectOperationException {
    return XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo>" + value + "</foo>");
  }

  @Test
  public void testGetTextValue() {
    ReadAction.runBlocking(() -> assertEquals("bar", createTag("bar").getValue().getText()));
  }

  @Test
  public void testCharRefs() {
    ReadAction.runBlocking(() -> {
      String[] names = XmlTagUtil.getCharacterEntityNames();
      for (String name : names) {
        XmlTag tag = createTag("foo&" + name + ";bar");
        assertEquals("foo" + XmlTagUtil.getCharacterByEntityName(name) + "bar", tag.getValue().getTrimmedText());
      }
    });
  }

  @Test
  public void testLocalNSDeclarations() {
    ReadAction.runBlocking(() -> {
      final XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo xmlns='aaa' xmlns:a='bbbb'/>");
      final Object[] nsPrefixes = ArrayUtil.toObjectArray(tag.getLocalNamespaceDeclarations().keySet());
      Arrays.sort(nsPrefixes);
      assertEquals(2, nsPrefixes.length);
      assertEquals("a",nsPrefixes[1]);
      assertEquals("",nsPrefixes[0]);
    });
  }

  @Test
  public void testCDATA() {
    ReadAction.runBlocking(() -> {
      XmlTag tag = createTag("foo<![CDATA[<>&'\"]]>bar");
      assertEquals("foo<>&'\"bar", tag.getValue().getTrimmedText());
    });
  }

  @Test
  public void testWhitespacesInAttributes() {
    ReadAction.runBlocking(() -> {
      XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a c=d>b</a>");
      assertEquals("b", tag.getValue().getText());
    });
  }

  @Test
  public void testCreateChildTag() {
    final XmlTag rootTag = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a xmlns=\"aNamespace\"/>"));
    final XmlTag childTag = ReadAction.computeBlocking(() -> rootTag.createChildTag("b", "bNamespace", null, true));
    ReadAction.runBlocking(() -> assertEquals("bNamespace", childTag.getNamespace()));

    WriteCommandAction.runWriteCommandAction(null, () -> {
      XmlTag beanTag = (XmlTag)rootTag.add(childTag);
      assertEquals("bNamespace", beanTag.getNamespace());
    });
  }

  @Test
  public void testDeleteTag() {
    XmlTag aTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a><b/> </a>"));
    final XmlTag bTag = ReadAction.computeBlocking(() -> aTag.findFirstSubTag("b"));
    WriteCommandAction.runWriteCommandAction(null, () -> bTag.delete());

    ReadAction.runBlocking(() -> assertEquals(0, aTag.getSubTags().length));
  }

  @Test
  public void testReplaceTag() {
    final XmlTag aTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a><b/></a>"));
    final XmlTag bTag = ReadAction.computeBlocking(() -> aTag.findFirstSubTag("b"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      PsiElement cTag = bTag.replace(XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<c/>"));
      assertEquals(1, aTag.getSubTags().length);
      assertEquals(cTag, aTag.getSubTags()[0]);
    });
  }

  @Test
  public void testAddText() {
    final XmlElementFactory elementFactory = XmlElementFactory.getInstance(projectFixture.get());
    final XmlTag aTag = ReadAction.computeBlocking(() -> elementFactory.createTagFromText("<a>1</a>"));
    final XmlText displayText = ReadAction.computeBlocking(() -> elementFactory.createDisplayText("2"));

    WriteCommandAction.runWriteCommandAction(null, () -> {
      final PsiElement psiElement = aTag.addAfter(displayText, aTag.getValue().getChildren()[0]);
      assertEquals(psiElement.getContainingFile(), aTag.getContainingFile());
    });
  }

  @Test
  public void testWhitespaceInsideTag() {
    WriteCommandAction.runWriteCommandAction(null, () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<p/>").getValue().setText("\n"));
  }

  @Test
  public void testSetAttribute_ForXhtml() {
    XmlFile xhtmlFile = ReadAction.computeBlocking(
      () -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("dummy.xhtml", "<html/>"));
    final XmlTag rootTag = ReadAction.computeBlocking(() -> xhtmlFile.getDocument().getRootTag());

    WriteCommandAction.runWriteCommandAction(null, () -> {
      rootTag.setAttribute("foo", "bar");
    });

    ReadAction.runBlocking(() -> {
      assertEquals(1, rootTag.getAttributes().length);
      assertEquals("bar", rootTag.getAttributeValue("foo"));
      assertEquals("foo", rootTag.getAttributes()[0].getName());
    });
  }

  @Test
  public void testSetAttribute() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html/>"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      rootTag.setAttribute("foo", "bar");
    });

    ReadAction.runBlocking(() -> {
      assertEquals(1, rootTag.getAttributes().length);
      assertEquals("bar", rootTag.getAttributeValue("foo"));
      assertEquals("foo", rootTag.getAttributes()[0].getName());
      assertEquals("<html foo=\"bar\"/>", rootTag.getText());
    });
  }

  @Test
  public void testSetAttributeWithQuotes() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html/>"));
    final String value = "a \"b\" c";
    WriteCommandAction.runWriteCommandAction(null, () -> {
      rootTag.setAttribute("foo", value);
    });

    ReadAction.runBlocking(() -> {
      assertEquals(1, rootTag.getAttributes().length);
      assertEquals(value, rootTag.getAttributeValue("foo"));
      assertEquals("foo", rootTag.getAttributes()[0].getName());
      assertEquals("<html foo='" + value + "'/>", rootTag.getText());
    });
  }

  @Test
  public void testSetAttributeWithQuotes2() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html/>"));
    final String value = "'a \"b\" c'";
    WriteCommandAction.runWriteCommandAction(null, () -> {
      rootTag.setAttribute("foo", value);
    });

    final String expected = value.replaceAll("\"", "&quot;");
    ReadAction.runBlocking(() -> {
      assertEquals(1, rootTag.getAttributes().length);
      assertEquals(expected, rootTag.getAttributeValue("foo"));
      assertEquals(value, rootTag.getAttribute("foo").getDisplayValue());
      assertEquals("foo", rootTag.getAttributes()[0].getName());
      assertEquals("<html foo=\"" + expected + "\"/>", rootTag.getText());
    });
  }

  @Test
  public void testSetAttributeUpdateText() {
    ReadAction.runBlocking(() -> {
      final String value = "a \"b\" c";
      final XmlTag rootTag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html foo='" + value + "'/>");

      assertEquals(1, rootTag.getAttributes().length);
      assertEquals(value, rootTag.getAttributeValue("foo"));

      final XmlAttribute foo = rootTag.getAttribute("foo");
      final String text = foo.getValueElement().getText();
      assertEquals("'" + value + "'", text);

      ((PsiLanguageInjectionHost)foo.getValueElement()).updateText(text);
      assertEquals("<html foo='" + value + "'/>", rootTag.getText());
    });
  }

  @Test
  public void testSetAttributeWithNamespaces() {
    final XmlTag rootTag = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<ns:tag xmlns:ns=\"xxx\"/>"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      rootTag.setAttribute("foo", "", "bar");
    });

    ReadAction.runBlocking(() -> {
      assertEquals(2, rootTag.getAttributes().length);
      assertEquals("bar", rootTag.getAttributeValue("foo"));
      assertEquals("foo", rootTag.getAttributes()[1].getName());
      assertEquals("<ns:tag xmlns:ns=\"xxx\" foo=\"bar\"/>", rootTag.getText());
    });
  }

  @Test
  public void testTextEdit1() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html>aaa</html>"));
    final XmlText xmlText = ReadAction.computeBlocking(() -> rootTag.getValue().getTextElements()[0]);
    WriteCommandAction.runWriteCommandAction(null, () -> xmlText.removeText(0, 3));

    ReadAction.runBlocking(() -> assertEquals("<html></html>", rootTag.getText()));
  }

  @Test
  public void testTextEdit2() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html>a&lt;a</html>"));
    WriteCommandAction.runWriteCommandAction(null, () -> rootTag.getValue().getTextElements()[0].removeText(0, 3));

    ReadAction.runBlocking(() -> assertEquals("<html></html>", rootTag.getText()));
  }

  @Test
  public void testTextEdit3() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html>a&lt;a</html>"));
    final XmlText xmlText = ReadAction.computeBlocking(() -> rootTag.getValue().getTextElements()[0]);
    WriteCommandAction.runWriteCommandAction(null, () -> xmlText.removeText(1, 2));

    ReadAction.runBlocking(() -> {
      assertEquals(1, xmlText.getChildren().length);
      assertEquals("<html>aa</html>", rootTag.getText());
    });
  }

  @Test
  public void testTextEdit4() {
    final XmlTag rootTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html>aaa</html>"));
    final XmlText xmlText = ReadAction.computeBlocking(() -> rootTag.getValue().getTextElements()[0]);
    WriteCommandAction.runWriteCommandAction(null, () -> xmlText.removeText(1, 2));

    ReadAction.runBlocking(() -> {
      assertEquals(1, xmlText.getChildren().length);
      assertEquals("<html>aa</html>", rootTag.getText());
    });
  }

  @Test
  public void testTextEdit5() {
    final XmlTag rootTag = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html><x>xxx</x>\n<y>yyy</y></html>"));
    final XmlTag y = ReadAction.computeBlocking(() -> rootTag.findFirstSubTag("y"));

    final PsiFile file = ReadAction.computeBlocking(() -> y.getContainingFile());
    ReadAction.runBlocking(() -> {
      String text = y.getValue().getText();
      TextRange textRange = y.getValue().getTextRange();

      assertEquals(text, textRange.substring(file.getText()));
    });

    WriteCommandAction.writeCommandAction(projectFixture.get(), file).run(() -> CodeStyleManager.getInstance(projectFixture.get()).adjustLineIndent(file, y.getTextOffset()));

    ReadAction.runBlocking(() -> {
      String text = y.getValue().getText();
      TextRange textRange = y.getValue().getTextRange();

      assertEquals(text, textRange.substring(file.getText()));
    });
  }

  @Test
  public void testTextEdit6() {
    final XmlTag rootTag = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<html>a<b>1</b>c</html>"));
    final XmlTag xmlTag = ReadAction.computeBlocking(() -> rootTag.findFirstSubTag("b"));
    WriteCommandAction.runWriteCommandAction(null, () -> xmlTag.delete());

    ReadAction.runBlocking(() -> assertEquals("<html>ac</html>", rootTag.getText()));
  }

  @Test
  public void testBrace() {
   final XmlTag tagFromText = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a/>"));
    WriteCommandAction.runWriteCommandAction(null, () -> tagFromText.getValue().setText("<"));

    ReadAction.runBlocking(() -> assertEquals("<", tagFromText.getValue().getTextElements()[0].getValue()));
  }

  @Test
  public void testEmptyTextRange() {
    ReadAction.runBlocking(() -> {
      final String text = "<a></a>";
      final String name = "test.xhtml";
      XmlTag rootTag = createTag(name, text);
      TextRange textRange = rootTag.getValue().getTextRange();
      assertEquals(3, textRange.getStartOffset());
      assertEquals(3, textRange.getEndOffset());
    });
  }

  @Test
  public void testDeleteTagBetweenText() {
    final XmlTag tag = ReadAction.computeBlocking(() -> createTag("foo.xhtml", "<p>a<div/>b</p>"));
    final XmlTag div = ReadAction.computeBlocking(() -> tag.getSubTags()[0]);
    final PsiFile file = ReadAction.computeBlocking(() -> tag.getContainingFile());
    WriteCommandAction.writeCommandAction(projectFixture.get(), file).run(() -> div.delete());
    ReadAction.runBlocking(() -> assertEquals("<p>ab</p>", tag.getText()));
  }

  private static XmlTag createTag(final String name, final String text) {
    final XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText(name, XmlFileType.INSTANCE, text, LocalTimeCounter.currentTime(), true);
    return file.getDocument().getRootTag();
  }

  private static @NotNull PsiFile createFile(@NonNls @NotNull String fileName, @NonNls @NotNull String text) {
    FileType fileType = FileTypeManager.getInstance().getFileTypeByFileName(fileName);
    return PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText(fileName, fileType, text, LocalTimeCounter.currentTime(), true, false);
  }

  // tests whether rangemarker gets changed when texts are merged, passes
  @Test
  public void testRangeMarker1() throws IncorrectOperationException {
    final XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)createFile("file.xhtml", "<a>1234<b></b>567</a>"));
    final XmlTag root = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    final XmlTag tag = ReadAction.computeBlocking(() -> root.findFirstSubTag("b"));

    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      final int offset = tag.getTextOffset();

      Document document = PsiDocumentManager.getInstance(projectFixture.get()).getDocument(root.getContainingFile());
      RangeMarker marker = document.createRangeMarker(offset - 3, offset);
      tag.delete();


      assertEquals(4, marker.getStartOffset());
      assertEquals(7, marker.getEndOffset());
    }, "", null)));
  }

  // this one fails, the difference is that we do some manipulations before: move "234" before the tag
  @Test
  public void testRangeMarker2() throws IncorrectOperationException {
    final XmlTag root = ReadAction.computeBlocking(() -> createTag("file.xhtml", "<a>1<b>234</b>567</a>"));
    final XmlTag tag = ReadAction.computeBlocking(() -> root.findFirstSubTag("b"));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      Document document = PsiDocumentManager.getInstance(projectFixture.get()).getDocument(root.getContainingFile());
      XmlTagChild child = tag.getValue().getChildren()[0];
      assertTrue(child instanceof XmlText && child.getText().equals("234"));

      try {
        tag.getParent().addBefore(child, tag);

        assertEquals(7, tag.getTextOffset());
        RangeMarker marker = document.createRangeMarker(4, 7);
        tag.delete();

        assertEquals(4, marker.getStartOffset());
        assertEquals(7, marker.getEndOffset());

      }
      catch (IncorrectOperationException e) {
      }
    }, "", null)));
  }

  // the previous test relveals one problem with text merge, "234" in fact is not merged with "1"
  @Test
  public void test3() throws IncorrectOperationException {
    final XmlTag root = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a>1<b>234</b>456</a>"));
    final XmlTag tag = ReadAction.computeBlocking(() -> root.findFirstSubTag("b"));

    final XmlTagChild child = ReadAction.computeBlocking(() -> tag.getValue().getChildren()[0]);
    ReadAction.runBlocking(() -> assertTrue(child instanceof XmlText && child.getText().equals("234")));

    WriteCommandAction.runWriteCommandAction(null, () -> {
      assertNotNull(tag.getParent().addBefore(child, tag));
      tag.delete();
    });


    ReadAction.runBlocking(() -> {
      assertEquals(1, root.getValue().getChildren().length);
      assertEquals("1234456", root.getValue().getChildren()[0].getText());
    });
  }

  @Test
  public void test3XHTML() throws IncorrectOperationException {
    final XmlTag root = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>1<b>234</b>456</a>"));
    final XmlTag tag = ReadAction.computeBlocking(() -> root.findFirstSubTag("b"));

    final XmlTagChild child = ReadAction.computeBlocking(() -> tag.getValue().getChildren()[0]);
    ReadAction.runBlocking(() -> assertTrue(child instanceof XmlText && child.getText().equals("234")));

    WriteCommandAction.runWriteCommandAction(null, () -> {
      assertNotNull(tag.getParent().addBefore(child, tag));
      tag.delete();
    });


    ReadAction.runBlocking(() -> {
      assertEquals(1, root.getValue().getChildren().length);
      assertEquals("1234456", root.getValue().getChildren()[0].getText());
    });
  }

  @Test
  public void testDisplayText() {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("  <foo/>"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      tag.add(XmlElementFactory.getInstance(projectFixture.get()).createDisplayText("aaa\nbbb"));
    });

    ReadAction.runBlocking(() -> assertEquals("aaa\nbbb", tag.getValue().getTextElements()[0].getValue()));
  }

  @Test
  public void testXHTMLAddBefore1() {
    final XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("test.xhtml",
                                                                                                              "<a>a <b>123</b> c</a>"));
    final XmlTag tagB = ReadAction.computeBlocking(() -> file.getDocument().getRootTag().findFirstSubTag("b"));

    final XmlTagChild[] tagElements = ReadAction.computeBlocking(() -> tagB.getValue().getChildren());
    final PsiElement parent = ReadAction.computeBlocking(() -> tagB.getParent());

    WriteCommandAction.runWriteCommandAction(null, () -> {
      PsiElement first = parent.addBefore(tagElements[0], tagB);
      assertNotNull(first);
    });
  }

  @Test
  public void testXHTMLSetAttribute1() {
    WriteCommandAction.writeCommandAction(projectFixture.get()).run(() -> {
      final XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("test.xhtml", "<a/>");
      final XmlTag tagB = file.getDocument().getRootTag();

      tagB.setAttribute("a", "");
      assertEquals("<a a=\"\"/>", tagB.getText());

      tagB.setAttribute("b", "");
      assertEquals("<a a=\"\" b=\"\"/>", tagB.getText());

      tagB.setAttribute("c", "");
      assertEquals("<a a=\"\" b=\"\" c=\"\"/>", tagB.getText());

      tagB.getAttributes()[1].delete();
      assertEquals("<a a=\"\"  c=\"\"/>", tagB.getText());
    });
  }

  @Test
  public void testXHTMLNbsp1() {
    ReadAction.runBlocking(() -> {
      final XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("test.xhtml", "<a>&nbsp;</a>");
      final XmlTag tagB = file.getDocument().getRootTag();
      assertEquals(tagB.getValue().getTextElements().length, 1);
      assertEquals(tagB.getValue().getTextElements()[0].getValue(), " ");
    });
  }

  @Test
  public void testDeleteTagWithMultilineWhitespace1() {
    final XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("test.xml",
                                                                                                              "<a>\n  <a/>\n</a>"));
    final XmlTag tagB = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> tagB.getSubTags()[0].delete()));

    ReadAction.runBlocking(() -> assertEquals("<a>\n  </a>", tagB.getText()));
  }

  @Test
  public void testDeleteTagWithMultilineWhitespace2() {
    final XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get())
      .createFileFromText("test.xml", "<a>\n    <a>\n <b>\n     hasgdgasjdgasdg    asgdjhasgd</b>\n </a>\n</a>"));
    final XmlTag tagB = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    WriteCommandAction.runWriteCommandAction(null, () -> tagB.getSubTags()[0].getSubTags()[0].delete());

    ReadAction.runBlocking(() -> assertEquals("<a>\n    <a>\n </a>\n</a>", tagB.getText()));
  }

  @Test
  public void testXHTMLRangeMarkers2() {
    XmlTag tag = ReadAction.computeBlocking(() -> createTag("file.xhtml", "<a>xyz</a>"));
    PsiFile psiFile = ReadAction.computeBlocking(() -> tag.getContainingFile());
    Document document = ReadAction.computeBlocking(() -> PsiDocumentManager.getInstance(psiFile.getProject()).getDocument(psiFile));
    RangeMarker rangeMarker = ReadAction.computeBlocking(() -> document.createRangeMarker(5, 5));
    final XmlText text = ReadAction.computeBlocking(() -> (XmlText) tag.getValue().getChildren()[0]);

    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      try{
        text.removeText(2, 3);
      }
      catch(IncorrectOperationException ioe){}
    }, "", null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)));

    assertEquals(5, rangeMarker.getStartOffset());
    assertEquals(5, rangeMarker.getEndOffset());
  }

  @Test
  public void testXHTMLTextInsert() {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>xyz</a>"));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> tag.getValue().getTextElements()[0].insertText("<", 1)));

    ReadAction.runBlocking(() -> assertEquals("<a>x&lt;yz</a>", tag.getText()));
  }

  @Test
  public void testSimpleTextInsertion() {
    doTestSimpleInsertion("xyz", "a");
    doTestSimpleInsertion(" xyz", "a");
    doTestSimpleInsertion("x yz", "a");
    doTestSimpleInsertion("xy z", "a");
    doTestSimpleInsertion("xyz ", "a");
    doTestSimpleInsertion(" xyz ", "a");
    doTestSimpleInsertion(" x y z ", "a");
  }

  @Test
  public void testWhitespaceTextInsertion() {
    doTestSimpleInsertion("xyz", " ");
  }

  @Test
  public void testSimpleTextDeletion() {
    doTestSimpleDeletion("xyz");
    doTestSimpleDeletion(" xyz");
    doTestSimpleDeletion("x yz");
    doTestSimpleDeletion("xy z");
    doTestSimpleDeletion("xyz ");
    doTestSimpleDeletion(" xyz ");
    doTestSimpleDeletion(" x y z ");
  }

  @Test
  public void testWhitespaceDeletion() {
    doTestSimpleDeletion(" xyz");
    doTestSimpleDeletion("x yz");
    doTestSimpleDeletion("xy z");
    doTestSimpleDeletion("xyz ");
    doTestSimpleDeletion(" xyz ");
    doTestSimpleDeletion(" x y z ");
  }

  private static void doTestSimpleDeletion(final String text) throws IncorrectOperationException {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      for (int i = 0; i < text.length(); i++) {
        for (int j = i; j < text.length(); j++) {
          XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>" + text + "</a>");
          final PsiElement[] children = tag.getValue().getTextElements();
          assertEquals(1, children.length);
          final XmlText xmlText = (XmlText)children[0];
          assertEquals(text, xmlText.getText());
          xmlText.removeText(i, j);
          final StringBuilder expected = new StringBuilder(text);
          expected.delete(i, j);
          assertEquals(expected.toString(), xmlText.getValue());
        }
      }
    }));
  }

  private static void doTestSimpleInsertion(final String text, final String textToInsert) throws IncorrectOperationException {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      for (int i = 0; i <= text.length(); i++) {
        XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>" + text + "</a>");
        final PsiElement[] children = tag.getValue().getTextElements();
        assertEquals(1, children.length);
        final XmlText xmlText = (XmlText)children[0];
        assertEquals(text, xmlText.getValue());
        xmlText.insertText(textToInsert, i);
        final StringBuilder expected = new StringBuilder(text);
        expected.insert(i, textToInsert);
        assertEquals(expected.toString(), xmlText.getValue());
      }
    }));
  }

  @Test
  public void testEscapedInsertion() {
    ReadAction.runBlocking(() -> {
      doTestEscapedInsertion("xyz", "&");
      doTestEscapedInsertion("xyz", "&&");
      doTestEscapedInsertion("xyz", "&x&");
      doTestEscapedInsertion("&xyz", "a");
      doTestEscapedInsertion("&xyz", " ");
      doTestEscapedInsertion("x&yz", "a");
      doTestEscapedInsertion("x&yz", " ");
      doTestEscapedInsertion("xy&z", "a");
      doTestEscapedInsertion("xy&z", " ");
      doTestEscapedInsertion("xyz&", "a");
      doTestEscapedInsertion("xyz&", " ");
      doTestEscapedInsertion("&x&y&z&", "a");
      doTestEscapedInsertion(" x&y&z&", "a");
      doTestEscapedInsertion(" x y&z&", "a");
      doTestEscapedInsertion("&x y&z&", "a");
      doTestEscapedInsertion("&x y&z ", "a");
      doTestEscapedInsertion("&x&y&z&", "<");
      doTestEscapedInsertion("&x&y&z&", ">");
      doTestEscapedInsertion("_xyz", "a");
      doTestEscapedInsertion("x_yz", "a");
      doTestEscapedInsertion("xy_z", "a");
      doTestEscapedInsertion("xyz_", "a");
      doTestEscapedInsertion("_xyz_", "a");
      doTestEscapedInsertion("_x_y_z_", "a");
    });
  }

  public void notestEscapedDeletion() {
    doTestEscapedDeletion("&");
    doTestEscapedDeletion("&&");
    doTestEscapedDeletion(" &&");
    doTestEscapedDeletion(" & &");
    doTestEscapedDeletion(" & & ");
    doTestEscapedDeletion(" && ");
    doTestEscapedDeletion("&& ");
    doTestEscapedDeletion("& ");
    doTestEscapedDeletion(" ");
    doTestEscapedDeletion("&abc");
    doTestEscapedDeletion("a&bc");
    doTestEscapedDeletion("ab&c");
    doTestEscapedDeletion("abc&");
    doTestEscapedDeletion(" &abc");
    doTestEscapedDeletion("a &bc");
    doTestEscapedDeletion("ab &c");
    doTestEscapedDeletion("abc &");
    doTestEscapedDeletion("& abc");
    doTestEscapedDeletion("a& bc");
    doTestEscapedDeletion("ab& c");
    doTestEscapedDeletion("abc& ");
  }

  private static void doTestEscapedInsertion(final String text, final String textToInsert) throws IncorrectOperationException {
    String tagText = toEscapedText(text);
    for (int i = 0; i <= text.length(); i++) {
      XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>" + tagText + "</a>");
      final PsiElement[] children = tag.getValue().getTextElements();
      assertEquals(1, children.length);
      final XmlText xmlText = (XmlText)children[0];
      assertEquals(tagText, xmlText.getText());
      xmlText.insertText(textToInsert, i);
      final StringBuilder expectedDisplay = new StringBuilder(text.replace('_', ' '));
      expectedDisplay.insert(i, textToInsert);
      assertEquals(expectedDisplay.toString(), xmlText.getValue());

//      final String expectedText = toEscapedText(expectedDisplay.toString());
//      assertEquals(expectedText, xmlText.getText());
    }
  }

  private static void doTestEscapedDeletion(final String text) throws IncorrectOperationException {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      String tagText = toEscapedText(text);
      for (int i = 0; i < text.length(); i++) {
        for (int j = i; j < text.length(); j++) {
          XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>" + tagText + "</a>");
          final PsiElement[] children = tag.getValue().getTextElements();
          assertEquals(1, children.length);
          final XmlText xmlText = (XmlText)children[0];
          assertEquals(tagText, xmlText.getText());
          xmlText.removeText(i, j);
          final StringBuilder expectedDisplay = new StringBuilder(text.replace('_', ' '));
          expectedDisplay.delete(i, j);
          assertEquals(expectedDisplay.toString(), xmlText.getValue());

          final String expectedText = toEscapedText(expectedDisplay.toString());
          assertEquals(expectedText, xmlText.getText());
        }
      }
    }));
  }

  @Test
  public void testWhitespacesInEmptyXHTMLTag() {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a> <b/> </a>"));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> tag.findFirstSubTag("b").delete()));

    ReadAction.runBlocking(() -> assertEquals("<a>  </a>", tag.getText()));
  }

  @Test
  public void test2() {
    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)createFile("file.xml", "<a>x y</a>"));
    XmlTag tag = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    final XmlText xmlText = ReadAction.computeBlocking(() -> tag.getValue().getTextElements()[0]);

    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      try {
        xmlText.insertText("z", 1);
      }
      catch (IncorrectOperationException e) {
        throw new RuntimeException(e);
      }
    }, "", null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)));
    ReadAction.runBlocking(() -> assertEquals("<a>xz y</a>", tag.getText()));
  }

  private static String toDisplay(String text) {
    text = text.replaceAll("&lt;", "<");
    text = text.replaceAll("&gt;", ">");
    text = text.replaceAll("&amp;", "&");
    text = text.replaceAll("&apos;", "'");
    text = text.replaceAll("&quot;", "\"");
    text = text.replaceAll("<!\\[CDATA\\[", "");
    text = text.replaceAll("\\]\\]>", "");
    return text.replaceAll("&nbsp;", "_");
  }

  private static String toEscapedText(String original) {
    String text = original.replaceAll("<", "&lt;");
    text = text.replaceAll(">", "&gt;");
    text = text.replaceAll("&", "&amp;");
    text = text.replaceAll("'", "&apos;");
    text = text.replaceAll("\"", "&quot;");
    text = text.replaceAll("_", "&nbsp;");
    assertEquals(original, toDisplay(text));
    return text;
  }

  @Test
  public void testCoordinateMappingConsistent() {
    ReadAction.runBlocking(() -> {
      doCoordinateMappingConsistentFromDisplayText("abc");
      doCoordinateMappingConsistentFromDisplayText(" abc");
      doCoordinateMappingConsistentFromDisplayText(" a bc");
      doCoordinateMappingConsistentFromDisplayText(" a b c");
      doCoordinateMappingConsistentFromDisplayText(" a b c ");
      doCoordinateMappingConsistentFromDisplayText(" ab c ");
      doCoordinateMappingConsistentFromDisplayText(" abc ");
      doCoordinateMappingConsistentFromDisplayText("abc ");

      doCoordinateMappingConsistentFromDisplayText(" ");
      doCoordinateMappingConsistentFromDisplayText("&");

      doCoordinateMappingConsistentFromDisplayText("&abc");
      doCoordinateMappingConsistentFromDisplayText(" &abc");
      doCoordinateMappingConsistentFromDisplayText(" a& bc");
      doCoordinateMappingConsistentFromDisplayText(" a &b c");
      doCoordinateMappingConsistentFromDisplayText(" a b& c ");
      doCoordinateMappingConsistentFromDisplayText(" ab c& ");
      doCoordinateMappingConsistentFromDisplayText(" ab&c ");
      doCoordinateMappingConsistentFromDisplayText("abc &");
      doCoordinateMappingConsistentFromDisplayText("abc&");
      doCoordinateMappingConsistentFromDisplayText("ab&c&");
      doCoordinateMappingConsistentFromDisplayText("ab&c");
      doCoordinateMappingConsistentFromDisplayText("a&b&c");

      doCoordinateMappingConsistentFromEscapedText("<![CDATA[ ]]>");
      doCoordinateMappingConsistentFromEscapedText("<![CDATA[x]]>");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[x]]>");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[x]]>xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx&amp;<![CDATA[x]]>xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx&amp;<![CDATA[x]]>&amp;xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[x]]>&amp;xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[xas]]>&amp;xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[xa>s]]>&amp;xxx");
      doCoordinateMappingConsistentFromEscapedText("xxx<![CDATA[x<a>s]]>&amp;xxx");
    });
  }

  @Test
  public void testNBSP() {
    final XmlTag tagA = ReadAction.computeBlocking(
      () -> XmlElementFactory.getInstance(projectFixture.get()).createXHTMLTagFromText("<a>1<b>&nbsp;</b></a>"));

    final XmlTag tagB = ReadAction.computeBlocking(() -> tagA.findFirstSubTag("b"));
    final XmlTagChild nbsp = ReadAction.computeBlocking(() -> tagB.getValue().getChildren()[0]);
    ReadAction.runBlocking(() -> assertEquals("&nbsp;", nbsp.getText()));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      tagA.addBefore(nbsp.copy(), tagB);
    }));

    ReadAction.runBlocking(() -> {
      XmlTagChild nbsp1 = tagA.getValue().getChildren()[0];
      assertEquals("1&nbsp;", nbsp1.getText());
    });
  }

  private static void doCoordinateMappingConsistentFromDisplayText(final String text) throws IncorrectOperationException {
    doCoordinateMappingConsistentFromEscapedText(toEscapedText(text));
  }

  private static void doCoordinateMappingConsistentFromEscapedText(final String tagText) throws IncorrectOperationException {
    String text = toDisplay(tagText);
    XmlTag tag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a>" + tagText + "</a>");
    final PsiElement[] children = tag.getValue().getTextElements();
    assertEquals(1, children.length);
    final XmlText xmlText = (XmlText)children[0];
    assertEquals(tagText, xmlText.getText());

    for (int i = 0; i <= text.length(); i++) {
      final int physical = xmlText.displayToPhysical(i);
      final int display = xmlText.physicalToDisplay(physical);
      assertEquals(display, i, "Coords mapping failed for: '" + tagText + "' - " + physical);
    }

    assertEquals(0, xmlText.physicalToDisplay(0), "Coords mapping failed for: '" + tagText + "'");
    assertEquals(tagText.length(), xmlText.displayToPhysical(text.length()));
    assertEquals(text.length(), xmlText.physicalToDisplay(tagText.length()));
  }

  @Test
  public void testStrangeCharactesInText() {
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<a/>").getValue().setText("@#$%@$%$${${''}")));
  }

  @Test
  public void testPsiToDocumentSynchronizationFailed(@TempDir Path tempDir) throws Throwable {
    String text = "<wpd><methods> </methods></wpd>";
    final File tempFile = Files.createTempFile(tempDir, "idea-test", ".xml").toFile();
    tempFile.createNewFile();
    FileUtil.writeToFile(tempFile, text);

    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> CommandProcessor.getInstance().executeCommand(projectFixture.get(), () -> {
      VfsTestUtil.syncRefresh();
      XmlFile file ;//createTemporaryFile("wpd.xml", text));
      try {
        file = (XmlFile)PsiManager.getInstance(projectFixture.get()).findFile(VfsUtil.findFileByURL(tempFile.toURL()));
      }
      catch (MalformedURLException e) {
        throw new RuntimeException(e);
      }

      final XmlTag methodTag = file.getDocument().getRootTag().findFirstSubTag("methods");
      try {
        methodTag.add(XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<method/>"));
      }
      catch (IncorrectOperationException e) {
        throw new RuntimeException(e);
      }
    }, "", null, UndoConfirmationPolicy.DO_NOT_REQUEST_CONFIRMATION)));
  }

  @Test
  public void testXmlFormattingException() {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo>bar</foo>"));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      tag.add(XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<bar/>"));
    }));
  }

  @Test
  public void testSetNamespace() {
    XmlFile xhtmlFile = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("dummy.xml",
                                                                                                             "<html><body/></html>"));

    final XmlTag rootTag = ReadAction.computeBlocking(() -> xhtmlFile.getDocument().getRootTag());

    ReadAction.runBlocking(() -> rootTag.getSubTags()[0].getNamespace());  // fill the cache

    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      rootTag.setAttribute("xmlns", "http://www.ru");
    }));

    ReadAction.runBlocking(() -> assertEquals("http://www.ru", rootTag.getSubTags()[0].getNamespace()));
  }

   @Test
   public void testInsert() {
     String html = "<html><head /><body><hr /></body>\n</html>";
     XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("xxx.xhtml", html));
     XmlTag body = ReadAction.computeBlocking(() -> file.getDocument().getRootTag().findFirstSubTag("body"));
     final XmlTag hr = ReadAction.computeBlocking(() -> body.getSubTags()[0]);

     final XmlText text = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createDisplayText("p"));
     EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
       PsiElement element = hr.getParentTag().addAfter(text, hr);
       assertEquals(element.getParent(), hr.getParentTag());
     }));
   }

  @Test
  public void testCollapse() throws IncorrectOperationException {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo></foo>"));
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> {
      tag.collapseIfEmpty();
      assertEquals("<foo/>", tag.getText());

      final XmlTag tag1 = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo>abc</foo>");
      tag1.collapseIfEmpty();
      assertEquals("<foo/>", tag1.getText());

      final XmlTag tag2 = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<foo><boo/></foo>");
      tag2.collapseIfEmpty();
      assertEquals("<foo><boo/></foo>", tag2.getText());
    }));
  }

  @Test
  public void testSetName() {
    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("dummy.xml", XmlFileType.INSTANCE, "<fooBarGoo>1</fooBarGoo>", 0, true));
    final XmlTag tag = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    final Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      tag.setName("xxx");
      assertEquals("<xxx>1</xxx>", tag.getText());
      assertEquals("<xxx>1</xxx>", document.getText());
    });
  }

  @Test
  public void testSetAttributeValue() {
    XmlFile file = ReadAction.computeBlocking(() -> (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("dummy.xml", XmlFileType.INSTANCE, "<fooBarGoo attr>1</fooBarGoo>", 0, true));
    final XmlTag tag = ReadAction.computeBlocking(() -> file.getDocument().getRootTag());
    final Document document = ReadAction.computeBlocking(() -> file.getViewProvider().getDocument());
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      tag.setAttribute("attr", "");
      assertEquals("<fooBarGoo attr=\"\">1</fooBarGoo>", tag.getText());
      assertEquals("<fooBarGoo attr=\"\">1</fooBarGoo>", document.getText());
    });
  }
}
