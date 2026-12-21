// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.resolve;

import com.intellij.openapi.module.Module;
import com.intellij.openapi.util.RecursionGuard;
import com.intellij.openapi.util.RecursionManager;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.psi.PsiElement;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.QualifiedName;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.ref.SoftReference;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * The resolve results of qualified names and the importable names of files, for one module or one interpreter.
 * See {@link #getInstance(Module)} and {@link PythonSdkPathCache#getPathCache()}.
 */
public final class PythonPathCache {
  /**
   * The cache of {@code module}. The module keeps it in its user data until a dependency changes, see
   * {@link PyResolveCachesInvalidator#getPathCacheDependencies()}.
   */
  public static @NotNull PythonPathCache getInstance(@NotNull Module module) {
    return CachedValuesManager.getManager(module.getProject()).getCachedValue(module, () -> CachedValueProvider.Result.create(
      new PythonPathCache(), PyResolveCachesInvalidator.getInstance(module.getProject()).getPathCacheDependencies()));
  }

  private final Map<QualifiedName, SoftReference<List<PsiElement>>> myCache = new ConcurrentHashMap<>();
  private final Map<String, List<QualifiedName>> myQNameCache = new ConcurrentHashMap<>();

  public void clearCache() {
    if (myCache.isEmpty() && myQNameCache.isEmpty()) return;
    PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.PATH_CACHE_CLEARS);
    myCache.clear();
    myQNameCache.clear();
  }

  /***
   * @return null if nothing found in cache. If path resolves to nothing you get empty list
   */
  public @Nullable List<PsiElement> get(final @NotNull QualifiedName qualifiedName) {
    final SoftReference<List<PsiElement>> references = myCache.get(qualifiedName);
    if (references == null) {
      return null;
    }
    final List<PsiElement> elements = references.get();
    if (elements != null && !elements.stream().allMatch(PsiElement::isValid)) {
      // At least one element is invalid
      return null;
    }
    return elements != null ? Collections.unmodifiableList(elements) : null;
  }

  /**
   * Returns the cached results for {@code qualifiedName}, or computes them with {@code compute} and caches them.
   * The cache keeps no result that a recursion guard cut short during {@code compute}.
   * A cut before this call does not stop the cache.
   */
  @ApiStatus.Internal
  public @NotNull List<PsiElement> getOrCompute(@NotNull QualifiedName qualifiedName,
                                                @NotNull Supplier<@NotNull List<PsiElement>> compute) {
    final List<PsiElement> cached = get(qualifiedName);
    if (cached != null) {
      return cached;
    }
    final RecursionGuard.StackStamp stamp = RecursionManager.markStack();
    final List<PsiElement> results = compute.get();
    if (stamp.mayCacheNow()) {
      put(qualifiedName, results);
    }
    return results;
  }

  public void put(QualifiedName qualifiedName, List<PsiElement> results) {
    if (results != null) {
      myCache.put(qualifiedName, new SoftReference<>(results));
    }
  }

  public @Nullable List<QualifiedName> getNames(VirtualFile vFile) {
    if (vFile == null) {
      return null;
    }
    final List<QualifiedName> names = myQNameCache.get(vFile.getUrl());
    return names != null ? Collections.unmodifiableList(names) : null;
  }

  public void putNames(VirtualFile vFile, List<QualifiedName> qNames) {
    myQNameCache.put(vFile.getUrl(), new ArrayList<>(qNames));
  }
}
