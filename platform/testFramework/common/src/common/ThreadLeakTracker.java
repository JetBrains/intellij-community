// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.testFramework.common;

import com.intellij.diagnostic.CoroutineDumperKt;
import com.intellij.diagnostic.JVMResponsivenessMonitor;
import com.intellij.diagnostic.PerformanceWatcher;
import com.intellij.execution.process.ProcessIOExecutorService;
import com.intellij.ide.RegionUrlMapper;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.Application;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.impl.TestOnlyThreading;
import com.intellij.openapi.diagnostic.AsyncLogKt;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.Pair;
import com.intellij.openapi.util.ShutDownTracker;
import com.intellij.psi.stubs.StubIndex;
import com.intellij.psi.stubs.StubIndexEx;
import com.intellij.util.FlushingDaemon;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.indexing.FileBasedIndex;
import com.intellij.util.indexing.FileBasedIndexEx;
import com.intellij.util.ui.EDT;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.ApiStatus.Internal;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.jetbrains.annotations.TestOnly;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.io.NettyUtil;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ForkJoinWorkerThread;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.concurrent.locks.LockSupport;
import java.util.prefs.Preferences;

import static com.intellij.diagnostic.CoroutineDumperKt.COROUTINE_DUMP_HEADER;

@TestOnly
@Internal
public final class ThreadLeakTracker {
  private ThreadLeakTracker() { }

  private static final MethodHandle getThreads = getThreadsMethodHandle();

  public static @NotNull Map<String, Thread> getThreads() {
    Thread[] threads;
    try {
      // faster than Thread.getAllStackTraces().keySet()
      threads = (Thread[])getThreads.invokeExact();
    }
    catch (Throwable e) {
      throw new RuntimeException(e);
    }

    if (threads.length == 0) {
      return Collections.emptyMap();
    }

    Map<String, Thread> map = new HashMap<>(threads.length);
    for (Thread thread : threads) {
      map.put(thread.getName(), thread);
    }
    return map;
  }

  // The name of the single-file Rider backend host.
  // The value must match the AssemblyName in the project of the backend host.
  private static final String RIDER_BACKEND_HOST_NAME = "Rider.BackendHost";

  // contains prefixes of the thread names which are known to be long-running (and thus exempted from the leaking threads' detection)
  private static final Set<String> wellKnownOffenders;

