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
package com.intellij.codeInsight;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.XmlElementFactory;
import com.intellij.psi.xml.XmlTag;
import com.intellij.psi.xml.XmlText;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IncorrectOperationException;
import com.intellij.xml.util.XmlUtil;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author lesya, dsl
 */
@TestApplication
public class XmlTagWriteTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void test1() throws IncorrectOperationException {
    XmlElementFactory elementFactory = XmlElementFactory.getInstance(projectFixture.get());
    final XmlTag xmlTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<tag1/>"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      xmlTag.add(xmlTag.createChildTag("tag2", XmlUtil.EMPTY_URI, null, false));
    });


    ReadAction.runBlocking(() -> {
      assertEquals("<tag1><tag2/></tag1>", xmlTag.getText());
      XmlTag createdFromText = elementFactory.createTagFromText(xmlTag.getText());
      assertEquals("tag1", createdFromText.getName());
      assertEquals(1, createdFromText.getSubTags().length);
      assertEquals("tag2", createdFromText.getSubTags()[0].getName());
    });
  }

  @Test
  public void test2() throws IncorrectOperationException {
    final XmlTag xmlTag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<tag1></tag1>"));
    WriteCommandAction.runWriteCommandAction(null, () -> {
      xmlTag.add(xmlTag.createChildTag("tag2", XmlUtil.EMPTY_URI, null, false));
    });


    ReadAction.runBlocking(() -> {
      assertEquals("<tag1><tag2/></tag1>", xmlTag.getText());
      XmlTag createdFromText = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText(xmlTag.getText());
      assertEquals("tag1", createdFromText.getName());
      assertEquals(1, createdFromText.getSubTags().length);
      assertEquals("tag2", createdFromText.getSubTags()[0].getName());
    });
  }

  @Test
  public void test3() {
    final XmlTag tag = ReadAction.computeBlocking(() -> XmlElementFactory.getInstance(projectFixture.get()).createTagFromText("<b>\n0123456</b>"));
    final XmlText text = ReadAction.computeBlocking(() -> (XmlText) tag.getValue().getChildren()[0]);
    String textS = ReadAction.computeBlocking(() -> text.getText());
    EdtTestUtil.runInEdtAndWait(() -> ApplicationManager.getApplication().runWriteAction(() -> text.insertText("lala", 2)));

    ReadAction.runBlocking(() -> {
      XmlText text2 = (XmlText)tag.getValue().getChildren()[0];
      assertEquals(textS.substring(0, 2) + "lala" + textS.substring(2), text2.getText());
    });
  }
}
