// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.codeInsight.completion.modcompletion;

import com.intellij.codeInsight.completion.CompletionType;
import com.intellij.codeInsight.completion.LightModCompletionServiceImpl;
import com.intellij.codeInsight.template.postfix.settings.PostfixTemplateStorage;
import com.intellij.codeInsight.template.postfix.templates.LanguagePostfixTemplate;
import com.intellij.codeInsight.template.postfix.templates.PostfixModExpander;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplate;
import com.intellij.codeInsight.template.postfix.templates.PostfixTemplateProvider;
import com.intellij.lang.java.JavaLanguage;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.editor.Document;
import com.intellij.openapi.editor.Editor;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.testFramework.DumbModeTestUtils;
import com.intellij.testFramework.EdtTestUtil;
import com.intellij.testFramework.fixtures.LightJavaCodeInsightTestFixture;
import com.intellij.testFramework.fixtures.LightJavaProject;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaCodeInsightFixture;
import static com.intellij.testFramework.fixtures.LightJavaFixturesKt.lightJavaProjectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.disposableFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The postfix template provider of the ModCommand completion asks a template that is not dumb-aware for nothing in the dumb mode.
 * Such a template can read an index in each of its methods.
 */
@TestApplication
public final class PostfixModCompletionDumbModeTest {
  private static final TestFixture<LightJavaProject> projectFixture = lightJavaProjectFixture();
  private final TestFixture<LightJavaCodeInsightTestFixture> codeInsightFixture = lightJavaCodeInsightFixture(projectFixture);
  private final TestFixture<Disposable> disposableFixture = disposableFixture();

  /** The methods that the provider calls in the smart mode. The order of the calls is not a part of the contract. */
  private static final Set<String> SMART_MODE_CALLS = Set.of("getDescription", "isApplicableForModCommand", "createModExpander");

  @Test
  public void testTemplateThatIsNotDumbAwareGetsNoCallInDumbMode() {
    EdtTestUtil.runInEdtAndWait(() -> doTestTemplateThatIsNotDumbAwareGetsNoCallInDumbMode());
  }

  private void doTestTemplateThatIsNotDumbAwareGetsNoCallInDumbMode() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    ProbeProvider provider = new ProbeProvider();
    LanguagePostfixTemplate.LANG_EP.addExplicitExtension(JavaLanguage.INSTANCE, provider, disposableFixture.get());
    myFixture.configureByText("Test.java", """
      class Test {
        void test(String s) {
          s.probe<caret>
        }
      }
      """);
    int offset = myFixture.getCaretOffset();

    DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
      LightModCompletionServiceImpl.getItems(myFixture.getFile(), offset, 1, CompletionType.BASIC, item -> { });
    });
    assertEquals(List.of(), provider.myCalls);

    // The same request in the smart mode asks the template, so the check above is not empty.
    LightModCompletionServiceImpl.getItems(myFixture.getFile(), offset, 1, CompletionType.BASIC, item -> { });
    assertEquals(SMART_MODE_CALLS, Set.copyOf(provider.myCalls));
  }

  /** A template that the user saved in the settings. The storage of the templates must not ask it for its hash code. */
  @Test
  public void testStoredTemplateThatIsNotDumbAwareGetsNoCallInDumbMode() {
    EdtTestUtil.runInEdtAndWait(() -> doTestStoredTemplateThatIsNotDumbAwareGetsNoCallInDumbMode());
  }

  private void doTestStoredTemplateThatIsNotDumbAwareGetsNoCallInDumbMode() {
    LightJavaCodeInsightTestFixture myFixture = codeInsightFixture.get();
    ProbeProvider provider = new ProbeProvider();
    LanguagePostfixTemplate.LANG_EP.addExplicitExtension(JavaLanguage.INSTANCE, provider, disposableFixture.get());
    PostfixTemplateStorage storage = PostfixTemplateStorage.getInstance();
    // The storage is an application service. The test puts back the templates that it had before.
    List<PostfixTemplate> oldTemplates = storage.getTemplateList(provider);
    storage.setTemplates(provider, List.of(new ProbeTemplate(provider, "stored")));
    try {
      myFixture.configureByText("Test.java", """
        class Test {
          void test(String s) {
            s.stored<caret>
          }
        }
        """);
      int offset = myFixture.getCaretOffset();

      DumbModeTestUtils.runInDumbModeSynchronously(myFixture.getProject(), () -> {
        LightModCompletionServiceImpl.getItems(myFixture.getFile(), offset, 1, CompletionType.BASIC, item -> { });
      });
      assertEquals(List.of(), provider.myCalls);

      // The same request in the smart mode asks the templates, so the check above is not empty.
      LightModCompletionServiceImpl.getItems(myFixture.getFile(), offset, 1, CompletionType.BASIC, item -> { });
      assertEquals(SMART_MODE_CALLS, Set.copyOf(provider.myCalls));
    }
    finally {
      storage.setTemplates(provider, oldTemplates);
    }
  }

  private static final class ProbeProvider implements PostfixTemplateProvider {
    private final List<String> myCalls = new ArrayList<>();
    private final Set<PostfixTemplate> myTemplates = Set.of(new ProbeTemplate(this, "probe"));

    @Override
    public @NotNull Set<PostfixTemplate> getTemplates() {
      return myTemplates;
    }

    @Override
    public boolean isTerminalSymbol(char currentChar) {
      return currentChar == '.';
    }

    @Override
    public void preExpand(@NotNull PsiFile file, @NotNull Editor editor) {
    }

    @Override
    public void afterExpand(@NotNull PsiFile file, @NotNull Editor editor) {
    }

    @Override
    public @NotNull PsiFile preCheck(@NotNull PsiFile copyFile, @NotNull Editor realEditor, int currentOffset) {
      return copyFile;
    }
  }

  /** A template that is not dumb-aware and records the calls of the methods that the provider can cause before it copies the file. */
  private static final class ProbeTemplate extends PostfixTemplate {
    private final ProbeProvider myProbeProvider;

    ProbeTemplate(ProbeProvider provider, String name) {
      super(name, name, name, provider);
      myProbeProvider = provider;
    }

    /** The hash code of a template calls this method, so a set of templates calls it. */
    @Override
    public @NotNull String getDescription() {
      myProbeProvider.myCalls.add("getDescription");
      return "probe";
    }

    @Override
    public boolean isApplicableForModCommand() {
      myProbeProvider.myCalls.add("isApplicableForModCommand");
      return true;
    }

    @Override
    public @Nullable PostfixModExpander createModExpander() {
      myProbeProvider.myCalls.add("createModExpander");
      return null;
    }

    @Override
    public boolean isApplicable(@NotNull PsiElement context, @NotNull Document copyDocument, int newOffset) {
      return false;
    }

    @Override
    public void expand(@NotNull PsiElement context, @NotNull Editor editor) {
    }
  }
}
