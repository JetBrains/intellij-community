// Copyright 2000-2023 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.concurrency;

import com.intellij.concurrency.ConcurrentCollectionFactory;
import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.Disposer;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.containers.ContainerUtil;
import com.intellij.util.ui.UIUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@ExtendWith(CatchLogErrorsInAllThreadsExtension.class)
public class BoundedTaskExecutorTest {
  private static final Logger LOG = Logger.getInstance(BoundedTaskExecutorTest.class);
  private String testName;

  @BeforeEach
  void setUp(@NotNull TestInfo testInfo) {
    testName = testInfo.getTestMethod().orElseThrow().getName();
    awaitAppPoolQuiescence("Can't start test: ");
  }

  @AfterEach
  void tearDown() {
    awaitAppPoolQuiescence("After tear down ");
  }

  private String getPoolName() {
    return "A"+testName;
  }

  private static void awaitAppPoolQuiescence(String msg) {
    long start = System.currentTimeMillis();
    while (true) {
      List<Thread> alive = Thread.getAllStackTraces().keySet().stream()
        .filter(thread -> thread.getName().startsWith(AppScheduledExecutorService.POOLED_THREAD_PREFIX))
        .filter(thread -> thread.getState() == Thread.State.RUNNABLE)
        .filter(thread -> thread.getStackTrace().length != 0) // there can be RUNNABLE zombies with empty stacktrace
        .toList();

      long finish = System.currentTimeMillis();
      if (alive.isEmpty()) break;
      if (finish-start > 10000) {
        System.err.println(ThreadDumper.dumpThreadsToString());
        throw new RuntimeException(msg+alive.size() +" threads are still alive: "+alive);
      }
    }
  }

  @Test
  public void testReallyBound() throws InterruptedException {
    for (int maxTasks=1; maxTasks<5;maxTasks++) {
      LOG.debug("maxTasks = " + maxTasks);
      ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory("maxTasks = " + maxTasks));
      ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, maxTasks);
      AtomicInteger running = new AtomicInteger();
      AtomicInteger max = new AtomicInteger();
      AtomicInteger executed = new AtomicInteger();
      int N = 10000;
      for (int i = 0; i < N; i++) {
        executor.execute(() -> {
          int r = running.incrementAndGet();
          try {
            TimeoutUtil.sleep(1);
            max.accumulateAndGet(r, Math::max);
            executed.incrementAndGet();
          }
          finally {
            running.decrementAndGet();
          }
        });
      }

