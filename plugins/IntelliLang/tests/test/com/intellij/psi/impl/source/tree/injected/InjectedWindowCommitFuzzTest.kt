// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.source.tree.injected

import com.intellij.injected.editor.DocumentWindow
import com.intellij.injected.editor.VirtualFileWindow
import com.intellij.lang.Language
import com.intellij.lang.injection.InjectedLanguageManager
import com.intellij.lang.injection.MultiHostInjector
import com.intellij.lang.injection.MultiHostRegistrar
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.projectRoots.ProjectJdkTable
import com.intellij.openapi.roots.ModuleRootModificationUtil
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Segment
import com.intellij.openapi.util.TextRange
import com.intellij.psi.ElementManipulators
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiLanguageInjectionHost
import com.intellij.psi.PsiLiteralExpression
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiPolyadicExpression
import com.intellij.psi.PsiVariable
import com.intellij.psi.SyntaxTraverser
import com.intellij.psi.impl.DebugUtil
import com.intellij.psi.util.PsiUtilCore
import com.intellij.testFramework.IdeaTestUtil
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.fixtures.DefaultLightProjectDescriptor
import com.intellij.testFramework.javaCodeInsightFixture
import com.intellij.testFramework.junit5.fixture.disposableFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import com.intellij.testFramework.junit5.TestApplication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes

/**
 * Random edits, commits, injector changes and concurrent lookups on a host file with injected windows.
 *
 * The seeds of the scenarios start at a fixed base, so each run checks the same scenarios.
 * Set `injected.window.fuzz.seed` to replay one scenario, `injected.window.fuzz.base` to check other scenarios,
 * and `injected.window.fuzz.scenarios` to run more scenarios.
 */
@TestApplication
class InjectedWindowCommitFuzzTest {
  companion object {
    /** An opened heavy project with one Java module, the mock JDK 1.7 and the JetBrains annotations, for all the tests of the class. */
    private val projectFixture = testFixture("injectedWindowFuzzProject") {
      val projectFixture = projectFixture(openAfterCreation = true)
      val project = projectFixture.init()
      val module = projectFixture.moduleFixture(tempPathFixture(), moduleTypeId = "JAVA_MODULE").init()
      val jdkDisposable = disposableFixture().init()
      val jdk = IdeaTestUtil.getMockJdk17()
      edtWriteAction {
        ProjectJdkTable.getInstance().addJdk(jdk, jdkDisposable)
        ModuleRootModificationUtil.setModuleSdk(module, jdk)
      }
      ModuleRootModificationUtil.updateModel(module, DefaultLightProjectDescriptor::addJetBrainsAnnotations)
      IndexingTestUtil.waitUntilIndexesAreReady(project)
      initialized(project) {}
    }
  }

  /** A code insight fixture whose temporary directory is a new source root of the module for each test. */
  private val myFixture by testFixture("injectedWindowFuzzCodeInsight") {
    val moduleFixture = testFixture("injectedWindowFuzzModule") {
      initialized(ModuleManager.getInstance(projectFixture.init()).modules.single()) {}
    }
    val pathFixture = tempPathFixture()
    // the source root is set up first, so it goes away after the editors of the test close
    moduleFixture.sourceRootFixture(pathFixture = pathFixture).init()
    val fixture = javaCodeInsightFixture(projectFixture, pathFixture).init()
    fixture.testDataPath = PathManager.getHomePath()
    initialized(fixture) {}
  }

  private val project get() = myFixture.project

  @Test
  fun `two injections into an empty host do not overlap after an insert`(): Unit = timeoutRunBlocking(timeout = 1.minutes, context = Dispatchers.EDT) {
    val injector = FuzzInjector()
    manager().registerMultiHostInjector(injector, myFixture.testRootDisposable)
    val hostFile = myFixture.configureByText("Empty.java", "class A {\n  String s0 = \"\";\n}\n")
    val offset = hostFile.text.indexOf("\"\"") + 1
    val oldFile = runReadActionBlocking { manager().findInjectedElementAt(hostFile, offset)?.containingFile }
    assertTrue(oldFile != null)
    injector.set("s0", FuzzConfig("", "]", "JSON", false))
    PsiManager.getInstance(project).dropPsiCaches()
    val newFile = runReadActionBlocking { manager().findInjectedElementAt(hostFile, offset)?.containingFile }
    assertTrue(newFile != null && newFile !== oldFile)
    runReadActionBlocking { checkNoOverlaps(InjectedLanguageManagerImpl.getCachedInjectedDocumentsForTest(hostFile)) }

    WriteCommandAction.runWriteCommandAction(project) { myFixture.editor.document.insertString(offset, "[1]") }
    PsiDocumentManager.getInstance(project).commitAllDocuments()

    assertFalse(oldFile!!.isValid, "the new injection must replace the old injected file")
    runReadActionBlocking { checkNoOverlaps(InjectedLanguageManagerImpl.getCachedInjectedDocumentsForTest(hostFile)) }
  }

