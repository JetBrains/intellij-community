// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework;

import com.intellij.find.ngrams.TrigramIndex;
import com.intellij.ide.IdeEventQueue;
import com.intellij.ide.ProhibitAWTEvents;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.AccessToken;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.application.impl.LaterInvocator;
import com.intellij.openapi.application.impl.NonBlockingReadActionImpl;
import com.intellij.openapi.application.impl.TestOnlyThreading;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.DumbService;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectManager;
import com.intellij.openapi.project.ex.ProjectEx;
import com.intellij.openapi.project.impl.ProjectImpl;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.ObjectTree;
import com.intellij.openapi.util.Predicates;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.platform.diagnostic.telemetry.TelemetryManager;
import com.intellij.psi.impl.cache.impl.id.IdIndex;
import com.intellij.psi.search.GlobalSearchScope;
import com.intellij.psi.stubs.StubUpdatingIndex;
import com.intellij.testFramework.common.DumpKt;
import com.intellij.testFramework.common.TestApplicationKt;
import com.intellij.testFramework.common.ThreadLeakTracker;
import com.intellij.testFramework.common.ThreadUtil;
import com.intellij.util.PairProcessor;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.io.PersistentEnumeratorCache;
import com.intellij.util.ref.DebugReflectionUtil;
import com.intellij.util.ref.GCUtil;
import com.intellij.util.ref.IgnoredTraverseEntry;
import com.intellij.util.ui.EDT;
import com.intellij.util.ui.UIUtil;
import com.jetbrains.JBR;
import kotlinx.coroutines.TimeoutCancellationException;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;

import javax.swing.SwingUtilities;
import java.lang.invoke.MethodHandles;
import java.lang.ref.SoftReference;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Vector;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import java.util.function.Supplier;

@TestOnly
public final class LeakHunter {
  private static final Logger LOG = Logger.getInstance(LeakHunter.class);
  private static final List<Runnable> ourProjectCleanups = new CopyOnWriteArrayList<>();

  @TestOnly
  private static @NotNull String getCreationPlace(@NotNull Project project) {
    String creationTrace = project instanceof ProjectEx ? ((ProjectEx)project).getCreationTrace() : null;
    return project + " " + (creationTrace == null ? " " : creationTrace);
  }

  @TestOnly
  public static void checkProjectLeak() throws AssertionError {
    checkProjectLeak(Predicates.alwaysTrue());
  }

  @TestOnly
  public static void checkProjectLeak(@NotNull Predicate<Field> shouldExamineField) throws AssertionError {
    Predicate<ProjectImpl> isReallyLeak = project -> !project.isDefault() && !project.isLight();
    if (canProjectLeak(isReallyLeak)) {
      checkLeak(allRoots(), ProjectImpl.class, shouldExamineField, isReallyLeak);
    }
  }

  @TestOnly
  public static void checkNonDefaultProjectLeak() {
    checkNonDefaultProjectLeak(Predicates.alwaysTrue());
  }

  @TestOnly
  public static void checkNonDefaultProjectLeak(@NotNull Predicate<Field> shouldExamineField) {
    Predicate<ProjectImpl> isReallyLeak = project -> !project.isDefault();
    if (canProjectLeak(isReallyLeak)) {
      checkLeak(allRoots(), ProjectImpl.class, shouldExamineField, isReallyLeak);
    }
  }

  @TestOnly
  public static void checkNonDefaultProjectLeakWithIgnoredEntries(@NotNull List<? extends IgnoredTraverseEntry> ignoredTraverseEntries) {
    checkNonDefaultProjectLeakWithIgnoredEntries(ignoredTraverseEntries, Predicates.alwaysTrue());
  }

  @TestOnly
  public static void checkNonDefaultProjectLeakWithIgnoredEntries(@NotNull List<? extends IgnoredTraverseEntry> ignoredTraverseEntries,
                                                                  @NotNull Predicate<Field> shouldExamineField) {
    Predicate<ProjectImpl> isReallyLeak = project -> !project.isDefault();
    if (canProjectLeak(isReallyLeak)) {
      checkLeak(allRoots(), ProjectImpl.class, ignoredTraverseEntries, shouldExamineField, isReallyLeak);
    }
  }

