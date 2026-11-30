// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.lang.properties;

import com.intellij.codeInsight.HeavyJavaCodeInsightFixture;
import com.intellij.find.FindManager;
import com.intellij.find.findUsages.FindUsagesHandler;
import com.intellij.find.findUsages.FindUsagesManager;
import com.intellij.find.findUsages.FindUsagesOptions;
import com.intellij.find.findUsages.JavaClassFindUsagesOptions;
import com.intellij.find.impl.FindManagerImpl;
import com.intellij.lang.findUsages.LanguageFindUsages;
import com.intellij.lang.properties.psi.Property;
import com.intellij.openapi.application.PluginPathManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.psi.PsiReference;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.search.searches.ReferencesSearch;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.usageView.UsageInfo;
import com.intellij.util.CommonProcessors;
import com.intellij.util.Processor;
import org.junit.jupiter.api.Test;

import static com.intellij.codeInsight.HeavyJavaCodeInsightFixture.heavyJavaCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * @author Maxim.Mossienko
 */
@TestApplication
public class PropertiesFindUsagesTest {
  private static final String BASE_PATH = "testData/findUsages/";

  private final TestFixture<HeavyJavaCodeInsightFixture> heavyFixture =
    heavyJavaCodeInsightFixture(PluginPathManager.getPluginHomePath("java-i18n") + "/");

  @Test
  public void testFindUsages() {
    heavyFixture.get().configureByFile(BASE_PATH+"xx.properties", BASE_PATH);

    PsiReference[] references = findReferences();
    assertEquals(1, references.length);
    assertEquals("X.java", ReadAction.computeBlocking(() -> references[0].getElement().getContainingFile().getName()));
  }
  @Test
  public void testFindUsagesInPropValue() {
    heavyFixture.get().configureByFile(BASE_PATH+"Y.java", BASE_PATH);

    UsageInfo[] usages = findUsages();
    assertEquals(1, usages.length);
    String fileName = ReadAction.computeBlocking(() -> {
      PsiElement element = usages[0].getElement();
      return element.getContainingFile().getName();
    });
    assertEquals("xx.properties", fileName);
  }

  @Test
  public void testFindUsagesInConditionalExpression() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    fixture.configureByFiles(BASE_PATH, BASE_PATH + "conditional.properties", BASE_PATH + "Conditional.java");

    PsiReference[] usages = ReadAction.computeBlocking(() -> {
      PsiElement element = fixture.getFile().findElementAt(fixture.getEditor().getCaretModel().getOffset());
      Property prop = PsiTreeUtil.getNonStrictParentOfType(element, Property.class);
      return ReferencesSearch.search(prop).toArray(PsiReference.EMPTY_ARRAY);
    });
    assertEquals(2, usages.length);
  }

  private static void processUsages(final PsiElement element,
                                    final FindUsagesOptions options,
                                    final Processor<? super UsageInfo> processor) {
    FindUsagesManager findUsagesManager = ((FindManagerImpl)FindManager.getInstance(element.getProject())).getFindUsagesManager();
    FindUsagesHandler handler = findUsagesManager.getFindUsagesHandler(element, false);
    assertNotNull(handler);
    handler.processElementUsages(element, processor, options);
  }

  private PsiReference[] findReferences() {
    PsiNamedElement namedElement = getElementAtCaret();

    return ReadAction.computeBlocking(() -> {
      GlobalSearchScope searchScope = GlobalSearchScope.allScope(heavyFixture.get().getProject());

      return ReferencesSearch.search(namedElement, searchScope, false).toArray(PsiReference.EMPTY_ARRAY);
    });
  }

  private UsageInfo[] findUsages() {
    PsiNamedElement namedElement = getElementAtCaret();
    JavaClassFindUsagesOptions options = new JavaClassFindUsagesOptions(heavyFixture.get().getProject());
    options.isFieldsUsages=true;
    options.isMethodsUsages=true;
    options.isUsages=true;
    CommonProcessors.CollectProcessor<UsageInfo> processor = new CommonProcessors.CollectProcessor<>();
    ReadAction.runBlocking(() -> processUsages(namedElement, options, processor));
    return processor.toArray(UsageInfo.EMPTY_ARRAY);
  }

  private PsiNamedElement getElementAtCaret() {
    HeavyJavaCodeInsightFixture fixture = heavyFixture.get();
    PsiNamedElement namedElement = ReadAction.computeBlocking(() -> {
      PsiElement element = fixture.getFile().findElementAt(fixture.getEditor().getCaretModel().getOffset());
      return PsiTreeUtil.getParentOfType(element, PsiNamedElement.class);
    });
    assertTrue(ReadAction.computeBlocking(() -> LanguageFindUsages.canFindUsagesFor(namedElement)), "Cannot find element in caret");
    return namedElement;
  }
}