  private fun manager() = InjectedLanguageManager.getInstance(project)

  /** Checks only rule R1 and the absence of exceptions, so it runs without the internals of the fix. */
  @Test
  fun `concurrent readers never see their injected file become invalid`(): Unit = timeoutRunBlocking(timeout = 10.minutes, context = Dispatchers.EDT) {
    forEachSeed { seed -> Scenario(seed, checkInternals = false).run() }
  }

  @Test
  fun `commits keep the injected windows consistent`(): Unit = timeoutRunBlocking(timeout = 10.minutes, context = Dispatchers.EDT) {
    forEachSeed { seed -> Scenario(seed, checkInternals = true).run() }
  }

  @Test
  fun `commits of a non-physical copy keep the injected windows consistent`(): Unit = timeoutRunBlocking(timeout = 10.minutes, context = Dispatchers.EDT) {
    forEachSeed { seed -> Scenario(seed, checkInternals = true).runOnCopy() }
  }

  private suspend fun forEachSeed(action: suspend (Long) -> Unit) {
    val fixedSeed = System.getProperty("injected.window.fuzz.seed")?.toLong()
    val seeds = if (fixedSeed != null) listOf(fixedSeed)
    else {
      val base = System.getProperty("injected.window.fuzz.base")?.toLong() ?: 0L
      val count = System.getProperty("injected.window.fuzz.scenarios")?.toInt() ?: 6
      (0 until count).map { base + it }
    }
    for (seed in seeds) {
      try {
        action(seed)
      }
      catch (e: Throwable) {
        throw AssertionError("fuzz scenario failed, replay with -Dinjected.window.fuzz.seed=$seed: $e", e)
      }
    }
  }

