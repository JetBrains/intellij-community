package andel.test.tokens

import andel.tokens.Token2
import andel.tokens.Tokens
import andel.tokens.tokenIndex
import fleet.jmhunit.Bench
import fleet.jmhunit.Benchmarks
import org.junit.jupiter.api.Disabled
import org.openjdk.jmh.profile.AsyncProfiler
import org.openjdk.jmh.runner.options.ChainedOptionsBuilder
import kotlin.test.Test

@Disabled
class TokensBench: Benchmarks() {
  
  override fun benchmarkOptions(optionsBuilder: ChainedOptionsBuilder) {
    optionsBuilder
      //.addProfiler(AsyncProfiler::class.java,
      //             "libPath=/Users/jetzajac/async-profiler-2.5-macos/build/libasyncProfiler.dylib;output=flamegraph")
//      .forks(0)
      .warmupIterations(1)
      .measurementIterations(2)
  }
  
  private fun prepareTokens(): Tokens<Int> = 
    Tokens.fromTokens(sequence {
      repeat(10000) {
        yield(Token2(
          length = 2,
          type = 0,
          restartable = false,
          edited = false
        ))
      }
    })
  
  @Test
  fun iterateTokenTypes() = benchmark {
    val tokens = prepareTokens()
    Bench { hole ->
      val view = tokens.view()
      repeat(10000) { i ->
        hole.consume(view.tokenType(i.tokenIndex))
      }
    }
  }
  
  @Test
  fun iterateOffsets() = benchmark {
    val tokens = prepareTokens()
    Bench { hole ->
      val view = tokens.view()
      repeat(10000) { i ->
        hole.consume(view.tokenStart(i.tokenIndex))
      }
    }
  }
}