  /**
   * Whether a project that matches {@code isReallyLeak} is still in memory after a full garbage collection.
   * The heap walk follows only strong references, so without such a project it finds nothing, and the caller can skip it.
   * {@link ProjectImpl} tracks its instances only in the unit test mode. Outside this mode, the answer is always {@code true}.
   */
  private static boolean canProjectLeak(@NotNull Predicate<ProjectImpl> isReallyLeak) {
    Application application = ApplicationManager.getApplication();
    if (application == null || !application.isUnitTestMode()) {
      return true;
    }

    tryClearingNonReachableObjects();
    for (ProjectImpl project : ProjectImpl.getUncollectedProjects()) {
      if (isReallyLeak.test(project)) {
        return true;
      }
    }
    return false;
  }

  @TestOnly
  public static void checkLeak(@NotNull Object root, @NotNull Class<?> suspectClass) throws AssertionError {
    checkLeak(root, suspectClass, null);
  }

  /**
   * Checks if there is a memory leak if an object of type {@code suspectClass} is strongly accessible via references from the {@code root} object.
   * <p/>
   * <b>Note</b>: This check may load neighbor test classes and find problematic leaks there, (e.g., problematic static fields initialization).
   */
  @TestOnly
  public static <T> void checkLeak(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                   @NotNull Class<T> suspectClass,
                                   @Nullable Predicate<? super T> isReallyLeak) throws AssertionError {
    checkLeak(rootsSupplier, suspectClass, Predicates.alwaysTrue(), isReallyLeak);
  }

  @TestOnly
  public static <T> void checkLeak(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                   @NotNull Class<T> suspectClass,
                                   @NotNull Predicate<Field> shouldExamineField,
                                   @Nullable Predicate<? super T> isReallyLeak) throws AssertionError {
    processLeaks(rootsSupplier, suspectClass, isReallyLeak, null, shouldExamineField, (leaked, backLink) -> {
      String message = getLeakedObjectDetails(leaked, backLink, true);

      System.out.println(message);
      System.out.println(";-----");
      ThreadUtil.printThreadDump();

      throw new AssertionError(message);
    });
  }

  @TestOnly
  public static <T> void checkLeak(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                   @NotNull Class<T> suspectClass,
                                   @NotNull List<? extends IgnoredTraverseEntry> ignoredTraverseEntries,
                                   @Nullable Predicate<? super T> isReallyLeak) throws AssertionError {
    checkLeak(rootsSupplier, suspectClass, ignoredTraverseEntries, Predicates.alwaysTrue(), isReallyLeak);
  }

  @TestOnly
  public static <T> void checkLeak(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                   @NotNull Class<T> suspectClass,
                                   @NotNull List<? extends IgnoredTraverseEntry> ignoredTraverseEntries,
                                   @NotNull Predicate<Field> shouldExamineField,
                                   @Nullable Predicate<? super T> isReallyLeak) throws AssertionError {
    processLeaks(rootsSupplier, suspectClass, isReallyLeak,
                 createLeakBackLinkProcessor(ignoredTraverseEntries),
                 shouldExamineField,
                 (leaked, backLink) -> {
                   String message = getLeakedObjectDetails(leaked, backLink, true);

                   System.out.println(message);
                   System.out.println(";-----");
                   ThreadUtil.printThreadDump();

                   throw new AssertionError(message);
                 });
  }

  private static @NotNull Predicate<? super DebugReflectionUtil.BackLink<?>> createLeakBackLinkProcessor(@NotNull List<? extends IgnoredTraverseEntry> ignoredTraverseEntries) {
    return backLink -> {
      for (IgnoredTraverseEntry entry : ignoredTraverseEntries) {
        if (entry.test(backLink)) {
          return true;
        }
      }
      return false;
    };
  }

  /**
   * Checks if there is a memory leak if an object of type {@code suspectClass} is strongly accessible via references from the {@code root} object.
   */
  @TestOnly
  public static <T> boolean processLeaks(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                         @NotNull Class<T> suspectClass,
                                         @Nullable Predicate<? super T> isReallyLeak,
                                         @Nullable Predicate<? super DebugReflectionUtil.BackLink<?>> leakBackLinkProcessor,
                                         @NotNull PairProcessor<? super T, Object> processor) throws AssertionError {
    return processLeaks(rootsSupplier, suspectClass, isReallyLeak, leakBackLinkProcessor, Predicates.alwaysTrue(), processor);
  }