  private inner class Scenario(private val seed: Long, private val checkInternals: Boolean) {
    private val random = Random(seed)
    private val injector = FuzzInjector()
    private val seenFiles = ConcurrentLinkedQueue<PsiFile>()
    private val seenEditors = ArrayList<Pair<Editor, PsiFile>>()
    private val log = ArrayList<String>()
    private val manager get() = InjectedLanguageManager.getInstance(project)
    private val documentManager get() = PsiDocumentManager.getInstance(project)
    private lateinit var hostFile: PsiFile
    private var comparedConfigVersion = 0
    private lateinit var hostEditor: Editor
    private val document: Document get() = hostEditor.document

    suspend fun run() {
      val disposable = Disposer.newDisposable()
      try {
        manager.registerMultiHostInjector(injector, disposable)
        hostFile = myFixture.configureByText("Fuzz${seed.toULong()}.java", FUZZ_HOST_TEXT)
        hostEditor = myFixture.editor
        repeat(STEPS) { step ->
          try {
            step()
            if (checkInternals) {
              runReadActionBlocking {
                for (file in hostFile.viewProvider.allFiles) checkNoOverlaps(InjectedLanguageManagerImpl.getCachedInjectedDocumentsForTest(file))
              }
            }
          }
          catch (e: Throwable) {
            throw AssertionError("step $step, document:\n${document.text}\nsteps:\n${log.joinToString("\n")}", e)
          }
        }
        commitAndCheck()
      }
      finally {
        Disposer.dispose(disposable)
      }
    }

    private suspend fun step() {
      val kind = random.nextInt(100)
      log += when (kind) {
        in 0 until 30 -> "edit"
        in 30 until 42 -> "config"
        in 42 until 60 -> "lookup"
        in 60 until 65 -> "dropFileCaches"
        in 65 until 80 -> "commit"
        in 80 until 85 -> "commit under progress"
        else -> "burst"
      }
      when (kind) {
        in 0 until 30 -> WriteCommandAction.runWriteCommandAction(project) { randomEdit(random, document) }
        in 30 until 42 -> injector.mutate(random)
        in 42 until 60 -> lookupOnEdt()
        in 60 until 65 -> manager.dropFileCaches(hostFile)
        in 65 until 80 -> commitAndCheck()
        in 80 until 85 -> {
          val committed = documentManager.hasUncommitedDocuments()
          documentManager.commitAllDocumentsUnderProgress()
          if (committed) checkAfterWriteCommit()
        }
        else -> concurrentBurst()
      }
    }

    private fun lookupOnEdt() {
      if (!documentManager.isCommitted(document)) return
      runReadActionBlocking {
        repeat(3) {
          val offset = randomLiteralOffset(random, document.immutableCharSequence) ?: return@repeat
          val file = manager.findInjectedElementAt(hostFile, offset)?.containingFile ?: return@repeat
          if (checkInternals) {
            // rule L1
            assertFalse(InjectedLanguageManagerImpl.isReplacedInjectedFileForTest(file), "a lookup returned a replaced injected file")
          }
          touch(file)
          seenFiles += file
          if (random.nextBoolean()) {
            val editor = InjectedLanguageUtil.getInjectedEditorForInjectedFile(hostEditor, file)
            if (editor !== hostEditor) seenEditors += editor to file
          }
        }
      }
    }

    /** Background readers look up and replace injections, while the EDT edits, drops caches and commits. */
    private suspend fun concurrentBurst() {
      val stop = AtomicBoolean()
      val readerSeeds = List(3) { random.nextLong() }
      val writes = random.nextInt(1, 6)
      coroutineScope {
        val readers = readerSeeds.map { readerSeed -> launch(Dispatchers.Default) { reader(Random(readerSeed), stop) } }
        try {
          repeat(writes) {
            delay(random.nextLong(0, 5).milliseconds)
            when (random.nextInt(4)) {
              0 -> manager.dropFileCaches(hostFile)
              1 -> injector.mutate(random)
              else -> {
                WriteCommandAction.runWriteCommandAction(project) { randomEdit(random, document) }
                if (random.nextBoolean()) documentManager.commitAllDocuments() else documentManager.commitAllDocumentsUnderProgress()
              }
            }
          }
          delay(random.nextLong(0, 5).milliseconds)
        }
        finally {
          stop.set(true)
        }
        readers.joinAll()
      }
    }

    private suspend fun reader(random: Random, stop: AtomicBoolean) {
      var rounds = 0
      while (!stop.get() || rounds == 0) {
        rounds++
        readAction {
          if (!documentManager.isCommitted(document)) return@readAction
          val text = document.immutableCharSequence
          val files = ArrayList<PsiFile>()
          repeat(4) {
            if (random.nextInt(3) == 0) injector.mutate(random)
            val offset = randomLiteralOffset(random, text) ?: return@repeat
            val file = manager.findInjectedElementAt(hostFile, offset)?.containingFile ?: return@repeat
            touch(file)
            files += file
            seenFiles += file
          }
          // rule R1: an injected file that a reader got stays valid until its read action ends
          for (file in files) {
            assertTrue(file.isValid, "an injected file became invalid in the read action of its reader: $file")
            touch(file)
          }
        }
        yield()
      }
    }

    private fun commitAndCheck() {
      val committed = documentManager.hasUncommitedDocuments()
      documentManager.commitAllDocuments()
      if (committed) checkAfterWriteCommit()
      checkAgainstFreshInjection()
    }

    private fun checkAfterWriteCommit() {
      if (!checkInternals) return
      runReadActionBlocking {
        val cachedWindows = identitySet<DocumentWindow>()
        for (file in hostFile.viewProvider.allFiles) {
          // the read moves the live detached windows back into the cached list
          val cached = manager.getCachedInjectedDocumentsInRange(file, file.textRange)
          checkNoOverlaps(cached)
          for (window in cached) assertTrue(window.isValid, "the commit kept an invalid window in the cached list")
          // rule R2: a commit under write access clears the replaced set
          assertEquals(emptyList<DocumentWindow>(), InjectedLanguageManagerImpl.getReplacedInjectedDocumentsForTest(file))
          cachedWindows.addAll(cached)
        }
        for (file in identitySet<PsiFile>().apply { addAll(seenFiles) }) {
          if (!file.isValid) continue
          val window = (file.viewProvider.virtualFile as VirtualFileWindow).documentWindow
          assertFalse(InjectedLanguageManagerImpl.isReplacedInjectedFileForTest(file), "a replaced injected file stayed valid after a commit")
          assertTrue(window in cachedWindows, "a valid injected file is not in the cached list of its host: $file")
        }
        for ((editor, file) in seenEditors) {
          // rule E1
          if (!file.isValid) assertTrue(editor.isDisposed, "the editor window of a cleared window is not disposed")
        }
      }
      seenEditors.removeIf { it.first.isDisposed }
    }

    /** Compares the cached injected files with the injected files of a fresh copy of the host. */
    private fun checkAgainstFreshInjection() {
      val version = injector.version.get()
      if (version != comparedConfigVersion) {
        // a change of an injection setting drops the PSI caches, so the cached injections are out of date
        PsiManager.getInstance(project).dropPsiCaches()
        comparedConfigVersion = version
      }
      runReadActionBlocking {
        val copy = hostFile.copy() as PsiFile
        for (offset in literalOffsets(document.immutableCharSequence)) {
          val cached = manager.findInjectedElementAt(hostFile, offset)?.containingFile
          val fresh = manager.findInjectedElementAt(copy, offset)?.containingFile
          assertEquals(fresh?.language, cached?.language, "the injection at $offset differs from a fresh injection")
          if (cached == null || fresh == null) continue
          seenFiles += cached
          touch(cached)
          val window = (cached.viewProvider.virtualFile as VirtualFileWindow).documentWindow
          assertEquals(window.text, cached.text, "the injected file does not match its window at $offset")
          assertEquals(fresh.text, cached.text, "the injected text at $offset differs from a fresh injection")
          assertEquals(DebugUtil.psiToString(fresh, true), DebugUtil.psiToString(cached, true),
                       "the injected tree at $offset differs from a fresh injection")
        }
      }
    }

    /** A completion copy: one thread edits, looks up and commits it in a read action, with no write access. */
    suspend fun runOnCopy() {
      val disposable = Disposer.newDisposable()
      try {
        manager.registerMultiHostInjector(injector, disposable)
        val original = myFixture.configureByText("Fuzz${seed.toULong()}.java", FUZZ_HOST_TEXT)
        withContext(Dispatchers.Default) {
          runReadActionBlocking {
            val copy = original.copy() as PsiFile
            val copyDocument = copy.viewProvider.document
            val files = ArrayList<PsiFile>()
            repeat(STEPS) { step ->
              try {
                when (random.nextInt(10)) {
                  in 0 until 3 -> randomEdit(random, copyDocument)
                  3 -> injector.mutate(random)
                  4 -> manager.dropFileCaches(copy)
                  in 5 until 8 -> {
                    if (documentManager.isCommitted(copyDocument)) {
                      val offset = randomLiteralOffset(random, copyDocument.immutableCharSequence)
                      val file = offset?.let { manager.findInjectedElementAt(copy, it) }?.containingFile
                      if (file != null) {
                        assertFalse(InjectedLanguageManagerImpl.isReplacedInjectedFileForTest(file), "a lookup returned a replaced injected file")
                        touch(file)
                        files += file
                      }
                    }
                  }
                  else -> {
                    val committed = !documentManager.isCommitted(copyDocument)
                    documentManager.commitDocument(copyDocument)
                    assertEquals(copyDocument.text, copy.text)
                    if (committed) checkCopyAfterCommit(copy, files)
                  }
                }
              }
              catch (e: Throwable) {
                throw AssertionError("step $step, document:\n${copyDocument.text}", e)
              }
            }
          }
        }
      }
      finally {
        Disposer.dispose(disposable)
      }
    }

    private fun checkCopyAfterCommit(copy: PsiFile, files: List<PsiFile>) {
      val cachedWindows = identitySet<DocumentWindow>()
      for (file in copy.viewProvider.allFiles) {
        val cached = manager.getCachedInjectedDocumentsInRange(file, file.textRange)
        checkNoOverlaps(cached)
        // rule R2, the copy row
        assertEquals(emptyList<DocumentWindow>(), InjectedLanguageManagerImpl.getReplacedInjectedDocumentsForTest(file))
        cachedWindows.addAll(cached)
      }
      for (file in files) {
        if (!file.isValid) continue
        assertFalse(InjectedLanguageManagerImpl.isReplacedInjectedFileForTest(file), "a replaced injected file stayed valid after a commit")
        assertTrue((file.viewProvider.virtualFile as VirtualFileWindow).documentWindow in cachedWindows,
                   "a valid injected file is not in the cached list of its host: $file")
      }
    }
  }
}

