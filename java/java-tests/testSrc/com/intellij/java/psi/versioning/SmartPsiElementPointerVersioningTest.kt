// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.java.psi.versioning

import com.intellij.lang.Language
import com.intellij.lang.LanguageParserDefinitions
import com.intellij.lang.java.JavaLanguage
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ex.ApplicationManagerEx
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.command.writeCommandAction
import com.intellij.openapi.editor.ex.DocumentEx
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.FileViewProvider
import com.intellij.psi.FileViewProviderFactory
import com.intellij.psi.JavaPsiFacade
import com.intellij.psi.LanguageFileViewProviders
import com.intellij.psi.MultiplePsiFilesPerDocumentFileViewProvider
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiField
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiJavaFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SingleRootFileViewProvider
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.impl.PsiDocumentManagerBase
import com.intellij.psi.impl.PsiDocumentManagerEx
import com.intellij.psi.impl.smartPointers.SelfElementInfo
import com.intellij.psi.impl.smartPointers.SmartPointerAnchorProvider
import com.intellij.psi.impl.smartPointers.SmartPointerEx
import com.intellij.psi.impl.smartPointers.SmartPsiElementPointerImpl
import com.intellij.psi.impl.source.PsiFileImpl
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning
import com.intellij.psi.impl.source.tree.mvcc.InternalPsiVersioning.PsiVersioningLockingListener
import com.intellij.psi.util.PsiVersioningService
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.testFramework.junit5.fixture.editorFixture
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.psiFileFixture
import com.intellij.testFramework.junit5.fixture.sourceRootFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.junit5.fixture.testFixture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.future.asCompletableFuture
import org.junit.jupiter.api.Assertions.assertAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Disabled
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

@TestApplication
internal class SmartPsiElementPointerVersioningTest {
  private val tempDir = tempPathFixture()
  private val projectFixture = projectFixture(tempDir, openAfterCreation = true)
  private val moduleFixture = projectFixture.moduleFixture("main")
  private val sourceRootFixture = moduleFixture.sourceRootFixture(pathFixture = tempDir)
  private val fileFixture = sourceRootFixture.psiFileFixture(
    "PointerTarget.java",
    """
      class PointerTarget {
        int before;
        int target;
        int after;
      }
    """.trimIndent(),
  )
  private val stubFileFixture = sourceRootFixture.psiFileFixture(
    "StubPointerTarget.java",
    """
      class StubPointerTarget {
        int target;
      }
    """.trimIndent(),
  )
  private val multiRootViewProviderFixture = testFixture {
    val registration = Disposer.newDisposable()
    LanguageFileViewProviders.INSTANCE.addExplicitExtension(PlainTextLanguage.INSTANCE, JavaRootViewProviderFactory(), registration)
    initialized(Unit) { Disposer.dispose(registration) }
  }
  private val multiRootFileFixture = sourceRootFixture.psiFileFixture(
    MULTI_ROOT_FILE_NAME,
    "class MultiRootPointerTarget {}",
  ).dependsOn(multiRootViewProviderFixture)
  private val editorFixture = fileFixture.editorFixture()

  @TestDisposable
  lateinit var disposable: Disposable

  private val project by projectFixture
  private val document get() = editorFixture.get().document
  private val file get() = assertNotNull(PsiDocumentManager.getInstance(project).getPsiFile(document)) as PsiJavaFile

  companion object {
    private const val MULTI_ROOT_FILE_NAME = "MultiRootPointerTarget.txt"

    @BeforeAll
    @JvmStatic
    fun requirePersistentSyntaxTree() {
      assertTrue(InternalPsiVersioning.isVersionedSyntaxTreeEnabled())
    }
  }

  @BeforeEach
  fun setUpVersioning() {
    installVersioningListeners(disposable)
    PsiDocumentManager.getInstance(project).commitDocument(document)
    runReadActionBlocking {
      file.node // force-loading the node
    }
    (PsiDocumentManager.getInstance(project) as PsiDocumentManagerEx).disableBackgroundCommit(disposable)
  }

