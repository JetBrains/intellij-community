// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package de.plushnikov.intellij.plugin.postfix;

import com.intellij.codeInsight.completion.CompletionItemLookupElement;
import com.intellij.codeInsight.lookup.LookupElement;
import com.intellij.codeInsight.template.impl.TemplateManagerImpl;
import com.intellij.codeInsight.template.impl.TemplateState;
import com.intellij.codeInsight.template.postfix.completion.PostfixTemplateModCompletionItemProvider;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.ui.ChooserInterceptor;
import com.intellij.ui.UiInterceptors;
import com.intellij.util.containers.ContainerUtil;
import de.plushnikov.intellij.plugin.LombokTestUtil;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static de.plushnikov.intellij.plugin.LombokFixturesKt.lombokCodeInsightFixture;
import static org.junit.jupiter.api.Assertions.assertNotNull;

@TestApplication
public class LombokVarPostfixTemplateTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture(LombokTestUtil.LOMBOK_JAVA_1_8_DESCRIPTOR);
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lombokCodeInsightFixture(projectFixture);

  @Test
  public void testSimpleVarl() {
    doTest("/postfix/varl/");
  }

  @Test
  public void testSimpleVal() {
    doTest("/postfix/val/");
  }

  @Test
  public void testStreamStepVal() {
    UiInterceptors.register(new ChooserInterceptor(List.of("Create variable inside current lambda", "Extract as 'map' operation"),
                                                   "Extract as 'map' operation"));
    doTest("/postfix/valStream/");
  }

  @Test
  public void testStreamStepValModCommand() {
    UiInterceptors.register(new ChooserInterceptor(List.of("Create variable inside current lambda", "Extract as 'map' operation"),
                                                   "Extract as 'map' operation"));
    EdtTestUtil.runInEdtAndWait(() -> {
      LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
      TemplateManagerImpl.setTemplateTesting(myFixture.getTestRootDisposable());
      Registry.get("postfix.template.mod.completion.enabled").setValue(true, myFixture.getTestRootDisposable());
      String pathSuffix = "/postfix/valStream/";
      myFixture.configureByFile(pathSuffix + myFixture.getTestName(true) + ".java");
      LookupElement[] elements = myFixture.completeBasic();
      LookupElement valItem = ContainerUtil.find(elements, element ->
        element instanceof CompletionItemLookupElement lookupElement &&
        lookupElement.item() instanceof PostfixTemplateModCompletionItemProvider.PostfixModCompletionItem item &&
        ((PostfixTemplate)item.contextObject()).getKey().equals(".val"));
      assertNotNull(valItem);
      myFixture.getLookup().setCurrentItem(valItem);
      myFixture.type('\t');
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      TemplateState state = TemplateManagerImpl.getTemplateState(myFixture.getEditor());
      if (state != null) {
        WriteCommandAction.runWriteCommandAction(myFixture.getProject(), () -> state.gotoEnd(false));
      }
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
      myFixture.checkResultByFile(pathSuffix + myFixture.getTestName(true) + "_after.java", true);
    });
  }

  protected void doTest(String pathSuffix) {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    myFixture.configureByFile(pathSuffix + myFixture.getTestName(true) + ".java");
    myFixture.type('\t');
    myFixture.checkResultByFile(pathSuffix + myFixture.getTestName(true) + "_after.java", true);
  }
}
