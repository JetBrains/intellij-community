// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.

package com.intellij.codeInsight;

import com.intellij.ide.highlighter.XmlFileType;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.psi.LiteralTextEscaper;
import com.intellij.psi.PsiFileFactory;
import com.intellij.psi.XmlElementFactory;
import com.intellij.psi.impl.source.codeStyle.CodeEditUtil;
import com.intellij.psi.impl.source.xml.XmlAttributeValueImpl;
import com.intellij.psi.xml.XmlAttribute;
import com.intellij.psi.xml.XmlElement;
import com.intellij.psi.xml.XmlFile;
import com.intellij.psi.xml.XmlTag;
import com.intellij.psi.xml.XmlText;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class XmlTextTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void testInsertAtOffset() {
    WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> {
      @Language("XML")
      String xml = "<root>0123456789</root>";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get())
                                            .createFileFromText("foo.xml", XmlFileType.INSTANCE, xml, 1, true, false);
      XmlTag root = file.getDocument().getRootTag();
      final XmlText text1 = root.getValue().getTextElements()[0];

      assertFalse(CodeEditUtil.isNodeGenerated(root.getNode()));
      final XmlText text = text1;

      final XmlElement element = text.insertAtOffset(XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<bar/>"), 5);
      assertNotNull(element);
      assertTrue(element instanceof XmlText);
      assertEquals("01234", element.getText());
      assertEquals("<root>01234<bar/>56789</root>", text.getContainingFile().getText());
    });
  }

  @Test
  public void testPhysicalToDisplayIfHasGaps2() {
    ReadAction.runBlocking(() -> {
      @Language("XML")
      String xml = "<div>&amp;abc</div>";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("foo.xml", XmlFileType.INSTANCE, xml);
      XmlTag root = file.getDocument().getRootTag();
      final XmlText text = root.getValue().getTextElements()[0];

      assertEquals("&abc", text.getValue());
      assertEquals(0, text.physicalToDisplay(0));
      assertEquals(1, text.physicalToDisplay(5));
      assertEquals(2, text.physicalToDisplay(6));
      assertEquals(3, text.physicalToDisplay(7));
      assertEquals(4, text.physicalToDisplay(8));
    });
  }

  @Test
  public void testDisplayToPhysical() {
    ReadAction.runBlocking(() -> {
      @Language("XML")
      String xml = "<div>&amp;abc</div>";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("foo.xml", XmlFileType.INSTANCE, xml);
      XmlTag root = file.getDocument().getRootTag();
      final XmlText text = root.getValue().getTextElements()[0];

      assertEquals("&abc", text.getValue());
      assertEquals(0, text.displayToPhysical(0));
      assertEquals(5, text.displayToPhysical(1));
      assertEquals(6, text.displayToPhysical(2));
      assertEquals(7, text.displayToPhysical(3));
      assertEquals(8, text.displayToPhysical(4));
    });
  }

  @Test
  public void testDisplayToPhysical2() {
    ReadAction.runBlocking(() -> {
      @Language("XML")
      String xml = "<div><![CDATA[ ]]></div>";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("foo.xml", XmlFileType.INSTANCE, xml);
      XmlTag root = file.getDocument().getRootTag();
      final XmlText text = root.getValue().getTextElements()[0];

      assertEquals(" ", text.getValue());
      assertEquals(9, text.displayToPhysical(0));
      assertEquals(13, text.displayToPhysical(1));
    });
  }

  @Test
  public void testXmlAttributeEscaperCalculatesDisplayToPhysicalCorrectlyInPresenseOfXmlEntities() {
    ReadAction.runBlocking(() -> {
      @Language("HTML")
      String xml = """
        <!DOCTYPE html>
        <html xmlns="http://www.w3.org/1999/xhtml"
        \txmlns:th="http://www.thymeleaf.org">
          <td style="text-align: right" th:utext="'&euro; ' + ${{item.netPrice}}">XXX</td>
        </html>""";
      XmlFile file = (XmlFile)PsiFileFactory.getInstance(projectFixture.get()).createFileFromText("foo.xml", XmlFileType.INSTANCE, xml);
      XmlTag root = file.getDocument().getRootTag();
      XmlTag tag = root.findFirstSubTag("td");
      XmlAttribute attribute = tag.getAttribute("th:utext");
      XmlAttributeValueImpl value = (XmlAttributeValueImpl)attribute.getValueElement();
      assertEquals("'&#8364; ' + ${{item.netPrice}}", attribute.getDisplayValue());

      LiteralTextEscaper<XmlAttributeValueImpl> escaper = value.createLiteralTextEscaper();
      int offset = escaper.getOffsetInHost(31, new TextRange(1, 31));
      assertEquals(31, offset);
    });
  }
}