private const val STEPS = 120

/** Rule C1: the cached list of a host file holds no two windows with intersecting host ranges. */
private fun checkNoOverlaps(windows: List<DocumentWindow>) {
  assertEquals(windows.size, identitySet<DocumentWindow>().apply { addAll(windows) }.size, "the cached list holds a window twice")
  for (i in windows.indices) {
    for (j in i + 1 until windows.size) {
      for (a in windows[i].hostRanges) {
        for (b in windows[j].hostRanges) {
          assertFalse(hostRangesIntersect(a, b),
                      "the cached list holds two windows with intersecting host ranges: ${describe(windows[i])} and ${describe(windows[j])}")
        }
      }
    }
  }
}

/** Whether two host ranges share a character, or an empty range lies at the same offset as, or strictly inside, the other range. */
private fun hostRangesIntersect(a: Segment, b: Segment): Boolean {
  val range1 = TextRange.create(a)
  val range2 = TextRange.create(b)
  return when {
    range1.isEmpty && range2.isEmpty -> range1.startOffset == range2.startOffset
    range1.isEmpty -> range2.startOffset < range1.startOffset && range1.startOffset < range2.endOffset
    range2.isEmpty -> range1.startOffset < range2.startOffset && range2.startOffset < range1.endOffset
    else -> range1.intersectsStrict(range2)
  }
}

