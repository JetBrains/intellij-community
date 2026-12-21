// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.LowMemoryWatcher;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiTreeChangeAdapter;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.impl.PsiTreeChangeEventImpl;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;

/**
 * Caches contexts by their constraints. This class is thread-safe.
 * <p>
 * User contexts are flushed for PSI changes that can affect code outside a function, for dumb mode changes, and under low memory.
 * A body-local change (see {@link PyBodyLocalFunctions}) keeps physical contexts and removes non-physical contexts. It drops
 * values in the changed scope and values under static keys.
 * Library contexts use a separate map that can outlive PSI changes to user code. The library tracker and low memory invalidate it.
 * {@link PyLibraryModificationTracker} reacts to root changes, dumb mode changes, forced reparses, edits to library or .pyi
 * files, and external changes to those files.
 * See {@link #getContext(TypeEvalContext)}
 *
 * @author Ilya.Kazakevich
 */
@ApiStatus.Internal
public final class TypeEvalContextCacheImpl implements TypeEvalContextCache, Disposable {

  private final @NotNull CachedValue<ConcurrentMap<TypeEvalConstraints, TypeEvalContext>> myCachedMapStorage;
  private final @NotNull CachedValue<ConcurrentMap<TypeEvalConstraints, TypeEvalContext>> myLibrariesCachedMapStorage;
  private final LowMemoryWatcher myLowMemoryWatcher;
  private final SimpleModificationTracker myLowMemoryModificationTracker = new SimpleModificationTracker();
  /**
   * Takes the place of {@code PsiModificationTracker.MODIFICATION_COUNT} for the user contexts. It changes on every PSI change
   * that is not in the body of a body-local function, that is, on every change that can affect code outside its
   * function.
   */
  private final SimpleModificationTracker myOutOfCodeBlockModificationTracker = new SimpleModificationTracker();

  TypeEvalContextCacheImpl(@NotNull Project project) {
    myCachedMapStorage = CachedValuesManager.getManager(project).createCachedValue(new CachedValueProvider<>() {
      @Override
      public @NotNull CachedValueProvider.Result<ConcurrentMap<TypeEvalConstraints, TypeEvalContext>> compute() {
        // This method is called if cache is empty. Create new map for it.
        // Concurrent map allows several threads to call get and put, so it is thread safe but not atomic
        final ConcurrentMap<TypeEvalConstraints, TypeEvalContext> map = ContainerUtil.createConcurrentSoftValueMap();
        return new CachedValueProvider.Result<>(map, myOutOfCodeBlockModificationTracker, myLowMemoryModificationTracker,
                                                DumbService.getInstance(project).getModificationTracker());
      }
    });

    myLibrariesCachedMapStorage = CachedValuesManager.getManager(project).createCachedValue(new CachedValueProvider<>() {
      @Override
      public @NotNull CachedValueProvider.Result<ConcurrentMap<TypeEvalConstraints, TypeEvalContext>> compute() {
        // This method is called if cache is empty. Create new map for it.
        // Concurrent map allows several threads to call get and put, so it is thread safe but not atomic
        final ConcurrentMap<TypeEvalConstraints, TypeEvalContext> map = ContainerUtil.createConcurrentSoftValueMap();
        return new CachedValueProvider.Result<>(map, PyLibraryModificationTracker.Companion.getInstance(project),
                                                myLowMemoryModificationTracker);
      }
    });

    myLowMemoryWatcher = LowMemoryWatcher.register(() -> {
      myLowMemoryModificationTracker.incModificationCount();
      myCachedMapStorage.getValue();
    });
    PsiManager.getInstance(project).addPsiTreeChangeListenerBackgroundable(new MyPsiTreeChangeListener(), this);
  }

  private void processPsiChange(@NotNull PsiTreeChangeEvent event, boolean before) {
    if (event instanceof PsiTreeChangeEventImpl eventImpl && eventImpl.isGenericChange() &&
        (!before || event.getParent() instanceof PsiFile)) {
      return;
    }

    // An exception, also a control flow exception, must not leave the contexts in place.
    boolean reused = false;
    try {
      reused = PyBodyLocalFunctions.dropValuesOfChangedBody(event, myCachedMapStorage::getValue);
    }
    finally {
      if (!reused) {
        invalidateAllContexts();
      }
    }
  }

  private void invalidateAllContexts() {
    PyCodeInsightCounters.inc(Counter.CONTEXT_FULL_INVALIDATIONS);
    myOutOfCodeBlockModificationTracker.incModificationCount();
  }

  private final class MyPsiTreeChangeListener extends PsiTreeChangeAdapter {
    @Override
    public void beforeChildAddition(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, true);
    }