      executor.shutdown();
      if (!executor.awaitTermination(N + 50000, TimeUnit.MILLISECONDS)) {
        fail(ThreadDumper.dumpThreadsToString());
      }
      backendExecutor.shutdownNow();
      if (!backendExecutor.awaitTermination(100, TimeUnit.SECONDS)) {
        fail(ThreadDumper.dumpThreadsToString());
      }
      assertEquals(maxTasks, max.get());
      assertEquals(N, executed.get());
    }
  }

  @Test
  public void testCallableReallyReturnsValue() throws Exception{
    ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory(testName));
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, 1);

    Future<Integer> f1 = executor.submit(() -> 42);
    int result = f1.get();
    assertEquals(42, result);
    executor.shutdownNow();
    if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    backendExecutor.shutdownNow();
    if (!backendExecutor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testEarlyCancelPreventsRunning() throws ExecutionException, InterruptedException {
    AtomicBoolean run = new AtomicBoolean();
    ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory(testName));
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, 1);

    int delay = 1000;
    Future<?> s1 = executor.submit(() -> TimeoutUtil.sleep(delay));
    Future<Integer> f1 = executor.submit(() -> {
      run.set(true);
      return 42;
    });
    f1.cancel(false);
    s1.get();
    assertTrue(f1.isDone());
    assertTrue(f1.isCancelled());
    assertFalse(run.get());
    assertTrue(s1.isDone());
    executor.shutdownNow();
    if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    backendExecutor.shutdownNow();
    if (!backendExecutor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testStressWhenSomeTasksCallOtherTasksGet() throws Exception {
    BoundedScheduledExecutorTest.doTestBoundedExecutor(
      testName,
      (backendExecutor, maxSimultaneousTasks) -> AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, maxSimultaneousTasks),
      maxSimultaneousTasks -> 3000,
      (executor, runnable, i)-> executor.submit(runnable));

  }

  @Test
  public void testSequentialSubmitsMustExecuteSequentially() throws ExecutionException, InterruptedException {
    ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory(testName));
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, 1);
    int N = 100000;
    StringBuffer log = new StringBuffer(N*4);
    StringBuilder expected = new StringBuilder(N * 4);

    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      String text = i + " ";
      futures[i] = executor.submit(() -> log.append(text));
    }
    for (int i = 0; i < N; i++) {
      expected.append(i).append(" ");
      futures[i].get();
    }

    String logs = log.toString();
    assertEquals(expected.toString(), logs);
    executor.shutdownNow();
    if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    backendExecutor.shutdownNow();
    if (!backendExecutor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testStressForHorribleABAProblemWhenFirstThreadFinishesTaskAndIsAboutToDecrementCountAndSecondThreadIncrementsCounterToTwoThenSkipsExecutionThenDecrementsItBackAndTheFirstThreadFinishedDecrementingSuccessfully() throws Exception {
    ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory(testName));
    int maxSimultaneousTasks = 1;
    final Disposable myDisposable = Disposer.newDisposable();
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), backendExecutor, maxSimultaneousTasks, myDisposable);
    AtomicInteger running = new AtomicInteger();
    AtomicInteger maxThreads = new AtomicInteger();

    try {
      int N = 100000;
      for (int i = 0; i < N; i++) {
        final int finalI = i;
        Future<?> future = executor.submit(new Runnable() {
          @Override
          public void run() {
            maxThreads.accumulateAndGet(running.incrementAndGet(), Math::max);

            try {
              if (finalI % 100 == 0) {
                TimeoutUtil.sleep(1);
              }
            }
            finally {
              running.decrementAndGet();
            }
          }

          @Override
          public String toString() {
            return "iteration " + finalI;
          }
        });
        CountDownLatch waitCompleted = new CountDownLatch(1);
        CountDownLatch waitStarted = new CountDownLatch(1);
        UIUtil.invokeLaterIfNeeded(() -> {
          try {
            waitStarted.countDown();
            ((BoundedTaskExecutor)executor).waitAllTasksExecuted(1, TimeUnit.MINUTES);
            waitCompleted.countDown();
          }
          catch (Exception e) {
            throw new RuntimeException(e);
          }
        });
        waitStarted.await();
        executor.execute(new Runnable() {
          @Override
          public void run() {
            maxThreads.accumulateAndGet(running.incrementAndGet(), Math::max);

            try {
              Thread.yield();
            }
            finally {
              running.decrementAndGet();
            }
          }

          @Override
          public String toString() {
            return "check for " + finalI;
          }
        });
        //TimeoutUtil.sleep(1);
        executor.execute(new Runnable() {
          @Override
          public void run() {
            maxThreads.accumulateAndGet(running.incrementAndGet(), Math::max);

            try {
              Thread.yield();
            }
            finally {
              running.decrementAndGet();
            }
          }

          @Override
          public String toString() {
            return "check 2 for " + finalI;
          }
        });
        assertTrue(waitCompleted.await(1, TimeUnit.MINUTES));
        assertTrue(future.isDone());
      }
      UIUtil.invokeAndWaitIfNeeded(() -> {
        try {
          ((BoundedTaskExecutor)executor).waitAllTasksExecuted(1, TimeUnit.MINUTES);
        }
        catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
    }
    finally {
      Disposer.dispose(myDisposable);
      assertTrue(executor.isShutdown());
    }

    assertEquals(1, maxThreads.get(), "Max threads was: " + maxThreads + " but bound was 1");
    backendExecutor.shutdownNow();
    if (!backendExecutor.awaitTermination(1, TimeUnit.MINUTES)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testShutdownNowMustCancel() throws InterruptedException {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100000;
    StringBuffer log = new StringBuffer(N*4);

    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      futures[i] = executor.submit(() -> log.append(" "));
    }
    List<Runnable> runnables = executor.shutdownNow();
    assertTrue(executor.isShutdown());

    Thread.sleep(1000); // wait for a rare chance of a task executing right now
    assertEquals(N - log.length(), runnables.size());

    BoundedScheduledExecutorTest.checkEveryPossibleSubmitThrows(executor);

    for (int i = 0; i < log.length(); i++) {
      assertFalse(futures[i].isCancelled());
      assertTrue(futures[i].isDone());
    }
    for (int i = log.length(); i < N; i++) {
      assertTrue(futures[i].isCancelled());
      assertTrue(futures[i].isDone());
    }

    if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testShutdownMustDisableSubmit() throws ExecutionException, InterruptedException {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100000;
    StringBuffer log = new StringBuffer(N*4);

    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      futures[i] = executor.submit(() -> log.append(" "));
    }
    executor.shutdown();
    assertTrue(executor.isShutdown());

    BoundedScheduledExecutorTest.checkEveryPossibleSubmitThrows(executor);

    for (int i = 0; i < N; i++) {
      assertFalse(futures[i].isCancelled());
      futures[i].get();
    }

    String logs = log.toString();
    assertEquals(StringUtil.repeat(" ",N), logs);
    if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
  }

  @Test
  public void testNoExtraThreadsAreEverCreated() throws InterruptedException, ExecutionException {
    for (int nMaxThreads=1; nMaxThreads<10; nMaxThreads++) {
      LOG.debug("nMaxThreads = " + nMaxThreads);
      ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),nMaxThreads);
      int N = 1000000;
      Set<Thread> workers = ConcurrentCollectionFactory.createConcurrentSet();

      CountDownLatch allStarted = new CountDownLatch(1);
      List<Future<?>> saturate = ContainerUtil.map(Collections.nCopies(nMaxThreads, null), o -> executor.submit(new Runnable() {
        @Override
        public void run() {
          try {
            allStarted.await();
          }
          catch (InterruptedException e) {
            throw new RuntimeException(e);
          }
        }

        @Override
        public String toString() {
          return "warmup";
        }
      }));


      List<Future<?>> futures = new ArrayList<>(N);
      for (int i = 0; i < N; i++) {
        final int finalI = i;
        futures.add(executor.submit(new Runnable() {
          @Override
          public void run() {
            workers.add(Thread.currentThread());
          }

          @Override
          public String toString() {
            return "Runnable test "+finalI;
          }
        }));
        //System.out.println("i = " + i+" submitted");
      }

      allStarted.countDown();
      ConcurrencyUtil.getAll(saturate);
      ConcurrencyUtil.getAll(futures);

      //System.out.println("workers.size() = " + workers.size());
      assertTrue(workers.size() <= nMaxThreads,
                 "Must create no more than "+nMaxThreads+" workers but got: "+workers);
      executor.shutdownNow();
      if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    }
  }

  @Test
  public void testAwaitTerminationDoesWait() throws InterruptedException {
    for (int maxTasks=1; maxTasks<10; maxTasks++) {
      LOG.debug("maxTasks = " + maxTasks);
      ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), maxTasks);
      int N = 1000;
      StringBuffer log = new StringBuffer(N*4);

      Future<?>[] futures = new Future[N];
      for (int i = 0; i < N; i++) {
        int finalI = i;
        futures[i] = executor.submit(() -> {
          if (finalI < 100) {
            TimeoutUtil.sleep(2);
          }
          return log.append(" ");
        });
      }
      executor.shutdown();
      if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());

      for (Future<?> future : futures) {
        assertTrue(future.isDone());
        assertFalse(future.isCancelled());
      }
      assertEquals(N, log.length());
    }
  }

  @Test
  public void testAwaitTerminationDoesNotCompletePrematurely() throws InterruptedException {
    ExecutorService executor2 = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    Future<?> future = executor2.submit(() -> TimeoutUtil.sleep(10000));
    executor2.shutdown();
    assertFalse(executor2.awaitTermination(1, TimeUnit.SECONDS));
    assertFalse(future.isDone());
    assertFalse(future.isCancelled());
    if (!executor2.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    assertTrue(future.isDone());
    assertFalse(future.isCancelled());
  }

  @Test
  public void testErrorsThrownInFiredAndForgottenTaskMustBeLogged() {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    Throwable error = LoggedErrorProcessor.executeAndReturnLoggedError(() -> {
      try {
        AtomicBoolean executed = new AtomicBoolean();
        executor.execute(() -> {
          try {
            throw new Error("error "+testName);
          }
          finally {
            executed.set(true);
          }
        });
        while (!executed.get()) {}
        TimeoutUtil.sleep(100); // that tiny moment between throwing new Error() and catching it in BoundedTaskExecutor.wrapAndExecute()
      }
      finally {
        executor.shutdownNow();
      }
    });
    assertEquals("error " + testName, error.getMessage());
  }

  @Test
  public void testSeveralWaitAllTasksExecutedDontCauseDeadlock() throws Throwable {
    BoundedTaskExecutor executor = (BoundedTaskExecutor)AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), AppExecutorUtil.getAppExecutorService(), 2);
    for (int i=0; i<1000 ;i++) {
      Future<?> future1 = executor.submit(() -> TimeoutUtil.sleep(1));
      Future<?> future2 = executor.submit(() -> TimeoutUtil.sleep(1));
      Future<?> wait1 = AppExecutorUtil.getAppExecutorService().submit(() -> {
        try {
          executor.waitAllTasksExecuted(10, TimeUnit.SECONDS);
        }
        catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
      Future<?> wait2 = AppExecutorUtil.getAppExecutorService().submit(() -> {
        try {
          executor.waitAllTasksExecuted(10, TimeUnit.SECONDS);
        }
        catch (Exception e) {
          throw new RuntimeException(e);
        }
      });
      future1.get();
      future2.get();
      wait1.get();
      wait2.get();
    }
  }

  @Test
  public void testIsTerminatedMustQueryIfAllTasksAreExecuted() throws InterruptedException, ExecutionException {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    Future<?> future = executor.submit(() -> TimeoutUtil.sleep(2_000));
    executor.shutdown();
    assertTrue(executor.isShutdown());
    assertFalse(executor.isTerminated());
    future.get();
    TimeoutUtil.sleep(20); // to let BoundedExecutor catchup the task termination
    assertTrue(executor.isTerminated(), executor.toString());
  }

  @Test
  public void testShutdownMustBeIdempotentByExecutorServiceContract() {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(),AppExecutorUtil.getAppExecutorService(), 1);
    executor.shutdown();
    assertTrue(executor.isShutdown());
    executor.shutdown();
    assertTrue(executor.isShutdown());
  }

  @Test
  public void testConcurrentThreadsHaveDistinctIndicesInTheirNames() throws Exception {
    int maxThreads = 3;
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), AppExecutorUtil.getAppExecutorService(), maxThreads);
    CountDownLatch allStarted = new CountDownLatch(maxThreads);
    CountDownLatch canFinish = new CountDownLatch(1);
    Set<String> names = ConcurrentCollectionFactory.createConcurrentSet();
    List<Future<?>> futures = new ArrayList<>();
    try {
      for (int i = 0; i < maxThreads; i++) {
        futures.add(executor.submit(() -> {
          names.add(Thread.currentThread().getName());
          allStarted.countDown();
          assertTrue(canFinish.await(100, TimeUnit.SECONDS));
          return null;
        }));
      }
      if (!allStarted.await(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
    }
    finally {
      canFinish.countDown();
    }
    for (Future<?> future : futures) {
      future.get();
    }
    executor.shutdownNow();

    Set<String> expected = new HashSet<>();
    for (int i = 0; i < maxThreads; i++) {
      expected.add(getPoolName() + "-" + i);
    }
    assertEquals(expected, new HashSet<>(names));
  }

  @Test
  public void testThreadNameIndicesAreReused() throws Exception {
    int maxThreads = 3;
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), AppExecutorUtil.getAppExecutorService(), maxThreads);
    Set<String> names = ConcurrentCollectionFactory.createConcurrentSet();
    for (int i = 0; i < 200; i++) {
      executor.submit(() -> names.add(Thread.currentThread().getName())).get();
    }
    executor.shutdownNow();

    assertTrue(names.size() <= maxThreads, names.toString());
    for (String name : names) {
      assertTrue(name.startsWith(getPoolName() + "-"), name);
    }
  }

  @Test
  public void testSingleThreadedExecutorUsesPoolNameAsIs() throws Exception {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), AppExecutorUtil.getAppExecutorService(), 1);
    Future<String> name = executor.submit(() -> Thread.currentThread().getName());
    assertEquals(getPoolName(), name.get());
    executor.shutdownNow();
  }

  @Test
  public void testThreadNameIsRestoredAfterTheThreadStopsServingThePool() throws Exception {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), AppExecutorUtil.getAppExecutorService(), 2);
    Future<Thread> future = executor.submit(() -> Thread.currentThread());
    Thread thread = future.get();
    executor.shutdownNow();

    long deadline = System.currentTimeMillis() + 100_000;
    while (!thread.getName().startsWith(AppScheduledExecutorService.POOLED_THREAD_PREFIX)) {
      if (System.currentTimeMillis() > deadline) {
        fail("Thread name was not restored: '" + thread.getName() + "'");
      }
    }
  }

  @Test
  public void testThreadNameIsIntactWhenChangeThreadNameIsFalse() throws Exception {
    ExecutorService executor = AppExecutorUtil.createBoundedApplicationPoolExecutor(getPoolName(), 3, false);
    Future<String> name = executor.submit(() -> Thread.currentThread().getName());
    assertTrue(name.get().startsWith(AppScheduledExecutorService.POOLED_THREAD_PREFIX), name.get());
    executor.shutdownNow();
  }
}
