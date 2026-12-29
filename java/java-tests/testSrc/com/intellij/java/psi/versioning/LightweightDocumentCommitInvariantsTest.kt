// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.versioning

import com.intellij.extapi.psi.StubBasedPsiElementBase
import com.intellij.ide.IdeEventQueue
import com.intellij.ide.highlighter.JavaFileType
import com.intellij.lang.ASTNode
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.UiWithModelAccess
import com.intellij.openapi.application.backgroundWriteAction
import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.command.undo.UndoUtil
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.impl.DocumentImpl
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.util.TextRange
import com.intellij.platform.util.coroutines.childScope
import com.intellij.psi.AbstractFileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiTreeChangeAdapter
import com.intellij.psi.PsiTreeChangeEvent
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.impl.DocumentCommitProcessor
import com.intellij.psi.impl.IsolatedTimelineWatcher
import com.intellij.psi.impl.PsiDocumentManagerBase
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.impl.PsiManagerEx
import com.intellij.psi.impl.PsiTreeChangePreprocessor
import com.intellij.psi.impl.smartPointers.SmartPsiElementPointerImpl
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.CompositeElement
import com.intellij.psi.impl.source.tree.JavaElementType
import com.intellij.psi.impl.source.tree.TreeUtil
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.impl.source.tree.mvcc.PsiVersioningGarbageCollector
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.PsiTestUtil
import com.intellij.testFramework.common.DEFAULT_TEST_TIMEOUT
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.common.waitUntil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.util.IncorrectOperationException
import com.intellij.util.LocalTimeCounter
import com.intellij.util.concurrency.ThreadingAssertions
import com.intellij.util.ref.GCWatcher
import com.intellij.util.ui.EDT
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.lang.ref.Reference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class LightweightDocumentCommitInvariantsTest {

  private companion object {
    private val BASE_TEXT = """
      class Small {
        void existing() {
        }
      }
    """.trimIndent()

    private val UPDATED_TEXT = """
      class Small {
        void existing() {
          int updated = 1;
        }

        void added() {
        }
      }
    """.trimIndent()

    /** The text that a test inserts before `existing()` in [BASE_TEXT]. */
    private const val ADDED_METHOD = "  void added() {\n  }\n\n"

    /** The text that a test inserts at the end of `Small` in [BASE_TEXT]. */
    private const val SECOND_METHOD = "  void second(int p) {\n  }\n"

    /** The text that a test inserts at the start of the document. */
    private const val LEADING_COMMENT = "// leading\n"
  }

  private val _project = projectFixture(openAfterCreation = true)
  private val _module = _project.moduleFixture("src")
  private val _sourceRoot = _module.sourceRootFixture()
  private val _psiFile = _sourceRoot.psiFileFixture("Small.java", "class Small {}")
  private val _editor = _psiFile.editorFixture()
  private val _otherPsiFile = _sourceRoot.psiFileFixture("Other.java", "class Other {}")
  private val _otherEditor = _otherPsiFile.editorFixture()

  private val project by _project
  private val editor by _editor
  private val otherEditor by _otherEditor

  @BeforeEach
  fun awaitIndexing() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  /**
   * AI-generated test.
   */
  @Test
  fun `lightweight commit keeps live document and published psi intact`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    val lightweightText = withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        ThreadingAssertions.assertNoReadAccess()
        Assertions.assertFalse(ApplicationManager.getApplication().isWriteAccessAllowed)

        documentManager.commitDocument(document)
        currentPsiFile(document).text
      }
    }

    Assertions.assertEquals(UPDATED_TEXT, lightweightText, "Lightweight committed PSI must correspond to the updated document")
    Assertions.assertEquals(UPDATED_TEXT, document.text, "Lightweight commit must not change the live document")
    Assertions.assertFalse(
      documentManager.isCommitted(document),
      "Lightweight commit should not mark the live document committed after inspecting versioned PSI",
    )
    Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString())
    Assertions.assertEquals(BASE_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * `doCommitLightweight` must set the commit flag before it calls the document commit processor.
   *
   * ```
   * replace the processor with one that checks isCommitInProgress
   * modify the document in a versioned environment
   * commitDocument(document)
   * assert the processor sees the commit flag
   * ```
   */
  @Test
  fun `lightweight commit is in progress while it prepares the commit`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase
    val processorField = PsiDocumentManagerBase::class.java.getDeclaredField("myDocumentCommitProcessor")
    processorField.isAccessible = true
    val originalProcessor = processorField.get(documentManager) as DocumentCommitProcessor
    processorField.set(documentManager, object : DocumentCommitProcessor {
      override fun commitSynchronously(document: Document, project: Project, psiFile: PsiFile): Unit = error("Unexpected synchronous commit")

      override fun commitAsynchronously(
        project: Project,
        documentManager: PsiDocumentManagerEx,
        document: Document,
        reason: Any,
        modality: ModalityState,
      ): Unit = error("Unexpected asynchronous commit")

      override fun commitSynchronouslyLightweight(document: Document, project: Project) {
        Assertions.assertTrue(documentManager.isCommitInProgress,
                              "Lightweight commit must be in progress before it prepares the commit")
      }
    })

    try {
      withContext(Dispatchers.UiWithModelAccess) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(UPDATED_TEXT)
        }
        documentManager.allowIsolatedCommits(document) {
          documentManager.commitDocument(document)
        }
      }
    }
    finally {
      processorField.set(documentManager, originalProcessor)
    }
  }

  @Test
  fun `lightweight commit does not publish document commit side effects`(@TestDisposable disposable: Disposable) = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val eventCount = AtomicInteger()
    val afterCommitCallback = AtomicBoolean()
    val listener = object : PsiTreeChangeAdapter() {
      override fun childAdded(event: PsiTreeChangeEvent) {
        eventCount.incrementAndGet()
      }

      override fun childRemoved(event: PsiTreeChangeEvent) {
        eventCount.incrementAndGet()
      }

      override fun childReplaced(event: PsiTreeChangeEvent) {
        eventCount.incrementAndGet()
      }

      override fun childrenChanged(event: PsiTreeChangeEvent) {
        eventCount.incrementAndGet()
      }

      override fun propertyChanged(event: PsiTreeChangeEvent) {
        eventCount.incrementAndGet()
      }
    }
    PsiManager.getInstance(project).addPsiTreeChangeListener(listener, disposable)

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.performForCommittedDocument(document) {
          afterCommitCallback.set(true)
        }
        documentManager.commitDocument(document)
      }
    }

    Assertions.assertEquals(0, eventCount.get(), "Lightweight commit must not fire PSI tree change events")
    Assertions.assertFalse(afterCommitCallback.get(), "Lightweight commit must not run after-commit callbacks")
    Assertions.assertFalse(documentManager.isCommitted(document), "Lightweight commit must leave the live document uncommitted")
    Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString())

    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    withContext(Dispatchers.UiWithModelAccess) {
      IdeEventQueue.getInstance().flushQueue()
    }
    Assertions.assertTrue(afterCommitCallback.get(), "Normal commit should run the callback scheduled before lightweight commit")
  }

  /**
   * Smart pointers are not versioned, so a lightweight commit must leave every pointer of the main timeline alone. The
   * commit must not run `updatePointers`, which shifts a range by the pending events, and must not run
   * `updatePointerTargetsAfterReparse`, which re-anchors a pointer that has a cached element.
   *
   * ```
   * pointer = smartPointer(method "existing")   // resolve it, so it has a cached element
   * document.setText(UPDATED_TEXT)              // no commit
   * remember pointer.range and pointer.element.text
   * allowIsolatedCommits(document) { commitDocument(document) }   // lightweight
   * assert the range and the element text did not change
   * commitDocument(document)                    // normal, so it may move the pointer
   * assert the element now holds the new text   // proves the assertions above can observe a move
   * ```
   */
  @Test
  fun `lightweight commit does not relocate smart pointers`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    // A pointer with a resolved element is the case that `updatePointerTargetsAfterReparse` re-anchors.
    val pointer = readAction {
      val method = PsiTreeUtil.findChildrenOfType(currentPsiFile(document), PsiMethod::class.java).single { it.name == "existing" }
      SmartPointerManager.getInstance(project).createSmartPsiElementPointer(method)
    }
    readAction {
      Assertions.assertNotNull(pointer.element, "The pointer must resolve before the document changes")
    }

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
    }

    // Take the state after the document change, so the assertions below measure the lightweight commit alone.
    val rangeBeforeCommit = readAction { pointer.range?.let(TextRange::create) }
    val textBeforeCommit = readAction { pointer.element?.text }
    Assertions.assertNotNull(textBeforeCommit, "The pointer must still resolve while the change waits for a commit")

    withContext(Dispatchers.UiWithModelAccess) {
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
      }
    }

    // Smart pointers are not versioned, so a lightweight commit must leave every pointer of the main timeline alone.
    Assertions.assertEquals(rangeBeforeCommit, readAction { pointer.range?.let(TextRange::create) },
                            "Lightweight commit must not move the range of a smart pointer")
    Assertions.assertEquals(textBeforeCommit, readAction { pointer.element?.text },
                            "Lightweight commit must not re-anchor a smart pointer to the forked tree")

    // A normal commit publishes the reparse, so it moves the pointer to the new text. This shows that the assertions
    // above can observe a relocation.
    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    readAction {
      val element = pointer.element
      Assertions.assertNotNull(element, "The pointer must survive the normal commit")
      Assertions.assertTrue(element!!.text.contains("int updated = 1;"),
                            "A normal commit must anchor the pointer to the reparsed element")
    }
  }

  /**
   * The scenario that the separate state holder exists for. A forked timeline keeps its own last committed text, so a
   * later computation in the same timeline reparses from that text and not from the published one.
   *
   * ```
   * timeline = forkTimeline()                  // published text is T0
   * document.setText(T1)
   * withTimeline(timeline) {
   *   assert lastCommittedText == T0           // the fork starts from the published text
   *   commitDocument(document)                 // the forked PSI now matches T1
   * }
   * document.setText(T2)                       // write action, no commit
   * writeAction { }                            // another one, so the main counter moves again
   * withTimeline(timeline) {
   *   assert lastCommittedText == T1           // not T0
   *   assert !isCommitted(document)
   *   commitDocument(document)
   *   assert the forked PSI matches T2
   * }
   * assert the main timeline still sees T0
   * ```
   */
  @Test
  fun `a re-entered forked timeline reparses from its own last commit`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val firstText = UPDATED_TEXT
    val secondText = UPDATED_TEXT.replace("int updated = 1;", "int updated = 1;\n      int second = 2;")

    val timeline = PsiVersioningService.forkTimeline()
    try {
      withContext(Dispatchers.UiWithModelAccess) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(firstText)
        }
        PsiVersioningService.executeWithTimeline(timeline) {
          Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString(),
                                  "Before its first commit the fork reparses from the published text")
          documentManager.commitDocument(document)
          Assertions.assertEquals(firstText, currentPsiFile(document).text)
        }

        // The main timeline advances in each write action, and neither of them commits the document.
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(secondText)
        }
        WriteCommandAction.runWriteCommandAction(project) {
          // an unrelated write action, so the version counter moves again
        }

        PsiVersioningService.executeWithTimeline(timeline) {
          Assertions.assertEquals(firstText, documentManager.getLastCommittedText(document).toString(),
                                  "A re-entered fork must reparse from the text of its own last commit")
          Assertions.assertFalse(documentManager.isCommitted(document),
                                 "The document changed after the forked commit, so the fork must see it as uncommitted")

          documentManager.commitDocument(document)
          Assertions.assertEquals(secondText, currentPsiFile(document).text)
        }
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(timeline)
    }

    // The main timeline never published anything, so it still sees the base text.
    Assertions.assertFalse(documentManager.isCommitted(document))
    Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString())
    Assertions.assertEquals(BASE_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * The main version counter advances in every write action, but the pending state of a document must not. It ends only
   * when the document is published.
   *
   * ```
   * writeAction { document.setText(UPDATED_TEXT) }   // the counter moves
   * writeAction { }                                  // it moves again, still no commit
   * assert lastCommittedText == BASE_TEXT
   * assert eventsSinceCommit is not empty
   * writeAction { commitDocument(document) }
   * assert the published PSI matches UPDATED_TEXT     // the commit still reparses
   * ```
   */
  @Test
  fun `the pending state spans write actions that do not commit`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase

    writeCommandAction(project, "") {
      document.setText(UPDATED_TEXT)
    }
    writeCommandAction(project, "") {
      // an unrelated write action, so the main version counter moves without a commit
    }

    Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString(),
                            "The pending state must survive a write action that does not commit")
    Assertions.assertFalse(documentManager.getEventsSinceCommit(document).isEmpty(),
                           "The accumulated document events must survive too")

    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    Assertions.assertEquals(UPDATED_TEXT, readAction { currentPsiFile(document).text },
                            "The commit must still reparse after the counter moved")
  }

  /**
   * A publish retires the event log that a forked watermark points into, so a publish must drop the baseline of every
   * forked timeline of that document.
   *
   * ```
   * timeline = forkTimeline()
   * document.setText(UPDATED_TEXT)
   * withTimeline(timeline) { commitDocument(document) }   // the fork records a baseline
   * writeAction { commitDocument(document) }              // the publish must flush it
   * withTimeline(timeline) {
   *   assert lastCommittedText == UPDATED_TEXT            // the published text, not a stale forked one
   *   assert isCommitted(document)
   * }
   * ```
   */
  @Test
  fun `a real commit flushes the state of every forked timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    val timeline = PsiVersioningService.forkTimeline()
    try {
      withContext(Dispatchers.UiWithModelAccess) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(UPDATED_TEXT)
        }
        PsiVersioningService.executeWithTimeline(timeline) {
          documentManager.commitDocument(document)
        }
      }

      writeCommandAction(project, "") {
        documentManager.commitDocument(document)
      }
      Assertions.assertEquals(UPDATED_TEXT, readAction { currentPsiFile(document).text })

      withContext(Dispatchers.UiWithModelAccess) {
        PsiVersioningService.executeWithTimeline(timeline) {
          // The publish retired the event log the forked baseline pointed into, so the fork falls back to the published
          // text instead of using a baseline that no longer relates to it.
          Assertions.assertEquals(UPDATED_TEXT, documentManager.getLastCommittedText(document).toString())
          Assertions.assertTrue(documentManager.isCommitted(document))
        }
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(timeline)
    }
  }

  /**
   * A forked baseline belongs to one exclusive version, so a commit in one timeline must not commit another one.
   *
   * Note that `doForkTimeline` derives the forked version from the current main version. Two forks taken with no write
   * action between them are therefore one and the same version, so the test separates them with a write action.
   *
   * ```
   * writeAction { document.setText(UPDATED_TEXT) }
   * first = forkTimeline()
   * writeAction { }                       // so the next fork lands on another version
   * second = forkTimeline()
   * withTimeline(first) { commitDocument(document); assert isCommitted(document) }
   * withTimeline(second) {
   *   assert !isCommitted(document)
   *   assert lastCommittedText == BASE_TEXT
   * }
   * ```
   */
  @Test
  fun `two forked timelines do not observe each other`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    // `doForkTimeline` derives the forked version from the current main version, so two forks taken with no write action
    // between them are one and the same version. Separate them with a write action to get two distinct timelines.
    val psiFile = writeCommandAction(project, "") {
      val file = currentPsiFile(document)
      document.setText(UPDATED_TEXT)
      Assertions.assertFalse(documentManager.isCommitted(document), "The edit must leave the document uncommitted")
      file
    }
    val first = PsiVersioningService.forkTimeline()
    writeCommandAction(project, "") {
      // an unrelated write action, so the next fork lands on another version
    }
    val second = PsiVersioningService.forkTimeline()
    try {
      withContext(Dispatchers.UiWithModelAccess) {
        PsiVersioningService.executeWithTimeline(first) {
          documentManager.commitDocument(document)
          Assertions.assertTrue(documentManager.isCommitted(document))
          Assertions.assertEquals(UPDATED_TEXT, psiFile.text)
        }
        PsiVersioningService.executeWithTimeline(second) {
          Assertions.assertFalse(documentManager.isCommitted(document),
                                 "A commit in one forked timeline must not commit another one")
          Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString())
          Assertions.assertEquals(BASE_TEXT, psiFile.text)
        }
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(second)
      PsiVersioningService.forgetForkedTimeline(first)
    }
  }

  /**
   * The answer to "does this document wait for a commit?" belongs to one document, not to the whole timeline. A single
   * flag for every document reported one answer for all of them.
   *
   * ```
   * writeAction { first.setText(...); second.setText(...) }
   * allowIsolatedCommits(first) {
   *   commitDocument(first)
   *   assert isCommitted(first)
   *   assert !isCommitted(second)          // the commit of `first` must not cover `second`
   *   commitDocument(second)
   *   assert the PSI of `second` matches its document
   * }
   * ```
   */
  @Test
  fun `a lightweight commit of one document leaves the other one uncommitted`() = runVersionedTest {
    val document = editor.document
    val otherDocument = otherEditor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        // The platform commits a change at once when the document has no cached PSI. A late PSI reload can drop that PSI.
        currentPsiFile(otherDocument)
        document.setText(UPDATED_TEXT)
        otherDocument.setText("class Other { void added() {} }")
      }
      // The API asks a block to use one document. This test needs both documents on one timeline, because the
      // invariant is that the pending flag belongs to a document and not to the timeline.
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        Assertions.assertTrue(documentManager.isCommitted(document))
        Assertions.assertFalse(documentManager.isCommitted(otherDocument),
                               "A commit of one document must not mark another document committed")
        documentManager.commitDocument(otherDocument)
        Assertions.assertEquals(otherDocument.immutableCharSequence.toString(), currentPsiFile(otherDocument).text)
      }
    }
  }

  /**
   * Both `performWhenAllCommitted` methods need the main timeline queue of uncommitted documents, and they schedule a
   * commit that publishes to the main timeline. A versioned computation must not use either.
   *
   * ```
   * allowIsolatedCommits(document) {
   *   assert performWhenAllCommitted throws IncorrectOperationException
   *   assert performLaterWhenAllCommitted throws IncorrectOperationException
   * }
   * freezePsiVersion {
   *   assert performWhenAllCommitted throws IncorrectOperationException
   * }
   * ```
   */
  @Test
  fun `performWhenAllCommitted is prohibited in a versioned environment`() = runVersionedTest {
    withContext(Dispatchers.UiWithModelAccess) {
      val document = editor.document
      val documentManager = PsiDocumentManager.getInstance(project)
      documentManager.allowIsolatedCommits(document) {
        Assertions.assertThrows(IncorrectOperationException::class.java) {
          documentManager.performWhenAllCommitted { }
        }
        Assertions.assertThrows(IncorrectOperationException::class.java) {
          documentManager.performLaterWhenAllCommitted { }
        }
      }
      PsiVersioningService.freezePsiVersion {
        Assertions.assertThrows(IncorrectOperationException::class.java) {
          documentManager.performWhenAllCommitted { }
        }
      }
    }
  }

  /**
   * A publish must end the isolated timeline of the document.
   *
   * The forked version stays frozen as long as the timeline lives, and a frozen version holds the cleanup barrier of
   * the whole application. So a publish that keeps the timeline retains every version after it.
   *
   * ```
   * allowIsolatedCommits(document) { commitDocument(document) }
   * assert one more forked version is frozen      // the timeline outlives the block
   * writeAction { commitDocument(document) }      // a publish
   * assert the frozen forked versions are back to the initial set
   * ```
   */
  @Test
  fun `a publish releases the isolated timeline of the document`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val before = frozenForkedVersions()

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      val isolatedText = documentManager.allowIsolatedCommits(document) {
        ThreadingAssertions.assertNoReadAccess()
        documentManager.commitDocument(document)
        currentPsiFile(document).text
      }
      Assertions.assertEquals(UPDATED_TEXT, isolatedText, "An isolated commit must produce the PSI of the updated document")
    }

    Assertions.assertEquals(before.size + 1, frozenForkedVersions().size,
                            "The isolated timeline must outlive the block, so the next call reuses it")

    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }

    Assertions.assertEquals(before, frozenForkedVersions(),
                            "A publish must release the isolated timeline of the document")
  }

  /**
   * A block that commits nothing must end the isolated timeline of the document.
   *
   * The document has no pending change here, so no lightweight commit records a forked baseline. A later call reads the
   * published text anyway, so the fork buys nothing. It only holds the cleanup barrier of the whole application.
   *
   * ```
   * // the document has no pending change
   * allowIsolatedCommits(document) { }
   * assert the frozen forked versions are back to the initial set
   * ```
   */
  @Test
  fun `a block that commits nothing releases the isolated timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val before = frozenForkedVersions()

    withContext(Dispatchers.UiWithModelAccess) {
      val isolatedText = documentManager.allowIsolatedCommits(document) {
        ThreadingAssertions.assertNoReadAccess()
        Assertions.assertTrue(documentManager.isCommitted(document), "The document must wait for no commit here")
        currentPsiFile(document).text
      }
      Assertions.assertEquals(BASE_TEXT, isolatedText)
    }

    Assertions.assertEquals(before, frozenForkedVersions(),
                            "A block that records no forked baseline must release its isolated timeline")
  }

  /**
   * A second call for the same document must reuse the timeline of the first one, so it reparses from its own last
   * commit instead of the published text.
   *
   * ```
   * document.setText(T1)
   * allowIsolatedCommits(document) { commitDocument(document) }    // the isolated PSI matches T1
   * document.setText(T2); writeAction { }                          // the main counter moves, nothing is published
   * allowIsolatedCommits(document) {
   *   assert lastCommittedText == T1                               // not the published text
   *   commitDocument(document)                                     // the isolated PSI matches T2
   * }
   * assert the main timeline still sees the base text
   * ```
   */
  @Test
  fun `a second isolated commit reuses the timeline of its document`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val firstText = UPDATED_TEXT
    val secondText = UPDATED_TEXT.replace("int updated = 1;", "int updated = 1;\n      int second = 2;")

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(firstText)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        Assertions.assertEquals(firstText, currentPsiFile(document).text)
      }

      // The main timeline advances, and neither write action commits the document.
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(secondText)
      }
      WriteCommandAction.runWriteCommandAction(project) {
        // an unrelated write action, so the version counter moves again
      }

      documentManager.allowIsolatedCommits(document) {
        Assertions.assertEquals(firstText, documentManager.getLastCommittedText(document).toString(),
                                "A second call must reuse the timeline, so it reparses from its own last commit")
        documentManager.commitDocument(document)
        Assertions.assertEquals(secondText, currentPsiFile(document).text)
      }
    }

    Assertions.assertFalse(documentManager.isCommitted(document), "An isolated commit must not publish the document")
    Assertions.assertEquals(BASE_TEXT, documentManager.getLastCommittedText(document).toString())
    Assertions.assertEquals(BASE_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * AI-generated test
   *
   * A caller that already holds a lock gets no isolated timeline. The version of the lock is the one the computation
   * uses, and a fork would install a version that conflicts with it.
   *
   * ```
   * readAction { assert allowIsolatedCommits throws }
   * assert no forked version was frozen
   * ```
   */
  @Test
  fun `an isolated commit under a lock runs the action directly`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    readAction {
      assertThrows<IllegalStateException> {
        documentManager.allowIsolatedCommits(document) { }
      }
    }
  }

  /**
   * Each document has its own isolated timeline, so a nested call for another document would run that document on a
   * timeline that does not belong to it.
   *
   * ```
   * allowIsolatedCommits(document) {
   *   allowIsolatedCommits(otherDocument) { }    // reports an error
   * }
   * ```
   */
  @Test
  fun `a nested isolated commit of another document reports an error`() = runVersionedTest {
    val document = editor.document
    val otherDocument = otherEditor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val messages = mutableListOf<String>()

    withContext(Dispatchers.UiWithModelAccess) {
      LoggedErrorProcessor.executeWith<Throwable>(object : LoggedErrorProcessor() {
        override fun processError(category: String, message: String, details: Array<String>, t: Throwable?): Set<Action> {
          messages.add(message)
          return Action.NONE
        }
      }) {
        documentManager.allowIsolatedCommits(document) {
          documentManager.allowIsolatedCommits(otherDocument) { }
        }
      }
    }

    Assertions.assertEquals(1, messages.size, "A nested call for another document must report one error: $messages")
    Assertions.assertTrue(messages.single().contains("has no isolated timeline"), messages.single())
  }

  /**
   * The central invariant of a lightweight commit: the baseline that the fork records is the text that its committed PSI matches.
   *
   * ```
   * document.setText(T1);
   * allowIsolatedCommits {
   *   assert getLastCommittedText == psiFile.text
   *   commitDocument()
   * }
   *
   * document.setText(T2);
   * allowIsolatedCommits {
   *   assert getLastCommittedText == psiFile.text
   *   commitDocument()
   * }
   * ```
   */
  @Test
  fun `a lightweight commit records the text that its psi matches`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val secondText = UPDATED_TEXT.replace("int updated = 1;", "int updated = 1;\n      int second = 2;")

    withContext(Dispatchers.UiWithModelAccess) {
      for (text in listOf(UPDATED_TEXT, secondText)) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(text)
        }
        documentManager.allowIsolatedCommits(document) {
          documentManager.commitDocument(document)
          Assertions.assertEquals(
            currentPsiFile(document).text,
            documentManager.getLastCommittedText(document).toString(),
            "the fork must record the text that its PSI matches",
          )
        }
      }
    }
  }

  /**
   * AI-generated test.
   *
   * `lightweight commit does not publish document commit side effects` covers the after-events of a PSI change.
   * This test covers the before-events, which `DiffLog` suppresses on its own condition.
   *
   * The two halves of one event pair must agree. A before-event without its after-event leaves each listener that
   * tracks a change in progress in a broken state.
   */
  @Test
  fun `a lightweight commit fires no before-change psi events`(@TestDisposable disposable: Disposable) = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val beforeEvents = AtomicInteger()
    val afterEvents = AtomicInteger()
    val listener = object : PsiTreeChangeAdapter() {
      override fun beforeChildAddition(event: PsiTreeChangeEvent) {
        beforeEvents.incrementAndGet()
      }

      override fun beforeChildRemoval(event: PsiTreeChangeEvent) {
        beforeEvents.incrementAndGet()
      }

      override fun beforeChildReplacement(event: PsiTreeChangeEvent) {
        beforeEvents.incrementAndGet()
      }

      override fun beforeChildrenChange(event: PsiTreeChangeEvent) {
        beforeEvents.incrementAndGet()
      }

      override fun beforePropertyChange(event: PsiTreeChangeEvent) {
        beforeEvents.incrementAndGet()
      }

      override fun childAdded(event: PsiTreeChangeEvent) {
        afterEvents.incrementAndGet()
      }

      override fun childRemoved(event: PsiTreeChangeEvent) {
        afterEvents.incrementAndGet()
      }

      override fun childReplaced(event: PsiTreeChangeEvent) {
        afterEvents.incrementAndGet()
      }

      override fun childrenChanged(event: PsiTreeChangeEvent) {
        afterEvents.incrementAndGet()
      }

      override fun propertyChanged(event: PsiTreeChangeEvent) {
        afterEvents.incrementAndGet()
      }
    }
    PsiManager.getInstance(project).addPsiTreeChangeListener(listener, disposable)

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
      }
    }

    Assertions.assertEquals(0, beforeEvents.get(), "a lightweight commit must fire no before-change PSI event")
    Assertions.assertEquals(0, afterEvents.get(), "a lightweight commit must fire no PSI change event")
  }

  /**
   * A lightweight commit must not clear the stubbed spine of the main timeline.
   *
   * The PSI of the main timeline can use a `SpineRef`. Such a reference finds its AST node through the cached spine of the file.
   * A lightweight commit skips `switchToStrongRefs` and `clearStub`, so the main PSI keeps its `SpineRef`s.
   * If the commit also cleared the shared spine, the next normal commit rebuilt it inside `switchToStrongRefs`.
   * A stub factory that reads PSI in `shouldCreateStub` then recursed into the spine and got `StackOverflowPreventedException`.
   *
   * ```
   * mainSpine = fileElement.stubbedSpine
   * document.setText(UPDATED_TEXT)
   * allowIsolatedCommits(document) {
   *   commitDocument(document)
   *   assert the forked spine is another one, and it has the stub of the added method
   * }
   * assert fileElement.stubbedSpine is still mainSpine
   * ```
   */
  @Test
  fun `a lightweight commit keeps the stubbed spine of the main timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)

    val fileElement = readAction { (currentPsiFile(document) as PsiFileImpl).treeElement } ?: error("The file must have an AST")
    val mainSpine = readAction { fileElement.stubbedSpine }
    val mainStubCount = mainSpine.stubCount

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        Assertions.assertSame(fileElement, (currentPsiFile(document) as PsiFileImpl).treeElement,
                              "A lightweight commit must reparse the AST of the main timeline, not replace it")
        val forkedSpine = fileElement.stubbedSpine
        Assertions.assertNotSame(mainSpine, forkedSpine, "The fork must compute the spine of its own AST")
        Assertions.assertTrue(forkedSpine.stubCount > mainStubCount,
                              "The forked spine must have the stub of the added method")
      }
    }

    readAction {
      Assertions.assertSame(mainSpine, fileElement.stubbedSpine,
                            "A lightweight commit must not clear or replace the stubbed spine of the main timeline")
      Assertions.assertEquals(mainStubCount, fileElement.stubbedSpine.stubCount)
    }
  }

  /**
   * A lightweight commit on EDT must not deadlock with a commit of the main timeline that transfers its write action to EDT.
   *
   * A commit in a background write action holds the PSI lock of the file in `DiffLog.doActualPsiChange`.
   * Then `PsiManagerImpl.fireEvent` transfers the write action to EDT for a plain tree change preprocessor and waits for EDT.
   * When the lightweight commit on EDT waits for the same PSI lock, `PsiLock` dispatches urgent events on EDT.
   * So EDT runs the transferred write action, and both commits finish.
   *
   * ```
   * document.setText(UPDATED_TEXT)
   * background: backgroundWriteAction { commitDocument(document) }
   *   the first PSI event holds the PSI lock of the file and lets EDT continue
   *   it waits until EDT queues on the PSI lock or finishes the lightweight commit
   *   fireEvent transfers the write action to EDT
   * EDT: allowIsolatedCommits(document) { commitDocument(document) }
   *   PsiLock dispatches urgent events on EDT while it waits, so the transferred write action runs
   * ```
   */
  @Test
  fun `a lightweight commit does not deadlock with a commit that transfers its write action to EDT`(@TestDisposable disposable: Disposable) = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val psiLock = readAction {
      (currentPsiFile(document).viewProvider as AbstractFileViewProvider).filePsiLock
    }

    val backgroundCommitHoldsPsiLock = CompletableDeferred<Unit>()
    val lightweightCommitFinished = AtomicBoolean()
    val transferredPreprocessorRanOnEdt = AtomicBoolean()
    val firstEventUnderPsiLock = AtomicBoolean(true)

    // `fireEvent` transfers the write action to EDT for a preprocessor that is not backgroundable.
    psiManager.addTreeChangePreprocessor(PsiTreeChangePreprocessor {
      if (EDT.isCurrentThreadEdt() && backgroundCommitHoldsPsiLock.isCompleted) {
        transferredPreprocessorRanOnEdt.set(true)
      }
    }, disposable)
    psiManager.addTreeChangePreprocessorBackgroundable(PsiTreeChangePreprocessor {
      if (EDT.isCurrentThreadEdt() || !psiLock.lockForTests.isHeldByCurrentThread || !firstEventUnderPsiLock.compareAndSet(true, false)) {
        return@PsiTreeChangePreprocessor
      }
      backgroundCommitHoldsPsiLock.complete(Unit)
      val deadline = System.nanoTime() + DEFAULT_TEST_TIMEOUT.inWholeNanoseconds / 2
      while (!psiLock.lockForTests.hasQueuedThreads() && !lightweightCommitFinished.get()) {
        check(System.nanoTime() < deadline) { "The lightweight commit on EDT did not reach the PSI lock in time" }
        Thread.sleep(1)
      }
    }, disposable)

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
    }

    val backgroundCommitFailure = coroutineScope {
      val backgroundCommit = async(Dispatchers.Default) {
        runCatching {
          backgroundWriteAction {
            documentManager.commitDocument(document)
          }
        }.exceptionOrNull()
      }
      backgroundCommitHoldsPsiLock.await()
      val lightweightText = withContext(Dispatchers.UiWithModelAccess) {
        documentManager.allowIsolatedCommits(document) {
          documentManager.commitDocument(document)
          currentPsiFile(document).text
        }
      }
      lightweightCommitFinished.set(true)
      Assertions.assertEquals(UPDATED_TEXT, lightweightText, "The lightweight commit must produce the PSI of the updated document")
      backgroundCommit.await()
    }

    Assertions.assertNull(backgroundCommitFailure, "The background commit must succeed: $backgroundCommitFailure")
    Assertions.assertTrue(transferredPreprocessorRanOnEdt.get(), "The background commit must transfer its write action to EDT")
    Assertions.assertTrue(documentManager.isCommitted(document))
    Assertions.assertEquals(UPDATED_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * A forked timeline must reject a switch to spine refs before it takes the PSI lock of the file.
   * A commit of the main timeline can hold this lock and wait for EDT.
   *
   * A wait for the lock ends with the same exception after the release.
   * So the test also asserts that the other thread still holds the lock when EDT gets the exception.
   */
  @Test
  fun `a forked timeline rejects spine refs while another thread holds the PSI lock`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val psiFile = readAction { currentPsiFile(document) as PsiFileImpl }
    // The strong reference keeps the AST, so the isolated commit does not load it under the PSI lock.
    val fileElement = readAction { psiFile.calcTreeElement() }
    val psiLock = (psiFile.viewProvider as AbstractFileViewProvider).filePsiLock

    val psiLockHeld = CompletableDeferred<Unit>()
    val spineReadFinished = CountDownLatch(1)
    coroutineScope {
      val releasedAfterSpineRead = async(Dispatchers.IO) {
        psiLock.lock().use {
          psiLockHeld.complete(Unit)
          spineReadFinished.await(DEFAULT_TEST_TIMEOUT.inWholeMilliseconds / 2, TimeUnit.MILLISECONDS)
        }
      }
      psiLockHeld.await()
      try {
        withContext(Dispatchers.UiWithModelAccess) {
          documentManager.allowIsolatedCommits(document) {
            val failure = assertThrows<IllegalStateException> { psiFile.stubbedSpine }
            Assertions.assertEquals("It is not allowed to switch to spine refs inside isolated commit", failure.message)
          }
        }
      }
      finally {
        spineReadFinished.countDown()
      }
      Assertions.assertTrue(releasedAfterSpineRead.await(), "The forked timeline must not wait for the PSI lock")
    }
    Reference.reachabilityFence(fileElement)
  }

  /**
   * An async commit that a forked timeline requests must start on the main timeline.
   * The commit task reads the last committed text when it is created, and later it reparses the PSI of the main timeline.
   * In a forked timeline, the last committed text is the forked baseline, so it did not match the main PSI.
   * The commit failed with "Last committed text length: N, old file node length: M".
   * A live template that ends in lock-free typing requests such a commit at the end of its bulk update.
   *
   * ```
   * document.setText(UPDATED_TEXT)               // the main timeline has BASE_TEXT as the last committed text
   * allowIsolatedCommits(document) {
   *   commitDocument(document)                   // the forked baseline is UPDATED_TEXT
   *   bulkUpdateStarting(document)
   *   bulkUpdateFinished(document)               // requests an async commit
   *   assert the commit processor got no request
   * }
   * wait until the commit processor gets the request
   * assert the request came from the main timeline, and the last committed text was BASE_TEXT
   * ```
   */
  @Test
  fun `an async commit requested in a forked timeline starts on the main timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase
    // Each entry is the timeline of a request and the last committed text when the commit task would read it.
    val requests = CopyOnWriteArrayList<Pair<Boolean, String>>()
    val processorField = PsiDocumentManagerBase::class.java.getDeclaredField("myDocumentCommitProcessor")
    processorField.isAccessible = true
    val originalProcessor = processorField.get(documentManager) as DocumentCommitProcessor
    processorField.set(documentManager, object : DocumentCommitProcessor by originalProcessor {
      override fun commitAsynchronously(
        project: Project,
        documentManager: PsiDocumentManagerEx,
        document: Document,
        reason: Any,
        modality: ModalityState,
      ) {
        requests.add(InternalPsiVersioning.isInForkedTimeline() to documentManager.getLastCommittedText(document).toString())
      }
    })

    try {
      withContext(Dispatchers.UiWithModelAccess) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.setText(UPDATED_TEXT)
        }
        documentManager.allowIsolatedCommits(document) {
          documentManager.commitDocument(document)
          Assertions.assertEquals(UPDATED_TEXT, documentManager.getLastCommittedText(document).toString())
          // TODO: use DocumentUtil.executeInBulk when the lock-free typing relaxes the threading rules.
          //  A real bulk update needs the write-intent lock, so the test calls the listener methods directly.
          documentManager.bulkUpdateStarting(document)
          documentManager.bulkUpdateFinished(document)
          Assertions.assertEquals(emptyList<Pair<Boolean, String>>(), requests.toList(),
                                  "A forked timeline must not start an async commit")
        }
      }
      waitUntil({ "The async commit requested in the forked timeline did not start" }) {
        requests.isNotEmpty()
      }
      Assertions.assertEquals(listOf(false to BASE_TEXT), requests.toList(),
                              "The async commit must start on the main timeline with its last committed text")
    }
    finally {
      processorField.set(documentManager, originalProcessor)
    }

    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    Assertions.assertEquals(UPDATED_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * A lightweight commit must keep each stub-based PSI element bound to its own AST node in the forked timeline.
   * The PSI of a file can find its node through the stubbed spine of the file, by the index of the node.
   * An insertion before a stubbed node changes the index of that node in the forked spine only.
   *
   * ```
   * the main PSI finds its nodes through the stubbed spine
   * existing = the PSI of existing()
   * insert added() before existing()
   * allowIsolatedCommits(document) {
   *   commitDocument(document)
   *   assert existing.node.psi === existing, and existing has the range of existing()
   * }
   * assert the main timeline keeps the same binding, also after a real commit
   * ```
   */
  @Test
  fun `a lightweight commit keeps each stub-based PSI element bound to its node in the forked timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val existing = readAction {
      val file = currentPsiFile(document) as PsiFileImpl
      file.stubbedSpine
      Assertions.assertTrue(usesSpineRefs(file), "The precondition: the PSI of the file must find its nodes through the stubbed spine")
      methodAt(file, "existing")
    }

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        val file = currentPsiFile(document)
        Assertions.assertSame(existing, methodAt(file, "existing"), "The lightweight commit must keep the PSI of existing()")
        Assertions.assertSame(existing, existing.node.psi, "In the fork, the PSI of existing() must find its own node")
        Assertions.assertEquals(methodRange(file.text, "existing"), existing.textRange)
      }
    }

    readAction {
      Assertions.assertSame(existing, existing.node.psi)
      Assertions.assertEquals(methodRange(BASE_TEXT, "existing"), existing.textRange)
    }
    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    readAction {
      val file = currentPsiFile(document)
      Assertions.assertSame(existing, methodAt(file, "existing"))
      Assertions.assertSame(existing, existing.node.psi)
      Assertions.assertEquals(methodRange(file.text, "existing"), existing.textRange)
    }
  }

  /**
   * A forked timeline that reads the stubbed spine must not change how the PSI of the main timeline finds its nodes.
   * The timelines share the spine references of a file, but the forked spine has other indices.
   * In a versioned environment, `PsiFileImpl.getStubbedSpine` reads the spine through the AST.
   * A stub index query or a new smart pointer can call it.
   *
   * ```
   * the main PSI is bound directly to its nodes
   * existing = the PSI of existing()
   * insert added() before existing()
   * allowIsolatedCommits(document) {
   *   commitDocument(document)
   *   psiFile.getStubbedSpine()
   * }
   * assert existing.node.psi === existing in the main timeline
   * a real commit succeeds, and existing is still bound to its node
   * ```
   */
  @Test
  fun `a forked timeline that reads the stubbed spine keeps the PSI of the main timeline bound to its nodes`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val existing = readAction {
      val file = currentPsiFile(document) as PsiFileImpl
      Assertions.assertFalse(usesSpineRefs(file), "The precondition: the PSI of the file must be bound directly to its nodes")
      methodAt(file, "existing")
    }

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        assertThrows<IllegalStateException> {
          (currentPsiFile(document) as PsiFileImpl).stubbedSpine
        }
      }
    }

    readAction {
      Assertions.assertSame(existing, existing.node.psi, "The forked spine read must not change how the main PSI finds its node")
      Assertions.assertEquals(methodRange(BASE_TEXT, "existing"), existing.textRange)
    }
    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    readAction {
      Assertions.assertSame(existing, methodAt(currentPsiFile(document), "existing"))
      Assertions.assertSame(existing, existing.node.psi)
    }
  }

  /**
   * A main reader that switches the file to spine refs during a fork must not move the binding of the fork.
   * The main version V reaches the forked version V + 1.
   * If the fork saw the `SpineRef` of the main timeline, the ref would resolve through the forked spine.
   * The index of existing() points at added() there.
   *
   * ```
   * the main PSI is bound directly to its nodes
   * insert added() before existing()
   * allowIsolatedCommits {
   *   commitDocument(document)
   *   other thread: runReadAction { file.getStubbedSpine() }   // switchToSpineRefs at the main version
   *   assert existing.node.psi === existing
   * }
   * ```
   */
  @Test
  fun `a main reader that switches to spine refs during a fork keeps the binding of the fork`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val existing = readAction {
      PsiTreeUtil.findChildrenOfType(currentPsiFile(document), PsiMethod::class.java).single { it.name == "existing" }
    }
    val documentManager = PsiDocumentManager.getInstance(project)
    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        Assertions.assertSame(existing, existing.node.psi, "The precondition: the fork binds existing() to its node")
        val file = documentManager.getCachedPsiFile(document) as PsiFileImpl
        var mainReaderFailure: Throwable? = null
        val mainReader = Thread {
          try {
            ApplicationManager.getApplication().runReadAction { file.stubbedSpine }
          }
          catch (e: Throwable) {
            mainReaderFailure = e
          }
        }
        mainReader.start()
        mainReader.join(TimeUnit.SECONDS.toMillis(30))
        Assertions.assertFalse(mainReader.isAlive, "The main reader must finish")
        Assertions.assertNull(mainReaderFailure, "The main reader must succeed")
        Assertions.assertSame(existing, existing.node.psi,
                              "In the fork, existing() must keep its own node after a main reader switched to spine refs")
      }
    }
  }

  /**
   * An isolated commit must not change how the PSI of the main timeline finds its nodes.
   * A PSI element that is bound directly to its node has no green stub, so the green stub shows such a change.
   *
   * ```
   * attach the stub tree to the file, so that the main PSI finds its nodes through the stubbed spine
   * stub = existing.greenStub
   * insert added() before existing()
   * allowIsolatedCommits(document) { commitDocument(document) }
   * assert existing.greenStub === stub in the main timeline
   * ```
   */
  @Test
  fun `an isolated commit keeps the spine refs and the green stubs of the main timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val (existing, stub) = readAction {
      val file = currentPsiFile(document) as PsiFileImpl
      file.calcStubTree()
      Assertions.assertTrue(usesSpineRefs(file), "The precondition: the PSI of the file must find its nodes through the stubbed spine")
      val existing = methodAt(file, "existing") as StubBasedPsiElementBase<*>
      existing to existing.greenStub
    }
    Assertions.assertNotNull(stub, "The precondition: existing() must have a green stub")

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        Assertions.assertSame(existing, existing.node.psi, "In the fork, the PSI of existing() must find its own node")
      }
    }

    readAction {
      Assertions.assertTrue(usesSpineRefs(currentPsiFile(document) as PsiFileImpl))
      Assertions.assertSame(stub, existing.greenStub, "The isolated commit must keep the green stub of the main PSI")
      Assertions.assertSame(existing, existing.node.psi)
      Assertions.assertEquals(methodRange(BASE_TEXT, "existing"), existing.textRange)
    }
  }

  /**
   * The GC can collect the AST of a file while a client holds the PSI of the file.
   * An isolated commit must then bind this PSI to the same AST that the forked file uses.
   *
   * ```
   * the main PSI finds its nodes through the stubbed spine
   * existing = the PSI of existing()
   * insert added() before existing()
   * collect the AST of the file
   * allowIsolatedCommits(document) {
   *   commitDocument(document)
   *   assert existing is the PSI of existing() in the forked file, and its node is in the tree of this file
   * }
   * assert existing is bound to its node in the main timeline
   * ```
   */
  @Test
  fun `an isolated commit binds the live PSI after the GC collects the AST`() = runVersionedTest(timeout = 90.seconds) {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val file = readAction { currentPsiFile(document) as PsiFileImpl }
    val existing = readAction {
      file.stubbedSpine
      Assertions.assertTrue(usesSpineRefs(file), "The precondition: the PSI of the file must find its nodes through the stubbed spine")
      methodAt(file, "existing")
    }
    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
    }
    trackAst(file).ensureCollected()

    withContext(Dispatchers.UiWithModelAccess) {
      Assertions.assertFalse(file.isContentsLoaded, "The precondition: the file must have no AST")
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        val forkedFile = currentPsiFile(document) as PsiFileImpl
        Assertions.assertSame(existing, methodAt(forkedFile, "existing"), "The isolated commit must keep the PSI of existing()")
        Assertions.assertSame(existing, existing.node.psi, "In the fork, the PSI of existing() must find its own node")
        Assertions.assertTrue(containsNode(forkedFile.treeElement!!, existing.node), "The node must be in the tree of the forked file")
        Assertions.assertEquals(methodRange(forkedFile.text, "existing"), existing.textRange)
      }
    }

    readAction {
      Assertions.assertSame(existing, methodAt(file, "existing"))
      Assertions.assertSame(existing, existing.node.psi)
      Assertions.assertEquals(methodRange(BASE_TEXT, "existing"), existing.textRange)
    }
  }

  /**
   * A fork drops the stubs, so the stub PSI of a file with no AST would have no node.
   *
   * ```
   * collect the AST of the file
   * existing = the stub PSI of existing()
   * assert allowIsolatedCommits(document) throws IllegalStateException
   * ```
   */
  @Test
  fun `an isolated commit is not allowed for a stub-only file`() = runVersionedTest(timeout = 90.seconds) {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val file = readAction { currentPsiFile(document) as PsiFileImpl }
    // the index serves the stubs of a saved file
    edtWriteAction { FileDocumentManager.getInstance().saveDocument(document) }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    trackAst(file).ensureCollected()
    val existing = readAction {
      Assertions.assertNotNull(file.stubTree, "The precondition: the file must have a stub tree")
      (file as PsiJavaFile).classes.single().methods.single()
    }
    Assertions.assertFalse(file.isContentsLoaded, "The precondition: the file must have no AST")

    withContext(Dispatchers.UiWithModelAccess) {
      val exception = assertThrows<IllegalStateException> {
        documentManager.allowIsolatedCommits(document) {}
      }
      Assertions.assertTrue(exception.message!!.contains("Cannot initiate isolated timeline for stub-only file"),
                            "Unexpected failure: $exception")
    }
    Reference.reachabilityFence(existing)
  }

  /**
   * Returns a watcher of the AST of [file].
   * This function does not suspend, so no coroutine frame keeps the AST after it returns.
   */
  private fun trackAst(file: PsiFileImpl): GCWatcher = runReadActionBlocking { GCWatcher.tracking(file.node) }

  /**
   * `commitAllDocuments` must fail in a forked timeline.
   * A forked timeline commits one document, and the queue of the uncommitted documents belongs to the main timeline.
   *
   * ```
   * document.setText(UPDATED_TEXT)
   * allowIsolatedCommits(document) {
   *   assert commitAllDocuments() throws IllegalStateException
   * }
   * assert the document is not committed
   * ```
   */
  @Test
  fun `commitAllDocuments fails in a forked timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        val exception = assertThrows<IllegalStateException> {
          documentManager.commitAllDocuments()
        }
        // The lock prohibition in `allowIsolatedCommits` also throws an `IllegalStateException`, so the type alone is not sufficient.
        Assertions.assertTrue(exception.message!!.contains("only commit one document inside isolated timeline"),
                              "Unexpected failure: $exception")
      }
    }
    Assertions.assertFalse(documentManager.isCommitted(document), "The failed call must not publish the document")
    Assertions.assertEquals(BASE_TEXT, readAction { currentPsiFile(document).text })
  }

  /**
   * Returns the method whose name is [name] in [file]. The lookup goes up from the name leaf.
   * It does not read the name of a method, because a stale spine reference can give a wrong name.
   */
  private fun methodAt(file: PsiFile, name: String): PsiMethod {
    val offset = file.text.indexOf("void $name(")
    require(offset >= 0) { "No method '$name' in: ${file.text}" }
    val leaf = file.findElementAt(offset + "void ".length)
    return PsiTreeUtil.getParentOfType(leaf, PsiMethod::class.java) ?: error("No method at the offset $offset")
  }

  /**
   * Returns the range of the method [name] in [text], from `void` to the closing brace.
   */
  private fun methodRange(text: String, name: String): TextRange {
    val start = text.indexOf("void $name(")
    require(start >= 0) { "No method '$name' in: $text" }
    return TextRange(start, text.indexOf('}', start) + 1)
  }

  /**
   * Returns whether the stub-based PSI of [file] finds its AST nodes through the stubbed spine.
   */
  private fun usesSpineRefs(file: PsiFileImpl): Boolean {
    val getTrees = PsiFileImpl::class.java.getDeclaredMethod("getTrees")
    getTrees.isAccessible = true
    val trees = getTrees.invoke(file)
    val useSpineRefs = trees.javaClass.getDeclaredMethod("useSpineRefs")
    useSpineRefs.isAccessible = true
    return useSpineRefs.invoke(trees) as Boolean
  }

  /**
   * A fork that creates stub-based PSI for a shared AST node must not break the PSI of this node on the main timeline.
   * The main timeline does not have to get the PSI instance of the fork.
   */
  @Test
  fun `a shared node has usable PSI on the main timeline after a fork creates stub-based PSI for it`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val paramListNode = addSecondMethodAndGetItsParameterListNode(document)
    Assertions.assertNull(readAction { cachedPsi(paramListNode) }, "The precondition: the node must have no PSI before the fork")

    val documentManager = PsiDocumentManager.getInstance(project)
    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("void existing() {") + "void existing() {".length, " int x; ")
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        val forkedFile = currentPsiFile(document) as PsiFileImpl
        Assertions.assertTrue(containsNode(forkedFile.treeElement!!, paramListNode), "The precondition: the fork must share the node")
        Assertions.assertTrue(paramListNode.psi.isValid)
      }
    }

    val result = readAction {
      runCatching {
        val psi = paramListNode.psi
        psi.isValid && psi.node === paramListNode
      }
    }
    Assertions.assertTrue(result.getOrNull() == true,
                          "The main timeline must get usable PSI for the shared node: ${result.exceptionOrNull()?.stackTraceToString()}")
  }

  /**
   * A frozen reader at an older version must get usable PSI for a node after a newer version created PSI for that node.
   */
  @Test
  fun `a frozen reader can use PSI that a newer version created`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val paramListNode = addSecondMethodAndGetItsParameterListNode(document)
    Assertions.assertNull(readAction { cachedPsi(paramListNode) }, "The precondition: the node must have no PSI")

    val frozen = CountDownLatch(1)
    val created = CountDownLatch(1)
    var frozenResult: Result<Boolean>? = null
    val reader = Thread {
      frozenResult = runCatching {
        PsiVersioningService.freezePsiVersion {
          frozen.countDown()
          check(created.await(30, TimeUnit.SECONDS)) { "The main thread did not create the PSI" }
          paramListNode.psi.isValid
        }
      }
    }
    reader.start()
    Assertions.assertTrue(frozen.await(30, TimeUnit.SECONDS))

    writeCommandAction(project, "") { }  // moves the published version on
    readAction { paramListNode.psi }
    created.countDown()
    reader.join(TimeUnit.SECONDS.toMillis(30))

    Assertions.assertTrue(frozenResult?.getOrNull() == true,
                          "The frozen reader must use the cached PSI: ${frozenResult?.exceptionOrNull()?.stackTraceToString()}")
  }

  /**
   * An isolated commit must not instantiate PSI for stubbed nodes that have no cached PSI on the main timeline.
   */
  @Test
  fun `an isolated commit creates no PSI for the stubbed nodes of the main timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val paramListNode = addSecondMethodAndGetItsParameterListNode(document)
    try {
      val before = readAction { stubbedNodesWithPsi(document) }
      Assertions.assertTrue(before.first < before.second, "The precondition: some stubbed nodes must have no PSI: $before")

      val documentManager = PsiDocumentManager.getInstance(project)
      withContext(Dispatchers.UiWithModelAccess) {
        WriteCommandAction.runWriteCommandAction(project) {
          document.insertString(document.text.indexOf("void existing() {") + "void existing() {".length, " ")
        }
        documentManager.allowIsolatedCommits(document) {
          documentManager.commitDocument(document)
        }
      }

      val after = readAction { stubbedNodesWithPsi(document) }
      Assertions.assertEquals(before, after, "An isolated commit must not create PSI on the main timeline (nodes with PSI, all nodes)")
    }
    finally {
      Reference.reachabilityFence(paramListNode)
    }
  }

  /**
   * Inserts `second(int p)` on the main timeline and returns its parameter list node.
   * The commit events create the PSI of the method, but not the PSI of its parameter list.
   */
  private suspend fun addSecondMethodAndGetItsParameterListNode(document: Document): ASTNode {
    writeCommandAction(project, "") {
      document.insertString(document.text.lastIndexOf('}'), SECOND_METHOD)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
    return readAction {
      val fileElement = (currentPsiFile(document) as PsiFileImpl).treeElement ?: error("The file must have an AST")
      val classNode = TreeUtil.findChildBackward(fileElement, JavaElementType.CLASS) ?: error("No class")
      val second = classNode.getChildren(null).last { it.elementType == JavaElementType.METHOD }
      second.findChildByType(JavaElementType.PARAMETER_LIST) ?: error("No parameter list")
    }
  }

  /**
   * Returns the count of stubbed nodes with cached PSI and the total count of stubbed nodes, without the file node.
   */
  private fun stubbedNodesWithPsi(document: Document): Pair<Int, Int> {
    val fileElement = (currentPsiFile(document) as PsiFileImpl).treeElement ?: error("The file must have an AST")
    val nodes = fileElement.stubbedSpine.spineNodes
    return nodes.drop(1).count { cachedPsi(it) != null } to nodes.size - 1
  }

  private fun cachedPsi(node: ASTNode): Any? {
    val method = CompositeElement::class.java.getDeclaredMethod("getCachedPsi")
    method.isAccessible = true
    return method.invoke(node)
  }

  private fun containsNode(root: ASTNode, target: ASTNode): Boolean {
    if (root === target) return true
    var child = root.firstChildNode
    while (child != null) {
      if (containsNode(child, target)) return true
      child = child.treeNext
    }
    return false
  }

  /**
   * The isolated timeline of a document must end when the document becomes weakly reachable.
   *
   * ```
   * allowIsolatedCommits(lightDocument) { commitDocument(lightDocument) }
   * assert one more forked version is frozen      // the timeline outlives the block
   * run the version cleanup                       // the document is alive, so the timeline stays
   * collect lightDocument
   * wait until the frozen forked versions are back to the initial set
   * ```
   */
  @Test
  fun `the isolated timeline of a collected document releases its forked version`() = runVersionedTest(timeout = 90.seconds) {
    val collector = ApplicationManager.getApplication().service<PsiVersioningGarbageCollector>()
    val before = frozenForkedVersions()

    val documentRef = withContext(Dispatchers.UiWithModelAccess) {
      commitLightDocumentInIsolatedTimeline()
    }
    Assertions.assertEquals(before.size + 1, frozenForkedVersions().size,
                            "The isolated timeline must outlive the block, so the next call reuses it")

    collector.cleanupNow()
    Assertions.assertEquals(before.size + 1, frozenForkedVersions().size,
                            "The cleanup must keep the isolated timeline of a live document")

    GCWatcher.fromClearedRef(documentRef).ensureCollected()

    waitUntil({ "The isolated timeline of a collected document must release its forked version: ${frozenForkedVersions()} != $before" },
              timeout = 60.seconds) {
      frozenForkedVersions() == before
    }
  }

  /**
   * A publish ends the isolated timeline, so it must also stop the liveness check of the timeline.
   *
   * ```
   * allowIsolatedCommits(document) { commitDocument(document) }
   * assert one more watch is active
   * writeAction { commitDocument(document) }       // the publish retires the timeline
   * assert the watch count is back to the start value
   * ```
   */
  @Test
  fun `a publish stops the liveness check of the isolated timeline`() = runVersionedTest {
    val watcher = IsolatedTimelineWatcher.getInstance(project) ?: error("The project must have the isolated timeline watcher")
    val documentManager = PsiDocumentManager.getInstance(project)
    val document = editor.document
    resetToBaseText(document)
    val before = watcher.activeWatchCount()

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.setText(UPDATED_TEXT)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
      }
    }
    Assertions.assertEquals(before + 1, watcher.activeWatchCount(), "A new isolated timeline must start a liveness check")

    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    Assertions.assertEquals(before, watcher.activeWatchCount(), "A publish must stop the liveness check of the isolated timeline")
  }

  /**
   * The cancellation of the project scope must end each watched timeline exactly once, also for a live document.
   * A watch that starts after the cancellation must end at once.
   * The test uses its own scope, so it does not close the shared project of the fixture.
   */
  @Test
  fun `the cancellation of the watcher scope ends each watched timeline`() = timeoutRunBlocking(context = Dispatchers.Default) {
    val scope = childScope("isolated timeline watcher")
    val watcher = IsolatedTimelineWatcher(scope)
    val firstDocument = DocumentImpl("first")
    val secondDocument = DocumentImpl("second")
    val firstEnds = AtomicInteger()
    val secondEnds = AtomicInteger()
    watcher.watch(firstDocument) { firstEnds.incrementAndGet() }
    watcher.watch(secondDocument) { secondEnds.incrementAndGet() }
    Assertions.assertEquals(2, watcher.activeWatchCount())

    scope.cancel()
    waitUntil({ "Each watch must end after the cancellation: ${firstEnds.get()}, ${secondEnds.get()}, ${watcher.activeWatchCount()}" }) {
      firstEnds.get() == 1 && secondEnds.get() == 1 && watcher.activeWatchCount() == 0
    }

    val lateEnds = AtomicInteger()
    watcher.watch(DocumentImpl("late")) { lateEnds.incrementAndGet() }
    Assertions.assertEquals(1, lateEnds.get(), "A watch after the cancellation must end at once")
    Assertions.assertEquals(0, watcher.activeWatchCount())

    Assertions.assertEquals(1, firstEnds.get(), "A watch must end only once")
    Assertions.assertEquals(1, secondEnds.get(), "A watch must end only once")
    // The documents stay strongly reachable until here, so only the cancellation can end their watches.
    Assertions.assertEquals("first", firstDocument.text)
    Assertions.assertEquals("second", secondDocument.text)
  }

  /**
   * A lightweight commit must move the smart pointer ranges of its forked timeline.
   * The committed range of a pointer is versioned, so in the fork it must match the forked PSI.
   * The main timeline keeps its committed range until a real commit.
   *
   * ```
   * pointer = a smart pointer to existing(), with the range R
   * insert added() before existing()          // R moves to R'
   * allowIsolatedCommits(document) {
   *   commitDocument(document)
   *   assert pointer.range == R' and pointer.psiRange == R'
   * }
   * assert pointer.range == R' and pointer.psiRange == R in the main timeline
   * ```
   */
  @Test
  fun `a lightweight commit moves the smart pointer ranges of its forked timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val pointer = readAction { SmartPointerManager.createPointer(methodAt(currentPsiFile(document), "existing")) }
    val baseRange = readAction { TextRange.create(pointer.range!!) }
    val movedRange = baseRange.shiftRight(ADDED_METHOD.length)

    val forkedRanges = withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        pointer.range?.let { TextRange.create(it) } to pointer.psiRange?.let { TextRange.create(it) }
      }
    }

    Assertions.assertEquals(movedRange to movedRange, forkedRanges,
                            "In the fork, the document range and the committed range must match the forked PSI")
    readAction {
      Assertions.assertEquals(movedRange, TextRange.create(pointer.range!!))
      Assertions.assertEquals(baseRange, TextRange.create(pointer.psiRange!!), "The main timeline must keep its committed range")
    }
  }

  /**
   * A range that a forked timeline computes must not reach the main timeline.
   * The tracker of a file caches the ranges after the uncommitted events, and it identifies the cache by the event count.
   * A forked timeline has another baseline, so the same count describes other events.
   *
   * ```
   * pointer = a smart pointer to existing(), with the range R
   * insert added() before existing()                   // event 1
   * allowIsolatedCommits(document) { commitDocument(document) }
   * insert a comment at the start                      // event 2
   * allowIsolatedCommits(document) { pointer.range }   // the fork applies event 2 only
   * assert pointer.range in the main timeline is R moved by both insertions
   * a real commit
   * assert pointer.psiRange is R moved by both insertions, and the pointer finds existing()
   * ```
   */
  @Test
  fun `a range that a forked timeline computes does not change the ranges of the main timeline`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val pointer = readAction { SmartPointerManager.createPointer(methodAt(currentPsiFile(document), "existing")) }
    val baseRange = readAction { TextRange.create(pointer.range!!) }
    val movedRange = baseRange.shiftRight(ADDED_METHOD.length + LEADING_COMMENT.length)

    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
      }
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(0, LEADING_COMMENT)
      }
      documentManager.allowIsolatedCommits(document) {
        pointer.range
      }
    }

    readAction {
      Assertions.assertEquals(movedRange, pointer.range?.let { TextRange.create(it) },
                              "The main timeline must apply its own events to its own committed range")
    }
    writeCommandAction(project, "") {
      documentManager.commitDocument(document)
    }
    readAction {
      Assertions.assertEquals(movedRange, pointer.psiRange?.let { TextRange.create(it) })
      Assertions.assertSame(methodAt(currentPsiFile(document), "existing"), pointer.element, "The pointer must survive the real commit")
    }
  }

  /**
   * A lightweight commit does not update a stub-backed smart pointer whose range was not queried beforehand.
   * Stub-backed smart pointers are not supported in versioned environments (IJPL-255856).
   */
  @Test
  fun `a lightweight commit does not update a stub-backed smart pointer whose range was not queried beforehand`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val pointer = readAction {
      val method = methodAt(currentPsiFile(document), "existing")
      SmartPointerManager.createPointer(method) as SmartPsiElementPointerImpl<PsiMethod>
    }

    val (forkedRange, forkedPsiRange, restoredName) = withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        pointer.cacheElement(null)
        Triple(
          pointer.range?.let(TextRange::create),
          pointer.psiRange?.let(TextRange::create),
          pointer.element?.name,
        )
      }
    }

    Assertions.assertNull(forkedRange, "A stub-backed smart pointer does not resolve its document range in a forked timeline")
    Assertions.assertNull(forkedPsiRange, "A lightweight commit does not switch a stub-backed smart pointer to an AST range")
    Assertions.assertNull(restoredName, "A stub-backed smart pointer does not restore its element in a forked timeline")
  }

  /**
   * A lightweight commit must keep a smart pointer's cached element and committed range consistent after reparse.
   */
  @Test
  fun `a lightweight commit keeps smart pointer cached element consistent with its committed range`() = runVersionedTest {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val pointer = readAction {
      val method = methodAt(currentPsiFile(document), "existing")
      val pointer = SmartPointerManager.createPointer(method) as SmartPsiElementPointerImpl<PsiMethod>
      Assertions.assertNotNull(pointer.range)
      Assertions.assertNotNull(pointer.element)
      pointer
    }

    val (elementBeforeClear, psiRange, elementAfterClear) = withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        val nameStart = document.text.indexOf("existing")
        // Delete the anchor identifier in one edit so its range marker is invalidated, then insert a new name so the method survives reparse.
        document.deleteString(nameStart, nameStart + "existing".length)
        document.insertString(nameStart, "renamed")
      }
      documentManager.allowIsolatedCommits(document) {
        documentManager.commitDocument(document)
        val beforeClear = pointer.element
        val range = pointer.psiRange?.let(TextRange::create)
        pointer.cacheElement(null)
        val afterClear = pointer.element
        Triple(beforeClear, range, afterClear)
      }
    }

    if (elementBeforeClear != null) {
      Assertions.assertNotNull(psiRange, "A pointer that returns a cached element must also have a non-null psiRange")
      Assertions.assertTrue(
        elementBeforeClear === elementAfterClear,
        "Clearing the element cache must not change the restored element (afterClear was ${if (elementAfterClear == null) "null" else "different"})",
      )
    }
    else {
      Assertions.assertNull(psiRange)
      Assertions.assertNull(elementAfterClear)
    }
  }

  /**
   * Creates a document that only the returned reference holds, and leaves an isolated timeline with a forked commit for it.
   *
   * This function does not suspend, so no coroutine frame keeps the document after it returns.
   */
  private fun commitLightDocumentInIsolatedTimeline(): Ref<Document> {
    val documentManager = PsiDocumentManager.getInstance(project)
    val document = runReadActionBlocking {
      val psiFile = PsiFileFactory.getInstance(project)
        .createFileFromText("Light.java", JavaFileType.INSTANCE, BASE_TEXT, LocalTimeCounter.currentTime(), true)
      documentManager.getDocument(psiFile) ?: error("A light PSI file with the event system enabled must have a document")
    }
    // The undo stack would hold the document strongly.
    UndoUtil.disableUndoFor(document)
    ApplicationManager.getApplication().runWriteAction {
      document.setText(UPDATED_TEXT)
    }
    documentManager.allowIsolatedCommits(document) {
      documentManager.commitDocument(document)
      Assertions.assertEquals(UPDATED_TEXT, currentPsiFile(document).text)
    }
    Assertions.assertFalse(documentManager.isCommitted(document), "An isolated commit must not publish the document")
    return Ref(document)
  }

  /**
   * Returns each frozen version that belongs to a forked timeline. A forked version is an odd one.
   */
  private fun frozenForkedVersions(): Set<Long> {
    return InternalPsiVersioning.PsiVersionRegistry.instance.getFrozenKeys().filterTo(mutableSetOf()) { it % 2 != 0L }
  }

  /**
   * The AST load of `prepareForIsolatedCommit` waits for the PSI lock on EDT.
   * A background commit holds the lock and transfers its write action to EDT.
   * `PsiLock` runs the transferred write action on EDT inside `freezePsiVersion`.
   * So the background commit publishes a new version between the preparation and the fork.
   * The isolated commit must then prepare the PSI again, because the first trees are older than the fork.
   */
  @Test
  fun `an isolated commit prepares the PSI again when a background commit publishes during the AST load`(@TestDisposable disposable: Disposable) = runVersionedTest(timeout = 90.seconds) {
    val document = editor.document
    resetToBaseText(document)
    val documentManager = PsiDocumentManager.getInstance(project)
    val psiManager = PsiManagerEx.getInstanceEx(project)
    val file = readAction { currentPsiFile(document) as PsiFileImpl }
    val psiLock = (file.viewProvider as AbstractFileViewProvider).filePsiLock
    val existing = readAction {
      file.stubbedSpine
      Assertions.assertTrue(usesSpineRefs(file), "The precondition: the PSI of the file must find its nodes through the stubbed spine")
      methodAt(file, "existing")
    }
    withContext(Dispatchers.UiWithModelAccess) {
      WriteCommandAction.runWriteCommandAction(project) {
        document.insertString(document.text.indexOf("  void existing"), ADDED_METHOD)
      }
    }
    val expectedText = document.text
    trackAst(file).ensureCollected()
    val edtThread = withContext(Dispatchers.UiWithModelAccess) { Thread.currentThread() }

    val backgroundCommitHoldsPsiLock = CompletableDeferred<Unit>()
    val lightweightCommitFinished = AtomicBoolean()
    val transferredPreprocessorRanOnEdt = AtomicBoolean()
    val firstEventUnderPsiLock = AtomicBoolean(true)
    val edtStackWhenQueued = Ref<Array<StackTraceElement>>()

    psiManager.addTreeChangePreprocessor(PsiTreeChangePreprocessor {
      if (EDT.isCurrentThreadEdt() && backgroundCommitHoldsPsiLock.isCompleted) {
        transferredPreprocessorRanOnEdt.set(true)
      }
    }, disposable)
    psiManager.addTreeChangePreprocessorBackgroundable(PsiTreeChangePreprocessor {
      if (EDT.isCurrentThreadEdt() || !psiLock.lockForTests.isHeldByCurrentThread || !firstEventUnderPsiLock.compareAndSet(true, false)) {
        return@PsiTreeChangePreprocessor
      }
      backgroundCommitHoldsPsiLock.complete(Unit)
      val deadline = System.nanoTime() + 30.seconds.inWholeNanoseconds
      while (!psiLock.lockForTests.hasQueuedThreads() && !lightweightCommitFinished.get()) {
        check(System.nanoTime() < deadline) { "The lightweight commit on EDT did not reach the PSI lock in time" }
        Thread.sleep(1)
      }
      edtStackWhenQueued.set(edtThread.stackTrace)
    }, disposable)

    val outcome = coroutineScope {
      val backgroundCommit = async(Dispatchers.Default) {
        runCatching { backgroundWriteAction { documentManager.commitDocument(document) } }.exceptionOrNull()
      }
      backgroundCommitHoldsPsiLock.await()
      val lightweight = withContext(Dispatchers.UiWithModelAccess) {
        runCatching {
          documentManager.allowIsolatedCommits(document) {
            documentManager.commitDocument(document)
            val forkedFile = currentPsiFile(document) as PsiFileImpl
            listOf(
              "forked text matches the document" to (forkedFile.text == expectedText),
              "existing is the PSI of the fork" to (methodAt(forkedFile, "existing") === existing),
              "existing finds its own node in the fork" to (existing.node.psi === existing),
              "existing node is in the forked tree" to containsNode(forkedFile.treeElement!!, existing.node),
              "existing range in the fork" to (existing.textRange == methodRange(expectedText, "existing")),
            )
          }
        }
      }
      lightweightCommitFinished.set(true)
      lightweight to backgroundCommit.await()
    }

    val stack = edtStackWhenQueued.get()?.joinToString("\n  ") ?: "<none>"
    val mainState = readAction {
      listOf(
        "main text" to (currentPsiFile(document).text == expectedText),
        "main existing same" to (methodAt(currentPsiFile(document), "existing") === existing),
        "main existing node psi" to (existing.node.psi === existing),
        "main existing valid" to existing.isValid,
      )
    }

    Assertions.assertTrue(stack.contains("prepareForIsolatedCommit"), "The precondition: EDT must wait for the PSI lock in prepareForIsolatedCommit, but its stack is:\n  $stack")
    Assertions.assertTrue(transferredPreprocessorRanOnEdt.get(), "The precondition: the background commit must transfer its write action to EDT")
    Assertions.assertNull(outcome.second, "The background commit must succeed")
    val checks = outcome.first.getOrThrow()
    Assertions.assertTrue(checks.all { it.second }, "Fork checks: $checks")
    Assertions.assertTrue(mainState.all { it.second }, "Main checks: $mainState")
    Reference.reachabilityFence(existing)
  }

  private fun runVersionedTest(timeout: Duration = DEFAULT_TEST_TIMEOUT, action: suspend () -> Unit) {
    val disposable = Disposer.newDisposable()
    (PsiDocumentManagerBase.getInstance(project) as PsiDocumentManagerBase).disableBackgroundCommit(disposable)
    try {
      timeoutRunBlocking(timeout = timeout, context = Dispatchers.Default) {
        action()
      }
    } finally {
      Disposer.dispose(disposable)
    }
  }

  private suspend fun resetToBaseText(document: Document) {
    writeCommandAction(project, "") {
      document.setText(BASE_TEXT)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
    readAction {
      val psiFile = currentPsiFile(document)
      PsiTestUtil.checkFileStructure(psiFile)
      Assertions.assertEquals(BASE_TEXT, psiFile.text)
    }
  }

  private fun currentPsiFile(document: Document): PsiFile {
    return PsiDocumentManager.getInstance(project).getPsiFile(document) ?: error("PSI file should exist for $document")
  }
}
