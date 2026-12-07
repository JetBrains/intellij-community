// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.openapi.editor.impl;

import com.intellij.ide.impl.OpenProjectTask;
import com.intellij.openapi.application.ex.ApplicationManagerEx;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.editor.RangeMarker;
import com.intellij.openapi.editor.ex.MarkupIterator;
import com.intellij.openapi.editor.ex.RangeMarkerEx;
import com.intellij.openapi.editor.ex.RangeMarkers;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.TextRange;
import com.intellij.testFramework.junit5.TestApplication;
import com.intellij.testFramework.junit5.fixture.TestFixture;
import com.intellij.util.CommonProcessors;
import com.intellij.util.ThrowableRunnable;
import com.intellij.util.TimeoutUtil;
import com.intellij.util.containers.ContainerUtil;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static com.intellij.testFramework.junit5.fixture.FixturesKt.projectFixture;
import static com.intellij.testFramework.junit5.fixture.FixturesKt.tempPathFixture;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertIterableEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

@TestApplication
public class IntervalTreeTest {
  @SuppressWarnings("deprecation")
  private static final TestFixture<Project> projectFixture = projectFixture(tempPathFixture(), OpenProjectTask.build(), false);

  private final DocumentImpl document = new DocumentImpl(" ".repeat(1000));
  private final RangeMarkerTreeForTests tree = new RangeMarkerTreeForTests();

  @BeforeEach
  void setUp() {
    assumeFalse(RangeMarkers.Holder.USE_PMARKER_IMPLEMENTATION, "See SnapshotMarkerEngineImplTest instead. This test covers the legacy interval tree but the snapshot marker engine is on. Turn off RangeMarkers.Holder.USE_PMARKER_IMPLEMENTATION temporarily if you really need to run this test");
  }

  private static void runTest(@NotNull ThrowableRunnable<Throwable> testRunnable) throws Throwable {
    RedBlackTree.runAssertingInternalInvariants(testRunnable);
  }

  @Test
  public void testDeliciousOrder() throws Throwable {
    runTest(() -> {
      RangeMarkerImpl r01 = create(0, 1);
      create(1, 2);
      RangeMarkerImpl r23 = create(2, 3);
      create(3, 4);

      try (MarkupIterator<RangeMarkerEx> iterator = tree.overlappingDeliciousIterator(new TextRange(0, 4), MY_FLAVOR_FLAG)) {
        assertIterableEquals(List.of(r01, r23), (Iterable<RangeMarkerEx>)() -> iterator);
      }
    });
  }

  private RangeMarkerImpl create(int start, int end) {
    RangeMarkerImpl marker = new RangeMarkerImpl(document, start, end, false, false) {
      @Override
      public byte getFlavorFlags() {
        return isStickingToRight() ? MY_FLAVOR_FLAG : 0;
      }
    };
    tree.addInterval(marker, start, end, false, false, false, 0);
    marker.setStickingToRight(start%2==0);
    tree.verifyProperties();
    return marker;
  }
  @Test
  public void test1() throws Throwable {
    runTest(() -> {
      create(2, 3);
      create(2, 3);
    });
  }
  @Test
  public void test2() throws Throwable {
    runTest(() -> {
      create(2, 3);
      create(0, 1);
      create(2, 3);
    });
  }
  @Test
  public void test3() throws Throwable {
    runTest(() -> {
      create(33, 34);
      create(39, 40);
    });
  }
  @Test
  public void test4() throws Throwable {
    runTest(() -> {
      create(29, 30);
      create(90, 91);
    });
  }