  static {
    @SuppressWarnings("deprecation") List<String> offenders = List.of(
      // The app service AirIdeConnectionManager of Air holds one connection until the application ends, and the first test
      // that reaches it starts the pump thread of that connection. The name is AIR_IDE_APP_PUMP_THREAD_NAME of
      // AirIdeConnectionImpl.kt. The pump of each other air-ide connection has another name, so its leak still counts.
      "air-ide connection of the application",
      "ApplicationImpl pooled thread ", // com.intellij.util.concurrency.AppScheduledExecutorService.POOLED_THREAD_PREFIX
      "AWT-EventQueue-",
      "AWT-Shutdown",
      "AWT-Windows",
      "BaseDataReader: error stream of embeddings-server",
      "BaseDataReader: output stream of embeddings-server",
      "BatchSpanProcessor_WorkerThread", // io.opentelemetry.sdk.trace.export.BatchSpanProcessor.WORKER_THREAD_NAME
      "Batik CleanerThread",
      "BC Entropy Daemon",
      "CefBgThread",
      "CefHandlers-",
      "Cidr Symbol Building Thread", // ForkJoinPool com.jetbrains.cidr.lang.symbols.symtable.building.OCBuildingActivityExecutionService
      "Cleaner-0", // Thread[Cleaner-0,8,InnocuousThreadGroup], java.lang.ref.Cleaner in android layoutlib, Java9+
      "CompilerThread0",
      "Coroutines Debugger Cleaner", // kotlinx.coroutines.debug.internal.DebugProbesImpl.startWeakRefCleanerThread
      "docker-java-stream", // com.github.dockerjava.core.DefaultInvocationBuilder.executeAndStream spawns this for every streaming command (events, logs, attach, pull, etc.)
      "dockerjava-netty",
      "embeddings-server",
      "EventQueueMonitor-ComponentEvtDispatch", // com.sun.java.accessibility.util.ComponentEvtDispatchThread
      "External compiler",
      "Finalizer",
      FlushingDaemon.NAME,
      "FrontendToBackend",
      "grpc-default-worker-",  // grpc_netty_shaded
      "grpc-nio-worker-",
      "HttpClient-",  // JRE's HttpClient thread pool is not supposed to be disposed - to reuse connections
      ProcessIOExecutorService.POOLED_THREAD_PREFIX,
      "IDEA Test Case Thread",
      "IjentThreadPool-",  // Many tests use global IJents that start lazily on the first request but exit when the whole application exits.
      "Image Fetcher ",
      "InnocuousThreadGroup",
      "Java2D Disposer",
      "JNA Cleaner",
      "Jndi-Dns-address-change-listener",
      "JobScheduler FJ pool ",
      "JPS thread pool",
      JVMResponsivenessMonitor.MONITOR_THREAD_NAME,
      "Keep-Alive-SocketCleaner", // Thread[Keep-Alive-SocketCleaner,8,InnocuousThreadGroup], JBR-11
      "Keep-Alive-Timer",
      // com.intellij.remoteDev.tests.LambdaTestsConstants#protocolName - the rd wire to a lambda-framework IDE.
      // That IDE is shared by every test class of a launch, so its sender and receiver outlive any one of them;
      // the first class to run would otherwise report them as its own leak. Same case as "FrontendToBackend".
      "LambdaTestProtocol",
      "LocalEventBusServerThread", // com.intellij.tools.ide.starter.bus.shared.server.LocalEventBusServer
      "main",
      "Monitor Ctrl-Break",
      "Netty ",
      "ObjectCleanerThread",
      // see okhttp3.ConnectionPool: "this pool holds up to 5 idle connections which will be evicted after 5 minutes of inactivity"
      "OkHttp ",
      "Okio Watchdog", // Dockers "okio.AsyncTimeout.Watchdog"
      // com.jetbrains.plugins.webDeployment.connections.RemoteConnectionPool
      // uses org.apache.commons.vfs2.impl.DefaultFileSystemManager which
      // starts a long-running thread in org.apache.commons.vfs2.cache.SoftRefFilesCache.startThread:
      "org.apache.commons.vfs2.cache.SoftRefFilesCache$ReleaseThread",
      "Periodic tasks thread", // com.intellij.util.concurrency.AppDelayQueue.TransferThread
      "PeriodicMetricReader-worker-", // io.opentelemetry.sdk.metrics.export.PeriodicMetricReader
      "process reaper", // Thread[#46,process reaper(pid7496),10,InnocuousThreadGroup] (since JDK-8279488 part of InnocuousThreadGroup)
      "qtp", // used in tests for mocking via WireMock in integration testing
      "rd throttler", // daemon thread created by com.jetbrains.rd.util.AdditionalApiKt.getTimer
      "Reference Cleaner", // org.jetbrains.skia.impl.Cleaner: one daemon for each JVM, started on the first use of Skia
      "Reference Handler",
      RegionUrlMapper.LOADER_THREAD_PREFIX,
      "Rider.Backend", // ignore process + io threads because backend follows application lifecycle and can be started during the test
      "Rider.LightweightBackend", // same as Rider.Backend, but for the lightweight backend process
      "RMI GC Daemon",
      "RMI TCP ",
      "Save classpath indexes for file loader",
      "Shared Index Hash Index Flushing Queue",
      "Signal Dispatcher",
      "StatisticsFileEventLogger", // com.intellij.internal.statistic.eventLog.StatisticsFileEventLogger.logExecutor
      "SystemPropertyWatcher", //started by sun.awt.UNIXToolkit.initSystemPropertyWatcher
      "tc-okhttp-stream", // Dockers "com.github.dockerjava.okhttp.UnixDomainSocket.recv"
      "testcontainers",
      "timer-int", //serverIm,
      "timer-sys", //clientIm,
      "TimerQueue",
      "UserActivityMonitor thread",
      "VM Periodic Task Thread",
      "VM Thread",
      "WriteAheadLogFlusher",
      "YJPAgent-Telemetry"
    );
    validateWhitelistedThreads(offenders);
    wellKnownOffenders = new HashSet<>(offenders);
    // The value of RIDER_BACKEND_HOST_NAME can change, so the sorted list of literals does not contain it.
    wellKnownOffenders.add(RIDER_BACKEND_HOST_NAME);

    try {
      // init zillions of timers in e.g., MacOSXPreferencesFile
      Preferences.userRoot().flush();
    }
    catch (Throwable ignored) {
    }
  }

  // marks Thread with this name as long-running, which should be ignored from the thread-leaking checks
  public static void longRunningThreadCreated(@NotNull Disposable parentDisposable, @NotNull String @NotNull ... threadNamePrefixes) {
    ContainerUtil.addAll(wellKnownOffenders, threadNamePrefixes);
    Disposer.register(parentDisposable, () -> ContainerUtil.removeAll(wellKnownOffenders, threadNamePrefixes));
  }

  public static void awaitQuiescence() {
    AsyncLogKt.awaitLogQueueProcessed();
    NettyUtil.awaitQuiescenceOfGlobalEventExecutor(100, TimeUnit.SECONDS);
    ShutDownTracker.getInstance().waitFor(100, TimeUnit.SECONDS);
  }