private fun describe(window: DocumentWindow): String =
  "window@${System.identityHashCode(window)}${window.hostRanges.map { TextRange.create(it) }} '${window.text}'"

/** Reads the injected file the way a highlighting pass does. Each call throws when the file is not valid. */
private fun touch(file: PsiFile) {
  PsiUtilCore.ensureValid(file)
  val virtualFile = file.viewProvider.virtualFile as VirtualFileWindow
  assertTrue(virtualFile.documentWindow.isValid, "the window of a valid injected file is not valid")
  val manager = InjectedLanguageManager.getInstance(file.project)
  manager.getInjectionHost(file)
  manager.getTopLevelFile(file)
  for (element in SyntaxTraverser.psiTraverser(file)) {
    PsiUtilCore.ensureValid(element)
    manager.injectedToHost(element, element.textRange)
  }
}

private fun <T> identitySet(): MutableSet<T> = Collections.newSetFromMap(IdentityHashMap())

private val LITERAL = Regex("\"((?:[^\"\\\\\\n]|\\\\.)*)\"")

private fun literalValueRanges(text: CharSequence): List<IntRange> =
  LITERAL.findAll(text).map { it.groups[1]!!.range }.toList()

private fun literalOffsets(text: CharSequence): List<Int> =
  literalValueRanges(text).filter { !it.isEmpty() }.map { it.first }

private fun randomLiteralOffset(random: Random, text: CharSequence): Int? {
  val ranges = literalValueRanges(text)
  if (ranges.isEmpty()) return null
  val range = ranges.random(random)
  return random.nextInt(range.first, range.last + 2)
}

private val LITERAL_INSERTS = listOf("1", "a", " ", ",", ":", "{", "}", "[", "]", "\\\"", "\\n", "\\\"k\\\": 2", "true")
private val LITERAL_VALUES = listOf("{\\\"a\\\": 1}", "[1, 2, 3]", "x", "", "{\\\"b\\\": [true, null]}", "<a/>", "\\\"q\\\"")

