// Copyright 2000-2025 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.concurrency;

import com.intellij.diagnostic.ThreadDumper;
import com.intellij.openapi.util.Pair;
import com.intellij.testFramework.LoggedErrorProcessor;
import com.intellij.util.ConcurrencyUtil;
import com.intellij.util.IncorrectOperationException;
import com.intellij.util.ReflectionUtil;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInfo;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

@ExtendWith(CatchLogErrorsInAllThreadsExtension.class)
public class AppScheduledExecutorServiceTest {
  private record LogInfo(int runnable, @NotNull Thread currentThread) {
    private LogInfo(int runnable) {
      this(runnable, Thread.currentThread());
    }
  }

  private AppScheduledExecutorService service;
  @RegisterExtension
  final InvocationInterceptor temporaryServiceInterceptor = new InvocationInterceptor() {
    @Override
    public void interceptTestMethod(@NotNull Invocation<Void> invocation,
                                    @NotNull ReflectiveInvocationContext<Method> invocationContext,
                                    @NotNull ExtensionContext extensionContext) throws Throwable {
      AppScheduledExecutorService.withTemporaryAppScheduledServiceInTests(invocationContext.getExecutable().getName(), service -> {
        AppScheduledExecutorServiceTest.this.service = service;
        invocation.proceed();
      });
      AppScheduledExecutorServiceTest.this.service = null;
    }
  };

  @Test
  public void testDelayedWorks() throws Exception {
    assertFalse(service.isShutdown());
    assertFalse(service.isTerminated());
    // avoid conflicts when threads are timed out/restarted, since we are inclined to count them all in this test
    service.setBackendThreadPoolExecutorKeepAliveTimeInTests(1, TimeUnit.MINUTES);
    int N = 3;
    CountDownLatch c = new CountDownLatch(1);
    // pre-start all threads
    List<Future<Boolean>> futures = ContainerUtil.map(Collections.nCopies(N, null), _ -> service.submit(() -> c.await(1, TimeUnit.MINUTES)));
    c.countDown();
    for (Future<Boolean> future : futures) {
      future.get();
    }

    int size = service.getBackendPoolExecutorSize();
    assumeTrue(size == N, "Too low pool parallelism: " + size + " (required at least " + N + ")");

    int delay = 1000;
    long start = System.currentTimeMillis();
    List<LogInfo> log = Collections.synchronizedList(new ArrayList<>());
    List<ScheduledFuture<?>> f = IntStream.range(1, N+1).mapToObj(i -> service.schedule(() -> {
      log.add(new LogInfo(i));
      TimeoutUtil.sleep(1000);
    }, delay, TimeUnit.MILLISECONDS)).collect(Collectors.toList());

    Future<?> f4 = service.submit((Runnable)() -> log.add(new LogInfo(0)));

    assertFalse(ContainerUtil.exists(f, Future::isDone));

    TimeoutUtil.sleep(delay/2);
    Stream<Pair<? extends ScheduledFuture<?>, Boolean>> done = f.stream().map(f1 -> Pair.create(f1, f1.isDone()));
    long elapsed = System.currentTimeMillis() - start; // can be > delay/2 on overloaded agent
    if (elapsed < delay) {
      // before delay tasks must not be completed for sure.
      // after that - who knows if the task started execution but didn't finish yet
      done.forEach(pair -> assertFalse(pair.second, pair.first+": done: "+pair.first.isDone()));
    }

    assertTrue(f4.isDone());

    f.forEach(f1->waitFor(f1::isDone));

    assertEquals(N+1, log.size());
    assertEquals(0, log.get(0).runnable); // first executed must be not-delayed task
    Set<Thread> threads = ContainerUtil.map2Set(log, l->l.currentThread);
    assertEquals(N, threads.size(), log.toString()); // must be executed in parallel
  }

  @Test
  public void testMustNotBeAbleToShutdown() {
    checkCriticalMethodsThrow(service);
  }

