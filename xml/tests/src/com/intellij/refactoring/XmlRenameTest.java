// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.refactoring;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.javaee.ExternalResourceManagerExBase;
import com.intellij.psi.PsiReference;
import com.intellij.testFramework.junit5.TestApplication;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * @author Maxim.Mossienko
 */
@TestApplication
public class XmlRenameTest extends XmlRenameTestCase {

  @Test
  public void test1() throws Exception {
    doTest("anothertag","xml");
  }
  @Test
  public void test2() throws Exception {
    doTest("anothertag","xml");
  }
  @Test
  public void test5() throws Exception {
    doTest("mine","xml");
  }

  @Test
  public void test6() throws Exception {
    final String testName = heavyFixture.get().getTestName(false);
    doTest("id2",new String[] {testName+ ".dtd",testName+".xml"},testName + "_after.dtd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(2,references.length);
  }

  @Test
  public void test7() throws Exception {
    final String testName = heavyFixture.get().getTestName(false);
    doTest("my-event",new String[] {testName+ ".xsd",testName+".xml"},testName + "_after.xsd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(2,references.length);
  }

  @Test
  public void test8() throws Exception {
    final String testName = heavyFixture.get().getTestName(false);
    doTest("my-id",new String[] {testName+ ".dtd",testName+".xml"},testName + "_after.dtd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(1,references.length);
  }

  @Test
  public void test9() throws Exception {
    final String testName = heavyFixture.get().getTestName(false);
    doTest("9_2.dtd",new String[] {testName+".xml", testName+ ".dtd"},testName + "_after.xml");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(1,references.length);
  }

  @Test
  public void test3() throws Exception {
    String testName = heavyFixture.get().getTestName(false);
    doTest("span",new String[] {testName+ ".html","html.dtd"},testName + "_after.html");
    doTest("another-tag","xml");
  }

  @Test
  public void testSchemaRename() throws Exception {
    String location = "SchemaRename.xsd";
    String url = "http://aaa.bbb";
    ExternalResourceManagerExBase.registerResourceTemporarily(url, location, heavyFixture.get().getTestRootDisposable());

    doTest("New-Company",new String[] {"SchemaRename.xml",location},"SchemaRename_after.xml");

    checkDescriptorRenamed();

    doTest("New-Company",new String[] {"SchemaRename_2.xml",location},"SchemaRename_2_after.xml");
    checkDescriptorRenamed();

  }

  @Test
  public void testSchemaRename2() throws Exception {
    String location = "SchemaRename2.xsd";
    String url = "http://aaa.bbb";
    ExternalResourceManagerExBase.registerResourceTemporarily(url, location, heavyFixture.get().getTestRootDisposable());

    doTest(
    "NewCompany",
    new String[] {location,"SchemaRename2.xml","SchemaRename2_2.xml"},
      "SchemaRename2_after.xsd",
    () -> assertEquals(7, findReferencesToReferencedElementAtCaret().length)
    );

    assertEquals(7, findReferencesToReferencedElementAtCaret().length);
  }

  @Test
  public void testSchemaRenameForElementAnotherNamespace() throws Exception {
    doTest("NewCompany",new String[] {"SchemaRename3.xsd","SchemaRename3_2.xsd"},"SchemaRename3_after.xsd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(3,references.length);
  }

  @Test
  public void testSchemaRenameForComplexType() throws Exception {
    doTest("NewCompany2",new String[] {"SchemaRename4.xsd"},"SchemaRename4_after.xsd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(3,references.length);
  }

  @Test
  public void testRenameDtdUsedViaEntity() throws Exception {
    final String testName = heavyFixture.get().getTestName(false);
    doTest("anothertag",new String[] {testName+".dtd",testName + ".xml"},testName + "_after.dtd");
    final PsiReference[] references = findReferencesToReferencedElementAtCaret();
    assertEquals(6,references.length);
  }
  
  @Test
  public void testRenameNamespacePrefix() throws Exception {
    doTest("xxx", "xsd");
  }

  @Test
  public void testRenameInsideCDATA() throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.configureByFiles("insideCDATA", "insideCDATA/RenameInsideCDATA.xml");
    performAction("Shorten");
    fixture.checkResultByFile("insideCDATA/RenameInsideCDATA_after.xml");
  }
}