  @Test
  public void testReplacingMiddleOfDocumentWithManyMarkers() throws Throwable {
    runTest(() -> {
      DocumentImpl document = new DocumentImpl("abcdefghij\n".repeat(1_000));
      int length = document.getTextLength();
      int changeStart = length / 4;
      int changeEnd = 3 * length / 4;
      String replacement = "replacement\n";
      int shift = replacement.length() - (changeEnd - changeStart);
      List<RangeMarker> markers = new ArrayList<>();
      for (int offset = 0; offset + 5 <= length; offset += 3) {
        RangeMarker marker = document.createRangeMarker(offset, offset + 5);
        marker.setGreedyToLeft(offset % 2 == 0);
        marker.setGreedyToRight(offset % 5 == 0);
        markers.add(marker);
      }
      for (int offset = 0; offset < length; offset += 1_000) {
        markers.add(document.createRangeMarker(offset, offset));
        markers.add(document.createRangeMarker(offset, Math.min(length, offset + 4_000)));
      }
      RangeMarker enclosing = document.createRangeMarker(changeStart - 1, changeEnd + 1);
      markers.add(enclosing);
      List<TextRange> before = ContainerUtil.map(markers, RangeMarker::getTextRange);

      WriteCommandAction.runWriteCommandAction(projectFixture.get(), () -> document.replaceString(changeStart, changeEnd, replacement));

      for (int i = 0; i < markers.size(); i++) {
        RangeMarker marker = markers.get(i);
        TextRange range = before.get(i);
        if (range.getEndOffset() < changeStart) {
          assertEquals(range, marker.getTextRange());
        }
        else if (range.getStartOffset() > changeEnd) {
          assertEquals(range.shiftRight(shift), marker.getTextRange());
        }
        else if (range.getStartOffset() > changeStart && range.getEndOffset() < changeEnd) {
          assertFalse(marker.isValid());
        }
      }
      assertEquals(new TextRange(changeStart - 1, changeEnd + 1 + shift), enclosing.getTextRange());

      int window = 500;
      int step = 97;
      List<RangeMarker> valid = ContainerUtil.filter(markers, RangeMarker::isValid);
      for (int start = 0; start <= document.getTextLength(); start += step) {
        int end = Math.min(document.getTextLength(), start + window);
        Set<RangeMarker> expected = new HashSet<>();
        for (RangeMarker marker : valid) {
          if (Math.max(marker.getStartOffset(), start) <= Math.min(marker.getEndOffset(), end)) {
            expected.add(marker);
          }
        }
        Set<RangeMarker> found = new HashSet<>();
        document.processRangeMarkersOverlappingWith(start, end, new CommonProcessors.CollectProcessor<>(found));
        assertEquals(expected, found);
      }
    });
  }

  @Test
  public void testDeliciousRandomOrder() throws Throwable {
    runTest(() -> {
      int N = 100;
      int delicis=0;
      Random r = new Random();
      for (int i=0;i<N;i++) {
        int start = r.nextInt(N);
        int end = start + 1;
        //System.out.println("m = " + start);
        RangeMarkerImpl m = create(start, end);
        if (m.getFlavorFlags() == MY_FLAVOR_FLAG) {
          delicis++;
        }
      }

      try (MarkupIterator<RangeMarkerEx> iterator = tree.overlappingDeliciousIterator(new TextRange(0, N), MY_FLAVOR_FLAG)) {
        int c = 0;
        while (iterator.hasNext()) {
          RangeMarkerEx next = iterator.next();
          assertEquals(MY_FLAVOR_FLAG, next.getFlavorFlags());
          c++;
        }
        assertEquals(delicis, c);
      }
    });
  }
  /// see [IntervalTreeImpl#nextAvailableFlavorFlag()]; do not waste precious bits for tests
  private static final byte MY_FLAVOR_FLAG = 1;
  @Test
  public void testDeliciousIterationMustBeFastStress() throws Throwable {
    ApplicationManagerEx.runInStressTest(true, () -> {
      int N = 5000000;
      int delicis=0;
      Random r = new Random();
      for (int i=0;i<N;i++) {
        int start = r.nextInt(document.getTextLength());
        if (i%100000 == 0) {
          // every 100th is delicious
          start = start / 2 * 2;
        }
        else {
          start = start / 2 * 2 + 1;
        }
        int end = start + 1;
        RangeMarkerImpl m = create(start, end);
        if (m.getFlavorFlags() == MY_FLAVOR_FLAG) {
          delicis++;
        }
      }
      assertEquals(N, tree.size());

      //System.out.println("delicis = " + delicis);

      for (int i=0;i<10;i++) {
        int finalDelicis = delicis;
        long dt = TimeoutUtil.measureExecutionTime(() -> {
          try (MarkupIterator<RangeMarkerEx> iterator = tree.overlappingDeliciousIterator(new TextRange(0, document.getTextLength()),
                                                                                          MY_FLAVOR_FLAG)) {
            int c = 0;
            while (iterator.hasNext()) {
              RangeMarkerEx next = iterator.next();
              assertEquals(MY_FLAVOR_FLAG, next.getFlavorFlags());
              c++;
            }
            assertEquals(finalDelicis, c);
          }
        });
        AtomicInteger all = new AtomicInteger();
        long t = TimeoutUtil.measureExecutionTime(() -> {
          try (MarkupIterator<RangeMarkerEx> iterator = FilteringMarkupIterator.create(tree.overlappingIterator(new TextRange(0, document.getTextLength())),
                                                                                      h -> all.incrementAndGet() >= 0 && h.getFlavorFlags() ==
                                                                                                                         MY_FLAVOR_FLAG)) {
            int c = 0;
            while (iterator.hasNext()) {
              RangeMarkerEx next = iterator.next();
              assertEquals(MY_FLAVOR_FLAG, next.getFlavorFlags());
              c++;
            }
            assertEquals(finalDelicis, c);
          }
          assertEquals(N, all.get());
        });
        System.out.println("dt = " + dt+"; t = " + t);
        assertTrue(dt*10 < t, "dt = " + dt+"; t = " + t);
      }
    });
  }

