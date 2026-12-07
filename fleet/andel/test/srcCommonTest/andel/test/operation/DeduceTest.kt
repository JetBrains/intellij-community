package andel.test.operation

import andel.operation.Op
import andel.operation.Operation
import andel.operation.deduce
import andel.operation.deduceFast
import andel.text.Text
import andel.text.charSequence
import kotlin.math.min
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class DeduceTest {
  private val fragment = """
      public static char[][] makeCopy ( char[][] mat){
        assert mat != null;
        char[][] copy = new char[mat.length][mat[0].length];
        for (int r = 0; r < mat.length; r++) {
          for (int c = 0; c < mat[0].length; c++) {
            copy[r][c] = mat[r][c];
          }
        }
        return copy;
      }
  """.trimIndent()

  @Test
  fun `same strings`() {
    assertEquals(1, deduce(fragment, fragment).size)
  }

  @Test
  fun `one insert`() {
    val other = fragment.replaceFirst("mat", "mat1")
    val deducedOps = deduce(fragment, other)
    assertEquals(3, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `many inserts`() {
    val other = fragment.replace("mat", "matkek")
    val numberOfKeks = other.windowed(3).count { it == "kek" }
    val deducedOps = deduce(fragment, other)
    assertEquals(1 + 2 * numberOfKeks, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `one delete`() {
    val other = fragment.replaceFirst("mat", "ma")
    val deducedOps = deduce(fragment, other)
    assertEquals(3, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `many deletes`() {
    val other = fragment.replace("mat", "mt")
    val numberOfMts = other.windowed(2).count { it == "mt" }
    val deducedOps = deduce(fragment, other)
    assertEquals(1 + 2 * numberOfMts, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `one replacement`() {
    val other = fragment.replaceFirst("mat", "mkek")
    val deducedOps = deduce(fragment, other)
    assertEquals(3, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `many replacements`() {
    val other = fragment.replace("mat", "mkek")
    val numberOfKeks = other.windowed(3).count { it == "kek" }
    val deducedOps = deduce(fragment, other)
    assertEquals(1 + 2 * numberOfKeks, deducedOps.size, deducedOps.toString())
  }

  @Test
  fun `10 times fragment`() {
    val other = fragment.repeat(10)
    assertEquals(2, deduce(fragment, other).size)
  }

  @Test
  fun `10 times fragment vs zzzzz`() {
    val other = fragment.repeat(10)
    val other2 = fragment + "z".repeat(10000)
    assertEquals(2, deduce(other2, other).size)
    assertEquals(2, deduce(other, other2).size)
  }

  @Test
  fun `10 times fragment vs zzzzz with similar ending`() {
    val other = fragment.repeat(10)
    val other2 = fragment + "z".repeat(10000) + fragment
    // The operation retains the common prefix and suffix around one replacement.
    assertEquals(3, deduce(other2, other).size)
    assertEquals(3, deduce(other, other2).size)
  }

  @Test
  fun `deduced operations produce the target text`() {
    val random = Random(7284)
    repeat(500) { iteration ->
      val oldText = randomText(random)
      val newText = randomText(random)
      val operation = Operation(deduce(oldText, newText))
      val mutableText = Text.fromString(oldText).mutableView()

      mutableText.edit(operation)

      assertEquals(oldText.length, operation.lenBefore, "iteration $iteration length")
      assertEquals(newText, mutableText.charSequence().toString(), "iteration $iteration text")
    }
  }

  @Test
  fun `deduced operations match the reference with surrogate inputs`() {
    val random = Random(7284)
    repeat(2000) { iteration ->
      val oldText = randomSurrogateText(random)
      val newText = randomSurrogateText(random)

      assertEquals(referenceDeduce(oldText, newText), deduce(oldText, newText), "iteration $iteration")
    }
  }

  @Test
  fun `common prefix does not split a surrogate pair`() {
    assertEquals(
      listOf(Op.Replace("😀", "🚀"), Op.Retain(6)),
      deduce("😀 hello", "🚀 hello"),
    )
  }

  @Test
  fun `common suffix does not split a surrogate pair`() {
    val oldText = "a".repeat(11) + "\uD83D\uDE00"
    val newText = "b".repeat(11) + "\uD83E\uDE00"

    assertEquals(listOf(Op.Replace(oldText, newText)), deduce(oldText, newText))
  }

  @Test
  fun `one megabyte re-indent records one replacement per line`() {
    var lineCount = 0
    val before = buildString {
      while (length < 1_000_000) {
        append("line ${lineCount++}: value-${lineCount * 31}\n")
      }
    }
    val after = before.removeSuffix("\n").lineSequence().joinToString(separator = "\n", postfix = "\n") { "  $it" }
    val operation = Operation(deduce(before, after))
    val mutableText = Text.fromString(before).mutableView()

    mutableText.edit(operation)

    assertEquals(after, mutableText.charSequence().toString())
    assertEquals(lineCount, operation.ops.filterIsInstance<Op.Replace>().count())
  }

  @Test
  fun `fast same`() {
    assertEquals(0, deduceFast("dog", "dog").filterIsInstance<Op.Replace>().size)
  }

  @Test
  fun `fast different`() {
    assertEquals(0, deduceFast("dog", "cat").filterIsInstance<Op.Retain>().size)
  }

  @Test
  fun `fast prefix`() {
    val ops = deduceFast("do", "dog")
    assertEquals(2, ops.size)
    assertEquals(2, (ops[0] as? Op.Retain)?.len)
    assertEquals("", (ops[1] as? Op.Replace)?.delete)
    assertEquals("g", (ops[1] as? Op.Replace)?.insert)
  }

  @Test
  fun `fast suffix`() {
    val ops = deduceFast("dog", "og")
    assertEquals(2, ops.size)
    assertEquals("d", (ops[0] as? Op.Replace)?.delete)
    assertEquals("", (ops[0] as? Op.Replace)?.insert)
    assertEquals(2, (ops[1] as? Op.Retain)?.len)
  }

  @Test
  fun `fast suffix and prefix, delete longer`() {
    val ops = deduceFast("dog", "dg")
    assertEquals(3, ops.size)
    assertEquals(1, (ops[0] as? Op.Retain)?.len)
    assertEquals("o", (ops[1] as? Op.Replace)?.delete)
    assertEquals("", (ops[1] as? Op.Replace)?.insert)
    assertEquals(1, (ops[2] as? Op.Retain)?.len)
  }

  @Test
  fun `fast suffix and prefix, insert longer`() {
    val ops = deduceFast("dg", "dog")
    assertEquals(3, ops.size)
    assertEquals(1, (ops[0] as? Op.Retain)?.len)
    assertEquals("", (ops[1] as? Op.Replace)?.delete)
    assertEquals("o", (ops[1] as? Op.Replace)?.insert)
    assertEquals(1, (ops[2] as? Op.Retain)?.len)
  }

  private fun randomText(random: Random): String {
    val alphabet = "abcd"
    return buildString {
      repeat(random.nextInt(81)) {
        append(alphabet[random.nextInt(alphabet.length)])
      }
    }
  }

  private fun randomSurrogateText(random: Random): String {
    val alphabet = listOf("a", "b", " ", "😀", "🚀", "\uD83D", "\uDE00", "\uD83E")
    return buildString {
      repeat(random.nextInt(41)) {
        append(alphabet[random.nextInt(alphabet.size)])
      }
    }
  }
}

private const val referenceSequentMin = 5
private const val referenceDistanceMax = 10

/** Copies the drop-based `deduce` implementation from commit `a8cf30154bd1c` as an output oracle. */
@Suppress("NAME_SHADOWING")
private fun referenceDeduce(deletes: String, inserts: String): List<Op> {
  val result = ArrayList<Op>()
  var deletes = deletes
  var inserts = inserts

  while (deletes.isNotEmpty() || inserts.isNotEmpty()) {
    val commonPrefix = deletes.commonPrefixWith(inserts).length
    if (commonPrefix != 0) {
      result.add(Op.Retain(commonPrefix.toLong()))
      deletes = deletes.drop(commonPrefix)
      inserts = inserts.drop(commonPrefix)
    }
    else {
      val (deletesIdx, insertsIdx) = referenceCommonChar(deletes, inserts)
      val deletesPrefix = deletes.take(deletesIdx)
      val insertsPrefix = inserts.take(insertsIdx)

      check(deletesPrefix.isNotEmpty() || insertsPrefix.isNotEmpty())
      result.add(Op.Replace(deletesPrefix, insertsPrefix))
      deletes = deletes.drop(deletesIdx)
      inserts = inserts.drop(insertsIdx)
    }
  }

  return result
}

private fun referenceSimilarFromThere(s1: String, i1: Int, s2: String, i2: Int): Boolean {
  return (0 until referenceSequentMin).all { s1.getOrNull(i1 + it) == s2.getOrNull(i2 + it) }
}

private fun referenceCommonChar(s1: String, s2: String): Pair<Int, Int> {
  val nearestSimilarity = s2.take(referenceDistanceMax).withIndex().mapNotNull { (i2, c2) ->
    val found = s1.take(referenceDistanceMax).withIndex().firstOrNull { (i1, c1) ->
      c1 == c2 && referenceSimilarFromThere(s1, i1, s2, i2)
    }
    if (found != null) Pair(found.index, i2) else null
  }.minByOrNull { min(it.first, it.second) }

  if (nearestSimilarity != null)
    return nearestSimilarity

  val commonSuffix = s1.commonSuffixWith(s2).length
  if (commonSuffix == 0)
    return Pair(s1.length, s2.length)

  return Pair(s1.length - commonSuffix, s2.length - commonSuffix)
}
