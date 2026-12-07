package fleet.jmhunit;

import org.openjdk.jmh.annotations.Benchmark;
import org.openjdk.jmh.infra.Blackhole;

public class UniversalBenchmark {
  @Benchmark
  public void universal(Blackhole bh, BenchmarkState state) {
    state.bench.run(bh);
  }  
}