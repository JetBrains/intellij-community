// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.util;

import com.intellij.concurrency.JobLauncher;
import com.intellij.openapi.progress.EmptyProgressIndicator;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.testFramework.junit5.TestApplication;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertTrue;

@TestApplication
public class QueryTest {
  @Test
  public void testForEachIsThreadSafeByDefault() {
    List<String> src = IntStream.range(0, 100).mapToObj(String::valueOf).toList();
    AtomicBoolean processing = new AtomicBoolean();
    ProgressManager.getInstance().runProcess(()->
    parallelQuery(src).forEach(_ -> {
      assertTrue(processing.compareAndSet(false, true));
      TimeoutUtil.sleep(1);
      processing.set(false);
      return true;
    }), new EmptyProgressIndicator());
  }

  @Test
  public void testForEachIsParallelWhenAllowed() {
    int cores = Runtime.getRuntime().availableProcessors();
    assertTrue(cores > 1);
    int eachSleep = 200;
    long start = System.currentTimeMillis();
    ProgressManager.getInstance().runProcess(()->
    parallelQuery(Arrays.asList("a", "b")).allowParallelProcessing().forEach(_ -> {
      TimeoutUtil.sleep(eachSleep);
      return true;
    }), new EmptyProgressIndicator());
    long elapsed = System.currentTimeMillis() - start;
    assertTrue(elapsed < eachSleep * 2, "elapsed " + elapsed + " on " + cores + " cores");
  }

  private static AbstractQuery<String> parallelQuery(List<String> strings) {
    return new AbstractQuery<>() {
      @Override
      protected boolean processResults(@NotNull Processor<? super String> consumer) {
        JobLauncher.getInstance().invokeConcurrentlyUnderContextProgress(strings, consumer);
        return false;
      }
    };
  }
}