  public static void checkLeak(@NotNull Map<String, Thread> threadsBefore) throws AssertionError {
    waitForIndexInitialization();
    // compare threads by name because BoundedTaskExecutor reuses application thread pool for different bounded pools,
    // leaks of which we want to find
    Map<String, Thread> all = getThreads();
    Map<String, Thread> after = new HashMap<>(all);
    after.keySet().removeAll(threadsBefore.keySet());
    removeCoroutinesRunningBefore(after, threadsBefore.keySet());
    Map<Thread, StackTraceElement[]> stackTraces = ContainerUtil.map2Map(
      after.values(),
      thread -> new Pair<>(thread, thread.getStackTrace())
    );
    boolean screencastStarted = ContainerUtil.exists(stackTraces.values(), ThreadLeakTracker::isScreencastTokenWatcher);
    for (Thread thread : after.values()) {
      waitForThread(thread, stackTraces, all, after, screencastStarted);
    }
  }

  /**
   * Removes from {@code after} the threads that run a coroutine which already ran at the start, on the same or on another thread.
   * In the coroutine debug mode, a thread that runs a coroutine has the name "thread name @coroutine name#coroutine id".
   * When the coroutine resumes on another thread, the thread name changes, but the coroutine suffix stays.
   * For example, a test fixture coroutine sets up a project on one thread and waits for its teardown on another thread.
   */
  private static void removeCoroutinesRunningBefore(Map<String, Thread> after, Set<String> threadNamesBefore) {
    Set<String> coroutinesBefore = new HashSet<>();
    for (String name : threadNamesBefore) {
      String coroutine = getCoroutineSuffix(name);
      if (coroutine != null) {
        coroutinesBefore.add(coroutine);
      }
    }
    if (!coroutinesBefore.isEmpty()) {
      after.keySet().removeIf(name -> coroutinesBefore.contains(getCoroutineSuffix(name)));
    }
  }

  /**
   * Returns the suffix " @coroutine name#coroutine id" that the coroutine debug mode adds to the thread name, or null.
   */
  private static @Nullable String getCoroutineSuffix(String threadName) {
    int separator = threadName.lastIndexOf(" @");
    int idStart = threadName.lastIndexOf('#') + 1;
    if (separator < 0 || idStart <= separator || idStart == threadName.length()) {
      return null;
    }
    for (int i = idStart; i < threadName.length(); i++) {
      if (!Character.isDigit(threadName.charAt(i))) {
        return null;
      }
    }
    return threadName.substring(separator);
  }

  private static void waitForThread(Thread thread,
                                    @Unmodifiable Map<Thread, StackTraceElement[]> stackTraces,
                                    Map<String, Thread> all,
                                    Map<String, Thread> after,
                                    boolean screencastStarted) {
    if (!shouldWaitForThread(thread)) {
      return;
    }
    long start = System.currentTimeMillis();
    StackTraceElement[] traceBeforeWait = thread.getStackTrace();
    if (shouldIgnore(thread, traceBeforeWait, screencastStarted)) {
      return;
    }
    int WAIT_SEC = 10;
    long deadlineMs = start + TimeUnit.SECONDS.toMillis(WAIT_SEC);
    StackTraceElement[] stackTrace = traceBeforeWait;
    while (System.currentTimeMillis() < deadlineMs) {
      // give a blocked thread an opportunity to die if it's stuck doing invokeAndWait()
      if (EDT.isCurrentThreadEdt()) {
        TestOnlyThreading.releaseTheAcquiredWriteIntentLockThenExecuteActionAndTakeWriteIntentLockBack(() -> {
          UIUtil.dispatchAllInvocationEvents();
        });
      }
      else {
        UIUtil.pump();
      }
      // after some time, the submitted task can finish and the thread can become idle
      stackTrace = thread.getStackTrace();
      if (shouldIgnore(thread, stackTrace, screencastStarted)) break;
      // avoid busy-waiting, otherwise other threads might yield priority to this one (see sleepIfNeededToGivePriorityToAnotherThread)
      LockSupport.parkNanos(10_000_000);
    }

    // check once more because the thread name may be set via race
    if (shouldIgnore(thread, stackTrace, screencastStarted)) {
      return;
    }

    all.keySet().removeAll(after.keySet());
    Map<Thread, StackTraceElement[]> otherStackTraces = ContainerUtil.map2Map(all.values(), t -> Pair.create(t, t.getStackTrace()));

    String trace = PerformanceWatcher.printStacktrace("", thread, stackTrace);
    String traceBefore = PerformanceWatcher.printStacktrace("", thread, traceBeforeWait);

    String internalDiagnostic = internalDiagnostic(stackTrace);
    Map<Thread, StackTraceElement[]> newStackTraces = new HashMap<>(stackTraces);
    newStackTraces.put(thread, stackTrace);

    // null when kotlinx.coroutines DebugProbes is not installed (no coroutine info available)
    String coroutineDump = CoroutineDumperKt.dumpCoroutines(null, true, true);
    String coroutineSection = coroutineDump == null ? "" : "\n" + COROUTINE_DUMP_HEADER + "\n" + coroutineDump;

    throw new AssertionError(
      "Thread leaked: " + traceBefore + (trace.equals(traceBefore) ? "" : "(its trace after " + WAIT_SEC + " seconds wait:) " + trace) +
      internalDiagnostic +
      "\n\nLeaking threads dump:\n" + dumpThreadsToString(after, newStackTraces) +
      "\n----\nAll other threads dump:\n" + dumpThreadsToString(all, otherStackTraces) +
      coroutineSection
    );
  }

