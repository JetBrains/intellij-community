// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.daemon.impl.quickfix;

import com.intellij.codeInsight.daemon.impl.actions.AddImportAction;
import com.intellij.codeInsight.hint.QuestionAction;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.popup.ListPopupStepEx;
import com.intellij.openapi.ui.popup.PopupStep;
import com.intellij.openapi.ui.popup.util.BaseListPopupStep;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiClassOwner;
import com.intellij.psi.PsiDocCommentOwner;
import com.intellij.psi.PsiDocumentManager;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiMember;
import com.intellij.psi.SmartPsiElementPointer;
import com.intellij.psi.presentation.java.ClassPresentationUtil;
import com.intellij.psi.util.PsiUtil;
import com.intellij.ui.popup.list.ListPopupImpl;
import com.intellij.ui.popup.list.PopupListElementRenderer;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.concurrency.annotations.RequiresBackgroundThread;
import com.intellij.util.concurrency.annotations.RequiresReadLock;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.StatusText;
import org.jetbrains.annotations.Nls;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.Icon;
import javax.swing.JList;
import javax.swing.ListCellRenderer;
import java.awt.font.TextAttribute;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

abstract class StaticImportMemberQuestionAction<T extends PsiMember> implements QuestionAction {
  private static final Logger LOG = Logger.getInstance(StaticImportMemberQuestionAction.class);
  private final Project myProject;
  private final Editor myEditor;
  private final List<? extends T> myCandidates;
  private final SmartPsiElementPointer<? extends PsiElement> myRef;
  private final @NotNull @Nls String myMessage;

  StaticImportMemberQuestionAction(@NotNull Project project,
                                   Editor editor,
                                   @NotNull List<? extends T> candidates,
                                   @NotNull SmartPsiElementPointer<? extends PsiElement> ref,
                                   @NotNull @Nls String selectorTitle) {
    myProject = project;
    myEditor = editor;
    myCandidates = candidates;
    myRef = ref;
    myMessage = selectorTitle;
  }

  protected @NotNull @NlsContexts.PopupTitle String getPopupTitle() {
    return myMessage;
  }

  @Override
  public boolean execute() {
    PsiDocumentManager.getInstance(myProject).commitAllDocuments();

    PsiElement element = myRef.getElement();
    if (element == null || !element.isValid()){
      return false;
    }

    for (T targetMethod : myCandidates) {
      if (!targetMethod.isValid()) {
        return false;
      }
    }

    if (myCandidates.size() == 1){
      doImport(myCandidates.getFirst());
    }
    else{
      chooseAndImport(myEditor, myProject);
    }
    return true;
  }

  abstract protected void doImport(@NotNull T toImport);

  private void chooseAndImport(@NotNull Editor editor, @NotNull Project project) {
    if (ApplicationManager.getApplication().isUnitTestMode()) {
      doImport(myCandidates.getFirst());
      return;
    }
    ReadAction.nonBlocking(() -> ContainerUtil.map(myCandidates, member -> Candidate.create(member)))
      .expireWhen(editor::isDisposed)
      .finishOnUiThread(ModalityState.defaultModalityState(), candidates -> showPopup(editor, project, candidates))
      .submit(AppExecutorUtil.getAppExecutorService());
  }

  private void showPopup(@NotNull Editor editor, @NotNull Project project, @NotNull List<Candidate<T>> candidates) {
    CandidateStep<T> step = new CandidateStep<>(getPopupTitle(), candidates, project, this::doImport);
    new ListPopupImpl(project, step) {
      @Override
      protected ListCellRenderer<?> getListElementRenderer() {
        return new CandidateRenderer(this);
      }
    }.showInBestPositionFor(editor);
  }