private fun randomEdit(random: Random, document: Document) {
  val text = document.immutableCharSequence
  val ranges = literalValueRanges(text)
  when (random.nextInt(100)) {
    in 0 until 35 -> {
      val range = ranges.randomOrNull(random) ?: return
      val at = random.nextInt(range.first, range.last + 2)
      document.insertString(at, LITERAL_INSERTS.random(random))
    }
    in 35 until 55 -> {
      val range = ranges.randomOrNull(random)?.takeIf { !it.isEmpty() } ?: return
      val start = random.nextInt(range.first, range.last + 1)
      val end = random.nextInt(start + 1, minOf(range.last + 1, start + 4) + 1)
      document.deleteString(start, end)
    }
    in 55 until 65 -> {
      val range = ranges.randomOrNull(random) ?: return
      document.replaceString(range.first, range.last + 1, LITERAL_VALUES.random(random))
    }
    in 65 until 75 -> {
      // a change outside the hosts moves the host ranges
      val lineEnd = text.indexOf('\n', random.nextInt(text.length)).takeIf { it >= 0 } ?: return
      document.insertString(lineEnd, if (random.nextBoolean()) " " else "\n  ")
    }
    in 75 until 82 -> {
      val closing = text.lastIndexOf('}')
      if (closing < 0) return
      val name = "v" + random.nextInt(1000)
      val value = if (random.nextBoolean()) "\"${LITERAL_VALUES.random(random)}\""
      else "\"${LITERAL_VALUES.random(random)}\" + \"${LITERAL_VALUES.random(random)}\""
      document.insertString(closing, "  String $name = $value;\n")
    }
    in 82 until 88 -> {
      // removes a whole field with its hosts
      val lines = Regex("\\n[^\\n]*String [^\\n]*;").findAll(text).toList()
      val line = lines.randomOrNull(random) ?: return
      document.deleteString(line.range.first, line.range.last + 1)
    }
    in 88 until 94 -> {
      // splits a literal into a concatenation, which changes the number of hosts of the injection
      val range = ranges.randomOrNull(random)?.takeIf { !it.isEmpty() } ?: return
      val at = random.nextInt(range.first, range.last + 2)
      document.insertString(at, "\" + \"")
    }
    else -> {
      // breaks the Java code for a while, and keeps the end of each literal
      val at = random.nextInt(text.length + 1)
      document.insertString(at, listOf(";", "(", "+").random(random))
    }
  }
}

private val FUZZ_HOST_TEXT = """
  class A {
    String s0 = "{\"a\": 0}";
    String s1 = "[1, 2]";
    String s2 = "x";
    String m = "{\"b\": " + "[3]}";
  }
""".trimIndent() + "\n"

private class FuzzConfig(val prefix: String, val suffix: String, val languageId: String, val trim: Boolean)

private val DEFAULT_CONFIG = FuzzConfig("", "", "JSON", false)
private val PREFIXES = listOf("", "/* header */\n", "[")
private val SUFFIXES = listOf("", "\n/* footer */", "]")
private val LANGUAGES = listOf("JSON", "JSON", "TEXT", "XML")

/** Injects into the initializer of a field, as one place over all its literal operands. Each field has its own config. */
private class FuzzInjector : MultiHostInjector {
  private val configs = ConcurrentHashMap<String, FuzzConfig>()
  val version = AtomicInteger()

  fun set(name: String, config: FuzzConfig) {
    configs[name] = config
    version.incrementAndGet()
  }

  fun mutate(random: Random) {
    val name = listOf("s0", "s1", "s2", "m").random(random)
    configs[name] = FuzzConfig(PREFIXES.random(random), SUFFIXES.random(random), LANGUAGES.random(random), random.nextInt(4) == 0)
    version.incrementAndGet()
  }

  override fun getLanguagesToInject(registrar: MultiHostRegistrar, context: PsiElement) {
    val variable = context.parent as? PsiVariable ?: return
    if (variable.initializer !== context) return
    val hosts = when (context) {
      is PsiLiteralExpression -> listOf(context)
      is PsiPolyadicExpression -> context.operands.map { it as? PsiLiteralExpression ?: return }
      else -> return
    }
    if (hosts.any { it.value !is String }) return
    val config = configs[variable.name] ?: DEFAULT_CONFIG
    registrar.startInjecting(Language.findLanguageByID(config.languageId) ?: return)
    hosts.forEachIndexed { i, host ->
      var range = ElementManipulators.getValueTextRange(host)
      if (config.trim && hosts.size == 1 && range.length > 2 && '\\' !in host.text) {
        range = TextRange(range.startOffset + 1, range.endOffset - 1)
      }
      registrar.addPlace(if (i == 0) config.prefix else null, if (i == hosts.lastIndex) config.suffix else null,
                         host as PsiLanguageInjectionHost, range)
    }
    registrar.doneInjecting()
  }

  override fun elementsToInjectIn() = listOf(PsiLiteralExpression::class.java, PsiPolyadicExpression::class.java)
}

