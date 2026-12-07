// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi.resolve;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiFile;
import com.intellij.psi.XmlRecursiveElementVisitor;
import com.intellij.psi.xml.XmlAttribute;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileWriter;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class XmlResolve2Test {
  private static final String BASE_PATH = PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/psi/resolve/namespace/";

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture = heavyJavaCodeInsightFixture(BASE_PATH);

  protected PsiFile configByFile() throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    final String fullPath = BASE_PATH + fixture.getTestName(false) + ".xml";
    final VirtualFile vFile = StandardFileSystems.local().findFileByPath(fullPath.replace(File.separatorChar, '/'));
    assertNotNull(vFile, "file " + fullPath + " not found");

    String fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(vFile));

    return fixture.createFile(vFile.getName(), fileText);
  }

  private void doTest() throws Exception {
    PsiFile myFile = configByFile();
    class Visitor extends XmlRecursiveElementVisitor {
      final StringBuffer myOutput = new StringBuffer();

      @Override
      public void visitXmlAttribute(@NotNull XmlAttribute attribute) {
        myOutput
          .append("  Attribute: ").append(attribute.getName())
          .append("(")
          .append(attribute.getNamespace().isEmpty() ? "default" : attribute.getNamespace())
          .append(")\n");
        visitXmlElement(attribute);
      }

      @Override
      public void visitXmlTag(@NotNull XmlTag tag) {
        myOutput.append("Tag: ").append(tag.getName())
          .append("(").append(tag.getNamespace().isEmpty() ? "default" : tag.getNamespace())
          .append(")\n");
        visitXmlElement(tag);
      }

      public String getOutputString() {
        return myOutput.toString();
      }
    }
    Visitor visitor = new Visitor();
    ReadAction.runBlocking(() -> myFile.accept(visitor));
    checkResult(heavyFixture.get().getTestName(false) + ".txt", visitor.getOutputString());
  }

  protected void checkResult(String name, final String text) throws Exception {
    try {
      String expectedText = heavyFixture.get().loadFile(name);
      assertEquals(expectedText, text);
    }
    catch (Exception e) {
      if (!(e instanceof FileNotFoundException)) throw e;
      String fullName = BASE_PATH + name;
      try (FileWriter writer = new FileWriter(fullName)) {
        writer.write(text);
      }
      fail("No output text found. Created.");
    }
  }

  @Test
  public void test1() throws Exception {
    doTest();
  }

  @Test
  public void test2() throws Exception {
    doTest();
  }
}