  @Test
  public void testSeveralTastes() throws Throwable {
    runTest(() -> {
      final DocumentImpl document = new DocumentImpl(" ".repeat(1000));
      byte MY_OTHER_FLAG = 2;
      final RangeMarkerTreeForTests tree = new RangeMarkerTreeForTests();

      int N = 100;
      for (int i=0; i<N; i++) {
        RangeMarkerImpl marker = new RangeMarkerImpl(document, i, i+1, false, false) {
          @Override
          public byte getFlavorFlags() {
            return isGreedyToRight() ? MY_FLAVOR_FLAG : isGreedyToLeft() ? MY_OTHER_FLAG : 0;
          }
        };
        tree.addInterval(marker, i, i+1, i%2==0, i%2==1, false, 0);
        tree.verifyProperties();
      }

      try (MarkupIterator<RangeMarkerEx> iterator = tree.overlappingDeliciousIterator(new TextRange(0, document.getTextLength()),
                                                                                      MY_FLAVOR_FLAG)) {
        int c = 0;
        while (iterator.hasNext()) {
          RangeMarkerEx next = iterator.next();
          assertEquals(MY_FLAVOR_FLAG, next.getFlavorFlags());
          c++;
        }
        assertEquals(N/2, c);
      }
      try (MarkupIterator<RangeMarkerEx> iterator = tree.overlappingDeliciousIterator(new TextRange(0, document.getTextLength()), MY_OTHER_FLAG)) {
        int c = 0;
        while (iterator.hasNext()) {
          RangeMarkerEx next = iterator.next();
          assertEquals(MY_OTHER_FLAG, next.getFlavorFlags());
          c++;
        }
        assertEquals(N/2, c);
      }
    });
  }

  private static class RangeMarkerTreeForTests extends RangeMarkerTree<RangeMarkerEx> {
    @Override
    protected boolean keepIntervalOnWeakReference(@NotNull RangeMarkerEx interval) {
      return false;
    }

    @Override
    public @NotNull RMNode<RangeMarkerEx> addInterval(@NotNull RangeMarkerEx interval, int start, int end, boolean greedyToLeft, boolean greedyToRight, boolean stickingToRight, int layer) {
      return super.addInterval(interval, start, end, greedyToLeft, greedyToRight, stickingToRight, layer);
    }

    @Override
    public void verifyProperties() {
      super.verifyProperties();
    }

    @Override
    public int size() {
      return super.size();
    }

    @Override
    public MarkupIterator<RangeMarkerEx> overlappingDeliciousIterator(@NotNull TextRange range, byte tastePreference) {
      return super.overlappingDeliciousIterator(range, tastePreference);
    }

    @Override
    public @NotNull MarkupIterator<RangeMarkerEx> overlappingIterator(@NotNull TextRange rangeInterval) {
      return super.overlappingIterator(rangeInterval);
    }
  }
}
