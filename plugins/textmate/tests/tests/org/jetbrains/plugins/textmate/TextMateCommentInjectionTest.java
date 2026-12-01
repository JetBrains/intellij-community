// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.plugins.textmate;

import com.intellij.lang.injection.InjectedLanguageManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.psi.PsiFile;
import com.intellij.psi.impl.DebugUtil;
import com.intellij.testFramework.PlatformTestUtil;
import org.jetbrains.annotations.NotNull;

import java.util.Set;

/**
 * Checks that a {@code language=} comment injects the language of a TextMate bundle. The comment names the language by a file extension.
 */
public class TextMateCommentInjectionTest extends TextMateAcceptanceTestCase {
  private static final Set<String> BUNDLES = Set.of("cpp");

  @Override
  protected Set<String> getLoadingBundles() {
    return BUNDLES;
  }

  @Override
  protected String getTestPath() {
    return "/injection";
  }

  public void testCommentInjectionInTextMate() {
    myFixture.configureByFile(getTestName(false) + ".html");
    String parseTree = ReadAction.computeBlocking(() -> toParseTreeText(myFixture.getFile()));
    PlatformTestUtil.assertSameLinesWithFile(getTestDataPath() + "/" + getTestName(false) + ".txt", parseTree);
  }

  private static @NotNull String toParseTreeText(@NotNull PsiFile file) {
    InjectedLanguageManager manager = InjectedLanguageManager.getInstance(file.getProject());
    return DebugUtil.psiToString(file, true, false, (psiElement, consumer) ->
      manager.enumerate(psiElement, (injectedPsi, _) -> consumer.consume(injectedPsi)));
  }
}
