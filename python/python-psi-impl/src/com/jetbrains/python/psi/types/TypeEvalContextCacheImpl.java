// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.jetbrains.python.psi.types;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.LowMemoryWatcher;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiElement;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.psi.PsiTreeChangeAdapter;
import com.intellij.psi.PsiTreeChangeEvent;
import com.intellij.psi.impl.PsiTreeChangeEventImpl;
import com.intellij.psi.util.CachedValue;
import com.intellij.psi.util.CachedValueProvider;
import com.intellij.psi.util.CachedValuesManager;
import com.intellij.psi.util.PsiTreeUtil;
import com.intellij.util.containers.ContainerUtil;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters;
import com.jetbrains.python.codeInsight.PyCodeInsightCounters.Counter;
import com.jetbrains.python.psi.PyFile;
import com.jetbrains.python.psi.PyFunction;
import org.jetbrains.annotations.ApiStatus;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentMap;

/**
 * Caches context by their constraints (to prevent context cache loss). Class is thread safe.
 * <p>
 * Contexts for user code are flushed on every PSI change that can affect code outside its function, on dumb mode changes
 * and on low memory conditions. A change in the body of a body-local function (see {@link PyBodyLocalFunctions}) keeps
 * the contexts and drops only the types cached for that function. Contexts for library code are kept in a separate map
 * that deliberately outlives PSI changes — that is the point of the split — and is flushed only by
 * {@link PyLibraryModificationTracker} (roots change, dumb mode, forced reparse, or an edit inside a library file) or low
 * memory conditions.
 * See {@link #getContext(TypeEvalContext)}
 *
 * @author Ilya.Kazakevich
 */
@ApiStatus.Internal
public final class TypeEvalContextCacheImpl implements TypeEvalContextCache, Disposable {
  private static final String BODY_LOCAL_FUNCTION_REUSE_REGISTRY_KEY = "python.type.eval.context.reuse.for.body.local.function.changes";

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

  /**
   * Checks the parent of a PSI change before the change and again after it. The change itself can add a static side effect,
   * for example a {@code global} statement or a new attribute of {@code self}. Then the function is no longer body-local
   * after the change.
   * <p>
   * A change through the PSI API sends a generic before-event with the scope of the change and no specific before-event, so
   * the generic before-event counts. A commit of a document sends a generic before-event with the file as the scope, and then
   * specific events, so that generic event does not count. The generic after-event always has the file as its scope.
   */
  private void processPsiChange(@NotNull PsiTreeChangeEvent event, boolean before) {
    if (event instanceof PsiTreeChangeEventImpl eventImpl && eventImpl.isGenericChange() &&
        (!before || event.getParent() instanceof PsiFile)) {
      return;
    }

    // An exception, also a control flow exception, must not leave the contexts in place.
    boolean consumed = false;
    try {
      PyFunction function = findFunctionWithChangedBody(event);
      if (function == null || !PyBodyLocalFunctions.isBodyLocal(function)) return;

      ConcurrentMap<TypeEvalConstraints, TypeEvalContext> contexts = myCachedMapStorage.getValue();
      PyCodeInsightCounters.inc(Counter.CONTEXT_SCOPED_INVALIDATIONS);
      // A completion context has a copy of the file as its origin, so each completion adds one. They are not reused.
      contexts.keySet().removeIf(constraints -> constraints.myOrigin != null && !constraints.myOrigin.isPhysical());
      for (TypeEvalContext context : contexts.values()) {
        TypeEvalContextImpl contextImpl = (TypeEvalContextImpl)context;
        PyCodeInsightCounters.add(Counter.CONTEXT_DROPPED_ENTRIES, contextImpl.dropCachedValuesInside(function.getStatementList()) +
                                                                   contextImpl.dropRevisionCaches());
      }
      consumed = true;
    }
    finally {
      if (!consumed) {
        invalidateAllContexts();
      }
    }
  }

  private void invalidateAllContexts() {
    PyCodeInsightCounters.inc(Counter.CONTEXT_FULL_INVALIDATIONS);
    myOutOfCodeBlockModificationTracker.incModificationCount();
  }

  /**
   * @return the topmost function whose body holds the parent of the change, or null if there is none or the reuse is off
   */
  private static @Nullable PyFunction findFunctionWithChangedBody(@NotNull PsiTreeChangeEvent event) {
    if (!Registry.is(BODY_LOCAL_FUNCTION_REUSE_REGISTRY_KEY)) return null;

    PsiElement changedParent = event.getParent();
    if (changedParent == null || !(changedParent.getContainingFile() instanceof PyFile)) return null;

    PyFunction function = PsiTreeUtil.getParentOfType(changedParent, PyFunction.class, false);
    if (function == null) return null;

    PyFunction topmostFunction = PsiTreeUtil.getTopmostParentOfType(function, PyFunction.class);
    if (topmostFunction != null) {
      function = topmostFunction;
    }
    return PsiTreeUtil.isAncestor(function.getStatementList(), changedParent, false) ? function : null;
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
    final PsiFile origin = constraints.myOrigin == null ? null : constraints.myOrigin.getOriginalFile();
    // A file that is not a copy is its own original, and then the constraints are already the key
    final TypeEvalConstraints key = origin == constraints.myOrigin
                                    ? constraints
                                    : new TypeEvalConstraints(constraints.myAllowDataFlow,
                                                              constraints.myAllowStubToAST,
                                                              constraints.myAllowCallContext,
                                                              origin);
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
