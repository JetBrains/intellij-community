// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.platform.vcs.patch.lang.psi

import com.intellij.openapi.application.readAction
import com.intellij.openapi.diff.impl.patch.NotAPatchException
import com.intellij.openapi.diff.impl.patch.PatchLine
import com.intellij.openapi.diff.impl.patch.PatchReader
import com.intellij.openapi.diff.impl.patch.PatchSyntaxException
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.changes.patch.PatchFileType
import com.intellij.platform.vcs.patch.lang.PatchTokenTypes
import com.intellij.platform.vcs.patch.lang.lexer.CONTEXT_HUNK_SEPARATOR
import com.intellij.platform.vcs.patch.lang.lexer.isCountedHunkHeader
import com.intellij.platform.vcs.patch.lang.psi.util.PatchStructure
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.TokenType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.util.PathUtil
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.isRegularFile
import kotlin.io.path.readText
import kotlin.random.Random
import kotlin.time.Duration.Companion.minutes
import com.intellij.openapi.diff.impl.patch.PatchHunk as ReaderHunk

/**
 * Compares the hunks that [PatchReader] reads with the [PatchHunk]s of the PSI tree of the same text.
 * The diff viewers read a patch with [PatchReader], and the editor, the fence and the PSI read it with the Patch lexer.
 *
 * Each hunk becomes its before side and its after side: the context lines with the removed lines, and the context
 * lines with the added lines. A line carries its prefix kind, its text, its line number in the patch, and a mark for a
 * `\ No newline at end of file` line after it. A context hunk has no line numbers, because [PatchReader] gives none.
 * A hunk also has its file name on each side, by the rule of each reader.
 *
 * The test collects each kind of difference with its count and its shortest input, and fails with this list.
 * The inputs are the patch test data files of the PSI and of `PatchReader`, and random patches of typical lines.
 * See [RandomPatch] for the shapes of a random patch.
 *
 * The test skips the known deviations of the PSI:
 * - a text that [PatchReader] rejects, because the editor must show each text;
 * - a hunk without a full header, such as a bare `@@` header, because [PatchReader] reads no such hunk;
 * - a hunk before the first file section, because [PatchReader] reads no hunk there;
 * - a hunk header on the last line of the text, because [PatchReader] reads no hunk there;
 * - a file name in quotes, because [PatchReader] cuts a quoted name at its first space;
 * - a context diff with a hunk line without the space after its prefix, because [PatchReader] stops the side there.
 */
