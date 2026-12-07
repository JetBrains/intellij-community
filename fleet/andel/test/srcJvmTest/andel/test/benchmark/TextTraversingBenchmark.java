package andel.test.benchmark;

import andel.lines.LinesCache;
import andel.text.Text;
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

import java.util.concurrent.TimeUnit;

@State(Scope.Thread)
@Warmup(iterations = 10, time = 1)
@Measurement(iterations = 10, time = 1)
@Fork(1)
@BenchmarkMode(Mode.AverageTime)
@OutputTimeUnit(TimeUnit.MICROSECONDS)
public class TextTraversingBenchmark {

  @Param({
    "500",
    //"1500",
    //"5000",
    "15000",
    //"50000",
    //"150000",
    "500000",
  })
  private long charsCount;

  private Text text;
  private LinesCache linesCache;

  @Setup
  public void setText() {
    text = TextBenchmark.createText(charsCount);
    linesCache = TextBenchmark.createLinesCache(text);
  }

  @Benchmark
  public int iterateLines() {
    return TextBenchmark.countLines(text);
  }

  @Benchmark
  public int iterateLinesWithLineCache() {
    return TextBenchmark.countLines(text, linesCache);
  }

}
