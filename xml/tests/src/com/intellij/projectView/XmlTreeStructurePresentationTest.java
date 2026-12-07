// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.projectView;

import com.intellij.ide.structureView.impl.xml.XmlTagTreeElement;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.XmlElementFactory;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.junit.jupiter.api.Test;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

@TestApplication
public class XmlTreeStructurePresentationTest {
  private static final TestFixture<Project> projectFixture = projectFixture();

  @Test
  public void test() {
    ReadAction.runBlocking(() -> {
      String attributes = "attr1=\"value1\" arre2=\"value2\"";
      final String tagPresentation = "a " + attributes;
      final String tagText = "<" + tagPresentation + "/>";
      XmlTag xmlTag = XmlElementFactory.getInstance(projectFixture.get()).createTagFromText(tagText);
      final XmlTagTreeElement treeElement = new XmlTagTreeElement(xmlTag);
      assertEquals(xmlTag.getName(), treeElement.getPresentableText());
      assertEquals(attributes, treeElement.getLocationString());
    });
  }
}
