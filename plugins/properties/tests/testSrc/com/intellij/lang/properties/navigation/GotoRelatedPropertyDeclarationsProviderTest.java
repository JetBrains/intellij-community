// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.lang.properties.navigation;

import com.intellij.lang.properties.psi.Property;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.project.Project;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.containers.ContainerUtil;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.sharedCodeInsightProjectFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class GotoRelatedPropertyDeclarationsProviderTest {
  private static final TestFixture<Project> projectFixture = sharedCodeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = sharedCodeInsightFixture(projectFixture);

  @Test
  public void testReturnsPropertyInOtherLocales() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    myFixture.addFileToProject("p_fr.properties", "key=fr");
    PsiFile file = myFixture.addFileToProject("p.properties", "ke<caret>y=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(2, items.size());
      Set<String> fileNames = items.stream().map(i -> i.getElement().getContainingFile().getName()).collect(Collectors.toSet());
      assertEquals(Set.of("p_en.properties", "p_fr.properties"), fileNames);
    });
  }

  @Test
  public void testFallsBackToFileWhenKeyMissing() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    myFixture.addFileToProject("p_fr.properties", "other=fr");
    PsiFile file = myFixture.addFileToProject("p.properties", "ke<caret>y=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(2, items.size());
      // p_en has the key — navigates to the property element (inside the file)
      var enItem = ContainerUtil.find(items, i -> i.getElement().getContainingFile().getName().equals("p_en.properties"));
      assertNotNull(enItem);
      assertFalse(enItem.getElement() instanceof PsiFile);
      // p_fr doesn't have the key — navigates to the file itself
      var frItem = ContainerUtil.find(items, i -> i.getElement().getContainingFile().getName().equals("p_fr.properties"));
      assertNotNull(frItem);
      assertInstanceOf(PsiFile.class, frItem.getElement());
    });
  }

  @Test
  public void testExcludesCurrentFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "ke<caret>y=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(1, items.size());
      assertFalse(ContainerUtil.exists(items, i -> i.getElement().getContainingFile().getName().equals("p.properties")));
    });
  }

  @Test
  public void testFallsBackToFilesWhenNotOnProperty() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    myFixture.addFileToProject("p_fr.properties", "other=fr");
    PsiFile file = myFixture.addFileToProject("p.properties", "<caret>\nkey=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(2, items.size());
      assertTrue(ContainerUtil.and(items, i -> i.getElement() instanceof PsiFile));
    });
  }

  @Test
  public void testWorksWhenCaretOnValue() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "key=val<caret>ue");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      // Pass the leaf element at caret (inside value), not the Property node
      PsiElement leaf = file.findElementAt(myFixture.getCaretOffset());
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file, leaf));
      assertEquals(1, items.size());
      assertFalse(items.getFirst().getElement() instanceof PsiFile);
    });
  }

  @Test
  public void testWorksWhenCaretOnValueWithoutPsiElement() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "key=val<caret>ue");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      // Simulate real scenario: PSI_ELEMENT is null (no reference at value), but editor caret is on the value
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file, null));
      assertEquals(1, items.size());
      assertFalse(items.getFirst().getElement() instanceof PsiFile);
    });
  }

  @Test
  public void testWorksWhenCaretAtEndOfValue() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "key=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "key=value<caret>");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      // Caret is right after the last char of the value, PSI_ELEMENT may be null
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file, null));
      assertEquals(1, items.size());
      assertFalse(items.getFirst().getElement() instanceof PsiFile);
    });
  }

  @Test
  public void testEmptyForSingleFile() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    PsiFile file = myFixture.addFileToProject("p.properties", "key=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());
    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertTrue(items.isEmpty());
    });
  }

  @Test
  public void testResolvesEscapedKeyAcrossLocales() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "foo\\ bar=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "foo\\ b<caret>ar=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(1, items.size());
      var enItem = items.getFirst();
      assertEquals("p_en.properties", enItem.getElement().getContainingFile().getName());
      // Key matches — should navigate to the property, not fall back to the file
      assertFalse(enItem.getElement() instanceof PsiFile);
    });
  }

  @Test
  public void testResolvesUnicodeEscapedKeyAcrossLocales() {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.addFileToProject("p_en.properties", "A=en");
    PsiFile file = myFixture.addFileToProject("p.properties", "\\u004<caret>1=value");
    myFixture.configureFromExistingVirtualFile(file.getVirtualFile());

    ReadAction.run(() -> {
      var items = new GotoRelatedPropertyDeclarationsProvider().getItems(dataContext(file));
      assertEquals(1, items.size());
      var enItem = items.getFirst();
      assertEquals("p_en.properties", enItem.getElement().getContainingFile().getName());
      assertFalse(enItem.getElement() instanceof PsiFile);
    });
  }

  private DataContext dataContext(PsiFile file) {
    PsiElement property = PsiTreeUtil.getParentOfType(file.findElementAt(codeInsightFixture.get().getCaretOffset()), Property.class);
    return dataContext(file, property);
  }

  private DataContext dataContext(PsiFile file, PsiElement element) {
    var builder = SimpleDataContext.builder()
      .add(CommonDataKeys.PSI_FILE, file)
      .add(CommonDataKeys.PROJECT, file.getProject())
      .add(CommonDataKeys.EDITOR, codeInsightFixture.get().getEditor());
    if (element != null) {
      builder.add(CommonDataKeys.PSI_ELEMENT, element);
    }
    return builder.build();
  }

}
