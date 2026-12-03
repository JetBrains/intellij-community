// Copyright 2000-2018 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.openapi.vcs.changes.committed;

import com.intellij.openapi.application.ApplicationManager;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.BufferedListConsumer;
import com.intellij.util.Consumer;
import com.intellij.util.concurrency.Semaphore;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.Future;

import static java.util.Collections.synchronizedList;
import static org.assertj.core.api.Assertions.assertThat;

@TestApplication
public class BufferedListConsumerTest {

  @Test
  public void testHugeWriteRead() throws Exception {
    final Random random = new Random(17);
    final Set<Long> src = new HashSet<>(200);
    for (int i = 0; i < 100; i++) {
      src.add(System.currentTimeMillis());
      src.add(random.nextLong());
    }
    final int sourceSize = src.size();
    final List<Long> dst = synchronizedList(new ArrayList<>());
    final Semaphore semaphore = new Semaphore();
    Consumer<List<Long>> innerConsumer = items -> {
      dst.addAll(items);
      if (sourceSize == dst.size()) {
        semaphore.up();
      }
    };
    final BufferedListConsumer<Long> consumer = new BufferedListConsumer<>(9, innerConsumer, 4);
    semaphore.down();
    Future<?> thread = ApplicationManager.getApplication().executeOnPooledThread(() -> {
        for (Long aLong : src) {
          consumer.consumeOne(aLong);
        }
        consumer.flush();
      });

    int timeout = 10 * 1000;
    try {
      if (!semaphore.waitFor(timeout)) throw new Exception("Couldn't await background thread");

      // BufferedListConsumer calls inner consumer in some background thread. This thread could be not the same between calls, which could
      // lead to different elements order in dst and src.
      assertThat(dst).containsExactlyInAnyOrderElementsOf(src);
    }
    finally {
      thread.get();
    }
  }
}
