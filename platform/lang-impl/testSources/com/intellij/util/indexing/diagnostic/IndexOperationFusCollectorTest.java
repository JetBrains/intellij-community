// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.indexing.diagnostic;

import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.util.indexing.IndexId;
import com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationAggregatesCollector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;

import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.LookupAllKeysTrace;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.LookupTraceBase;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.TRACE_OF_ALL_KEYS_LOOKUP;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.TRACE_OF_ENTRIES_LOOKUP;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.TRACE_OF_STUB_ENTRIES_LOOKUP;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.lookupAllKeysStarted;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.lookupEntriesStarted;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.IndexOperationFusCollector.lookupStubEntriesStarted;
import static com.intellij.util.indexing.diagnostic.IndexLookupTimingsReporting.MAX_LOOKUP_DEPTH;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeFalse;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Tests for {@linkplain IndexLookupTimingsReporting.IndexOperationFusCollector}
 */
@TestApplication
public class IndexOperationFusCollectorTest {

  //This class mostly checks methods contracts. It would be nice to check reported events also, but there
  //     is no simple way to do it (so it seems)

  private static final IndexId<?, ?> INDEX_ID = IndexId.create("test-index");

  @Test
  public void stubEntriesLookupReportingDontThrowAnythingIfCalledInCorrectSequence() {
    var trace = lookupStubEntriesStarted(INDEX_ID);
    try (trace) {
      trace.withProject(null);
      trace.indexValidationFinished();
      trace.stubTreesDeserializingStarted();
      trace.totalKeysIndexed(10);
      trace.lookupFailed();
    }
  }

  @Test
  public void fileEntriesLookupReportingDontThrowAnythingIfCalledInCorrectSequence() {
    var trace = lookupEntriesStarted(INDEX_ID);
    try (trace) {
      trace.withProject(null);
      trace.indexValidationFinished();
      trace.totalKeysIndexed(10);
      trace.lookupFailed();
    }
  }

  @Test
  public void allKeysLookupReportingDontThrowAnythingIfCalledInCorrectSequence() {
    var trace = lookupAllKeysStarted(INDEX_ID);
    try (trace) {
      trace.withProject(null);
      trace.indexValidationFinished();
      trace.totalKeysIndexed(10);
      trace.lookupFailed();
    }
  }


  @Test
  public void reportingCouldBeReEnteredUpToMaxDepthAndDifferentTracesProvidedForEachReEntrantCall() {
    //check for 'allKeys' only, because all them have same superclass
    final Deque<LookupAllKeysTrace> tracesStack = new ArrayDeque<>();
    try {
      for (int i = 0; i < MAX_LOOKUP_DEPTH; i++) {
        final LookupAllKeysTrace trace = lookupAllKeysStarted(INDEX_ID);
        if (!tracesStack.isEmpty()) {
          assertNotSame(
            tracesStack.peek(),
            trace,
            "Each lookupStarted() call should return unique Trace instance"
          );
        }
        tracesStack.push(trace);
      }
      assertEquals(
        MAX_LOOKUP_DEPTH,
        new HashSet<>(tracesStack).size(),
        "All traces up to MAX_DEPTH must be different"
      );
    }
    finally {//unwind stack back to not affect other tests:
      for (int i = 0; i < MAX_LOOKUP_DEPTH; i++) {
        TRACE_OF_ALL_KEYS_LOOKUP.get().lookupFinished();
      }
    }
  }

  @Test
  public void reportingCouldBeReEnteredIfNotMoreThanMaxDepth() {
    //check for 'allKeys' only because all them have same superclass
    try {
      for (int i = 0; i < MAX_LOOKUP_DEPTH; i++) {
        lookupAllKeysStarted(INDEX_ID);
      }
    }
    finally {//unwind stack back to not affect other tests:
      for (int i = 0; i < MAX_LOOKUP_DEPTH; i++) {
        TRACE_OF_ALL_KEYS_LOOKUP.get().lookupFinished();
      }
    }
  }

  @Test
  public void reportingDontThrowExceptionIfStartedCalledMoreThanMaxDepth_without_THROW_ON_INCORRECT_USAGE() {
    assumeFalse(IndexLookupTimingsReporting.THROW_ON_INCORRECT_USAGE,
                "Check only if !THROW_ON_INCORRECT_USAGE");
    //check for 'allKeys' only because all them have same superclass
    try {
      for (int i = 0; i <= MAX_LOOKUP_DEPTH; i++) {
        lookupAllKeysStarted(INDEX_ID);
      }
    }
    finally {//unwind stack back to not affect other tests:
      for (int i = 0; i <= MAX_LOOKUP_DEPTH; i++) {
        TRACE_OF_ALL_KEYS_LOOKUP.get().lookupFinished();
      }
    }
  }

  @Test
  public void reportingDontThrowAnythingIfReportingMethodsCalledWithoutStartedFirst_without_THROW_ON_INCORRECT_USAGE() {
    assumeFalse(IndexLookupTimingsReporting.THROW_ON_INCORRECT_USAGE,
                "Check only if !THROW_ON_INCORRECT_USAGE");
    //check for 'allKeys' only because all them have same superclass
    try (var trace = TRACE_OF_ALL_KEYS_LOOKUP.get()) {
      trace.withProject(null);
      trace.withProject(null);
      trace.indexValidationFinished();
      trace.totalKeysIndexed(10);
      trace.lookupFailed();
      trace.lookupFinished();
    }
  }

  @Test
  public void lookupFinishedThrowExceptionIfCalledWithoutStartedFirst_with_THROW_ON_INCORRECT_USAGE() {
    assumeTrue(IndexLookupTimingsReporting.THROW_ON_INCORRECT_USAGE,
               "Check only if THROW_ON_INCORRECT_USAGE");
    //check for 'allKeys' only because all them have same superclass
    var trace = TRACE_OF_ALL_KEYS_LOOKUP.get();
    boolean finishWithoutStartFails;
    try {
      trace.lookupFinished();
      finishWithoutStartFails = false;
    }
    catch (AssertionError e) {
      finishWithoutStartFails = true;
    }

    assumeTrue(
      finishWithoutStartFails,
      ".started() must be called throw exception if THROW_ON_INCORRECT_USAGE=true"
    );
  }

  /** Checks IDEA-300630 */
  @Test
  public void bigValuesReportingDoesntThrowExceptions() {
    IndexOperationAggregatesCollector.recordAllKeysLookup(
      INDEX_ID, false, IndexOperationAggregatesCollector.MAX_TRACKABLE_DURATION_MS + 1
    );
  }

  /** Checks IDEA-300630 */
  @Test
  public void negativeValuesReportingDoesntThrowExceptions() {
    IndexOperationAggregatesCollector.recordAllKeysLookup(
      INDEX_ID, false, -1
    );
  }

  @AfterEach
  public void checkTestCleansAfterItself() {
    final LookupTraceBase<?>[] traces = {
      TRACE_OF_ALL_KEYS_LOOKUP.get(),
      TRACE_OF_ENTRIES_LOOKUP.get(),
      TRACE_OF_STUB_ENTRIES_LOOKUP.get()
    };
    for (LookupTraceBase<?> trace : traces) {
      if (trace.traceWasStarted()) {
        final String message = "All traces must be returned to un-initialized state after test: " + trace;
        //now fix it, so next tests are not affected
        while (trace.traceWasStarted()) {
          trace.lookupFinished();
        }
        //fail: i.e. assume test must clean for itself, and lack of cleanup is a test bug
        fail(message);
      }
    }
  }


}
