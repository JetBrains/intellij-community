// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util.concurrency;

import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.util.EmptyRunnable;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.TestTimeOut;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.TripleFunction;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;
import java.util.function.IntUnaryOperator;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SuppressWarnings("SuspiciousPackagePrivateAccess")
@ExtendWith(CatchLogErrorsInAllThreadsExtension.class)
public class BoundedScheduledExecutorTest {
  private static final Logger LOG = Logger.getInstance(BoundedScheduledExecutorTest.class);
  private String testName;

  @BeforeEach
  void setUp(@NotNull TestInfo testInfo) {
    testName = testInfo.getTestMethod().orElseThrow().getName();
  }

  @Test
  public void testSchedulesAreReallyBound() throws InterruptedException, ExecutionException {
    ExecutorService backendExecutor = AppExecutorUtil.getAppExecutorService();
    for (int maxTasks = 1; maxTasks < 5; maxTasks++) {
      LOG.debug("maxTasks = " + maxTasks);
      BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(backendExecutor, maxTasks);
      AtomicInteger running = new AtomicInteger();
      AtomicInteger max = new AtomicInteger();
      AtomicInteger executed = new AtomicInteger();
      int N = 10_000;
      ScheduledFuture<?>[] futures = new ScheduledFuture[N];
      for (int i = 0; i < N; i++) {
        futures[i] = executor.schedule(() -> {
          int r = running.incrementAndGet();
          try {
            TimeoutUtil.sleep(1);
            max.accumulateAndGet(r, Math::max);
            executed.incrementAndGet();
          }
          finally {
            running.decrementAndGet();
          }
        }, i%10, TimeUnit.MILLISECONDS);
      }
      ConcurrencyUtil.getAll(Arrays.asList(futures));
      assertEquals(0, executor.shutdownNow().size());
      assertTrue(executor.awaitTermination(N + N + 100_000, TimeUnit.MILLISECONDS));
      assertEquals(maxTasks, max.get());
      assertEquals(N, executed.get());
    }
  }

  @NotNull
  private BoundedScheduledExecutorService createBoundedScheduledExecutor(@NotNull ExecutorService backendExecutor, int maxTasks) {
    return new BoundedScheduledExecutorService("Running "+testName, backendExecutor, maxTasks);
  }