  // index initialization belongs to the shared application, not to the finished test; let it settle before the thread comparison
  private static void waitForIndexInitialization() {
    Application app = ApplicationManager.getApplication();
    if (app == null || app.isDisposed()) {
      return;
    }
    FileBasedIndex fileBasedIndex = app.getServiceIfCreated(FileBasedIndex.class);
    if (fileBasedIndex instanceof FileBasedIndexEx fileBasedIndexEx) {
      fileBasedIndexEx.waitUntilIndicesAreInitialized();
    }
    StubIndex stubIndex = app.getServiceIfCreated(StubIndex.class);
    if (stubIndex instanceof StubIndexEx stubIndexEx) {
      stubIndexEx.waitUntilStubIndexedInitialized();
    }
  }

  /**
   * A worker thread of the JUnit executor of a parallel run. Such a thread runs the tests, so it is no leak of a test.
   */
  private static final Pattern JUNIT_WORKER_THREAD_NAME = Pattern.compile("junit-\\d+-worker-\\d+");

  private static boolean shouldWaitForThread(Thread thread) {
    if (thread == Thread.currentThread() || JUNIT_WORKER_THREAD_NAME.matcher(thread.getName()).matches()) {
      return false;
    }
    ThreadGroup group = thread.getThreadGroup();
    if (group != null && "system".equals(group.getName()) || !thread.isAlive()) {
      return false;
    }
    return true;
  }

  private static boolean shouldIgnore(Thread thread, StackTraceElement[] stackTrace, boolean screencastStarted) {
    if (!thread.isAlive()) return true;
    if (stackTrace.length == 0) return true;
    if (isWellKnownOffender(thread.getName())) return true;

    return isIdleApplicationPoolThread(stackTrace)
           || isIdleCommonPoolThread(thread, stackTrace)
           || isIdleDelaySchedulerThread(thread, stackTrace)
           || isFutureTaskAboutToFinish(stackTrace)
           || isIdleDefaultCoroutineExecutorThread(thread, stackTrace)
           || isCoroutineSchedulerPoolThread(thread, stackTrace)
           || isKotlinCIOSelector(stackTrace)
           || isStarterTestFramework(stackTrace)
           || isJMXRemoteCall(stackTrace)
           || isBuildLogCall(stackTrace)
           || isVirtualThreadUnblocker(stackTrace)
           || isVirtualThreadPoller(stackTrace)
           || isJfrPeriodicTasks(stackTrace)
           || isIjentMediatorThread(stackTrace)
           || windowsCompletionPortLeakForDocker(stackTrace)
           || isSwingAccessibilityThread(stackTrace)
           || isWaylandScreencastThread(thread, stackTrace, screencastStarted);
  }

  /**
   * On Wayland, the first {@link java.awt.Robot} screen capture starts the screencast threads of the JDK.
   * They live until the JVM exits.
   * The watch service threads of the token storage have no owner frame.
   * Thus they are ignored only when the same leak check finds the "ScreencastWatcher" thread.
   *
   * @param screencastStarted true when the threads of the leak check include the "ScreencastWatcher" thread
   */
  private static boolean isWaylandScreencastThread(Thread thread, StackTraceElement[] stackTrace, boolean screencastStarted) {
    if (isScreencastTokenWatcher(stackTrace)) return true;
    // "auto-close screencast session" (alive) WAITING
    // at java.base/java.lang.Object.wait(Object.java:351)
    // at java.base/java.util.TimerThread.mainLoop(Timer.java:543)
    if (thread.getName().equals("auto-close screencast session")) {
      return ContainerUtil.exists(stackTrace, element -> element.getClassName().equals("java.util.TimerThread"));
    }
    if (!screencastStarted) return false;
    // "FileSystemWatchService" (alive) RUNNABLE
    // at java.base/sun.nio.fs.LinuxWatchService.poll(Native Method)
    // at java.base/sun.nio.fs.LinuxWatchService$Poller.run(LinuxWatchService.java:307)
    //
    // "MRFS-drain-local" (alive) WAITING
    // at java.base/sun.nio.fs.AbstractWatchService.take(AbstractWatchService.java:118)
    // at com.intellij.platform.core.nio.fs.MultiRoutingWatchServiceDelegate.lambda$startDrainThread$0(MultiRoutingWatchServiceDelegate.java:67)
    return ContainerUtil.exists(stackTrace, element ->
      element.getClassName().equals("sun.nio.fs.LinuxWatchService$Poller") ||
      element.getClassName().equals("com.intellij.platform.core.nio.fs.MultiRoutingWatchServiceDelegate") &&
      element.getMethodName().contains("startDrainThread")
    );
  }