@TestApplication
class PatchReaderDifferentialTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)

    private const val MAX_LISTED_SOURCES = 30

    private const val RANDOM_PATCHES = 3000

    private val CONTEXT_RANGE = Regex("""\*\*\* \d+,\d+ \*\*\*\*""")

    private val CORPUS_DIRECTORIES = listOf("platform/vcs-patch/lang/testData/psi", "platform/platform-tests/testData/diff")

    private val NAMES = listOf("x.java", "dir/y.kt", "my file.txt", "c.py")

    private val NAME_ENDS = listOf("", "\t2020-01-01 10:00:00", " 2020-01-01 10:00:00", "\t(revision 1)", " (working copy)")

    /** The hunk lines: a context line, an added line, a removed line, an empty line, and removed lines like a header. */
    private val HUNK_LINES = listOf(" context", "+added", "-removed", "", "--- y.txt", "-- ", "+++ z.txt", " ")

    /** The lines after the last counted line of a hunk. */
    private val LINES_AFTER_COUNTS = listOf("+extra", "-extra", " extra", "", "some text", "-- ")

    /** The lines after the last counted line of a hunk with smaller counts. Each can be a hunk line. */
    private val LINES_AFTER_SMALLER_COUNTS = listOf("+extra", "-extra", " extra", "")

    /** The texts of the context diff lines after the prefix. */
    private val CONTEXT_DIFF_TEXTS = listOf("line", "old", "", "--- y.txt", "*** z.txt", "! x", "+ x")

    private const val NO_NEWLINE = "\\ No newline at end of file"
  }

  private val project get() = projectFixture.get()

  private val differences = sortedMapOf<String, Difference>()

  @Test
  fun testDataFiles() {
    val community = Path.of(PlatformTestUtil.getCommunityPath())
    for (directory in CORPUS_DIRECTORIES) {
      val files = Files.walk(community.resolve(directory)).use { paths ->
        paths.filter { it.isRegularFile() && (it.extension == "patch" || it.extension == "diff") }.sorted().toList()
      }
      for (file in files) {
        compare(StringUtil.convertLineSeparators(file.readText()), community.relativize(file).toString())
      }
    }
  }

  @Test
  fun randomPatches() {
    val shapeCounts = sortedMapOf<String, Int>()
    val unreadCounts = sortedMapOf<String, Int>()
    var compared = 0
    for (seed in 0 until RANDOM_PATCHES) {
      val patch = RandomPatch(Random(seed))
      val read = compare(patch.text, "seed $seed")
      if (read) compared++
      for (shape in patch.shapes) {
        shapeCounts.merge(shape, 1, Int::plus)
        if (!read) unreadCounts.merge(shape, 1, Int::plus)
      }
    }
    println("$compared of $RANDOM_PATCHES random patches have hunks that PatchReader reads. The shapes:")
    println(shapeCounts.entries.joinToString("\n") { (shape, count) -> "  $shape: $count patches, ${unreadCounts[shape] ?: 0} without read hunks" })
    assertTrue(compared > RANDOM_PATCHES * 9 / 10, "PatchReader reads only $compared of $RANDOM_PATCHES random patches")
  }

  /**
   * A random patch of file sections, and the names of the [shapes] in it.
   *
   * A patch is a unified diff or, for one seed in five, a context diff. A unified hunk has the counts of its lines, larger
   * counts, or smaller counts with more lines after the counted lines. `Index: ` lines can come between the hunks and
   * between the files. A context hunk is well-formed: its ranges fit its lines, and its `! ` lines have a pair on the
   * other side. One side of a context hunk can have no lines. For one seed in four, each `\n` becomes `\r\n`.
   */
  private class RandomPatch(private val random: Random) {
    val shapes: MutableSet<String> = HashSet()

    val text: String

    private val out = StringBuilder()

    /** True after a hunk with larger counts, until the next line after the hunk names its shape. */
    private var countsExceeded = false

    init {
      if (random.nextInt(5) == 0) contextPatch() else unifiedPatch()
      endExceededHunk("the end of the text")
      text = if (random.nextInt(4) == 0) {
        shapes += "\\r\\n line breaks"
        out.toString().replace("\n", "\r\n")
      }
      else {
        out.toString()
      }
    }

    private fun line(line: String) {
      out.append(line).append('\n')
    }

    /** Appends [line], the first line after the hunks of a file or between two hunks. [kind] names the line. */
    private fun lineAfterHunk(line: String, kind: String) {
      endExceededHunk(kind)
      line(line)
    }

    private fun endExceededHunk(kind: String) {
      if (countsExceeded) shapes += "counts exceed the lines, then $kind"
      countsExceeded = false
    }

    private fun indexLines(name: String, shape: String?) {
      lineAfterHunk("Index: $name", "an Index line")
      line("===================================================================")
      if (shape != null) shapes += shape
    }

    private fun unifiedPatch() {
      repeat(random.nextInt(1, 4)) { fileIndex ->
        val name = NAMES.random(random)
        when {
          random.nextInt(3) == 0 -> lineAfterHunk("diff --git a/$name b/$name", "a file header")
          random.nextBoolean() -> indexLines(name, if (fileIndex > 0) "Index lines between files" else null)
        }
        val before = if (random.nextInt(6) == 0) "/dev/null" else "a/$name"
        val after = if (before != "/dev/null" && random.nextInt(6) == 0) "/dev/null" else "b/$name"
        lineAfterHunk("--- $before${NAME_ENDS.random(random)}", "a file header")
        line("+++ $after${NAME_ENDS.random(random)}")
        var start = 1
        repeat(random.nextInt(1, 4)) { hunkIndex ->
          if (hunkIndex > 0 && random.nextInt(5) == 0) indexLines(name, "Index lines between hunks")
          start = unifiedHunk(start)
        }
      }
    }

    /** Appends a unified hunk that starts at line [start] on each side, and returns the start of the next hunk. */
    private fun unifiedHunk(start: Int): Int {
      val lines = List(random.nextInt(1, 6)) { HUNK_LINES.random(random) }
      val beforeCount = lines.count { !it.startsWith("+") }
      val afterCount = lines.count { !it.startsWith("-") }
      val shape = random.nextInt(6)
      var beforeExcess = 0
      var afterExcess = 0
      if (shape == 0) {
        val side = random.nextInt(3)
        if (side != 1) beforeExcess = random.nextInt(1, 4)
        if (side != 0) afterExcess = random.nextInt(1, 4)
        shapes += "counts exceed the lines on " + arrayOf("the before side", "the after side", "both sides")[side]
      }
      lineAfterHunk("@@ -${range(start, beforeCount + beforeExcess)} +${range(start, afterCount + afterExcess)} @@", "a hunk header")
      if (random.nextInt(16) == 0) line(NO_NEWLINE)
      for (line in lines) {
        line(line)
        if (random.nextInt(8) == 0) line(NO_NEWLINE)
      }
      when (shape) {
        0 -> {
          countsExceeded = true
          if (random.nextInt(4) == 0) lineAfterHunk("some text", "a text line")
        }
        1 -> {
          val extra = List(random.nextInt(1, 4)) { LINES_AFTER_SMALLER_COUNTS.random(random) }
          shapes += "counts smaller than the lines, then " + when (extra.first().firstOrNull()) {
            '+' -> "an added line"
            '-' -> "a removed line"
            ' ' -> "a context line"
            else -> "an empty line"
          }
          extra.forEach(::line)
        }
        else -> if (random.nextInt(4) == 0) line(LINES_AFTER_COUNTS.random(random))
      }
      return start + beforeCount + 10
    }

    private fun contextPatch() {
      shapes += "a context diff"
      repeat(random.nextInt(1, 4)) {
        val name = NAMES.random(random)
        line("*** a/$name${NAME_ENDS.random(random)}")
        line("--- b/$name${NAME_ENDS.random(random)}")
        var start = 1
        repeat(random.nextInt(1, 4)) { start = contextHunk(start) }
      }
    }

    /**
     * Appends a context hunk that starts at line [start] on each side, and returns the start of the next hunk.
     * Two blocks of `! ` lines have a context line between them, because `PatchReader` cannot pair them otherwise.
     */
    private fun contextHunk(start: Int): Int {
      val oneSide = random.nextInt(4) == 0
      val additions = random.nextBoolean()
      val before = ArrayList<String>()
      val after = ArrayList<String>()
      var changedAfterContext = false
      repeat(random.nextInt(1, 6)) {
        val text = CONTEXT_DIFF_TEXTS.random(random)
        when (random.nextInt(if (oneSide) 2 else 4)) {
          0 -> {
            before += "  $text"
            after += "  $text"
            changedAfterContext = false
          }
          1 -> if (!oneSide || !additions) before += "- $text" else after += "+ $text"
          2 -> after += "+ $text"
          else -> if (!changedAfterContext) {
            repeat(random.nextInt(1, 3)) { before += "! $text" }
            repeat(random.nextInt(1, 3)) { after += "! new $text" }
            changedAfterContext = true
            shapes += "a context hunk with ! lines"
          }
        }
      }
      val beforeCount = before.size
      val afterCount = after.size
      if (oneSide) {
        if (additions) before.clear() else after.clear()
        shapes += "a context hunk with one side"
      }
      if (random.nextInt(8) == 0) {
        val marked = if (oneSide) before.ifEmpty { after } else if (random.nextBoolean()) before else after
        val prefixes = if (oneSide) listOf("  ", "- ", "+ ") else if (marked === before) listOf("- ", "! ") else listOf("+ ", "! ")
        if (prefixes.any { marked.lastOrNull()?.startsWith(it) == true }) {
          marked += NO_NEWLINE
          shapes += "a context hunk with a no-newline marker"
        }
      }
      line(CONTEXT_HUNK_SEPARATOR)
      line("*** ${contextRange(start, beforeCount)} ****")
      before.forEach(::line)
      line("--- ${contextRange(start, afterCount)} ----")
      after.forEach(::line)
      return start + beforeCount + 10
    }

    private fun range(start: Int, count: Int): String = if (count == 1) "$start" else "$start,$count"

    /** Returns the range of a context hunk side: the first line and the last line, with the first line twice for no lines. */
    private fun contextRange(start: Int, count: Int): String = "$start,${start + maxOf(count, 1) - 1}"
  }

  @AfterEach
  fun reportDifferences() {
    if (differences.isEmpty()) return
    fail<Unit>(differences.entries.joinToString("\n\n") { (kind, difference) -> "$kind: $difference" })
  }

  private sealed interface ReaderResult

  private data object Rejected : ReaderResult

  private data class Read(val hunks: List<Hunk>) : ReaderResult

  private data class Hunk(val leftName: String?, val rightName: String?, val before: List<Line>, val after: List<Line>) {
    override fun toString(): String =
      "left=$leftName right=$rightName\n    before: ${before.joinToString(" | ")}\n    after: ${after.joinToString(" | ")}"
  }

  /** A hunk line. [mark] is ' ', '-', '+', or '?' for a line that the PSI puts on a side where it does not belong. */
  private class Line(val mark: Char, val text: String, val number: Int?) {
    var noNewline: Boolean = false

    fun withoutNumber(): String = "$mark$text" + if (noNewline) "\\" else ""

    override fun toString(): String = (number?.let { "@$it " } ?: "") + withoutNumber()
  }

  private class Difference(val sources: MutableList<String>, val source: String, val text: String, val details: String) {
    override fun toString(): String {
      val listed = sources.take(MAX_LISTED_SOURCES).joinToString() + if (sources.size > MAX_LISTED_SOURCES) ", ..." else ""
      return "${sources.size} inputs ($listed), the shortest is $source:\n${text.prependIndent("  | ")}\n$details"
    }
  }

  /** Compares the hunks of [text] and returns true when [PatchReader] reads hunks from it. */
  private fun compare(text: String, source: String): Boolean {
    if (CONTEXT_HUNK_SEPARATOR in text && text.lineSequence().any { it == "!" || it == "+" || it == "-" }) return false
    val reader = readerHunks(text)
    val psi = psiHunks(text)
    val quotedNames = text.lineSequence().any { (it.startsWith("--- ") || it.startsWith("+++ ")) && '"' in it }
    for ((kind, details) in differencesOf(reader, psi, skipNames = quotedNames)) {
      val known = differences[kind]
      val sources = known?.sources ?: ArrayList()
      sources += source
      if (known == null || text.length < known.text.length) differences[kind] = Difference(sources, source, text, details)
    }
    return reader is Read && reader.hunks.isNotEmpty()
  }

  /** Compares the hunks. [skipNames] skips the compare of the file names, for a known deviation of the names. */
  private fun differencesOf(reader: ReaderResult, psi: List<Hunk>, skipNames: Boolean): Map<String, String> {
    val psiText = "  PSI:\n" + psi.joinToString("\n") { "    $it" }
    when (reader) {
      Rejected -> return emptyMap()
      is Read -> {
        val readerText = "  reader:\n" + reader.hunks.joinToString("\n") { "    $it" }
        val details = "$readerText\n$psiText"
        if (reader.hunks.size != psi.size) {
          val kind = if (reader.hunks.size > psi.size) "reader has more hunks" else "PSI has more hunks"
          return mapOf(kind to details)
        }
        val result = LinkedHashMap<String, String>()
        for ((readerHunk, psiHunk) in reader.hunks.zip(psi)) {
          if (sideText(readerHunk.before) != sideText(psiHunk.before) || sideText(readerHunk.after) != sideText(psiHunk.after)) {
            result["different hunk lines"] = details
          }
          else if (readerHunk.before.map { it.number } != psiHunk.before.map { it.number } ||
                   readerHunk.after.map { it.number } != psiHunk.after.map { it.number }) {
            result["different line numbers"] = details
          }
          if (skipNames) continue
          if (readerHunk.rightName != psiHunk.rightName) result["different right file name"] = details
          if (readerHunk.leftName != psiHunk.leftName) result["different left file name"] = details
        }
        return result
      }
    }
  }

  private fun sideText(side: List<Line>): List<String> = side.map { it.withoutNumber() }

  private fun readerHunks(text: String): ReaderResult {
    val patches = try {
      PatchReader(text).readTextPatches()
    }
    catch (_: NotAPatchException) {
      return Rejected
    }
    catch (_: PatchSyntaxException) {
      return Rejected
    }
    return Read(patches.flatMap { patch ->
      patch.hunks.map { hunk -> readerHunk(hunk, fileName(patch.beforeName, patch.afterName), fileName(patch.afterName, patch.beforeName)) }
    })
  }

  private fun readerHunk(hunk: ReaderHunk, leftName: String?, rightName: String?): Hunk {
    val lines = hunk.lines.map { line ->
      val mark = when (line.type) {
        PatchLine.Type.CONTEXT -> ' '
        PatchLine.Type.ADD -> '+'
        PatchLine.Type.REMOVE -> '-'
      }
      val number = line.patchFileLineNumber.takeIf { it != PatchLine.UNKNOWN_PATCH_FILE_LINE_NUMBER }
      Line(mark, line.text, number).apply { noNewline = line.isSuppressNewLine }
    }
    return Hunk(leftName, rightName, lines.filter { it.mark != '+' }, lines.filter { it.mark != '-' })
  }

  private fun psiHunks(text: String): List<Hunk> = timeoutRunBlocking(1.minutes) {
    readAction {
      val file = PsiFileFactory.getInstance(project).createFileFromText("a.patch", PatchFileType.INSTANCE, text)
      val firstSection = PsiTreeUtil.findChildOfType(file, PatchFileSection::class.java)?.textRange?.startOffset ?: text.length
      PsiTreeUtil.findChildrenOfType(file, PatchHunk::class.java)
        .filter { hunk -> hunk.textRange.startOffset >= firstSection && hasFullHeader(hunk) && !isLastLine(text, hunk.firstChild) }
        .map { hunk -> psiHunk(text, hunk) }
    }
  }

  /**
   * Returns true for a unified hunk with both counts in its header, and for a context hunk with a `*** n,m ****` range line
   * after its separator line.
   */
  private fun hasFullHeader(hunk: PatchHunk): Boolean {
    val first = hunk.firstChild
    if (first.node.elementType != PatchTokenTypes.HUNK_HEADER) return false
    if (!first.text.startsWith(CONTEXT_HUNK_SEPARATOR)) return isCountedHunkHeader(first.text)
    val range = generateSequence(first.nextSibling) { it.nextSibling }.firstOrNull { it !is PsiWhiteSpace }
    return range != null && range.node.elementType == PatchTokenTypes.HUNK_HEADER && CONTEXT_RANGE.matches(range.text)
  }

  /** Returns true when no line follows [element]: only the end of the text or one line break. */
  private fun isLastLine(text: String, element: PsiElement): Boolean =
    text.substring(element.textRange.endOffset).let { it.isEmpty() || it == "\n" || it == "\r\n" }

  /**
   * Builds the sides of a PSI hunk as [PatchReader] builds them.
   * A unified hunk has one part. A context hunk has a before part after its `*** ` range line and an after part after its
   * `--- ` range line. When one part has no lines, the other part gives both sides.
   */
  private fun psiHunk(text: String, hunk: PatchHunk): Hunk {
    val first = hunk.firstChild
    val paths = PatchStructure.hunkPathsOf(first)
    val context = first.text.startsWith(CONTEXT_HUNK_SEPARATOR)
    val prefixLength = if (context) 2 else 1
    val beforePart = ArrayList<Line>()
    val afterPart = ArrayList<Line>()
    var part: MutableList<Line>? = if (context) null else beforePart
    var last: Line? = null
    for (child in generateSequence(first) { it.nextSibling }) {
      val type = child.node.elementType
      val childText = child.text
      when (type) {
        TokenType.WHITE_SPACE -> continue
        PatchTokenTypes.HUNK_HEADER -> {
          if (context) part = when {
            childText.startsWith("*** ") -> beforePart
            childText.startsWith("--- ") -> afterPart
            else -> null
          }
          continue
        }
        PatchTokenTypes.NO_NEWLINE_MARKER -> {
          last?.noNewline = true
          continue
        }
      }
      val number = if (context) null else StringUtil.offsetToLineNumber(text, child.textRange.startOffset)
      val inAfter = part === afterPart
      val mark = when (type) {
        PatchTokenTypes.CONTEXT_LINE -> ' '
        PatchTokenTypes.ADDED_LINE -> if (context && !inAfter) '?' else '+'
        PatchTokenTypes.REMOVED_LINE -> if (context && inAfter) '?' else '-'
        PatchTokenTypes.CHANGED_LINE -> if (!context || part == null) '?' else if (inAfter) '+' else '-'
        else -> '?'
      }
      val line = Line(mark, childText.trimEnd('\r', '\n').drop(prefixLength), number)
      (part ?: beforePart).add(line)
      last = line
    }
    val leftName = fileName(paths.before, paths.after)
    val rightName = fileName(paths.after, paths.before)
    if (!context || beforePart.isEmpty() || afterPart.isEmpty()) {
      val lines = beforePart + afterPart
      return Hunk(leftName, rightName, lines.filter { it.mark != '+' }, lines.filter { it.mark != '-' })
    }
    return Hunk(leftName, rightName, beforePart, afterPart)
  }

  /** Returns the file name of [path], or of [fallback] without [path]: the name that picks the language of the code. */
  private fun fileName(path: String?, fallback: String?): String? =
    (path ?: fallback)?.let { PathUtil.getFileName(it) }?.takeIf { it.isNotEmpty() }
}