    @Override
    public void childAdded(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, false);
    }

    @Override
    public void beforeChildRemoval(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, true);
    }

    @Override
    public void childRemoved(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, false);
    }

    @Override
    public void beforeChildReplacement(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, true);
    }

    @Override
    public void childReplaced(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, false);
    }

    @Override
    public void beforeChildrenChange(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, true);
    }

    @Override
    public void childrenChanged(@NotNull PsiTreeChangeEvent event) {
      processPsiChange(event, false);
    }

    @Override
    public void beforeChildMovement(@NotNull PsiTreeChangeEvent event) {
      invalidateAllContexts();
    }

    @Override
    public void childMoved(@NotNull PsiTreeChangeEvent event) {
      invalidateAllContexts();
    }

    @Override
    public void beforePropertyChange(@NotNull PsiTreeChangeEvent event) {
      invalidateAllContexts();
    }

    @Override
    public void propertyChanged(@NotNull PsiTreeChangeEvent event) {
      if (!PsiTreeChangeEvent.PROP_WRITABLE.equals(event.getPropertyName())) {
        invalidateAllContexts();
      }
    }
  }

  private static TypeEvalContext retrieveFromStorage(@NotNull TypeEvalContext standard,
                                                     CachedValue<ConcurrentMap<TypeEvalConstraints, TypeEvalContext>> storage) {
    // map is thread safe but not atomic nor getValue() is, so in worst case several threads may produce same result
    // both explicit locking and computeIfAbsent leads to deadlock
    final TypeEvalConstraints key = ((TypeEvalContextImpl)standard).getConstraints();
    final ConcurrentMap<TypeEvalConstraints, TypeEvalContext> map = storage.getValue();
    final TypeEvalContext cachedContext = map.get(key);
    if (cachedContext != null) {
      return cachedContext;
    }
    PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.CONTEXT_LOOKUP_MISSES);
    TypeEvalContext oldValue =
      map.putIfAbsent(key, standard);// ConcurrentMap guarantees happens-before so from this moment get() should work in other threads
    return oldValue == null ? standard : oldValue;
  }

  @Override
  public @NotNull TypeEvalContext getContext(@NotNull TypeEvalContext standard) {
    return retrieveFromStorage(standard, myCachedMapStorage);
  }

  @Override
  public @Nullable TypeEvalContext getCachedContext(@NotNull TypeEvalConstraints constraints) {
    return myCachedMapStorage.getValue().get(constraints);
  }

  @Override
  public @NotNull TypeEvalContext getLibraryContext(@NotNull TypeEvalConstraints constraints) {
    // code completion will always have a new PsiFile, use the original file instead
    final TypeEvalConstraints key = getTypeEvalConstraints(constraints);
    final ConcurrentMap<TypeEvalConstraints, TypeEvalContext> map = myLibrariesCachedMapStorage.getValue();
    final TypeEvalContext cachedContext = map.get(key);
    if (cachedContext != null) {
      return cachedContext;
    }
    PyCodeInsightCounters.inc(PyCodeInsightCounters.Counter.CONTEXT_LOOKUP_MISSES);
    final TypeEvalContext fresh = new TypeEvalContextImpl.LibraryTypeEvalContext(key);
    final TypeEvalContext oldValue = map.putIfAbsent(key, fresh);
    return oldValue == null ? fresh : oldValue;
  }

  private static @NotNull TypeEvalConstraints getTypeEvalConstraints(@NotNull TypeEvalConstraints constraints) {
    final PsiFile origin = constraints.myOrigin == null ? null : constraints.myOrigin.getOriginalFile();
    // A file that is not a copy is its own original, and then the constraints are already the key
    final TypeEvalConstraints key = origin == constraints.myOrigin
                                    ? constraints
                                    : new TypeEvalConstraints(constraints.myAllowDataFlow,
                                                              constraints.myAllowStubToAST,
                                                              constraints.myAllowCallContext,
                                                              origin);
    return key;
  }

  @Override
  public void dispose() {
    myLowMemoryWatcher.stop();
  }

  /** The cached contexts of user code and of library code. */
  @TestOnly
  public @NotNull Map<String, List<TypeEvalContext>> getCachedContexts() {
    return Map.of("user", List.copyOf(myCachedMapStorage.getValue().values()),
                  "library", List.copyOf(myLibrariesCachedMapStorage.getValue().values()));
  }

  /** Drops both context maps and the caches of each context in them. */
  @TestOnly
  public void clear() {
    for (List<TypeEvalContext> contexts : getCachedContexts().values()) {
      for (TypeEvalContext context : contexts) {
        ((TypeEvalContextImpl)context).clearCaches();
      }
    }
    myCachedMapStorage.getValue().clear();
    myLibrariesCachedMapStorage.getValue().clear();
  }
}