  private static boolean isScreencastTokenWatcher(StackTraceElement[] stackTrace) {
    // "ScreencastWatcher" (alive) WAITING
    // at com.intellij.platform.core.nio.fs.MultiRoutingWatchServiceDelegate.take(MultiRoutingWatchServiceDelegate.java:126)
    // at java.desktop/sun.awt.screencast.TokenStorage$WatcherThread.run(TokenStorage.java:204)
    return ContainerUtil.exists(stackTrace, element -> element.getClassName().equals("sun.awt.screencast.TokenStorage$WatcherThread"));
  }

  private static boolean windowsCompletionPortLeakForDocker(StackTraceElement[] trace) {
    // IOCP on Windows leaked by a docker client
    return trace[0].getClassName().equals("sun.nio.ch.Iocp");
  }

  private static boolean isSwingAccessibilityThread(StackTraceElement[] trace) {
    return trace.length > 0 && trace[0].getClassName().equals("com.sun.java.accessibility.internal.AccessBridge") &&
           trace[0].getMethodName().equals("runDLL");
  }

  private static boolean isWellKnownOffender(String threadName) {
    for (String t : wellKnownOffenders) {
      if (threadName.contains(t)) {
        return true;
      }
    }
    return false;
  }

  // true, if somebody started a new thread via "executeInPooledThread()" and then the thread is waiting for the next task
  private static boolean isIdleApplicationPoolThread(StackTraceElement[] stackTrace) {
    return ContainerUtil.exists(stackTrace, element -> element.getMethodName().equals("getTask")
                                                       && element.getClassName().equals("java.util.concurrent.ThreadPoolExecutor"));
  }

  private static boolean isKotlinCIOSelector(StackTraceElement[] stackTrace) {
    return ContainerUtil.exists(stackTrace, element -> element.getMethodName().equals("select")
                                                       && element.getClassName().equals("io.ktor.network.selector.ActorSelectorManager"));
  }

  private static boolean isIdleCommonPoolThread(Thread thread, StackTraceElement[] stackTrace) {
    if (!ForkJoinWorkerThread.class.isAssignableFrom(thread.getClass())) {
      return false;
    }
    boolean insideAwaitWork = ContainerUtil.exists(
      stackTrace,
      element -> element.getMethodName().equals("awaitWork")
                 && element.getClassName().equals("java.util.concurrent.ForkJoinPool")
    );
    if (insideAwaitWork) return true;
    //java.lang.AssertionError: Thread leaked: Thread[ForkJoinPool.commonPool-worker-13,4,main] (alive) WAITING
    //--- its stacktrace:
    // at java.base@11.0.6/jdk.internal.misc.Unsafe.park(Native Method)
    // at java.base@11.0.6/java.util.concurrent.locks.LockSupport.park(LockSupport.java:194)
    // at java.base@11.0.6/java.util.concurrent.ForkJoinPool.runWorker(ForkJoinPool.java:1628)
    // at java.base@11.0.6/java.util.concurrent.ForkJoinWorkerThread.run(ForkJoinWorkerThread.java:177)
    return stackTrace.length > 2
           // can be both sun.misc.Unsafe and jdk.internal.misc.Unsafe on depending on the jdk
           && stackTrace[0].getClassName().endsWith(".Unsafe") && stackTrace[0].getMethodName().equals("park")
           && stackTrace[1].getClassName().equals("java.util.concurrent.locks.LockSupport") && stackTrace[1].getMethodName().equals("park")
           && stackTrace[2].getClassName().equals("java.util.concurrent.ForkJoinPool") && stackTrace[2].getMethodName().equals("runWorker");
  }

  // DelayScheduler is created when calling, for example, java.util.concurrent.CompletableFuture.orTimeout
  private static boolean isIdleDelaySchedulerThread(Thread thread, StackTraceElement[] stackTrace) {
    return thread.getClass().getName().equals("java.util.concurrent.DelayScheduler")
           && stackTrace.length > 1
           && stackTrace[0].getClassName().endsWith(".Unsafe") && stackTrace[0].getMethodName().equals("park")
           && stackTrace[1].getClassName().equals("java.util.concurrent.DelayScheduler") && stackTrace[1].getMethodName().equals("loop");
  }