  /**
   * Shows a candidate as the class and member name, with the package as the secondary text.
   * A candidate is final and has a substep, as in the intention popup.
   * Enter imports the candidate, and the "more" button opens the step that excludes its name from the auto-import.
   */
  private static final class CandidateStep<T extends PsiMember> extends BaseListPopupStep<Candidate<T>>
    implements ListPopupStepEx<Candidate<T>> {
    private final @NotNull Project myProject;
    private final @NotNull Consumer<? super T> myOnChosen;

    CandidateStep(@NotNull @NlsContexts.PopupTitle String title,
                  @NotNull List<Candidate<T>> candidates,
                  @NotNull Project project,
                  @NotNull Consumer<? super T> onChosen) {
      super(title, candidates);
      myProject = project;
      myOnChosen = onChosen;
    }

    @Override
    public boolean isAutoSelectionEnabled() {
      return false;
    }

    @Override
    public boolean isSpeedSearchEnabled() {
      return true;
    }

    @Override
    public PopupStep<?> onChosen(Candidate<T> selectedValue, boolean finalChoice) {
      if (finalChoice) {
        return doFinalStep(() -> {
          PsiDocumentManager.getInstance(myProject).commitAllDocuments();
          if (selectedValue.member().isValid()) {
            myOnChosen.accept(selectedValue.member());
          }
        });
      }
      return AddImportAction.getExcludesStep(myProject, selectedValue.qualifiedName());
    }

    @Override
    public boolean hasSubstep(Candidate<T> selectedValue) {
      return true;
    }

    @Override
    public boolean isFinal(Candidate<T> value) {
      return true;
    }

    @Override
    public @NotNull String getTextFor(Candidate<T> value) {
      return value.presentation().getPresentableText();
    }

    @Override
    public Icon getIconFor(Candidate<T> value) {
      return value.presentation().getIcon();
    }

    @Override
    public @Nullable String getSecondaryTextFor(Candidate<T> value) {
      return value.presentation().getContainerText();
    }

    @Override
    public @Nullable String getTooltipTextFor(Candidate<T> value) {
      return value.presentation().getLocationText();
    }

    @Override
    public void setEmptyText(@NotNull StatusText emptyText) {
    }
  }

  /**
   * Strikes out the text of a deprecated candidate. The renderer reuses one label for all rows, so it sets the font for each row.
   */
  private static final class CandidateRenderer extends PopupListElementRenderer<Object> {
    CandidateRenderer(@NotNull ListPopupImpl popup) {
      super(popup);
    }

    @Override
    protected void customizeComponent(JList<?> list, Object value, boolean isSelected) {
      super.customizeComponent(list, value, isSelected);
      boolean deprecated = value instanceof Candidate<?> candidate && candidate.deprecated();
      myTextLabel.setFont(myTextLabel.getFont().deriveFont(Map.of(TextAttribute.STRIKETHROUGH, deprecated)));
    }
  }

  /**
   * Holds the data of a popup row, which the popup computes in the background.
   *
   * @param qualifiedName the name that the excludes step of the row suggests to exclude from the auto-import
   */
  private record Candidate<T extends PsiMember>(@NotNull T member,
                                                @Nullable String qualifiedName,
                                                @NotNull TargetPresentation presentation,
                                                boolean deprecated) {
    private static final PsiElementRenderingInfo<PsiMember> RENDERING_INFO = new PsiElementRenderingInfo<>() {
      @Override
      public @NotNull String getPresentableText(@NotNull PsiMember element) {
        PsiClass aClass = element.getContainingClass();
        LOG.assertTrue(aClass != null);
        return ClassPresentationUtil.getNameForClass(aClass, false) + "." + element.getName();
      }

      @Override
      public @Nullable String getContainerText(@NotNull PsiMember element) {
        return element.getContainingFile() instanceof PsiClassOwner owner && !owner.getPackageName().isEmpty()
               ? owner.getPackageName()
               : null;
      }
    };

    /**
     * A member of a deprecated class is deprecated too, also when the member has no deprecation of its own.
     */
    @RequiresReadLock
    @RequiresBackgroundThread
    static <T extends PsiMember> @NotNull Candidate<T> create(@NotNull T member) {
      PsiClass containingClass = member.getContainingClass();
      boolean deprecated = member instanceof PsiDocCommentOwner owner && owner.isDeprecated() ||
                           containingClass != null && containingClass.isDeprecated();
      return new Candidate<>(member, PsiUtil.getMemberQualifiedName(member),
                             PsiElementRenderingInfo.targetPresentation(member, RENDERING_INFO), deprecated);
    }
  }
}