  @Test
  public void testSubmitsAreReallyBound() throws InterruptedException, ExecutionException {
    ExecutorService backendExecutor = AppExecutorUtil.getAppExecutorService();
    for (int maxTasks=1; maxTasks<5;maxTasks++) {
      LOG.debug("maxTasks = " + maxTasks);
      BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(backendExecutor, maxTasks);
      AtomicInteger running = new AtomicInteger();
      AtomicInteger max = new AtomicInteger();
      AtomicInteger executed = new AtomicInteger();
      int N = 10_000;
      Future<?>[] futures = new Future[N];
      for (int i = 0; i < N; i++) {
        futures[i] = executor.submit(() -> {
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
      ConcurrencyUtil.getAll(Arrays.asList(futures));
      assertEquals(0, executor.shutdownNow().size());
      assertTrue(executor.awaitTermination(N + N+100_000, TimeUnit.MILLISECONDS));
      assertEquals(maxTasks, max.get());
      assertEquals(N, executed.get());
    }
  }

  @Test
  public void testCallableReallyReturnsValue() throws Exception{
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);

    Future<Integer> f1 = executor.schedule(() -> 42, 1, TimeUnit.SECONDS);
    Integer result = f1.get();
    assertEquals(42, result.intValue());
    executor.shutdownNow();
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }

  @Test
  public void testEarlyCancelPreventsRunning() throws InterruptedException {
    AtomicBoolean run = new AtomicBoolean();
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);

    int delayMs = 10*1000;
    Future<?> s1 = executor.schedule(EmptyRunnable.getInstance(), delayMs, TimeUnit.MILLISECONDS);
    Future<Integer> f1 = executor.schedule(() -> {
      run.set(true);
      return 42;
    }, delayMs, TimeUnit.MILLISECONDS);
    f1.cancel(false);
    TimeoutUtil.sleep(delayMs + 1000);
    assertTrue(f1.isDone());
    assertTrue(f1.isCancelled());
    assertFalse(run.get());
    assertTrue(s1.isDone());
    executor.shutdownNow();
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }

  @Test
  public void testStressWhenSomeTasksCallOtherTasksGet() throws Exception {
    doTestBoundedExecutor(
      testName,
      (backendExecutor, maxSimultaneousTasks) -> createBoundedScheduledExecutor(backendExecutor, maxSimultaneousTasks),
      maxSimultaneousTasks -> 1000,
      (executor, runnable, i)-> ((BoundedScheduledExecutorService)executor).schedule(runnable, i % 10, TimeUnit.MILLISECONDS));
  }

  static void doTestBoundedExecutor(String testName,
                                    BiFunction<? super ExecutorService, ? super Integer, ? extends ExecutorService> executorCreator,
                                    IntUnaryOperator numberOfFuturesComputer,
                                    TripleFunction<? super ExecutorService, ? super Runnable, ? super Integer, ? extends Future<?>> executorScheduler) throws Exception {
    ExecutorService backendExecutor = Executors.newCachedThreadPool(ConcurrencyUtil.newNamedThreadFactory(testName));
    for (int maxSimultaneousTasks = 1; maxSimultaneousTasks < 20; maxSimultaneousTasks++) {
      LOG.debug("maxSimultaneousTasks = " + maxSimultaneousTasks);
      ExecutorService executor = executorCreator.apply(backendExecutor, maxSimultaneousTasks);
      AtomicInteger running = new AtomicInteger();
      AtomicInteger maxThreads = new AtomicInteger();
      AtomicInteger availableThreads =
        new AtomicInteger(maxSimultaneousTasks); // to avoid deadlocks when trying to wait inside the pool thread

      try {
        int N = numberOfFuturesComputer.applyAsInt(maxSimultaneousTasks);
        Future<?>[] futures = new Future[N];
        Random random = new Random();
        for (int i = 0; i < N; i++) {
          final int finalI = i;
          int maxDelayMs = Math.min(5, maxSimultaneousTasks);
          Runnable runnable = () -> {
            maxThreads.accumulateAndGet(running.incrementAndGet(), Math::max);

            try {
              int r = random.nextInt(maxDelayMs);
              int prev = finalI - r;
              if (prev < finalI && prev >= 0) {
                if (availableThreads.decrementAndGet() > 0) {
                  try {
                    futures[prev].get();
                  }
                  catch (Exception e) {
                    throw new RuntimeException(e);
                  }
                }
                availableThreads.incrementAndGet();
              }
              TimeoutUtil.sleep(r);
            }
            finally {
              running.decrementAndGet();
            }
          };
          futures[i] = executorScheduler.fun(executor, runnable, i);
        }
        ConcurrencyUtil.getAll(Arrays.asList(futures));
      }
      finally {
        executor.shutdownNow();
        if (!executor.awaitTermination(100, TimeUnit.SECONDS)) fail(ThreadDumper.dumpThreadsToString());
      }

      assertTrue(maxThreads.get() <= maxSimultaneousTasks, "Max threads was: " + maxThreads + " but bound was: " + maxSimultaneousTasks);
    }
  }

  @Test
  public void testSequentialSchedulesMustExecuteSequentially() throws ExecutionException, InterruptedException {
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100_000;
    StringBuffer log = new StringBuffer(N*4);
    StringBuilder expected = new StringBuilder(N * 4);

    Future<String>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      final int finalI = i;
      futures[i] = executor.schedule(() -> {
        String r = finalI + " ";
        log.append(r);
        return r;
      }, 0, TimeUnit.MILLISECONDS);
    }
    for (int i = 0; i < N; i++) {
      expected.append(futures[i].get());
    }

    String logs = log.toString();
    assertEquals(expected.toString(), logs);
    executor.shutdownNow();
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }


  @Test
  public void testShutdownNowMustCancel() throws InterruptedException {
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100_000;
    StringBuffer log = new StringBuffer(N*4);

    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      futures[i] = executor.schedule(() -> log.append(" "), 10, TimeUnit.SECONDS);
    }
    List<Runnable> runnables = executor.shutdownNow();
    assertTrue(executor.isShutdown());
    assertEquals(N, runnables.size());

    checkEveryPossibleSubmitThrows(executor);

    for (int i = 0; i < N; i++) {
      assertTrue(futures[i].isCancelled());
    }