  // in newer JDKs strange long hangups observed in Unsafe.unpark:
  // "Document Committing Pool" (alive) TIMED_WAITING
  //	at sun.misc.Unsafe.unpark(Native Method)
  //	at java.util.concurrent.locks.LockSupport.unpark(LockSupport.java:141)
  //	at java.util.concurrent.FutureTask.finishCompletion(FutureTask.java:372)
  //	at java.util.concurrent.FutureTask.set(FutureTask.java:233)
  //	at java.util.concurrent.FutureTask.run(FutureTask.java:274)
  //	at com.intellij.util.concurrency.BoundedTaskExecutor.doRun(BoundedTaskExecutor.java:207)
  //	at com.intellij.util.concurrency.BoundedTaskExecutor.access$100(BoundedTaskExecutor.java:29)
  //	at com.intellij.util.concurrency.BoundedTaskExecutor$1.lambda$run$0(BoundedTaskExecutor.java:185)
  //	at com.intellij.util.concurrency.BoundedTaskExecutor$1$$Lambda$157/1473781324.run(Unknown Source)
  //	at com.intellij.util.ConcurrencyUtil.runUnderThreadName(ConcurrencyUtil.java:208)
  //	at com.intellij.util.concurrency.BoundedTaskExecutor$1.run(BoundedTaskExecutor.java:181)
  //	at java.util.concurrent.ThreadPoolExecutor.runWorker(ThreadPoolExecutor.java:1149)
  //	at java.util.concurrent.ThreadPoolExecutor$Worker.run(ThreadPoolExecutor.java:624)
  //	at java.lang.Thread.run(Thread.java:748)
  private static boolean isFutureTaskAboutToFinish(StackTraceElement[] stackTrace) {
    if (stackTrace.length < 5) {
      return false;
    }

    return stackTrace[0].getClassName().equals("sun.misc.Unsafe")
           && stackTrace[0].getMethodName().equals("unpark")
           && stackTrace[2].getClassName().equals("java.util.concurrent.FutureTask")
           && stackTrace[2].getMethodName().equals("finishCompletion");
  }

  /**
   * at sun.misc.Unsafe.park(Native Method)
   * at java.util.concurrent.locks.LockSupport.parkNanos(LockSupport.java:215)
   * at kotlinx.coroutines.DefaultExecutor.run(DefaultExecutor.kt:83)
   * at java.lang.Thread.run(Thread.java:748)
   */
  private static boolean isIdleDefaultCoroutineExecutorThread(Thread thread, StackTraceElement[] stackTrace) {
    if (stackTrace.length != 4) {
      return false;
    }
    return "kotlinx.coroutines.DefaultExecutor".equals(thread.getName())
           && (stackTrace[0].getClassName().equals("sun.misc.Unsafe") || stackTrace[0].getClassName().equals("jdk.internal.misc.Unsafe"))
           && stackTrace[0].getMethodName().equals("park")
           && stackTrace[2].getClassName().equals("kotlinx.coroutines.DefaultExecutor")
           && stackTrace[2].getMethodName().equals("run");
  }

  private static boolean isCoroutineSchedulerPoolThread(Thread thread, StackTraceElement[] stackTrace) {
    if (!"kotlinx.coroutines.scheduling.CoroutineScheduler$Worker".equals(thread.getClass().getName())) {
      return false;
    }
    //noinspection UnnecessaryLocalVariable
    boolean insideCpuWorkerIdle = ContainerUtil.exists(
      stackTrace,
      element -> element.getMethodName().equals("park")
                 && element.getClassName().equals("kotlinx.coroutines.scheduling.CoroutineScheduler$Worker")
    );
    return insideCpuWorkerIdle;
  }

  /**
   * Starter framework [intellij.ide.starter] / [intellij.ide.starter.extended] registers its own JUnit listeners.
   * A listener's order of execution isn't defined, so when the thread leak detector detects a leak,
   * the listener from starter might not have a chance to clean up after tests.
   */
  private static boolean isStarterTestFramework(StackTraceElement[] stackTrace) {
    // java.lang.AssertionError: Thread leaked: Thread[Redirect stderr,5,main] (alive) RUNNABLE
    //--- its stacktrace:
    // ...
    // at app//com.intellij.ide.starter.process.exec.ProcessExecutor$redirectProcessOutput$1.invoke(ProcessExecutor.kt:40)
    // at app//kotlin.concurrent.ThreadsKt$thread$thread$1.run(Thread.kt:30)

    return ContainerUtil.exists(
      stackTrace,
      element -> element.getClassName().contains("com.intellij.ide.starter")
    );
  }

