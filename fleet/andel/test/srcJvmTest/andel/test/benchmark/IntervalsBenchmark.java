package andel.test.benchmark;


import andel.intervals.Interval;
import andel.intervals.Intervals;
import andel.intervals.impl.Impl;
import andel.operation.Op;
import andel.operation.Operation;
import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.annotations.BenchmarkMode;
import org.openjdk.jmh.annotations.Fork;
import org.openjdk.jmh.annotations.Measurement;
import org.openjdk.jmh.annotations.Mode;
import org.openjdk.jmh.annotations.OutputTimeUnit;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.annotations.Warmup;
import org.openjdk.jmh.infra.Blackhole;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.concurrent.TimeUnit;

@State(Scope.Thread)
@Warmup(iterations = 5, time = 1)
@Measurement(iterations = 5, time = 1)
@Fork(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class IntervalsBenchmark {
  @Param({
    "10000",
    //"300000"
  })
  int textSize = 10_000;
  @Param({
    //"8",
    "16",
    //"32",
    //"64",
  })
  int nodeSize = 16;
  @Param({
    "legacy",
  })
  String intervalTreeKind;
  @Param({
    "disjoint",
    //"overlap",
    "tree",
    //"nested",
  })
  String intervalContent = "disjoint";

  Intervals<Long, String> myIntervals;

  @Setup
  public void initIntervals() {
    myIntervals = prepareIntervals();
  }

  public Intervals<Long, String> prepareIntervals() {
    Intervals<Long, String> result = switch (intervalTreeKind) {
      case "legacy" -> Impl.emptyImpl(nodeSize, false);
      default -> throw new IllegalArgumentException();
    };
    ArrayList<Interval<Long, String>> intervalsToAdd = new ArrayList<>();
    switch (intervalContent) {
      case "disjoint" -> {
        for (int i = 0; i + 1 <= textSize; i += 2) {
          intervalsToAdd.add(new Interval<>(Long.valueOf(i), i, i + 1, true, true, String.valueOf(i)));
        }
      }
      case "overlap" -> {
        for (int i = 0; i + 3 <= textSize; i += 2) {
          intervalsToAdd.add(new Interval<>(Long.valueOf(i), i, i + 3, true, true, String.valueOf(i)));
        }
      }
      case "tree" -> {
        for (int step = 4; step <= textSize; step *= 2) {
          for (int i = 0; i + step <= textSize; i += step) {
            intervalsToAdd.add(new Interval<>(Long.valueOf(i + (long)(step - 4) * textSize), i, i + step, true, true, String.valueOf(i)));
          }
        }
      }
      case "nested" -> {
        for (int i = 0; i + i <= textSize / 2; i += 4) {
          intervalsToAdd.add(new Interval<>(Long.valueOf(i), i, textSize / 2 - i, true, true, String.valueOf(i)));
          intervalsToAdd.add(new Interval<>(Long.valueOf(i + 2), textSize / 2 + i, textSize - i, true, true, String.valueOf(i)));
        }
      }
    }
    intervalsToAdd.sort(Comparator.comparing(interval -> interval.from));
    return result.addIntervals(intervalsToAdd);
  }

  @Benchmark
  public void buildTree(Blackhole blackhole) {
    var intervals = prepareIntervals();
    blackhole.consume(intervals);
  }

  @Benchmark
  public void add(Blackhole blackhole) {
    long id = Long.MAX_VALUE - 239;
    var changed = myIntervals.addIntervals(Collections.singletonList(new Interval<>(id, textSize / 4, textSize / 2, true, true, "addition")));
    blackhole.consume(changed);
  }

  @Benchmark
  public void remove(Blackhole blackhole) {
    var removing = myIntervals.findById(800L);
    var changed = myIntervals.removeByIds(Collections.singletonList(removing.id));
    blackhole.consume(changed);
  }

  @Benchmark
  public void edit(Blackhole blackhole) {
    var operation = new Operation(Arrays.asList(
      new Op.Retain(textSize / 2),
      new Op.Replace("", "i".repeat(50)),
      new Op.Replace("d".repeat(100), ""),
      new Op.Retain(textSize - (textSize / 2 + 100))));
    var changed = myIntervals.edit(operation);
    blackhole.consume(changed);
  }

}
