// Copyright 2000-2021 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.refactoring;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.codeInsight.TargetElementUtil;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.psi.xml.XmlTag;
import com.intellij.refactoring.rename.RenameProcessor;
import com.intellij.refactoring.rename.RenameUtil;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.PlatformTestUtil;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.xml.XmlElementDescriptor;
import com.intellij.xml.impl.schema.XmlElementDescriptorImpl;

import java.io.File;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertTrue;

public abstract class XmlRenameTestCase {
  protected final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture;

  protected XmlRenameTestCase() {
    this(PlatformTestUtil.getCommunityPath().replace(File.separatorChar, '/') + "/xml/tests/testData/xmlRename/");
  }

  protected XmlRenameTestCase(String testDataPath) {
    heavyFixture = heavyJavaCodeInsightFixture(testDataPath);
  }

  protected void doTest(final String newName, String ext) throws Exception {
    final String name = heavyFixture.get().getTestName(false);
    doTest(newName,new String[] {name+ "."+ ext},name + "_after."+ ext);

    // if the dtd gets renamed then subsequent same renaming fails!
    doTest(newName,new String[] {name+ "."+ ext},name + "_after."+ ext);
  }

  protected void doTest(final String newName, String[] fileNames,String fileNameAfter) throws Exception {
    doTest(newName, fileNames, fileNameAfter, null);
  }

  protected void doTest(final String newName, String[] fileNames,String fileNameAfter, Runnable afterConfigure) throws Exception {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    VirtualFile[] files = new VirtualFile[fileNames.length];

    for (int i = 0; i < fileNames.length; i++) {
      files[i] = fixture.findVirtualFile( fileNames[i]);
    }
    fixture.configureByFiles(null, files);
    if (afterConfigure != null) afterConfigure.run();
    performAction(newName);
    fixture.checkResultByFile(  fileNameAfter);
  }

  protected void checkDescriptorRenamed() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    PsiFile file = fixture.getFile();
    Editor editor = fixture.getEditor();
    ReadAction.runBlocking(() -> {
      final PsiElement elementAt = file.findElementAt(editor.getCaretModel().getOffset());
      final XmlTag parentOfType = PsiTreeUtil.getParentOfType(elementAt, XmlTag.class);
      final XmlElementDescriptor descriptor = parentOfType.getDescriptor();
      assertTrue(descriptor instanceof XmlElementDescriptorImpl && parentOfType.getLocalName().equals(descriptor.getName()),
                 "Rename of another func dcl failed");
    });
  }

  protected PsiReference[] findReferencesToReferencedElementAtCaret() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Editor editor = fixture.getEditor();
    Project project = fixture.getProject();
    return ReadAction.computeBlocking(() -> {
      PsiElement element = TargetElementUtil.findTargetElement(editor, TargetElementUtil
                                                                         .ELEMENT_NAME_ACCEPTED |
                                                                       TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);

      final PsiReference[] references =
        ReferencesSearch.search(element, GlobalSearchScope.allScope(project), true).toArray(PsiReference.EMPTY_ARRAY);
      return references;
    });
  }

  protected void performAction(String newName) {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    Project project = fixture.getProject();
    EdtTestUtil.runInEdtAndWait(() -> {
      PsiElement element = TargetElementUtil.findTargetElement(fixture.getEditor(), TargetElementUtil
                                                                                      .ELEMENT_NAME_ACCEPTED |
                                                                                    TargetElementUtil.REFERENCED_ELEMENT_ACCEPTED);
      assertTrue(RenameUtil.isValidName(project, element, newName), newName + " is not a valid name");
      new RenameProcessor(project, element, newName, false, false).run();
    });
  }
}