  /**
   * {@code com.intellij.driver.client.*} is using JMX. That might lead to long-living tasks.
   */
  private static boolean isJMXRemoteCall(StackTraceElement[] stackTrace) {
    // Thread leaked: Thread[JMX client heartbeat 3,5,main] (alive) TIMED_WAITING
    // --- its stacktrace:
    // at java.base@17.0.9/java.lang.Thread.sleep(Native Method)
    // at java.management@17.0.9/com.sun.jmx.remote.internal.ClientCommunicatorAdmin$Checker.run(ClientCommunicatorAdmin.java:180)
    // at java.base@17.0.9/java.lang.Thread.run(Thread.java:840)

    return ContainerUtil.exists(stackTrace, element -> element.getClassName().contains("com.sun.jmx.remote"));
  }

  /**
   * <a href="https://youtrack.jetbrains.com/issue/IDEA-349419/Flaky-thread-leak-in-ConsoleSpanExporter">IDEA-349419</a>
   */
  private static boolean isBuildLogCall(StackTraceElement[] stackTrace) {
    //java.lang.AssertionError: Thread leaked: Thread[#204,DefaultDispatcher-worker-6,5,main] (alive) RUNNABLE
    //  --- its stacktrace:
    //at java.base/java.io.FileOutputStream.writeBytes(Native Method)
    //at org.jetbrains.intellij.build.ConsoleSpanExporter.export(ConsoleSpanExporter.kt:44)
    //at com.intellij.platform.diagnostic.telemetry.exporters.BatchSpanProcessor$exportCurrentBatch$2.invokeSuspend(BatchSpanProcessor.kt:155)

    return ContainerUtil.exists(stackTrace, element -> element.getClassName().contains("org.jetbrains.intellij.build.ConsoleSpanExporter"));
  }

  /**
   * Virtual thread unblocker is a special physical thread that tries to unblock virtual threads that are stuck on monitor acquisition.
   */
  private static boolean isVirtualThreadUnblocker(StackTraceElement[] stackTrace) {
    // at java.base/java.lang.VirtualThread.takeVirtualThreadListToUnblock(Native Method)
    // at java.base/java.lang.VirtualThread.unblockVirtualThreads(VirtualThread.java:1507)
    // at java.base/java.lang.Thread.run(Thread.java:1474)
    // at java.base/jdk.internal.misc.InnocuousThread.run(InnocuousThread.java:148)
    return stackTrace[0].getClassName().equals("java.lang.VirtualThread") && stackTrace[0].getMethodName().equals("takeVirtualThreadListToUnblock")
      && stackTrace[1].getClassName().equals("java.lang.VirtualThread") && stackTrace[1].getMethodName().equals("unblockVirtualThreads");
  }

  /**
   * The JDK starts the poller threads ("MasterPoller", "Read-Poller", "Write-Poller") when a virtual thread first blocks on a socket.
   * They live until the JVM exits.
   */
  private static boolean isVirtualThreadPoller(StackTraceElement[] stackTrace) {
    // at java.base/sun.nio.ch.EPoll.wait(Native Method)
    // at java.base/sun.nio.ch.EPollPoller.poll(EPollPoller.java:74)
    // at java.base/sun.nio.ch.Poller.pollerLoop(Poller.java:248)
    // at java.base/java.lang.Thread.run(Thread.java:1474)
    // at java.base/jdk.internal.misc.InnocuousThread.run(InnocuousThread.java:148)
    return ContainerUtil.exists(stackTrace, element -> element.getClassName().equals("sun.nio.ch.Poller"));
  }

  /**
   * JFR threads just sleep ignoring InterruptedException.
   */
  private static boolean isJfrPeriodicTasks(StackTraceElement[] stackTrace) {
    // at java.base/java.lang.Object.wait0(Native Method)
    // at java.base/java.lang.Object.wait(Object.java:366)
    // at jdk.jfr/jdk.jfr.internal.PlatformRecorder.takeNap(PlatformRecorder.java:559)
    // at jdk.jfr/jdk.jfr.internal.PlatformRecorder.periodicTask(PlatformRecorder.java:527)
    // at jdk.jfr/jdk.jfr.internal.PlatformRecorder.lambda$startDiskMonitor$1(PlatformRecorder.java:446)
    // at java.base/java.lang.Thread.run(Thread.java:1583)
    return stackTrace.length >= 3 && stackTrace[2].getClassName().equals("jdk.jfr.internal.PlatformRecorder") && stackTrace[2].getMethodName().equals("takeNap");
  }


