package andel.test.benchmark

import andel.lines.FixedWidthSoftWrapBuilder
import andel.lines.LinesCache
import andel.lines.layoutLines
import andel.text.Text
import andel.text.textLines
import kotlin.random.Random

object TextBenchmark {

  @JvmOverloads
  @JvmStatic
  fun createText(charsCount: Long = 100000, alphabet: String = "ab cd ef gh ij kl mn op qr ts uv wx yz\n", seed: Long = 239): Text {
    val random = Random(seed)
    val s = StringBuilder()
    for (i in 0 until charsCount) {
      val choice = random.nextInt(alphabet.length)
      s.append(alphabet[choice])
    }
    return Text.fromString(s.toString())
  }

  @JvmStatic
  fun createLinesCache(text: Text): LinesCache {
    val softWrapBuilder = FixedWidthSoftWrapBuilder(Float.POSITIVE_INFINITY, 6f)
    return layoutLines(text, softWrapBuilder = softWrapBuilder)
  }

  @JvmStatic
  fun countLines(text: Text, linesCache: LinesCache): Int {
    return text.view().textLines().count { it.isNotEmpty() && linesCache.linesLayout().line(it.fromChar).to < it.toChar }
  }

  @JvmStatic
  fun countLines(text: Text): Int {
    return text.view().textLines().count { it.isNotEmpty() }
  }

  @JvmStatic
  fun randomLines(text: Text): Int {
    val textLines = text.view().textLines()
    val random = Random(239)
    val indices = generateSequence { random.nextInt(textLines.size) }
    return indices.take(textLines.size).map { textLines.get(it) }.count { it.fromChar < it.toChar }
  }

  @JvmStatic
  fun countLinesBack(text: Text): Int {
    return text.view().textLines().asReversed().count { it.fromChar < it.toChar }
  }

}

fun doTheJob() {
  val text = TextBenchmark.createText()
  //val linesCache = TextBenchmark.createLinesCache(text)
  repeat(800) {
    TextBenchmark.countLines(text)
    TextBenchmark.countLinesBack(text)
  }
}

fun warmup() {
  repeat(5) {
    println("warmup $it")
    doTheJob()
  }
  println("finished warmup")
}

fun main() {
  warmup()
  doTheJob()
}