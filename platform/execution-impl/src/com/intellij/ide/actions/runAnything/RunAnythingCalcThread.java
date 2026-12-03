// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.ide.actions.runAnything;

import com.intellij.ide.actions.runAnything.groups.RunAnythingCompletionGroup;
import com.intellij.ide.actions.runAnything.groups.RunAnythingGeneralGroup;
import com.intellij.ide.actions.runAnything.groups.RunAnythingGroup;
import com.intellij.ide.actions.runAnything.groups.RunAnythingRecentGroup;
import com.intellij.ide.actions.runAnything.items.RunAnythingItem;
import com.intellij.openapi.actionSystem.DataContext;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Computable;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.List;

final class RunAnythingCalcThread implements Computable<RunAnythingSearchListModel> {
  private final @NotNull String myPattern;
  private final @NotNull DataContext myDataContext;
  private final @NotNull Project myProject;

  RunAnythingCalcThread(@NotNull Project project, @NotNull DataContext context, @NotNull String pattern) {
    myProject = project;
    myPattern = pattern;
    myDataContext = context;
  }

  @Override
  public RunAnythingSearchListModel compute() {
    List<RunAnythingItem> items;
    RunAnythingSearchListModel model;

    if (RunAnythingPopupUI.isHelpMode(myPattern)) {
      model = new RunAnythingSearchListModel.RunAnythingHelpListModel(myProject);
      items = buildHelpGroups((RunAnythingSearchListModel.RunAnythingHelpListModel)model);
      model.addAll(0, items);
    }
    else {
      model = new RunAnythingSearchListModel.RunAnythingMainListModel(myProject);
      items = buildAllGroups(model);

      model.addAll(0, items);

      loadEntireSingleMatchedGroup(model, items);
    }

    return model;
  }

  private void loadEntireSingleMatchedGroup(@NotNull RunAnythingSearchListModel model, @NotNull List<RunAnythingItem> items) {
    RunAnythingGroup currentTitleGroup;
    RunAnythingGroup titleGroup = null;
    RunAnythingGroup moreGroup = null;
    int index = 0;

    for (int i = 0; i < items.size(); i++) {
      // check for single group (and optionally recent group) in the result list
      currentTitleGroup = model.findGroupByTitleIndex(i);
      if (currentTitleGroup instanceof RunAnythingRecentGroup) {
        continue;
      }

      if (currentTitleGroup != null) {
        if (titleGroup == null) {
          titleGroup = currentTitleGroup;
        }
        else {
          return;
        }
      }

      moreGroup = model.findGroupByMoreIndex(i);
      if (moreGroup == null) {
        continue;
      }

      if (moreGroup instanceof RunAnythingRecentGroup) {
        moreGroup = null;
        continue;
      }

      index = i;
    }

    if (moreGroup != null) {
      RunAnythingPopupUI.insert(moreGroup, model, myDataContext, myPattern, index, 100);
    }
  }

  private @NotNull List<RunAnythingItem> buildHelpGroups(@NotNull RunAnythingSearchListModel.RunAnythingHelpListModel model) {
    List<RunAnythingItem> items = new ArrayList<>();

    model.getGroups().forEach(group -> {
      group.collectItems(myDataContext, items, RunAnythingPopupUI.trimHelpPattern(myPattern));
    });

    return items;
  }

  private @NotNull List<RunAnythingItem> buildAllGroups(@NotNull RunAnythingSearchListModel model) {
    List<RunAnythingItem> items = new ArrayList<>();
    if (myPattern.trim().isEmpty()) {
      RunAnythingGroup recentGroup =
        model.getGroups().stream().filter(group -> group instanceof RunAnythingRecentGroup).findFirst().orElse(null);
      assert recentGroup != null;
      recentGroup.collectItems(myDataContext, items, myPattern);
    }
    else {
      buildCompletionGroups(myDataContext, items, model);
    }

    return items;
  }

  private void buildCompletionGroups(@NotNull DataContext dataContext,
                                     @NotNull List<RunAnythingItem> items,
                                     @NotNull RunAnythingSearchListModel model) {
    if (DumbService.getInstance(myProject).isDumb()) {
      return;
    }

    model.getGroups().stream()
      .filter(group -> group instanceof RunAnythingCompletionGroup ||
                       group instanceof RunAnythingGeneralGroup ||
                       group instanceof RunAnythingRecentGroup)
      .filter(group -> RunAnythingCache.getInstance(myProject).isGroupVisible(group))
      .forEach(group -> {
        group.collectItems(dataContext, items, myPattern);
      });
  }
}