  /**
   * We permit leaking IJent threads if IJent is intended to be shared for the whole application
   * Normally IJent needs to be destroyed after each test. It is relatively cheap to set it up.
   */
  private static boolean isIjentMediatorThread(StackTraceElement[] stackTrace) {
    // at java.base@17.0.9/java.io.FileInputStream.readBytes(Native Method)
    // at java.base@17.0.9/java.io.FileInputStream.read(FileInputStream.java:276)
    // at java.base@17.0.9/java.io.BufferedInputStream.read1(BufferedInputStream.java:282)
    // at java.base@17.0.9/java.io.BufferedInputStream.read(BufferedInputStream.java:343)
    // at java.base@17.0.9/sun.nio.cs.StreamDecoder.readBytes(StreamDecoder.java:270)
    // at java.base@17.0.9/sun.nio.cs.StreamDecoder.implRead(StreamDecoder.java:313)
    // at java.base@17.0.9/sun.nio.cs.StreamDecoder.read(StreamDecoder.java:188)
    // at java.base@17.0.9/java.io.InputStreamReader.read(InputStreamReader.java:177)
    // at java.base@17.0.9/java.io.BufferedReader.fill(BufferedReader.java:162)
    // at java.base@17.0.9/java.io.BufferedReader.readLine(BufferedReader.java:329)
    // at java.base@17.0.9/java.io.BufferedReader.readLine(BufferedReader.java:396)
    // at kotlin.io.LinesSequence$iterator$1.hasNext(ReadWrite.kt:85)
    // at com.intellij.platform.ijent.spi.IjentSessionMediatorKt.ijentProcessStderrLogger(IjentSessionMediator.kt:186)
    // at com.intellij.platform.ijent.spi.IjentSessionMediatorKt.access$ijentProcessStderrLogger(IjentSessionMediator.kt:1)
    // at com.intellij.platform.ijent.spi.IjentSessionMediatorKt$ijentProcessStderrLogger$1.invokeSuspend(IjentSessionMediator.kt)
    // at kotlin.coroutines.jvm.internal.BaseContinuationImpl.resumeWith(ContinuationImpl.kt:33)
    // at kotlinx.coroutines.DispatchedTask.run(DispatchedTask.kt:104)
    if (System.getProperty("ide.testFramework.share.ijent.application.wide", "false").equals("true")) {
      return ContainerUtil.exists(stackTrace, element ->
        element.getClassName().contains("com.intellij.platform.ijent.spi.IjentSessionMediatorKt") ||
        element.getClassName().contains("com.intellij.platform.ijent.spi.IjentThreadPool$IjentThreadFactory") ||
        element.getClassName().contains("com.intellij.platform.ijent.impl.hyperv.HyperV")
      );
    }
    return false;
  }

  private static CharSequence dumpThreadsToString(Map<String, Thread> after, Map<Thread, StackTraceElement[]> stackTraces) {
    StringBuilder f = new StringBuilder();
    for (Map.Entry<String, Thread> entry : after.entrySet()) {
      Thread t = entry.getValue();
      f.append('"').append(entry.getKey()).append("\" (").append(t.isAlive() ? "alive" : "dead").append(") ").append(t.getState())
        .append('\n');
      for (StackTraceElement element : stackTraces.get(t)) {
        f.append("\tat ").append(element).append('\n');
      }
      f.append('\n');
    }
    return f;
  }

  private static String internalDiagnostic(StackTraceElement[] stackTrace) {
    return stackTrace.length < 5
           ? "stackTrace.length: " + stackTrace.length
           : "(diagnostic: " +
             "0: " + stackTrace[0].getClassName() +
             " : " + stackTrace[0].getClassName().equals("sun.misc.Unsafe") +
             " . " + stackTrace[0].getMethodName() +
             " : " + stackTrace[0].getMethodName().equals("unpark") +
             " 2: " + stackTrace[2].getClassName() +
             " : " + stackTrace[2].getClassName().equals("java.util.concurrent.FutureTask") +
             " . " + stackTrace[2].getMethodName() +
             " : " + stackTrace[2].getMethodName().equals("finishCompletion") +
             ")";
  }

  private static MethodHandle getThreadsMethodHandle() {
    try {
      return MethodHandles.privateLookupIn(Thread.class, MethodHandles.lookup())
        .findStatic(Thread.class, "getThreads", MethodType.methodType(Thread[].class));
    }
    catch (Throwable e) {
      throw new IllegalStateException("Unable to access the Thread#getThreads method", e);
    }
  }

  private static void validateWhitelistedThreads(List<String> offenders) {
    List<String> sorted = new ArrayList<>(offenders);
    sorted.sort(String::compareToIgnoreCase);
    if (offenders.equals(sorted)) {
      return;
    }
    @SuppressWarnings("deprecation") String proper = String
      .join(",\n", ContainerUtil.map(sorted, s -> '"' + s + '"'))
      .replaceAll('"' + FlushingDaemon.NAME + '"', "FlushingDaemon.NAME")
      .replaceAll('"' + ProcessIOExecutorService.POOLED_THREAD_PREFIX + '"', "ProcessIOExecutorService.POOLED_THREAD_PREFIX");
    throw new AssertionError("Thread names must be sorted (for ease of maintenance). Something like this will do:\n" + proper);
  }
}
