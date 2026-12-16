// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.siyeh.ig.psiutils;

import com.intellij.psi.CommonClassNames;
import com.intellij.psi.PsiClass;
import com.intellij.psi.PsiExpression;
import com.intellij.psi.PsiMethod;
import com.intellij.psi.PsiMethodCallExpression;
import com.intellij.psi.PsiReferenceExpression;
import com.intellij.psi.codeStyle.JavaCodeStyleManager;
import com.intellij.util.containers.ContainerUtil;
import com.siyeh.ig.callMatcher.CallMatcher;
import one.util.streamex.StreamEx;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;

import java.util.Arrays;
import java.util.List;

/**
 * Replaces a {@code Map.of()} call with a {@code Map.ofEntries()} call.
 */
@ApiStatus.Internal
public final class MapOfEntriesUtil {
  private static final String MAP_OF_METHOD = "of";
  private static final String MAP_OF_ENTRIES_METHOD = "ofEntries";
  private static final String MAP_ENTRY_METHOD = "entry";

  /**
   * The text of a {@code Map.ofEntries()} call in the action names.
   */
  public static final String MAP_OF_ENTRIES_CALL_TEXT = "Map." + MAP_OF_ENTRIES_METHOD + "()";

  /**
   * The maximum number of key-value pairs of a {@code Map.of()} call.
   */
  public static final int MAP_OF_MAX_PAIRS = 10;

  private static final CallMatcher MAP_OF = CallMatcher.staticCall(CommonClassNames.JAVA_UTIL_MAP, MAP_OF_METHOD);

  private MapOfEntriesUtil() {
  }

  /**
   * Returns {@code true} when {@code call} is a {@code Map.of()} call with zero or more key-value pairs.
   */
  public static boolean canReplaceWithMapOfEntries(@NotNull PsiMethodCallExpression call) {
    return MAP_OF.matches(call) && hasKeyValuePairs(call);
  }

  /**
   * Returns {@code true} when {@code call} is a {@code Map.of()} call with key-value pairs that does not resolve,
   * for example because it has too many arguments.
   */
  public static boolean isUnresolvedMapOf(@NotNull PsiMethodCallExpression call) {
    var methodExpression = call.getMethodExpression();
    if (!MAP_OF_METHOD.equals(methodExpression.getReferenceName()) || !hasKeyValuePairs(call) || call.resolveMethod() != null) {
      return false;
    }
    var candidates = methodExpression.multiResolve(false);
    return candidates.length > 0 &&
           ContainerUtil.and(candidates, candidate -> candidate.getElement() instanceof PsiMethod method && MAP_OF.methodMatches(method));
  }

  /**
   * Returns {@code true} when {@code call} has zero or more key-value pairs and no qualifier or a class as the qualifier.
   * The call must have an even number of arguments.
   */
  private static boolean hasKeyValuePairs(@NotNull PsiMethodCallExpression call) {
    if (call.getArgumentList().getExpressionCount() % 2 != 0) return false;
    var qualifier = call.getMethodExpression().getQualifierExpression();
    return qualifier == null || qualifier instanceof PsiReferenceExpression reference && reference.resolve() instanceof PsiClass;
  }

  /**
   * Replaces {@code call} with a {@code Map.ofEntries()} call. Each key-value pair of {@code call} becomes a {@code Map.entry()} call.
   */
  public static void replaceWithMapOfEntries(@NotNull PsiMethodCallExpression call) {
    var parameterList = call.getMethodExpression().getParameterList();
    String typeArguments = parameterList == null ? "" : parameterList.getText();
    var ct = new CommentTracker();
    String text = createMapOfEntriesText(Arrays.asList(call.getArgumentList().getExpressions()), typeArguments, ct);
    var result = ct.replaceAndRestoreComments(call, text);
    JavaCodeStyleManager.getInstance(result.getProject()).shortenClassReferences(result);
  }

  /**
   * Returns the text of a {@code java.util.Map.ofEntries()} call. Each key-value pair becomes a {@code java.util.Map.entry()} call.
   *
   * @param keysAndValues the keys and the values in turn. The list must have an even size.
   * @param typeArguments the explicit type arguments of the call, for example {@code <String, Integer>}, or an empty string.
   * @param ct            the tracker that keeps the comments of the keys and the values.
   */
  public static @NotNull String createMapOfEntriesText(@NotNull List<? extends PsiExpression> keysAndValues,
                                                       @NotNull String typeArguments,
                                                       @NotNull CommentTracker ct) {
    return StreamEx.ofSubLists(keysAndValues, 2)
      .map(pair -> ct.commentsBefore(pair.getFirst()) + CommonClassNames.JAVA_UTIL_MAP + "." + MAP_ENTRY_METHOD +
                   "(" + ct.text(pair.getFirst()) + "," + ct.textWithComments(pair.get(1)) + ")")
      .joining(",", CommonClassNames.JAVA_UTIL_MAP + "." + typeArguments + MAP_OF_ENTRIES_METHOD + "(", ")");
  }
}
