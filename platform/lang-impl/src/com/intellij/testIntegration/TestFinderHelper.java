// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.

package com.intellij.testIntegration;

import com.intellij.lang.LangBundle;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Comparing;
import com.intellij.openapi.util.NlsContexts;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiNamedElement;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.text.NameUtilCore;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.Unmodifiable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Asks the {@link TestFinder} extensions. While the project of the element is dumb, each method asks only the dumb-aware finders.
 */
public final class TestFinderHelper {
  public static PsiElement findSourceElement(final @NotNull PsiElement from) {
    return findSourceElement(from, getFinders(from));
  }

  static PsiElement findSourceElement(@NotNull PsiElement from, @NotNull List<? extends TestFinder> finders) {
    for (TestFinder each : finders) {
      PsiElement result = each.findSourceElement(from);
      if (result != null) return result;
    }
    return null;
  }

  public static Collection<PsiElement> findTestsForClass(final @NotNull PsiElement element) {
    Collection<PsiElement> result = new LinkedHashSet<>();
    for (TestFinder each : getFinders(element)) {
      result.addAll(each.findTestsForClass(element));
    }
    return result;
  }

  public static Collection<PsiElement> findClassesForTest(final @NotNull PsiElement element) {
    Collection<PsiElement> result = new LinkedHashSet<>();
    for (TestFinder each : getFinders(element)) {
      result.addAll(each.findClassesForTest(element));
    }
    return result;
  }

  public static boolean isTest(PsiElement element) {
    if (element == null) return false;
    return isTest(element, getFinders(element));
  }

  static boolean isTest(@NotNull PsiElement element, @NotNull List<? extends TestFinder> finders) {
    for (TestFinder each : finders) {
      if (each.isTest(element)) return true;
    }
    return false;
  }

  @ApiStatus.Experimental
  public static boolean navigateToTestImmediately(@NotNull PsiElement element) {
    for (TestFinder each : getFinders(element)) {
      if (each.navigateToTestImmediately(element)) {
        return true;
      }
    }
    return false;
  }

  public static @NotNull @NlsContexts.ProgressTitle String getSearchingForTestsForClassProgressTitle(@NotNull PsiElement element) {
    List<TestFinder> finders = getFinders(element);
    Set<String> titles = ContainerUtil.map2SetNotNull(finders, finder -> finder.getSearchingForTestsForClassProgressTitle(element));
    return ContainerUtil.getOnlyItem(titles, LangBundle.message("progress.title.searching.for.tests.for.class"));
  }

  public static @NotNull @NlsContexts.ProgressTitle String getSearchingForClassesForTestProgressTitle(@NotNull PsiElement element) {
    List<TestFinder> finders = getFinders(element);
    Set<String> titles = ContainerUtil.map2SetNotNull(finders, finder -> finder.getSearchingForClassesForTestProgressTitle(element));
    return ContainerUtil.getOnlyItem(titles, LangBundle.message("progress.title.searching.for.classes.for.test"));
  }

  public static List<TestFinder> getFinders() {
    return TestFinder.EP_NAME.getExtensionList();
  }

  /**
   * The finders that can run in {@code project} now: all of them in smart mode, and only the dumb-aware ones while the project is dumb.
   */
  static @NotNull List<TestFinder> getFinders(@NotNull Project project) {
    return DumbService.getInstance(project).filterByDumbAwareness(getFinders());
  }

  /**
   * True when a finder is dumb aware, so Go to Test can run while the project is dumb.
   */
  static boolean hasDumbAwareFinders() {
    return ContainerUtil.exists(getFinders(), DumbService::isDumbAware);
  }

  private static @NotNull List<TestFinder> getFinders(@NotNull PsiElement element) {
    return getFinders(element.getProject());
  }

  public static Integer calcTestNameProximity(final String className, final String testName) {
    int posProximity = testName.indexOf(className);
    int sizeProximity = testName.length() - className.length();

    return posProximity + sizeProximity;
  }

  public static List<PsiElement> getSortedElements(final List<? extends Pair<? extends PsiNamedElement, Integer>> elementsWithWeights,
                                                   final boolean weightsAscending) {
    return getSortedElements(elementsWithWeights, weightsAscending, null);
  }

  public static List<PsiElement> getSortedElements(final @Unmodifiable List<? extends Pair<? extends PsiNamedElement, Integer>> elementsWithWeights,
                                                   final boolean weightsAscending,
                                                   final @Nullable Comparator<? super PsiElement> sameNameComparator) {
    List<? extends Pair<? extends PsiNamedElement, Integer>> sorted = ContainerUtil.sorted(elementsWithWeights, (o1, o2) -> {
      int result = weightsAscending ? o1.second.compareTo(o2.second) : o2.second.compareTo(o1.second);
      if (result == 0) result = Comparing.compare(o1.first.getName(), o2.first.getName());
      if (result == 0 && sameNameComparator != null) result = sameNameComparator.compare(o1.first, o2.first);

      return result;
    });
    final List<PsiElement> result = new ArrayList<>(elementsWithWeights.size());
    for (Pair<? extends PsiNamedElement, Integer> each : sorted) {
      result.add(each.first);
    }

    return result;
  }

  public static List<Pair<String, Integer>> collectPossibleClassNamesWithWeights(String testName) {
    List<@NotNull String> words = NameUtilCore.splitNameIntoWordList(testName);
    List<Pair<String, Integer>> result = new ArrayList<>();

    for (int from = 0; from < words.size(); from++) {
      for (int to = from; to < words.size(); to++) {
        result.add(new Pair<>(StringUtil.join(words.subList(from, to + 1), ""),
                              words.size() - from + to));
      }
    }

    return result;
  }
}