  @TestOnly
  public static <T> boolean processLeaks(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                         @NotNull Class<T> suspectClass,
                                         @Nullable Predicate<? super T> isReallyLeak,
                                         @Nullable Predicate<? super DebugReflectionUtil.BackLink<?>> leakBackLinkProcessor,
                                         @NotNull Predicate<Field> shouldExamineField,
                                         @NotNull PairProcessor<? super T, Object> processor) throws AssertionError {
    tryClearingNonReachableObjects();

    boolean noLeak = runDetectorPassInReadAction(rootsSupplier, suspectClass, isReallyLeak, leakBackLinkProcessor, shouldExamineField,
                                                 PairProcessor.alwaysFalse());
    if (noLeak) {
      return true;
    }
    // The cleanup waits for the smart mode. A background thread cannot wait for it in a read action.
    runAdditionalCleanup();
    return runDetectorPassInReadAction(rootsSupplier, suspectClass, isReallyLeak, leakBackLinkProcessor, shouldExamineField, processor);
  }

  private static <T> boolean runDetectorPassInReadAction(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                                         @NotNull Class<T> suspectClass,
                                                         @Nullable Predicate<? super T> isReallyLeak,
                                                         @Nullable Predicate<? super DebugReflectionUtil.BackLink<?>> leakBackLinkProcessor,
                                                         @NotNull Predicate<Field> shouldExamineField,
                                                         @NotNull PairProcessor<? super T, Object> processor) {
    Computable<Boolean> pass = () -> {
      try (AccessToken ignored = ProhibitAWTEvents.start("checking for leaks")) {
        return runDetectorPass(rootsSupplier, suspectClass, isReallyLeak, leakBackLinkProcessor, shouldExamineField, processor);
      }
    };
    Application application = ApplicationManager.getApplication();
    return application == null ? pass.compute() : application.runReadAction(pass);
  }

  private static <T> boolean runDetectorPass(@NotNull Supplier<? extends Map<Object, String>> rootsSupplier,
                                             @NotNull Class<T> suspectClass,
                                             @Nullable Predicate<? super T> isReallyLeak,
                                             @Nullable Predicate<? super DebugReflectionUtil.BackLink<?>> leakBackLinkProcessor,
                                             @NotNull Predicate<Field> shouldExamineField,
                                             @NotNull PairProcessor<? super T, Object> processor) {
    return DebugReflectionUtil.walkObjects(1_000, 1_000_000, rootsSupplier.get(), suspectClass, Predicates.alwaysTrue(), shouldExamineField,
                                           (leaked, backLink) -> {
                                             if (leakBackLinkProcessor != null && leakBackLinkProcessor.test(backLink)) {
                                               return true;
                                             }
                                             if (isReallyLeak == null || isReallyLeak.test(leaked)) {
                                               return processor.process(leaked, backLink);
                                             }
                                             return true;
                                           });
  }


  private static void runAdditionalCleanup() {
    try {
      Thread.sleep(1000);
    }
    catch (InterruptedException e) {
      // ok, let's proceed with clearing
    }
    tryClearingNonReachableObjects();
  }

