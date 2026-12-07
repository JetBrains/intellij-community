package fleet.jmhunit;

import org.openjdk.jmh.annotations.Level;
import org.openjdk.jmh.annotations.Param;
import org.openjdk.jmh.annotations.Scope;
import org.openjdk.jmh.annotations.Setup;
import org.openjdk.jmh.annotations.State;
import org.openjdk.jmh.runner.options.OptionsBuilder;

import java.lang.reflect.Method;

@State(Scope.Benchmark)
public class BenchmarkState {
  @Param("")
  public String benchmarkClassName;
  @Param("")
  public String benchmarkMethodName;

  Bench bench;

  @Setup(Level.Trial)
  public void setUp() {
    try {
      Class<Benchmarks> benchmarkClass = (Class<Benchmarks>) getClass().getClassLoader().loadClass(benchmarkClassName);
      Benchmarks x = benchmarkClass.newInstance();
      Method benchmarkMethod = benchmarkClass.getDeclaredMethod(benchmarkMethodName);
      Prepare[] prepareRef = new Prepare[1];
      x.prepareSetter = prepare -> prepareRef[0] = prepare;
      benchmarkMethod.invoke(x);
      bench = prepareRef[0].prepare(new OptionsBuilder()/* to be ignored*/);
    }
    catch (Exception e) {
      throw new RuntimeException(e);
    }
  }
}