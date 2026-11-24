// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.navigation;

import com.intellij.ide.actions.searcheverywhere.FileSearchEverywhereContributor;
import com.intellij.ide.actions.searcheverywhere.SearchEverywhereContributor;
import com.intellij.ide.util.scopeChooser.ScopeDescriptor;
import com.intellij.mock.MockProgressIndicator;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.actionSystem.ActionPlaces;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.actionSystem.CommonDataKeys;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.actionSystem.impl.SimpleDataContext;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Disposer;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.util.ObjectUtils;
import com.intellij.util.indexing.FindSymbolParameters;
import org.jetbrains.annotations.NotNull;

import java.util.List;

public final class ChooseByNameTestUtil {
  public static List<?> calcContributorElements(SearchEverywhereContributor<?> contributor, String text) {
    return contributor.search(text, new MockProgressIndicator(), ELEMENTS_LIMIT).getItems();
  }

  public static SearchEverywhereContributor<Object> createFileContributor(Project project,
                                                                          Disposable parentDisposable,
                                                                          PsiElement context,
                                                                          boolean everywhere) {
    TestFileContributor res = new TestFileContributor(createEvent(project, context));
    res.setEverywhere(everywhere);
    Disposer.register(parentDisposable, res);
    return res;
  }

  public static SearchEverywhereContributor<Object> createFileContributor(Project project, Disposable parentDisposable) {
    return createFileContributor(project, parentDisposable, null, false);
  }

  public static AnActionEvent createEvent(Project project, PsiElement context) {
    assert project != null;
    DataContext dataContext = SimpleDataContext.getProjectContext(project);
    PsiFile file = ObjectUtils.tryCast(context, PsiFile.class);
    if (file != null) {
      dataContext = SimpleDataContext.getSimpleContext(CommonDataKeys.PSI_FILE, file, dataContext);
    }

    return AnActionEvent.createFromDataContext(ActionPlaces.UNKNOWN, null, dataContext);
  }

  public static AnActionEvent createEvent(Project project) {
    return createEvent(project, null);
  }

  public static final Integer ELEMENTS_LIMIT = 30;

  private static class TestFileContributor extends FileSearchEverywhereContributor {
    private TestFileContributor(@NotNull AnActionEvent event) {
      super(event);
    }

    public void setEverywhere(boolean state) {
      myScopeDescriptor = new ScopeDescriptor(FindSymbolParameters.searchScopeFor(myProject, state));
    }

    @NotNull
    @Override
    public String getSearchProviderId() {
      return "FileSearchEverywhereContributor";
    }
  }
}