  // we want to avoid walking heap during indexing, because zillions of UpdateOp and other transient indexing requests stored in the temp queue could OOME
  @TestOnly
  private static void waitForIndicesToUpdate() {
    ProjectManager projectManager = ApplicationManager.getApplication() == null ? null : ProjectManager.getInstance();
    for (Project project : projectManager == null ? new Project[0] : projectManager.getOpenProjects()) {
      if (EDT.isCurrentThreadEdt()) {
        TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
          UIUtil.dispatchAllInvocationEvents();
        });
        while (DumbService.getInstance(project).isDumb()) {
          DumbService.getInstance(project).waitForSmartMode(100L);
          TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
            UIUtil.dispatchAllInvocationEvents();
          });
        }
        ensureIndicesUpToDate(project);
      }
      else {
        DumbService.getInstance(project).waitForSmartMode();
        UIUtil.pump();
        // The dumb mode can start again after the wait, so the read action waits for the smart mode too.
        ReadAction.nonBlocking(() -> {
          ensureIndicesUpToDate(project);
          return null;
        }).inSmartMode(project).executeSynchronously();
      }
    }
  }

  private static void ensureIndicesUpToDate(@NotNull Project project) {
    FileBasedIndex.getInstance().ensureUpToDate(StubUpdatingIndex.INDEX_ID, project, GlobalSearchScope.allScope(project));
    FileBasedIndex.getInstance().ensureUpToDate(IdIndex.NAME, project, GlobalSearchScope.allScope(project));
    FileBasedIndex.getInstance().ensureUpToDate(TrigramIndex.INDEX_ID, project, GlobalSearchScope.allScope(project));
  }

  /**
   * Checks if there is a memory leak if an object of type {@code suspectClass} is strongly accessible via references from the {@code root} object.
   */
  @TestOnly
  public static <T> void checkLeak(@NotNull Object root, @NotNull Class<T> suspectClass, @Nullable Predicate<? super T> isReallyLeak)
    throws AssertionError {
    checkLeak(root, suspectClass, Predicates.alwaysTrue(), isReallyLeak);
  }

  @TestOnly
  public static <T> void checkLeak(@NotNull Object root,
                                   @NotNull Class<T> suspectClass,
                                   @NotNull Predicate<Field> shouldExamineField,
                                   @Nullable Predicate<? super T> isReallyLeak) throws AssertionError {
    checkLeak(() -> Collections.singletonMap(root, "Root object"), suspectClass, shouldExamineField, isReallyLeak);
  }

  @TestOnly
  public static @NotNull Supplier<Map<Object, String>> allRoots() {
    return () -> {
      Map<Object, String> result = new IdentityHashMap<>();
      Application application = ApplicationManager.getApplication();
      if (application != null) {
        result.put(application, "ApplicationManager.getApplication()");
      }
      result.put(Disposer.getTree(), "Disposer.getTree()");
      result.put(IdeEventQueue.getInstance(), "IdeEventQueue.getInstance()");
      result.put(LaterInvocator.getLaterInvocatorEdtQueue(), "LaterInvocator.getLaterInvocatorEdtQueue()");
      result.put(ThreadLeakTracker.getThreads().values(), "all live threads");
      // inspect static fields of all loaded classes
      Collection<?> allLoadedClasses = getLoadedClasses(LeakHunter.class.getClassLoader());
      if (allLoadedClasses != null) {
        result.put(allLoadedClasses, "all loaded classes statics");
      }
      return result;
    };
  }

  private static @Nullable Collection<?> getLoadedClasses(@NotNull ClassLoader classLoader) {
    for (Class<?> type : List.of(Vector.class, ArrayList.class)) {
      try {
        var lookup = MethodHandles.privateLookupIn(ClassLoader.class, MethodHandles.lookup());
        return (Collection<?>)lookup.findVarHandle(ClassLoader.class, "classes", type).get(classLoader);
      }
      catch (NoSuchFieldException | IllegalAccessException ignored) {
      }
    }
    LOG.warn("Cannot read the loaded classes of " + classLoader + ". The leak check does not examine static fields.");
    return null;
  }

  // perform as many magic tricks as possible to clear the memory of stale objects:
  // index update queues, caches, references to dangling threads/coroutines/invokeLaters, etc
  @TestOnly
  public static void tryClearingNonReachableObjects() {
    // avoid walking heap during indexes rebuilding because they allocate huge queues with a lot of short-lived transient UpdateOp objects during the process,
    // which then are stored in the leak-hunter own queue even though they are no longer reachable
    waitForIndicesToUpdate();

    if (EDT.isCurrentThreadEdt()) {
      UIUtil.dispatchAllInvocationEvents();
      // Remove expired invocations, so they are not used as object roots.
      LaterInvocator.purgeExpiredItems();
      NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
    }
    else {
      UIUtil.pump();
      try {
        SwingUtilities.invokeAndWait(() -> {
          LaterInvocator.purgeExpiredItems();
          NonBlockingReadActionImpl.waitForAsyncTaskCompletion();
        });
      }
      catch (InterruptedException | InvocationTargetException e) {
        throw new RuntimeException(e);
      }
    }
    NonBlockingReadActionImpl.dropTestTasks();
    PersistentEnumeratorCache.clearCacheForTests();
    flushTelemetry();
    tryGcSoftlyReachableObjects();
  }

  /**
   * Tries to clear softly reachable objects using JBR's fullGC if available,
   * falling back to {@link GCUtil#tryGcSoftlyReachableObjects()} otherwise.
   */
  @TestOnly
  private static void tryGcSoftlyReachableObjects() {
    if (JBR.isSystemUtilsSupported()) {
      SoftReference<Object> sentinel = new SoftReference<>(new Object());
      JBR.getSystemUtils().fullGC();
      if (sentinel.get() == null) {
        // Soft references were cleared by JBR.fullGC(), we can return
        return;
      }
      LOG.warn("JBR.fullGC() did not clear soft references, falling back to GCUtil");
    }
    GCUtil.tryGcSoftlyReachableObjects();
  }

  @TestOnly
  public static @NotNull String getLeakedObjectDetails(@NotNull Object leaked,
                                                       @Nullable Object backLink,
                                                       boolean detailedErrorDescription) {
    int hashCode = System.identityHashCode(leaked);
    // please update together with com.intellij.tests.JUnit5TeamCityRunner#assertNoUnhandledExceptions_isLeak
    String result = "Found a leaked instance of "+leaked.getClass()
                    +"\nInstance: "+leaked
                    +"\nHashcode: "+hashCode;
    if (detailedErrorDescription) {
      result += "\n"+getLeakedObjectErrorDescription(null);
    }
    if (backLink != null) {
      result += "\nExisting strong reference path to the instance:\n" +backLink.toString().indent(2);
    }

    if (backLink instanceof DebugReflectionUtil.BackLink<?>) {
      Disposable anchor = findObjectTreeAnchor((DebugReflectionUtil.BackLink<?>)backLink);
      if (anchor != null) {
        String path = Disposer.getTree().printParentChainToRoot(anchor);
        if (path != null) {
          result += "\n\nThe leaked object is reachable via a Disposable in the Disposer tree." +
                    "\nPath from that Disposable up to the Disposer ROOT:\n" + path;
        }
      }
    }

    String creationPlace = leaked instanceof Project ? getCreationPlace((Project)leaked) : null;
    if (creationPlace != null) {
      result += "\nThe instance was created at: "+creationPlace;
    }
    return result;
  }

  private static @Nullable Disposable findObjectTreeAnchor(@NotNull DebugReflectionUtil.BackLink<?> start) {
    ObjectTree tree = Disposer.getTree();
    for (DebugReflectionUtil.BackLink<?> link = start; link != null; link = link.prev()) {
      Object value = link.getValue();
      if (value instanceof Disposable && tree.printParentChainToRoot((Disposable)value) != null) {
        return (Disposable)value;
      }
    }
    return null;
  }

  @TestOnly
  public static @NotNull String getLeakedObjectErrorDescription(@Nullable String knownHeapDumpPath) {
    String result = """
      Error description:
        This error means that the object is expected to be collected by the garbage collector by this time, but it was not.
        Please make sure you dispose your resources properly. See https://plugins.jetbrains.com/docs/intellij/disposers.html""";

    if (TeamCityLogger.isUnderTC) {
      String buildUrl = TeamCityLogger.currentBuildUrl != null ? StringUtil.trimEnd(TeamCityLogger.currentBuildUrl, "/") : "";
      String buildArtifactsLink = !buildUrl.isBlank() ? " " + buildUrl + "?buildTab=artifacts" : "";

      result += "\n  You can find a memory snapshot `"
                + TestApplicationKt.LEAKED_PROJECTS
                + ".hprof.zip` in the \"Artifacts\" tab of the build run" + buildArtifactsLink + ".";
      result += "\n  See leaks investigation guide https://jb.gg/ijpl-project-leaks.";
      result += "\n  If you suspect a particular test, you can reproduce the problem locally " +
                "calling TestApplicationManager.testProjectLeak() after the test.";
    }
    else if (knownHeapDumpPath != null) {
      result += "\n  Please see ``" + knownHeapDumpPath + "` for a memory dump";
    }
    else {
      result += "\n  Try looking for '"+DumpKt.HEAP_DUMP_IS_PUBLISHED
        +"' line in the system output log below. It contains a path to a collected memory snapshot";
    }

    return result;
  }

  // OTel traces may store references to cancellation exceptions.
  // In the case of kotlin coroutines, a cancellation exception references `Job`, which may reference `CoroutineContext`,
  // which may reference `ComponentManager`s (such as `Project` of `Application`).
  // The traces are processed in batches, so we cannot predict when they get cleared,
  // although we know that they be cleared after a certain finite period of time.
  // Here we forcibly flush the batch and avoid a leak of component managers.
  // A flush that times out is no leak: a machine under load can need more time. A trace that still holds a component
  // manager then shows in the path of the leak report.
  private static void flushTelemetry() {
    try {
      TelemetryManager.getInstance().forceFlushMetricsBlocking();
    }
    catch (TimeoutCancellationException e) {
      LOG.warn("OpenTelemetry was not flushed before the leak check: " + e.getMessage());
    }
  }

  public static void registerProjectCleanup(@NotNull Runnable cleanup) {
    ourProjectCleanups.add(cleanup);
  }

  public static void cleanupAllProjects() {
    for (var each : ourProjectCleanups) {
      each.run();
    }
    ourProjectCleanups.clear();
  }
}
