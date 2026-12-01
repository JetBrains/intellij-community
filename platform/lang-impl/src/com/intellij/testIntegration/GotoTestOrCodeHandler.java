// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.testIntegration;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.codeInsight.navigation.GotoTargetHandler;
import com.intellij.codeInsight.navigation.NavigationUtil;
import com.intellij.icons.AllIcons;
import com.intellij.lang.LangBundle;
import com.intellij.navigation.ItemPresentation;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.pom.Navigatable;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.util.PsiUtilCore;
import com.intellij.util.ObjectUtils;
import com.intellij.util.SmartList;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

public class GotoTestOrCodeHandler extends GotoTargetHandler {
  @Override
  protected String getFeatureUsedKey() {
    return "navigation.goto.testOrCode";
  }

  @Override
  protected @Nullable GotoData getSourceAndTargetElements(final Editor editor, final PsiFile file) {
    PsiElement selectedElement = getSelectedElement(editor, file);
    PsiElement sourceElement = TestFinderHelper.findSourceElement(selectedElement);
    if (sourceElement == null) return null;

    List<AdditionalAction> actions = new SmartList<>();

    final List<PsiElement> candidates = Collections.synchronizedList(new ArrayList<>());
    if (TestFinderHelper.isTest(selectedElement)) {
      if (!ProgressManager.getInstance().runProcessWithProgressSynchronously(
        () -> {
          Collection<PsiElement> classes =
            ReadAction.computeBlocking(() -> TestFinderHelper.findClassesForTest(selectedElement));
          candidates.addAll(classes);
        },
        TestFinderHelper.getSearchingForClassesForTestProgressTitle(selectedElement), true, file.getProject())) {
        return null;
      }
    }
    else {
      final Ref<Boolean> navigateToTestImmediatelyRef = new Ref<>(false);
      if (!ProgressManager.getInstance().runProcessWithProgressSynchronously(
        () -> {
          Collection<PsiElement> tests = ReadAction.computeBlocking(() -> TestFinderHelper.findTestsForClass(selectedElement));
          candidates.addAll(tests);
          navigateToTestImmediatelyRef.set(candidates.size() == 1 && TestFinderHelper.navigateToTestImmediately(candidates.get(0)));
        },
        TestFinderHelper.getSearchingForTestsForClassProgressTitle(selectedElement), true, file.getProject())) {
        return null;
      }

      if (!navigateToTestImmediatelyRef.get()) {
        List<TestCreator> creators = LanguageTestCreators.INSTANCE.allForLanguage(file.getLanguage());
        for (TestCreator creator : DumbService.getInstance(file.getProject()).filterByDumbAwareness(creators)) {
          if (!creator.isAvailable(file.getProject(), editor, file)) continue;
          actions.add(new AdditionalAction() {
            @Override
            public @NotNull String getText() {
              String text = creator instanceof ItemPresentation ? ((ItemPresentation)creator).getPresentableText() : null;
              return ObjectUtils.notNull(text, LangBundle.message("action.create.new.test.text"));
            }

            @Override
            public Icon getIcon() {
              Icon icon = creator instanceof ItemPresentation ? ((ItemPresentation)creator).getIcon(false) : null;
              return ObjectUtils.notNull(icon, AllIcons.Actions.IntentionBulb);
            }

            @Override
            public void execute() {
              creator.createTest(file.getProject(), editor, file);
            }
          });
        }
      }
    }

    return new GotoData(sourceElement, PsiUtilCore.toPsiElementArray(candidates), actions);
  }

  public static @NotNull PsiElement getSelectedElement(Editor editor, PsiFile file) {
    return PsiUtilCore.getElementAtOffset(file, editor.getCaretModel().getOffset());
  }

  @Override
  protected boolean shouldSortTargets() {
    return false;
  }

  @Override
  protected @NotNull String getChooserTitle(@NotNull PsiElement sourceElement, String name, int length, boolean finished) {
    String suffix = finished ? "" : " so far";
    if (TestFinderHelper.isTest(sourceElement)) {
      return CodeInsightBundle.message("goto.test.chooserTitle.subject", name, length, suffix);
    }
    else {
      return CodeInsightBundle.message("goto.test.chooserTitle.test", name, length, suffix);
    }
  }

  @Override
  protected @NotNull String getFindUsagesTitle(@NotNull PsiElement sourceElement, String name, int length) {
    if (TestFinderHelper.isTest(sourceElement)) {
      return CodeInsightBundle.message("goto.test.findUsages.subject.title", name);
    }
    else {
      return CodeInsightBundle.message("goto.test.findUsages.test.title", name);
    }
  }

  @Override
  protected @NotNull String getNotFoundMessage(@NotNull Project project, @NotNull Editor editor, @NotNull PsiFile file) {
    return CodeInsightBundle.message("goto.test.notFound");
  }

  @Override
  protected @Nullable String getAdText(PsiElement source, int length) {
    if (length > 0 && !TestFinderHelper.isTest(source)) {
      RunSelectedTestAdvertisement service = ApplicationManager.getApplication().getService(RunSelectedTestAdvertisement.class);
      if (service != null) {
        @Nls String advertisement = service.generateAdvertisementText();
        if (advertisement != null) return advertisement;
      }
    }
    return null;
  }

  @Override
  protected boolean useEditorFont() {
    return false;
  }

  @Override
  @ApiStatus.Internal
  protected void navigateToElement(@Nullable Project project, @NotNull Navigatable element) {
    if (element instanceof PsiElement) {
      NavigationUtil.activateFileWithPsiElement((PsiElement)element, true);
    }
    else {
      element.navigate(true);
    }
  }

  @Override
  @ApiStatus.Obsolete
  protected void navigateToElement(@NotNull Navigatable element) {
    navigateToElement(null, element);
  }
}
