package andel.test.text

import andel.operation.Operation
import andel.text.Text
import andel.text.line
import fleet.jmhunit.Bench
import fleet.jmhunit.Benchmarks
import org.junit.jupiter.api.Disabled
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder
import kotlin.random.Random
import kotlin.test.Test

@Disabled
class TextBench : Benchmarks() {

  override fun benchmarkOptions(optionsBuilder: ChainedOptionsBuilder) {
    optionsBuilder
      //.addProfiler(AsyncProfiler::class.java,
      //             "libPath=/Users/jetzajac/async-profiler-2.5-macos/build/libasyncProfiler.dylib;output=flamegraph")
//      .forks(0)
      .warmupIterations(1)
      .measurementIterations(2)
  }

  @Test
  fun substring() = benchmark {
    val text = Text.fromStringExact(bigRandomText())
    Bench { bh ->
      bh.consume(text.view().string(1000_000, (1000_000 + 1000)))
    }
  }

  @Test
  fun iteration() = benchmark {
    val text = Text.fromStringExact(bigRandomText())
    val view = text.view()
    Bench { bh ->
      for (i in 0 until view.charCount) {
        bh.consume(view[i])
      }
    }
  }

  @Test
  fun stringIteration() = benchmark {
    val text = bigRandomText()
    Bench { bh ->
      for (i in 0 until text.length) {
        bh.consume(text[i])
      }
    }
  }

  @Test
  fun edit() = benchmark {
    val text = Text.fromStringExact(bigRandomText())
    val insertOperation = Operation.Companion.insertAt(1000_000, "hello there", text.charCount.toLong())
    Bench { bh ->
      bh.consume(text.mutableView()
                   .apply { edit(insertOperation) }
                   .text())
    }
  }

  @Test
  fun linesIteration() = benchmark {
    val text = Text.fromString(bigRandomText().chunked(100).joinToString(separator = "\n"))
    Bench { bh ->
      val view = text.view()
      for (i in 0 until text.lineCount.line) {
        bh.consume(view.lineStartOffset(i.line))
      }
    }
  }

  private fun bigRandomText(): String {
    return Random(239).nextBytes(4000_000).toString(Charsets.UTF_16)
  }
}