  @Test
  public void testMustNotBeAbleToShutdownGlobalPool() {
    ExecutorService service = AppExecutorUtil.getAppExecutorService();
    checkCriticalMethodsThrow(service);
  }

  private static void checkCriticalMethodsThrow(ExecutorService service) {
    assertThatThrownBy(() -> service.shutdown()).isInstanceOf(IncorrectOperationException.class).hasMessageContaining("You must not call this method on the global app pool");
    assertThatThrownBy(() -> service.shutdownNow()).isInstanceOf(IncorrectOperationException.class).hasMessageContaining("You must not call this method on the global app pool");
    if (service instanceof ThreadPoolExecutor) {
      assertThatThrownBy(() -> ((ThreadPoolExecutor)service).setThreadFactory(Thread::new)).isInstanceOf(IncorrectOperationException.class).hasMessageContaining("You must not call this method on the global app pool");
      assertThatThrownBy(() -> ((ThreadPoolExecutor)service).setCorePoolSize(0)).isInstanceOf(IncorrectOperationException.class).hasMessageContaining("You must not call this method on the global app pool");
    }
  }

  @Test
  public void testExceptionsFromScheduledTasksAreReported() {
    checkExceptionIsReported(
      action -> service.scheduleWithFixedDelay(action, 1, 1, TimeUnit.MILLISECONDS)
    );
    checkExceptionIsReported(
      action -> service.schedule(action, 1, TimeUnit.MILLISECONDS)
    );
  }

  private static void checkExceptionIsReported(Function<? super Runnable, ? extends ScheduledFuture<?>> runner) {
    Runnable fail = () -> {
      throw new RuntimeException("failed");
    };
    Throwable error = LoggedErrorProcessor.executeAndReturnLoggedError(() -> {
      ScheduledFuture<?> future = runner.apply(fail);
      waitFor(future::isDone);
    });
    assertEquals("failed", error.getMessage());
  }

  @Test
  public void testDelayedTasksReusePooledThreadIfExecuteAtDifferentTimes() {
    service.setBackendThreadPoolCorePoolSizeAndPrestartCoreThreadInTests(1);
    assertEquals(1, service.getBackendPoolExecutorSize());

    service.setNewThreadListener((thread, runnable) -> {
      Runnable firstTask = ReflectionUtil.getField(runnable.getClass(), runnable, Runnable.class, "firstTask");
      String msg = "Unexpected new thread created: " + thread + "; for first task "+firstTask+"; thread dump:\n" + ThreadDumper.dumpThreadsToString();
      System.err.println(msg);
      fail(msg);
    });

    long submitted = System.currentTimeMillis();
    AtomicBoolean agentOverloaded = new AtomicBoolean();
    int delay = 1000;
    List<LogInfo> log = Collections.synchronizedList(new ArrayList<>());
    AtomicLong f1Start = new AtomicLong();
    AtomicLong f2Start = new AtomicLong();
    AtomicLong f3Start = new AtomicLong();
    ScheduledFuture<?> f1 = service.schedule(new Runnable() {
      @Override
      public void run() {
        f1Start.set(System.currentTimeMillis());
        if (!log.isEmpty()) agentOverloaded.set(true);
        log.add(new LogInfo(1));
      }

      @Override
      public String toString() {
        return "f1";
      }
    }, delay, TimeUnit.MILLISECONDS);
    ScheduledFuture<?> f2 = service.schedule(new Runnable() {
      @Override
      public void run() {
        f2Start.set(System.currentTimeMillis());
        if (!f1.isDone()) agentOverloaded.set(true);
        log.add(new LogInfo(2));
      }

      @Override
      public String toString() {
        return "f2";
      }
    }, delay + delay, TimeUnit.MILLISECONDS);
    ScheduledFuture<?> f3 = service.schedule(new Runnable() {
      @Override
      public void run() {
        f3Start.set(System.currentTimeMillis());
        if (!f1.isDone()) agentOverloaded.set(true);
        if (!f2.isDone()) agentOverloaded.set(true);
        log.add(new LogInfo(3));
      }

      @Override
      public String toString() {
        return "f3";
      }
    }, delay + delay + delay, TimeUnit.MILLISECONDS);

    assertEquals(1, service.getBackendPoolExecutorSize());
    long now = System.currentTimeMillis();
    if (now > submitted + delay - 100) agentOverloaded.set(true);
    if (!agentOverloaded.get()) {
      assertFalse(f1.isDone());
      assertFalse(f2.isDone());
      assertFalse(f3.isDone());
    }

    waitFor(f1::isDone);
    waitFor(f2::isDone);
    waitFor(f3::isDone);
    if (f2Start.get() - f1Start.get() < delay/2 || f3Start.get() - f2Start.get() < delay/2) {
      agentOverloaded.set(true);
    }
    if (agentOverloaded.get()) {
      System.err.println("This agent is seriously thrashing. I give up.");
      return; // no no no no. something terribly wrong is happening right now. This agent is so crazily overloaded it makes no sense to test any further.
    }
    try {
      assertEquals(1, service.getBackendPoolExecutorSize());

      assertEquals(3, log.size());
      Set<Thread> usedThreads = ContainerUtil.map2Set(log, l->l.currentThread);
      assertEquals(1, usedThreads.size(), usedThreads.toString()); // must be executed in same thread
    }
    catch (AssertionError e) {
      System.err.println("ThreadDump:\n" + ThreadDumper.dumpThreadsToString());
      System.err.println("Process List:\n" + ProcessHandle.allProcesses().map(h -> h.pid() + ": " + h.info()).collect(Collectors.joining("\n")));
      throw e;
    }
  }

