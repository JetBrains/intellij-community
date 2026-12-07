// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.psi.resolve;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.completion.TagNameReferenceCompletionProvider;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.StandardFileSystems;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.impl.source.xml.TagNameReference;
import com.intellij.psi.xml.XmlElementDecl;
import com.intellij.psi.xml.XmlTag;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.CollectConsumer;
import com.intellij.xml.util.XmlUtil;
import org.junit.jupiter.api.Test;

import java.io.File;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.REFERENCE_MARKER;
import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class XmlResolveTest {
  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/psi/resolve/");

  @Test
  public void testDtdDescriptor1() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlElementDecl);
  }

  @Test
  public void testEmptyNamespaces() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlElementDecl);
  }

  @Test
  public void testOuterDtdDescriptor1() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());

    assertTrue(target instanceof XmlElementDecl);
    CollectConsumer<LookupElement> consumer = new CollectConsumer<>();
    ReadAction.runBlocking(() -> TagNameReferenceCompletionProvider.collectCompletionVariants((TagNameReference) ref, consumer));
    assertEquals(1, consumer.getResult().size());
    assertEquals("tag1", consumer.getResult().iterator().next().getLookupString());
  }

  @Test
  public void testCompoundDtdDescriptor1() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlElementDecl);
  }

  @Test
  public void testCompoundDtdDescriptor2() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlElementDecl);
  }

  @Test
  public void testDtdDescriptor2() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertEquals("simple.dtd", ReadAction.computeBlocking(() -> target.getContainingFile().getName()));
  }

  @Test
  public void testSimpleSchema() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlTag);
  }

  @Test
  public void testSchemaWithIncludes() throws Exception{
    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlTag);
  }

  @Test
  public void testSimpleSchemaFromResources() throws Exception{
    final String url = "http://test";
    ExternalResourceManagerExBase.registerResourceTemporarily(
      url,
      PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/psi/resolve/schema/simple.xsd",
      heavyFixture.get().getTestRootDisposable());

    PsiReference ref = configure();
    PsiElement target = ReadAction.computeBlocking(() -> ref.resolve());
    assertTrue(target instanceof XmlTag);
  }

  private PsiReference configure() throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    String filePath = fixture.getTestName(false) + ".xml";
    final String fullPath = PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/psi/resolve/" + filePath;
    final VirtualFile vFile = StandardFileSystems.local().findFileByPath(fullPath.replace(File.separatorChar, '/'));
    assertNotNull(vFile, "file " + filePath + " not found");

    String fileText = StringUtil.convertLineSeparators(VfsUtilCore.loadText(vFile));
    int offset = fileText.indexOf(REFERENCE_MARKER);
    assertTrue(offset >= 0);
    String text = fileText.substring(0, offset) + fileText.substring(offset + REFERENCE_MARKER.length());

    PsiFile myFile = fixture.createFile(vFile.getName(), text);
    myFile.putUserData(XmlUtil.TEST_PATH, vFile.getParent().getPath());
    return ReadAction.computeBlocking(() -> myFile.findReferenceAt(offset));
  }
}