  @BeforeEach
  fun waitForIndexing() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
  }

  /** AI-generated test. */
  @Test
  fun `a frozen reader does not restore pointers after a file is recreated`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val oldFile = stubFileFixture.get().virtualFile
    val (filePointer, rangePointer) = readAction {
      val original = assertNotNull(PsiManager.getInstance(project).findFile(oldFile))
      SmartPointerManager.createPointer(original) to
        SmartPointerManager.getInstance(project).createSmartPsiFileRangePointer(original, TextRange(0, 5))
    }
    val beforeDeletion = PsiVersioningService.forkTimeline()
    try {
      val replacement = writeCommandAction(project, "Recreate file") {
        val parent = oldFile.parent
        val name = oldFile.name
        val contents = oldFile.contentsToByteArray()
        oldFile.delete(this)
        parent.createChildData(this, name).also { it.setBinaryContent(contents) }
      }
      assertFalse(oldFile.isValid)
      assertTrue(replacement.isValid)
      PsiVersioningService.freezePsiVersion {
        assertAll(
          { assertNull(filePointer.element) },
          { assertNull(rangePointer.containingFile) },
        )
      }
      PsiVersioningService.executeWithTimeline(beforeDeletion) {
        assertEquals(oldFile, filePointer.element?.virtualFile)
        assertEquals(oldFile, rangePointer.containingFile?.virtualFile)
      }
    }
    finally {
      PsiVersioningService.forgetForkedTimeline(beforeDeletion)
    }
  }

  @Test
  fun `a frozen file pointer keeps its committed range after the file grows`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val (pointer, initialRange) = readAction {
      val original = file
      SmartPointerManager.createPointer(original) to original.textRange
    }
    val insertion = "// new line\n"
    mutateWhileFrozen(
      mutation = { edit(0, insertion, commit = true) },
      frozenAssertion = { assertEquals(initialRange, pointer.psiRange.asTextRange()) },
    )
    readAction {
      assertEquals(TextRange(0, initialRange.endOffset + insertion.length), pointer.psiRange.asTextRange())
    }
  }

  @Test
  fun `stable source pointer with populated and cleared caches`(): Unit = pointerTest { pointer, v0 ->
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertPointer(pointer, v0)
      assertPointer(pointer, v0)
      clearCache(pointer)
      assertPointer(pointer, v0)
      assertPointer(pointer, v0)
    }
    runReadActionBlocking {
      assertPointer(pointer, v0)
      clearCache(pointer)
      assertPointer(pointer, v0)
      assertPointer(pointer, v0)
    }
  }

  /** AI-generated test. */
  @Test
  fun `committed insertion preserves the older source pointer`(): Unit = pointerTest { pointer, v0 ->
    val insertion = "// committed\n"
    mutateWhileFrozen(
      mutation = { editBeforeTarget(insertion, commit = true) },
      frozenAssertion = {
        assertPointer(pointer, v0, expectedDocumentRange = null)
        clearCache(pointer)
        assertPointer(pointer, v0, expectedDocumentRange = null)
      },
    )

    runReadActionBlocking {
      assertPointer(pointer, v0.shifted(insertion.length))
    }
  }

  /** AI-generated test. */
  @Test
  fun `uncommitted insertions preserve committed source results`(): Unit = pointerTest { pointer, v0 ->
    val beforeCapture = "// pending one\n"
    val afterCapture = "// pending two\n"
    editBeforeTarget(beforeCapture, commit = false)
    assertFalse(PsiDocumentManager.getInstance(project).isCommitted(document))

    mutateWhileFrozen(
      mutation = { editBeforeTarget(afterCapture, commit = false) },
      frozenAssertion = {
        assertPointer(pointer, v0, expectedDocumentRange = null)
        assertFalse(PsiDocumentManager.getInstance(project).isCommitted(document))
      },
    )

    val totalShift = beforeCapture.length + afterCapture.length
    runReadActionBlocking {
      assertEquals(v0.range.shiftRight(totalShift), pointer.range.asTextRange())
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
      assertSame(v0.element, pointer.element)
    }

    commitDocument()
    runReadActionBlocking {
      assertPointer(pointer, v0.shifted(totalShift))
    }
  }

  /** AI-generated test. */
  @Test
  fun `committed deletion preserves the older source pointer`(): Unit = pointerTest { pointer, v0 ->
    mutateWhileFrozen(
      mutation = { replaceField("") },
      frozenAssertion = {
        assertPointer(pointer, v0, expectedDocumentRange = null)
        clearCache(pointer)
        assertPointer(pointer, v0, expectedDocumentRange = null)
      },
    )

    assertNull(pointer.element)
    assertNull(pointer.range)
    assertNull(pointer.psiRange)
    assertSame(v0.file, pointer.containingFile)
  }

  /** AI-generated test. */
  @Test
  fun `a replacement cannot enter the older element cache`(): Unit = pointerTest { pointer, v0 ->
    mutateWhileFrozen(
      mutation = {
        replaceFieldPsi(v0.element, "long replacement;")
      },
      frozenAssertion = {
        assertPointer(pointer, v0, expectedDocumentRange = null)
      },
    )

    val replacement = runReadActionBlocking {
      file.classes.single().fields.single { it.name == "replacement" }
    }
    assertNotSame(v0.element, replacement)
    runReadActionBlocking {
      assertNull(pointer.element)
      assertNotNull(pointer.range)
      assertNotNull(pointer.psiRange)
    }
  }

  /** AI-generated test. */
  @Test
  fun `several commits preserve one frozen source version`(): Unit = pointerTest { pointer, v0 ->
    val firstInsertion = "// first\n"
    val secondInsertion = "// second\n"
    val firstDone = CountDownLatch(1)
    val secondDone = CountDownLatch(1)
    val thirdDone = CountDownLatch(1)
    val releaseFirst = CountDownLatch(1)
    val releaseSecond = CountDownLatch(1)
    val releaseThird = CountDownLatch(1)
    val firstCurrent = AtomicReference<PointerSnapshot>()
    val secondCurrent = AtomicReference<PointerSnapshot>()
    val thirdCurrent = AtomicReference<PointerSnapshot>()
    val worker = async(Dispatchers.Default) {
      try {
        // first edit: inserting text before referent
        awaitBarrier(releaseFirst)
        editBeforeTarget(firstInsertion, commit = true)
        firstCurrent.set(currentSnapshot(pointer))
        firstDone.countDown()

        // second edit: replacing referent text
        awaitBarrier(releaseSecond)
        replaceTarget("expandedTarget")
        secondCurrent.set(currentSnapshot(pointer))
        secondDone.countDown()

        // third edit: inserting text after referent
        awaitBarrier(releaseThird)
        edit(document.text.indexOf("int after"), secondInsertion, commit = true)
        thirdCurrent.set(currentSnapshot(pointer))
        thirdDone.countDown()
      }
      finally {
        firstDone.countDown()
        secondDone.countDown()
        thirdDone.countDown()
      }
    }

    try {
      PsiVersioningService.freezePsiVersion {
        // check that changes before did not affect the frozen pointer
        assertFrozenAccess()
        releaseFirst.countDown()
        awaitBarrier(firstDone)
        assertPointer(pointer, v0, expectedDocumentRange = null)
        assertCurrentSnapshot(assertNotNull(firstCurrent.get()), "target", v0.range.shiftRight(firstInsertion.length))

        // check that changes replacement did not affect the frozen pointer
        releaseSecond.countDown()
        awaitBarrier(secondDone)
        assertPointer(pointer, v0, expectedDocumentRange = null)
        val expandedRange = TextRange(
          v0.range.startOffset + firstInsertion.length,
          v0.range.endOffset + firstInsertion.length + "expanded".length,
        )
        assertCurrentSnapshot(assertNotNull(secondCurrent.get()), "expandedTarget", expandedRange)

        // check that changes after did not affect the frozen pointer
        releaseThird.countDown()
        awaitBarrier(thirdDone)
        clearCache(pointer)
        assertPointer(pointer, v0, expectedDocumentRange = null)
        assertCurrentSnapshot(assertNotNull(thirdCurrent.get()), "expandedTarget", expandedRange)
      }
      worker.asCompletableFuture().join()
    }
    finally {
      releaseFirst.countDown()
      releaseSecond.countDown()
      releaseThird.countDown()
      worker.cancel()
      worker.asCompletableFuture().join()
    }
  }

  /** AI-generated test. */
  @Test
  fun `several commits ending in deletion preserve one frozen source version`(): Unit = pointerTest { pointer, v0 ->
    mutateWhileFrozen(
      mutation = {
        val p = pointer
        editBeforeTarget("// first\n  ", commit = true)
        editBeforeTarget("// second\n  ", commit = true)
        replaceField("")
      },
      frozenAssertion = {
        assertPointer(pointer, v0, expectedDocumentRange = null)
      },
    )
    assertSame(v0.file, pointer.containingFile)
  }

  /** AI-generated test. */
  @Test
  fun `concurrent frozen source versions remain isolated`(): Unit = pointerTest { pointer, v0 ->
    val aCaptured = CountDownLatch(1)
    val bCaptured = CountDownLatch(1)
    val releaseA = CountDownLatch(1)
    val releaseB = CountDownLatch(1)
    val readerA = async(Dispatchers.Default) {
      PsiVersioningService.freezePsiVersion {
        assertFrozenAccess()
        assertPointer(pointer, v0)
        aCaptured.countDown()
        awaitBarrier(releaseA)
        clearCache(pointer)
        repeat(2) { assertPointer(pointer, v0, expectedDocumentRange = null) }
      }
    }

    try {
      awaitBarrier(aCaptured)
      val firstInsertion = "// v1\n"
      editBeforeTarget(firstInsertion, commit = true)
      val v1 = currentSnapshot(pointer)
      val readerB = async(Dispatchers.Default) {
        PsiVersioningService.freezePsiVersion {
          assertFrozenAccess()
          assertPointer(pointer, v1)
          bCaptured.countDown()
          awaitBarrier(releaseB)
          clearCache(pointer)
          repeat(2) { assertPointer(pointer, v1, expectedDocumentRange = null) }
        }
      }
      try {
        awaitBarrier(bCaptured)
        val secondInsertion = "// v2\n"
        editBeforeTarget(secondInsertion, commit = true)
        runReadActionBlocking {
          assertPointer(pointer, v0.shifted(firstInsertion.length + secondInsertion.length))
        }
        releaseB.countDown()
        releaseA.countDown()
        readerB.asCompletableFuture().join()
        readerA.asCompletableFuture().join()
      }
      finally {
        releaseB.countDown()
        readerB.cancel()
        readerB.asCompletableFuture().join()
      }
    }
    finally {
      releaseA.countDown()
      readerA.cancel()
      readerA.asCompletableFuture().join()
    }
  }

  /** AI-generated test. */
  @Test
  fun `source restoration works without the element cache`(): Unit = pointerTest { pointer, v0 ->
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      val referentBefore = assertNotNull(pointer.element)
      clearCache(pointer)
      val restored = assertNotNull(pointer.element)
      assertSame(referentBefore, restored)
      assertPointer(pointer, v0)
    }

    mutateWhileFrozen(
      mutation = { editBeforeTarget("// changed\n", commit = true) },
      frozenAssertion = {
        val referentBefore = assertNotNull(pointer.element)
        clearCache(pointer)
        val restored = assertNotNull(pointer.element)
        assertSame(referentBefore, restored)
        assertPointer(pointer, v0, expectedDocumentRange = null)
      },
    )
  }

  /** AI-generated test. */
  @Test
  fun `stub pointer restoration does not work in frozen environment`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val (pointer, expectedElement, stubFile) = readAction {
      val stubFile = PsiManager.getInstance(project).findFile(stubFileFixture.get().virtualFile) as PsiJavaFile
      val stubFileImpl = stubFile as PsiFileImpl
      assertNotNull(stubFileImpl.stub)
      assertFalse(stubFileImpl.isContentsLoaded)
      val element = stubFile.classes.single().fields.single()
      val pointer = SmartPointerManager.createPointer(element) as SmartPointerEx<PsiField>
      Triple(pointer, element, stubFileImpl)
    }
    clearCache(pointer)
    runReadActionBlocking {
      assertSame(expectedElement, pointer.element)
      assertFalse(stubFile.isContentsLoaded)
    }
    clearCache(pointer)

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      // as of now, we do not allow stub-based pointers in versioned environment.
      // see IJPL-255856
      assertNull(pointer.element)
    }
  }

  /** AI-generated test. */
  @Test
  fun `file restoration works in frozen environment`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val expectedFile = runReadActionBlocking {
      file
    }
    val pointer = readAction {
      SmartPointerManager.createPointer(expectedFile) as SmartPointerEx<PsiJavaFile>
    }
    clearCache(pointer)

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertSame(expectedFile, pointer.element)
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen containing file preserves the language root`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val (pointer, expectedFile) = readAction {
      val baseFile = multiRootFileFixture.get()
      val viewProvider = baseFile.viewProvider
      val expectedFile = viewProvider.allFiles.single { it.language != viewProvider.baseLanguage }
      val element = assertNotNull((expectedFile as PsiJavaFile).classes.singleOrNull())
      val pointer = SmartPointerManager.createPointer(element) as SmartPointerEx<PsiElement>
      assertNotSame(baseFile, expectedFile)
      assertSame(expectedFile, pointer.containingFile)
      Pair(pointer, expectedFile)
    }

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertSame(expectedFile, pointer.containingFile)
    }
  }

  /** AI-generated test. */
  @Test
  fun `anchor restoration completes with an AST already available`(): Unit = pointerTest { pointer, v0 ->
    val hasAnchor = runReadActionBlocking {
      SmartPointerAnchorProvider.EP_NAME.extensionList.any { it.getAnchor(v0.element) != null }
    }
    assertTrue(hasAnchor, "The source pointer fixture must provide an anchor")
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      clearCache(pointer)
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
      clearCache(pointer)
      assertSame(v0.element, pointer.element)
      assertPointer(pointer, v0)
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen marker access cannot damage current source ranges`(): Unit = pointerTest { pointer, v0 ->
    val secondPointer = runReadActionBlocking {
      val element = file.classes.single().fields.single { it.name == "after" }
      SmartPointerManager.createPointer(element) as SmartPointerEx<PsiField>
    }
    val secondV0 = currentSnapshot(secondPointer)
    val committedInsertion = "// committed\n"
    val pendingInsertion = "// pending\n"
    editBeforeTarget(committedInsertion, commit = true)
    editBeforeTarget(pendingInsertion, commit = false)
    assertFalse(PsiDocumentManager.getInstance(project).isCommitted(document))

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertNotNull(pointer.range)
      assertEquals(v0.psiRange.shiftRight(committedInsertion.length), pointer.psiRange.asTextRange())
      assertPointer(secondPointer, secondV0.shifted(committedInsertion.length), expectedDocumentRange = null)
    }

    runReadActionBlocking {
      assertEquals(v0.psiRange.shiftRight(committedInsertion.length), pointer.psiRange.asTextRange())
      assertEquals(v0.range.shiftRight(committedInsertion.length + pendingInsertion.length), pointer.range.asTextRange())
      assertPointer(secondPointer, secondV0.shifted(committedInsertion.length), expectedDocumentRange = null)
    }
    clearCache(pointer)
    commitDocument()
    runReadActionBlocking {
      assertPointer(pointer, v0.shifted(committedInsertion.length + pendingInsertion.length))
      assertPointer(secondPointer, secondV0.shifted(committedInsertion.length + pendingInsertion.length))
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen element access does not acquire a lock`(): Unit = pointerTest { pointer, v0 ->
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertSame(v0.element, pointer.element)
      clearCache(pointer)
      assertSame(v0.element, pointer.element)
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen containing file access does not acquire a lock`(): Unit = pointerTest { pointer, v0 ->
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertSame(v0.file, pointer.containingFile)
      clearCache(pointer)
      assertSame(v0.file, pointer.containingFile)
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen document range access does not acquire a lock`(): Unit = pointerTest { pointer, v0 ->
    editBeforeTarget("// pending\n", commit = false)
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertNotNull(pointer.range)
      clearCache(pointer)
      assertNotNull(pointer.range)
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen committed range access does not acquire a lock`(): Unit = pointerTest { pointer, v0 ->
    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
      clearCache(pointer)
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
    }
  }

  /** AI-generated test. */
  @Test
  fun `frozen pointer equality does not acquire a lock`(): Unit = pointerTest { pointer, v0 ->
    clearCache(pointer)
    replaceFieldPsi(v0.element, "int target;")
    val equalPointer = runReadActionBlocking {
      val element = file.classes.single().fields.single { it.name == "target" }
      val p = SmartPointerManager.createPointer(element) as SmartPointerEx<PsiField>
      p.range // switching to AST
      p
    }
    assertNotSame(pointer, equalPointer)
    assertEquals(pointer, equalPointer)
    val cache = mapOf(pointer to "target")

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertEquals(pointer, equalPointer)
      assertEquals("target", cache[equalPointer])
    }
  }

  /**
   * Publishing a commit after only the document modification stamp changed must not fail in `MarkerCache`
   * when there are no document events.
   */
  @Test
  fun `publishing a modification stamp change without document events does not fail marker cache`(): Unit = pointerTest { pointer, v0 ->
    val documentManager = PsiDocumentManager.getInstance(project) as PsiDocumentManagerBase
    asyncEdit {
      (document as DocumentEx).setModificationStamp(document.modificationStamp + 1)
      documentManager.handleCommitWithoutPsi(document)
    }

    runReadActionBlocking {
      assertEquals(v0.range, pointer.range.asTextRange())
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
      assertNotNull(pointer.element)
    }
  }

  /**
   * A frozen reader must still see older pointers even after a newer version adds a pointer before them
   * and sorts the shared tracker list.
   */
  @Test
  fun `a frozen reader keeps seeing older pointers after a newer version adds and sorts a pointer before them`(): Unit =
    timeoutRunBlocking(timeout = 100.seconds, context = Dispatchers.Default) {
      val oldPointer = readAction {
        val afterField = file.classes.single().fields.single { it.name == "after" }
        val pointer = SmartPointerManager.createPointer(afterField) as SmartPointerEx<PsiField>
        assertNotNull(pointer.range)
        pointer
      }
      val v0 = currentSnapshot(oldPointer)
      val newPointerRef = AtomicReference<SmartPointerEx<PsiField>>()

      mutateWhileFrozen(
        mutation = {
          editBeforeTarget("// advance version\n", commit = true)
          val newPointer = runReadActionBlocking {
            val beforeField = file.classes.single().fields.single { it.name == "before" }
            val pointer = SmartPointerManager.createPointer(beforeField) as SmartPointerEx<PsiField>
            assertNotNull(pointer.range)
            pointer
          }
          newPointerRef.set(newPointer)
          edit(0, "// pending\n", commit = false)
          runReadActionBlocking {
            // Querying the newer pointer sorts the tracker list with `newPointer` before `oldPointer`.
            assertNotNull(newPointer.range)
          }
        },
        frozenAssertion = {
          assertNotNull(oldPointer.range, "The frozen reader must keep finding the older pointer range")
          assertEquals(v0.psiRange, oldPointer.psiRange.asTextRange())
          assertSame(v0.element, oldPointer.element)
        },
      )

      runReadActionBlocking {
        assertNotNull(newPointerRef.get()?.range)
      }
    }

  /**
   * A forked timeline with a cached `MarkerCache` entry does not see a pointer created later on the main timeline.
   * Marker cache invalidation across timelines is not supported for simplicity.
   */
  @Test
  fun `a forked timeline does not see ranges of a pointer created on the main timeline after the fork cached markers`(): Unit =
    pointerTest { pointer, _ ->
      val insertion = "// pending\n"
      edit(0, insertion, commit = false)

      val forkCachedMarkers = CountDownLatch(1)
      val secondPointerCreated = CountDownLatch(1)
      val secondPointerRef = AtomicReference<SmartPointerEx<PsiField>>()
      val secondBaseRangeRef = AtomicReference<TextRange>()

      val worker = async(Dispatchers.Default) {
        awaitBarrier(forkCachedMarkers)
        try {
          runReadActionBlocking {
            val afterField = file.classes.single().fields.single { it.name == "after" }
            val secondPointer = SmartPointerManager.createPointer(afterField) as SmartPointerEx<PsiField>
            assertNotNull(secondPointer.range)
            secondBaseRangeRef.set(TextRange.create(assertNotNull(secondPointer.psiRange)))
            secondPointerRef.set(secondPointer)
          }
        }
        finally {
          secondPointerCreated.countDown()
        }
      }

      val (forkedRange, forkedPsiRange) = try {
        PsiDocumentManager.getInstance(project).allowIsolatedCommits(document) {
          assertNotNull(pointer.range)
          forkCachedMarkers.countDown()
          awaitBarrier(secondPointerCreated)
          val secondPointer = assertNotNull(secondPointerRef.get())
          val rangeBeforeCommit = secondPointer.range.asTextRange()
          PsiDocumentManager.getInstance(project).commitDocument(document)
          val psiRangeAfterCommit = secondPointer.psiRange.asTextRange()
          rangeBeforeCommit to psiRangeAfterCommit
        }
      }
      finally {
        forkCachedMarkers.countDown()
        worker.asCompletableFuture().join()
      }

      val secondBaseRange = assertNotNull(secondBaseRangeRef.get())
      assertNull(forkedRange, "The fork reuses its cached markers and does not compute a range for the new pointer")
      assertEquals(secondBaseRange, forkedPsiRange, "The lightweight commit reuses the cached markers and does not shift the new pointer")
    }

  /**
   * Switching a `SelfElementInfo` inside an isolated timeline must not clear its shared `anchorIdentikit`
   * on the main timeline.
   */
  @Test
  fun `switching a pointer inside a forked timeline does not clear its anchor identikit on the main timeline`(): Unit =
    pointerTest { pointer, v0 ->
      val getElementInfo = SmartPsiElementPointerImpl::class.java.getDeclaredMethod("getElementInfo")
      getElementInfo.isAccessible = true
      val selfInfo = getElementInfo.invoke(pointer) as SelfElementInfo
      PsiDocumentManager.getInstance(project).allowIsolatedCommits(document) {
        assertFrozenAccess()
        selfInfo.switchToAnchor(v0.element)
      }

      clearCache(pointer)
      runReadActionBlocking {
        assertSame(v0.element, pointer.element, "The main timeline must still restore the anchored element after cache clear")
      }
    }

  /**
   * The pending events of the main timeline apply to the text of its last commit.
   * After a commit that the frozen version does not see, they do not apply to the committed range of the frozen version.
   * The frozen reader then gets its committed range, which matches its own text.
   */
  @Disabled // should be enabled after refactoring of isolated timelines after the double-document
  @Test
  fun `a frozen reader does not move its range by the pending events of a newer commit`(): Unit = pointerTest { pointer, v0 ->
    mutateWhileFrozen(
      mutation = {
        editBeforeTarget("// committed\n", commit = true)
        edit(0, "// pending\n", commit = false)
      },
      frozenAssertion = {
        assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
        assertEquals(v0.range, pointer.range.asTextRange())
      },
    )
  }

  /**
   * A save can set a new modification stamp on a committed document, for example the stamp of the file.
   * The committed text stays the same, so a frozen reader must still apply the pending events to its ranges.
   */
  @Test
  @Disabled // should be enabled after refactoring of isolated timelines after the double-document
  fun `a stamp change of a committed document keeps the pending events for a frozen reader`(): Unit = pointerTest { pointer, v0 ->
    val pendingInsertion = "// pending\n"
    asyncEdit {
      (document as DocumentEx).setModificationStamp(document.modificationStamp + 1000)
    }
    assertTrue(PsiDocumentManager.getInstance(project).isCommitted(document))
    editBeforeTarget(pendingInsertion, commit = false)

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
      assertEquals(v0.range.shiftRight(pendingInsertion.length), pointer.range.asTextRange())
    }
  }

  /**
   * A commit that does not move the range of a pointer must keep the stored state of the pointer.
   * A new state in a new PSI version costs a payload map and a cleanup registration for each pointer.
   */
  @Test
  fun `a commit keeps the state of a pointer whose range does not move`(): Unit = pointerTest { pointer, v0 ->
    val stateBefore = assertNotNull(storedState(pointer))
    edit(document.text.indexOf("int after"), "// after\n", commit = true)

    runReadActionBlocking {
      assertEquals(v0.psiRange, pointer.psiRange.asTextRange())
    }
    assertSame(stateBefore, storedState(pointer))
  }

  /**
   * Reading the range of a file smart pointer inside a frozen snapshot must not acquire a read lock.
   * With no cached document, the range is null, because a versioned environment does not read the content of a `VirtualFile`.
   */
  @Test
  fun `frozen file pointer range access does not acquire a lock`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val virtualFile = stubFileFixture.get().virtualFile
    val filePointer = readAction {
      val stubFile = assertNotNull(PsiManager.getInstance(project).findFile(virtualFile))
      val pointer = SmartPointerManager.createPointer(stubFile)
      assertNull(FileDocumentManager.getInstance().getCachedDocument(virtualFile),
                 "The precondition: the document must not be cached yet")
      pointer
    }

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertNull(filePointer.range, "A frozen reader must not read the file content to get the range")
      assertNull(filePointer.psiRange, "A frozen reader must not read the file content to get the PSI range")
    }

    assertNull(FileDocumentManager.getInstance().getCachedDocument(virtualFile),
               "The frozen range access must not load a document")
  }

  /**
   * A file-range smart pointer uses `Language.ANY` and must restore the base-language `PsiFile`
   * inside a frozen snapshot.
   */
  @Test
  fun `frozen file range pointer restores the base language containing file`(): Unit = timeoutRunBlocking(context = Dispatchers.Default) {
    val (rangePointer, expectedFile) = readAction {
      val expectedFile = file
      val rangePointer = SmartPointerManager.getInstance(project)
        .createSmartPsiFileRangePointer(expectedFile, TextRange(0, 5)) as SmartPointerEx<PsiFile>
      assertSame(expectedFile, rangePointer.containingFile)
      rangePointer to expectedFile
    }
    clearCache(rangePointer)

    PsiVersioningService.freezePsiVersion {
      assertFrozenAccess()
      assertSame(expectedFile, rangePointer.containingFile, "A Language.ANY range pointer must restore the base-language file")
    }
  }

  private fun pointerTest(body: CoroutineScope.(SmartPointerEx<PsiField>, PointerSnapshot) -> Unit): Unit =
    timeoutRunBlocking(timeout = 1000.seconds, context = Dispatchers.Default) {
      val (pointer, snapshot) = readAction {
        val element = file.classes.single().fields.single { it.name == "target" }
        val pointer = SmartPointerManager.createPointer(element) as SmartPointerEx<PsiField>
        val snapshot = PointerSnapshot(
          element,
          file,
          element.name,
          element.text,
          TextRange.create(assertNotNull(pointer.range)),
          TextRange.create(assertNotNull(pointer.psiRange)),
        )
        Pair(pointer, snapshot)
      }

      body(pointer, snapshot)
    }

  private fun assertPointer(
    pointer: SmartPointerEx<PsiField>,
    expected: PointerSnapshot,
    expectedDocumentRange: TextRange? = expected.range,
  ) {
    assertAll(
      {
        val element = assertNotNull(pointer.element)
        assertSame(expected.element, element)
        assertEquals(expected.name, element.name)
        assertContains(element.text, expected.text)
      },
      { assertSame(expected.file, pointer.containingFile) },
      {
        val actualDocumentRange = assertNotNull(pointer.range.asTextRange())
        if (expectedDocumentRange != null) {
          assertEquals(expectedDocumentRange, actualDocumentRange)
        }
      },
      { assertEquals(expected.psiRange, pointer.psiRange.asTextRange()) },
    )
  }

  private fun assertCurrentSnapshot(snapshot: PointerSnapshot, name: String, range: TextRange) {
    assertEquals(name, snapshot.name)
    assertSame(file, snapshot.file)
    assertEquals(range, snapshot.range)
    assertEquals(range, snapshot.psiRange)
  }

  private fun assertFrozenAccess() {
    com.intellij.util.concurrency.ThreadingAssertions.assertNoReadAccess()
    val application = ApplicationManagerEx.getApplicationEx()
    assertFalse(application.isWriteAccessAllowed)
    assertFalse(application.isWriteIntentLockAcquired)
  }

  private fun CoroutineScope.mutateWhileFrozen(mutation: CoroutineScope.() -> Unit, frozenAssertion: () -> Unit) {
    val startMutation = CountDownLatch(1)
    val mutationDone = CountDownLatch(1)
    val worker = async(Dispatchers.Default) {
      awaitBarrier(startMutation)
      try {
        mutation()
      }
      finally {
        mutationDone.countDown()
      }
    }
    try {
      PsiVersioningService.freezePsiVersion {
        assertFrozenAccess()
        startMutation.countDown()
        awaitBarrier(mutationDone)
        frozenAssertion()
      }
      worker.asCompletableFuture().join()
    }
    finally {
      startMutation.countDown()
      worker.cancel()
      worker.asCompletableFuture().join()
    }
  }

  private fun currentSnapshot(pointer: SmartPointerEx<PsiField>): PointerSnapshot = runReadActionBlocking {
    val element = assertNotNull(pointer.element)
    PointerSnapshot(
      element,
      file,
      element.name,
      element.text,
      TextRange.create(assertNotNull(pointer.range)),
      TextRange.create(assertNotNull(pointer.psiRange)),
    )
  }

  private fun storedState(pointer: SmartPointerEx<*>): Any? {
    val getElementInfo = SmartPsiElementPointerImpl::class.java.getDeclaredMethod("getElementInfo")
    getElementInfo.isAccessible = true
    val selfInfo = getElementInfo.invoke(pointer) as SelfElementInfo
    val state = SelfElementInfo::class.java.getDeclaredField("_state")
    state.isAccessible = true
    return state.get(selfInfo)
  }

  private fun awaitBarrier(barrier: CountDownLatch) {
    assertTrue(barrier.await(10, TimeUnit.SECONDS), "The test barrier did not open")
  }

  private fun clearCache(pointer: SmartPointerEx<*>) {
    (pointer as SmartPsiElementPointerImpl<*>).cacheElement(null)
    assertNull(pointer.cachedElement)
  }

  private fun CoroutineScope.editBeforeTarget(text: String, commit: Boolean) {
    edit(document.text.indexOf("int target"), text, commit)
  }

  private fun CoroutineScope.replaceTarget(replacement: String) {

    val start = document.text.indexOf("target")
    replace(start, start + "target".length, replacement)
  }

  private fun CoroutineScope.replaceField(replacement: String) {
    val start = document.text.indexOf("  int target;")
    replace(start, start + "  int target;\n".length, replacement)
  }

  private fun CoroutineScope.replaceFieldPsi(field: PsiField, replacement: String) {
    asyncEdit {
      val replacementField = JavaPsiFacade.getElementFactory(project).createFieldFromText(replacement, field.containingClass)
      field.replace(replacementField)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
  }

  private fun CoroutineScope.commitDocument() {
    asyncEdit {
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
  }

  private fun CoroutineScope.edit(offset: Int, text: String, commit: Boolean) {
    asyncEdit {
      document.insertString(offset, text)
      if (commit) {
        PsiDocumentManager.getInstance(project).commitDocument(document)
      }
    }
  }

  private fun CoroutineScope.replace(start: Int, end: Int, text: String) {
    asyncEdit {
      document.replaceString(start, end, text)
      PsiDocumentManager.getInstance(project).commitDocument(document)
    }
  }

  private fun CoroutineScope.asyncEdit(action: () -> Unit) {
    async(Dispatchers.Default) {
      writeCommandAction(project, "pointer edit") { action() }
    }.asCompletableFuture().get()
  }

  private fun installVersioningListeners(disposable: Disposable) {
    val listener = PsiVersioningLockingListener()
    ApplicationManagerEx.getApplicationEx().addWriteActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addWriteIntentReadActionListener(listener, disposable)
    ApplicationManagerEx.getApplicationEx().addSuspendingWriteActionListener(listener, disposable)
  }

  private fun com.intellij.openapi.util.Segment?.asTextRange(): TextRange? = this?.let(TextRange::create)

  private data class PointerSnapshot(
    val element: PsiField,
    val file: PsiJavaFile,
    val name: String,
    val text: String,
    val range: TextRange,
    val psiRange: TextRange
  ) {
    fun shifted(delta: Int): PointerSnapshot = copy(range = range.shiftRight(delta), psiRange = psiRange.shiftRight(delta))
  }

  /** Gives the file [MULTI_ROOT_FILE_NAME] a Java root next to its plain text root, as a template language does. */
  private class JavaRootViewProviderFactory : FileViewProviderFactory {
    override fun createFileViewProvider(
      file: VirtualFile,
      language: Language?,
      manager: PsiManager,
      eventSystemEnabled: Boolean,
    ): FileViewProvider {
      return if (file.name == MULTI_ROOT_FILE_NAME) JavaRootViewProvider(manager, file, eventSystemEnabled)
      else SingleRootFileViewProvider(manager, file, eventSystemEnabled)
    }
  }

  private class JavaRootViewProvider(
    manager: PsiManager,
    file: VirtualFile,
    eventSystemEnabled: Boolean,
  ) : MultiplePsiFilesPerDocumentFileViewProvider(manager, file, eventSystemEnabled) {
    override fun getBaseLanguage(): Language = PlainTextLanguage.INSTANCE

    override fun getLanguages(): Set<Language> = setOf(baseLanguage, JavaLanguage.INSTANCE)

    override fun createFile(lang: Language): PsiFile? {
      if (lang !in languages) return null
      return requireNotNull(LanguageParserDefinitions.INSTANCE.forLanguage(lang)).createFile(this)
    }

    override fun cloneInner(fileCopy: VirtualFile): MultiplePsiFilesPerDocumentFileViewProvider =
      JavaRootViewProvider(manager, fileCopy, false)
  }
}