  @Test
  public void testDelayedTasksThatFiredAtTheSameTimeAreExecutedConcurrently() throws InterruptedException, ExecutionException {
    final List<LogInfo> log = Collections.synchronizedList(new ArrayList<>());
    int delay = 500;

    int N = 20;
    List<? extends Future<?>> futures =
      ContainerUtil.map(Collections.nCopies(N, ""), _ -> service.schedule(()-> {
        log.add(new LogInfo(0));
        TimeoutUtil.sleep(10 * 1000);
      }
        , delay, TimeUnit.MILLISECONDS
      ));

    ConcurrencyUtil.getAll(futures);

    assertEquals(N, log.size());
    Set<Thread> usedThreads = ContainerUtil.map2Set(log, l -> l.currentThread);

    assertEquals(N, usedThreads.size());
  }

  @Test
  public void testAwaitTerminationMakesSureTasksTransferredToBackendExecutorAreFinished(@NotNull TestInfo testInfo) throws Throwable {
    int N = 20;
    int delay = 500;
    List<Future<?>> futures = new ArrayList<>(N);
    List<LogInfo> log = Collections.synchronizedList(new ArrayList<>());
    AppScheduledExecutorService.withTemporaryAppScheduledServiceInTests(testInfo.getTestMethod().orElseThrow().getName()+"2", service -> {
      futures.addAll(ContainerUtil.map(
        Collections.nCopies(N, ""),
        s -> service.schedule(() -> {
            TimeoutUtil.sleep(5000);
            log.add(new LogInfo(0));
          }, delay, TimeUnit.MILLISECONDS
        )
      ));
      TimeoutUtil.sleep(delay);
      service.waitUntilAllTasksAreTransferredInTests(20, TimeUnit.SECONDS);
    });
    for (Future<?> future : futures) {
      assertTrue(future.isDone());
    }
    assertEquals(N, log.size(), log.toString());
  }

  private static void waitFor(@NotNull BooleanSupplier runnable) throws RuntimeException {
    long start = System.currentTimeMillis();
    while (System.currentTimeMillis() < start + 60_000) {
      if (runnable.getAsBoolean()) return;
      TimeoutUtil.sleep(1);
    }
    throw new RuntimeException(new TimeoutException());
  }
}