    String logs = log.toString();
    assertEquals("", logs);
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }

  @Test
  public void testShutdownNowMustCancelEvenWhenWeSubmitViaConventionalExecutorServiceAPI() throws InterruptedException, ExecutionException {
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100_000;
    StringBuffer log = new StringBuffer(N*4);

    CountDownLatch okToContinue = new CountDownLatch(1);
    Future<?> first = executor.submit(() -> {
      try {
        okToContinue.await();
      }
      catch (InterruptedException e) {
        throw new RuntimeException(e);
      }
    });
    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      futures[i] = executor.submit(() -> log.append(" "));
    }
    List<Runnable> runnables = executor.shutdownNow();
    okToContinue.countDown();
    assertTrue(executor.isShutdown());
    assertEquals(N, runnables.size());

    checkEveryPossibleSubmitThrows(executor);

    for (int i = 0; i < N; i++) {
      assertTrue(futures[i].isCancelled());
    }
    first.get();

    String logs = log.toString();
    assertEquals("", logs);
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }

  static void checkEveryPossibleSubmitThrows(ExecutorService executor) {
    if (executor instanceof ScheduledExecutorService s) {
      assertThrows(RejectedExecutionException.class, () -> s.schedule(EmptyRunnable.getInstance(), 10, TimeUnit.SECONDS));
      assertThrows(RejectedExecutionException.class, () -> s.schedule(()->null, 10, TimeUnit.SECONDS));
      assertThatThrownBy(() -> s.scheduleAtFixedRate(()->{}, 10, 1, TimeUnit.SECONDS)).isInstanceOf(IncorrectOperationException.class).hasMessageContaining("bad for hibernation");
      assertThrows(RejectedExecutionException.class, () -> s.scheduleWithFixedDelay(()->{}, 10, 1, TimeUnit.SECONDS));
    }
    assertThrows(RejectedExecutionException.class, () -> executor.execute(EmptyRunnable.getInstance()));
    assertThrows(RejectedExecutionException.class, () -> executor.submit(EmptyRunnable.getInstance()));
    assertThrows(RejectedExecutionException.class, () -> executor.invokeAny(Collections.singletonList(()->null)));
    assertThrows(RejectedExecutionException.class, () -> executor.invokeAny(Collections.singletonList(()->null), 1, TimeUnit.NANOSECONDS));
    assertThrows(RejectedExecutionException.class, () -> executor.invokeAll(Collections.singletonList(()->null)));
    assertThrows(RejectedExecutionException.class, () -> executor.invokeAll(Collections.singletonList(()->null), 1, TimeUnit.NANOSECONDS));
  }

  @Test
  public void testShutdownMustDisableSubmit() throws InterruptedException {
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    int N = 100_000;
    StringBuffer log = new StringBuffer(N*4);

    Future<?>[] futures = new Future[N];
    for (int i = 0; i < N; i++) {
      futures[i] = executor.schedule(() -> log.append(" "), 10, TimeUnit.SECONDS);
    }
    executor.shutdown();
    assertTrue(executor.isShutdown());

    checkEveryPossibleSubmitThrows(executor);

    for (int i = 0; i < N; i++) {
      assertTrue(futures[i].isCancelled());
    }

    String logs = log.toString();
    assertEquals("", logs);
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
  }

  @Test
  public void testShutdownCancelsTaskEnqueuedAfterShutdown() {
    try (ExecutorService backendExecutor = Executors.newSingleThreadExecutor()) {
      SchedulingWrapper executor = new SchedulingWrapper(backendExecutor) {
        @Override
        public boolean isShutdown() {
          boolean wasShutdown = super.isShutdown();
          if (!wasShutdown) {
            // Run shutdown after the first check reads the flag and before the task enters the queue.
            shutdown();
          }
          return wasShutdown;
        }
      };
      ScheduledFuture<?> future = executor.schedule(EmptyRunnable.getInstance(), 1, TimeUnit.DAYS);
      try {
        assertThrows(CancellationException.class, () -> future.get(0, TimeUnit.SECONDS));
        assertFalse(executor.getDelayQueue().contains(future));
      }
      finally {
        future.cancel(false);
        executor.shutdown();
      }
    }
  }

  @Test
  public void testTransferAfterBackendShutdownCancelsPeriodicTask() throws InterruptedException {
    BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    executor.shutdown();
    assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS));

    SchedulingWrapper.MyScheduledFutureTask<Void> task =
      executor.new MyScheduledFutureTask<>(EmptyRunnable.getInstance(), null, 0, -1);
    task.executeMeInBackendExecutor();

    assertTrue(task.isCancelled());
  }

  @Test
  public void testAwaitTerminationDoesWait() throws InterruptedException {
    for (int maxTasks=1; maxTasks<10;maxTasks++) {
      ExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), maxTasks);
      int N = 100_000;
      StringBuffer log = new StringBuffer(N);

      Future<?>[] futures = new Future[N];
      for (int i = 0; i < N; i++) {
        futures[i] = executor.submit(() -> log.append(" "));
      }
      executor.shutdown();
      assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));

      String logs = log.toString();
      assertEquals(N, logs.length(), "maxTasks="+maxTasks);
      for (Future<?> future : futures) {
        assertTrue(future.isDone());
        assertFalse(future.isCancelled());
      }
    }
  }

  @Test
  public void testAwaitTerminationDoesNotCompletePrematurely() throws InterruptedException {
    ExecutorService executor2 = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    Future<?> future = executor2.submit(() -> TimeoutUtil.sleep(10_000));
    executor2.shutdown();
    assertFalse(executor2.awaitTermination(1, TimeUnit.SECONDS));
    assertFalse(future.isDone());
    assertFalse(future.isCancelled());
    assertTrue(executor2.awaitTermination(100, TimeUnit.SECONDS));
    assertTrue(future.isDone());
    assertFalse(future.isCancelled());
  }

  @Test
  public void testAwaitTerminationOfScheduledTask() throws InterruptedException {
    ScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    Future<?> future = executor.schedule(() -> TimeoutUtil.sleep(10_000), 100, TimeUnit.MILLISECONDS);
    executor.shutdown();
    assertTrue(future.isDone());
    assertTrue(future.isCancelled());
    assertTrue(executor.awaitTermination(100, TimeUnit.SECONDS));
    assertTrue(future.isDone());
    assertTrue(future.isCancelled());
  }

  @Test
  public void testShutdownVsScheduled() throws Exception {
    TestTimeOut t = TestTimeOut.setTimeout(20, TimeUnit.SECONDS);
    AtomicInteger count = new AtomicInteger();
    while (!t.isTimedOut()) {
      count.incrementAndGet();
      BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
      AtomicBoolean shutdownCalled = new AtomicBoolean();
      Future<?> future = executor.scheduleWithFixedDelay(new Runnable() {
        @Override
        public void run() {
          boolean isShutdown = executor.isShutdown();
          assertTrue(shutdownCalled.get() || !isShutdown);
        }

        @Override
        public String toString() {
          return testName+": executor N"+count;
        }
      }, 0, 1, TimeUnit.MILLISECONDS);
      if (!future.isDone()) {
        future.cancel(false);
      }
      shutdownCalled.set(true);
      executor.shutdown();

      assertTrue(executor.awaitTermination(60, TimeUnit.SECONDS));
      if (!future.isCancelled()) {
        future.get();
      }
      assertTrue(executor.isShutdown());
      executor.assertTerminatedWithBackendExecutorInTests();
    }
  }

  @Test
  public void testIsTerminatedMustQueryIfAllTasksAreExecuted() throws InterruptedException, ExecutionException {
    ExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    Future<?> future = executor.submit(() -> TimeoutUtil.sleep(2_000));
    executor.shutdown();
    assertFalse(executor.isTerminated());
    future.get();
    TimeoutUtil.sleep(20); // to let BoundedExecutor catchup the task termination
    assertTrue(executor.isTerminated(), executor.toString());
  }

  @Test
  public void testShutdownNowMustTerminateImmediately() {
    TestTimeOut t = TestTimeOut.setTimeout(20, TimeUnit.SECONDS);
    while (!t.isTimedOut()) {
      BoundedScheduledExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
      AtomicBoolean shutdownCalled = new AtomicBoolean();
      Future<?> future1 = executor.scheduleWithFixedDelay(() -> {
        boolean isShutdown = executor.isShutdown();
        assertTrue(shutdownCalled.get() || !isShutdown);
      }, 10, 10, TimeUnit.DAYS);
      Future<?> future2 = executor.schedule(() -> {
        boolean isShutdown = executor.isShutdown();
        assertTrue(shutdownCalled.get() || !isShutdown);
      }, 10, TimeUnit.DAYS);
      shutdownCalled.set(true);
      List<Runnable> runnables = executor.shutdownNow();
      assertEquals(2, runnables.size());
      assertTrue(executor.isShutdown());
      assertTrue(executor.isTerminated());
      assertTrue(future1.isCancelled()); // all scheduled tasks should be canceled automatically by design of SchedulingWrapper
      assertTrue(future2.isCancelled()); // all scheduled tasks should be canceled automatically by design of SchedulingWrapper
    }
  }

  @Test
  public void testShutdownMustBeIdempotentByExecutorServiceContract() {
    ExecutorService executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
    executor.shutdown();
    assertTrue(executor.isShutdown());
    executor.shutdown();
    assertTrue(executor.isShutdown());
  }


  @Test
  public void testScheduleDoesNotRaceWithShutdown_Stress() {
    IntStream.range(0, 200_000)
      .parallel()
      .forEach(value -> {
        var executor = createBoundedScheduledExecutor(AppExecutorUtil.getAppExecutorService(), 1);
        executor.scheduleWithFixedDelay(EmptyRunnable.getInstance(), 1, 1, TimeUnit.MILLISECONDS);
        TimeoutUtil.sleep(1);
        executor.shutdown();
        try {
          // check that a) no RejectedExecutionException are thrown and
          // b) termination is awaited correctly and no tasks sneaked into the queue between shutdown and schedule
          assertTrue(executor.awaitTermination(10, TimeUnit.MINUTES));
        }
        catch (InterruptedException e) {
          throw new RuntimeException(e);
        }
      });
  }
}
