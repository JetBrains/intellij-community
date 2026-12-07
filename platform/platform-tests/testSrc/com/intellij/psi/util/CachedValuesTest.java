// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.util;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.DefaultLogger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.SimpleModificationTracker;
import com.intellij.openapi.util.UserDataHolderBase;
import com.intellij.openapi.util.registry.Registry;
import com.intellij.psi.PsiFile;
import com.intellij.psi.PsiManager;
import com.intellij.testFramework.TestLoggerKt;
import com.intellij.testFramework.VfsTestUtil;
import com.intellij.testFramework.fixtures.CodeInsightTestFixture;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.TestDisposable;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.IdempotenceChecker;
import com.intellij.util.TimeoutUtil;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightFixture;
import static com.intellij.platform.testFramework.junit5.codeInsight.fixture.CodeInsightFixtureKt.codeInsightProjectFixture;
import static com.intellij.testFramework.EdtTestUtil.runInEdtAndWait;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@TestApplication
public class CachedValuesTest {
  private final TestFixture<Project> projectFixture = codeInsightProjectFixture();
  private final TestFixture<CodeInsightTestFixture> codeInsightFixture = codeInsightFixture(projectFixture);
  private final UserDataHolderBase holder = new UserDataHolderBase();

  @Test
  public void testCachedValueCapturingInvalidStuff(@TestDisposable Disposable testRootDisposable) throws Exception {
    DefaultLogger.disableStderrDumping(testRootDisposable);
    TestLoggerKt.rethrowLoggedErrorsIn(() -> {
      SimpleModificationTracker dependency = new SimpleModificationTracker();
      Function<String, String> getCached = arg ->
        CachedValuesManager.getManager(projectFixture.get()).getCachedValue(holder, () ->
          CachedValueProvider.Result.create("result " + arg, dependency));

      assertEquals("result foo", getCached.apply("foo"));

      dependency.incModificationCount();
      assertEquals("result foo", getCached.apply("foo"));

      dependency.incModificationCount();
      try {
        getCached.apply("bar");
        fail();
      }
      catch (AssertionError e) {
        String message = e.getMessage();
        assertTrue(message.contains("Incorrect CachedValue use"), message);
        assertTrue(message.contains("foo"), message);
        assertTrue(message.contains("bar"), message);
      }
    });
  }

  @Test
  public void testCalculateValueAtMostOncePerThread(@TestDisposable Disposable testRootDisposable) throws ExecutionException, InterruptedException {
    IdempotenceChecker.disableRandomChecksUntil(testRootDisposable);
    AtomicInteger calcCount = new AtomicInteger();
    SimpleModificationTracker dependency = new SimpleModificationTracker();
    Supplier<String> getCached = () -> CachedValuesManager.getManager(projectFixture.get()).getCachedValue(holder, () -> {
      calcCount.incrementAndGet();
      TimeoutUtil.sleep(10);
      return CachedValueProvider.Result.create("result", dependency);
    });
    assertEquals("result", getCached.get());
    assertEquals(1, calcCount.getAndSet(0));

    for (int r = 0; r < 1000; r++) {
      //      System.out.println("r = " + r)

      calcCount.set(0);
      dependency.incModificationCount();

      List<? extends Future<?>> jobs = IntStream.range(0, 4).mapToObj(_ -> ApplicationManager.getApplication().executeOnPooledThread(() -> {
        for (int i = 0; i < 10; i++) {
          assertEquals("result", getCached.get());
        }
      })).toList();
      for (Future<?> j : jobs) {
        j.get();
      }

      assertTrue(calcCount.get() <= jobs.size());
    }
  }

  @Test
  public void testAlwaysReturnUpToDateValueWithPsiModificationCountDependency() throws Exception {
    CachedValue<Long> cv = CachedValuesManager.getManager(projectFixture.get()).createCachedValue(() -> {
      //TimeoutUtil.sleep(1);
      return CachedValueProvider.Result.create(getPsiModCount(), PsiModificationTracker.MODIFICATION_COUNT);
    });
    assertEquals(getPsiModCount(), cv.getValue());

    for (int r = 0; r < 1_000; r++) {
      //      System.out.println("r = " + r)

      runInEdtAndWait(() -> PsiManager.getInstance(projectFixture.get()).dropPsiCaches());

      List<? extends Future<?>> jobs = IntStream
        .range(0, 8)
        .mapToObj(_ -> ApplicationManager.getApplication().executeOnPooledThread(() -> assertEquals(getPsiModCount(), cv.getValue())))
        .toList();
      for (Future<?> j : jobs) {
        j.get();
      }
    }
  }

  private Long getPsiModCount() {
    return PsiManager.getInstance(projectFixture.get()).getModificationTracker().getModificationCount();
  }

  @Test
  public void testExternalChangesDoNotLeadToRecomputationOfPsiFileDependentCache(@TestDisposable Disposable testRootDisposable) {
    CodeInsightTestFixture myFixture = codeInsightFixture.get();
    IdempotenceChecker.disableRandomChecksUntil(testRootDisposable);
    PsiFile file = myFixture.addFileToProject("a.txt", "");

    AtomicInteger recomputations = new AtomicInteger();
    CachedValue<String> cv = CachedValuesManager.getManager(projectFixture.get()).createCachedValue(() -> {
      recomputations.incrementAndGet();
      return CachedValueProvider.Result.create("x", file);
    });
    assertEquals("x", ReadAction.computeBlocking(cv::getValue));
    assertEquals(1, recomputations.get());

    VfsTestUtil.createFile(file.getVirtualFile().getParent(), "b.txt", "");

    assertEquals("x", ReadAction.computeBlocking(cv::getValue));
    assertEquals(1, recomputations.get());
  }

  @Test
  public void testRandomCheckStartsNoNestedRandomCheck(@TestDisposable Disposable testRootDisposable) {
    Registry.get("platform.random.idempotence.check.rate").setValue(1, testRootDisposable);
    SimpleModificationTracker dependency = new SimpleModificationTracker();
    AtomicInteger innerComputations = new AtomicInteger();
    AtomicInteger outerComputations = new AtomicInteger();
    CachedValuesManager manager = CachedValuesManager.getManager(projectFixture.get());
    CachedValue<String> inner = manager.createCachedValue(() -> {
      innerComputations.incrementAndGet();
      return CachedValueProvider.Result.create("inner", dependency);
    });
    CachedValue<String> outer = manager.createCachedValue(() -> {
      outerComputations.incrementAndGet();
      return CachedValueProvider.Result.create("outer " + inner.getValue(), dependency);
    });
    assertEquals("outer inner", outer.getValue());
    assertEquals(1, outerComputations.get());
    assertEquals(1, innerComputations.get());

    assertEquals("outer inner", outer.getValue());
    assertEquals(2, outerComputations.get());
    assertEquals(1, innerComputations.get());

    assertEquals("inner", inner.getValue());
    assertEquals(2, innerComputations.get());
  }
}
