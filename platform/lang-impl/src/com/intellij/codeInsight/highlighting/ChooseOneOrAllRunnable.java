// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.codeInsight.highlighting;

import com.intellij.codeInsight.CodeInsightBundle;
import com.intellij.ide.util.PsiElementRenderingInfo;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.editor.Editor;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.platform.backend.presentation.TargetPresentation;
import com.intellij.psi.PsiElement;
import com.intellij.ui.list.TargetPopup;
import com.intellij.util.concurrency.AppExecutorUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import javax.swing.ListSelectionModel;
import java.util.ArrayList;
import java.util.List;

/**
 * Shows a popup to choose one of the elements or all of them.
 * The popup computes the order and the presentation of the rows in the background.
 */
@ApiStatus.Internal
public abstract class ChooseOneOrAllRunnable<T extends PsiElement> implements Runnable {
  private final List<? extends T> myElements;
  private final Editor myEditor;

  private final @NlsContexts.PopupTitle String myTitle;

  public ChooseOneOrAllRunnable(@NotNull List<? extends T> elements, @NotNull Editor editor, @NotNull @NlsContexts.PopupTitle String title) {
    myElements = elements;
    myEditor = editor;
    myTitle = title;
  }

  protected abstract void selected(@NotNull List<? extends T> elements);

  protected abstract @NotNull PsiElementRenderingInfo<? super T> getRenderingInfo();

  @Override
  public void run() {
    if (myElements.size() == 1) {
      selected(myElements);
    }
    else if (myElements.size() > 1) {
      if (ApplicationManager.getApplication().isUnitTestMode()) {
        selected(sortElements());
        return;
      }
      ReadAction.nonBlocking(this::createRows)
        .expireWhen(myEditor::isDisposed)
        .finishOnUiThread(ModalityState.defaultModalityState(), this::showPopup)
        .submit(AppExecutorUtil.getAppExecutorService());
    }
  }

  private @NotNull List<? extends T> sortElements() {
    return ContainerUtil.sorted(myElements, PsiElementRenderingInfo.getComparator(getRenderingInfo()));
  }

  private @NotNull List<Row<T>> createRows() {
    List<? extends T> elements = sortElements();
    List<Row<T>> rows = new ArrayList<>();
    String allText = CodeInsightBundle.message("highlight.thrown.exceptions.chooser.all.entry");
    rows.add(new AllRow<>(elements, TargetPresentation.builder(allText).presentation()));
    for (T element : elements) {
      rows.add(new ElementRow<>(element, PsiElementRenderingInfo.targetPresentation(element, getRenderingInfo())));
    }
    return rows;
  }

  private void showPopup(@NotNull List<Row<T>> rows) {
    TargetPopup.buildTargetPopup(rows, Row::presentation, row -> selected(switch (row) {
        case AllRow<T> allRow -> allRow.elements();
        case ElementRow<T> elementRow -> List.of(elementRow.element());
      }))
      .setSelectionMode(ListSelectionModel.SINGLE_SELECTION)
      .setTitle(myTitle)
      .createPopup()
      .showInBestPositionFor(myEditor);
  }

  private sealed interface Row<T> permits AllRow, ElementRow {
    @NotNull TargetPresentation presentation();
  }

  private record AllRow<T>(@NotNull List<? extends T> elements, @NotNull TargetPresentation presentation) implements Row<T> {
  }

  private record ElementRow<T>(@NotNull T element, @NotNull TargetPresentation presentation) implements Row<T> {
  }
}
