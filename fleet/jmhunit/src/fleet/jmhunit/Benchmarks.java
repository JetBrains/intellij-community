package fleet.jmhunit;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestInfo;
import org.openjdk.jmh.runner.Runner;
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.util.function.Consumer;

public abstract class Benchmarks {

  String testMethodName;

  @BeforeEach
  public void beforeEach(TestInfo testInfo) {
    testMethodName = testInfo.getTestMethod().get().getName();
  }

  Consumer<Prepare> prepareSetter = null;
  
  protected void benchmarkOptions(ChainedOptionsBuilder optionsBuilder) { }

  protected void benchmark(Prepare benchmark) {
    if (prepareSetter != null) {
      prepareSetter.accept(benchmark);
    }
    else {
      ChainedOptionsBuilder optionsBuilder = new OptionsBuilder()
        .include(UniversalBenchmark.class.getSimpleName())
        .param("benchmarkClassName", getClass().getName())
        .param("benchmarkMethodName", testMethodName);
      benchmarkOptions(optionsBuilder);
      benchmark.prepare(optionsBuilder);
      try {
        new Runner(optionsBuilder.build()).run();
      }
      catch (Exception e) {
        throw new RuntimeException(e);
      }
    }
  }
}
