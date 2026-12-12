// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.openapi.application.edtWriteAction
import com.intellij.openapi.application.readAction
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.platform.testFramework.junit5.projectStructure.fixture.multiverseProjectFixture
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiManager
import com.intellij.psi.SmartPointerManager
import com.intellij.psi.SmartPsiElementPointer
import com.intellij.psi.SmartPsiFileRange
import com.intellij.psi.impl.smartPointers.SmartPointerManagerEx
import com.intellij.testFramework.IndexingTestUtil
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.StressTestApplication
import com.intellij.testFramework.junit5.fixture.fileOrDirInProjectFixture
import com.intellij.util.SmartList
import net.bytebuddy.agent.ByteBuddyAgent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.lang.instrument.Instrumentation
import java.lang.ref.Reference
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.IdentityHashMap

/**
 * A memory gate for the smart pointer tracker of a file.
 *
 * The Project View creates one file pointer per visible file, and each file then owns one
 * [com.intellij.psi.impl.smartPointers.SmartPointerTracker]. The test measures the retained size of
 * the new pointers: the bytes of the objects that the pointers own. See [retainedSize] for the
 * objects that the figure holds. The figure does not depend on the earlier tests in the JVM.
 *
 * The class is a stress test. Otherwise, the unit test mode restores every new pointer one time to
 * check it. The production code does not do that.
 */
@StressTestApplication
internal class SmartPointerTrackerMemoryTest {
  private val projectFixture = multiverseProjectFixture(withSharedSourceEnabled = true, openAfterCreation = true) {
    module("memory") {
      contentRoot("contentRoot") {
        sourceRoot("src") {}
      }
    }
  }

  private val project by projectFixture
  private val sourceRoot by projectFixture.fileOrDirInProjectFixture("memory/contentRoot/src")

  // Strong references. The trackers and the pointers are reachable from here only.
  private val psiFiles = ArrayList<PsiFile>()
  private val filePointers = ArrayList<SmartPsiElementPointer<PsiFile>>()
  private val rangePointers = ArrayList<SmartPsiFileRange>()

  /**
   * The Project View shape: one file pointer on a file that has no tracker yet.
   *
   * The figure holds the pointer, its info, the interned holder, the new tracker and its lists.
   */
  @Test
  fun `a file pointer on a file without a tracker retains a small tracker`() {
    timeoutRunBlocking(timeout = BENCHMARK_PREPARE_TIMEOUT) { prepareFiles() }
    val manager = SmartPointerManagerEx.getInstanceEx(project)
    for (psiFile in psiFiles) {
      assertNull(manager.getTracker(psiFile.viewProvider.virtualFile), "A measured file must have no tracker yet")
    }

    runReadActionBlocking {
      psiFiles.forEach { filePointers += SmartPointerManager.createPointer(it) }
    }

    val bytesPerPointer = retainedSize(filePointers) / FILE_COUNT
    println("SmartPointerTrackerMemoryTest: $bytesPerPointer B retained per file pointer on a file without a tracker")
    for (psiFile in psiFiles) {
      assertNotNull(manager.getTracker(psiFile.viewProvider.virtualFile), "Every measured file must have a tracker")
    }
    assertTrue(bytesPerPointer < MAX_BYTES_PER_FILE_POINTER,
               "A file pointer on a file without a tracker retains $bytesPerPointer B, the bound is $MAX_BYTES_PER_FILE_POINTER B")
  }

  /**
   * One range pointer on a file that already has a tracker with one file pointer.
   *
   * The figure holds the pointer, its info, its range and its slot in the self-pointer list.
   */
  @Test
  fun `a range pointer on a file with a tracker retains no tracker state`() {
    timeoutRunBlocking(timeout = BENCHMARK_PREPARE_TIMEOUT) { prepareFiles() }
    val manager = SmartPointerManagerEx.getInstanceEx(project)

    runReadActionBlocking {
      psiFiles.forEach { filePointers += SmartPointerManager.createPointer(it) }
    }
    val before = retainedSize(filePointers)
    runReadActionBlocking {
      psiFiles.forEach { rangePointers += manager.createSmartPsiFileRangePointer(it, RANGE) }
    }

    val bytesPerPointer = (retainedSize(filePointers + rangePointers) - before) / FILE_COUNT
    println("SmartPointerTrackerMemoryTest: $bytesPerPointer B retained per range pointer on a file with a tracker")
    for (psiFile in psiFiles) {
      assertEquals(1, project.smartPointersNumber(psiFile), "Every measured file must track its range pointer")
    }
    assertTrue(bytesPerPointer < MAX_BYTES_PER_RANGE_POINTER,
               "A range pointer on a file with a tracker retains $bytesPerPointer B, the bound is $MAX_BYTES_PER_RANGE_POINTER B")
  }

  // --- preparation ---

  private suspend fun prepareFiles() {
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    val files = edtWriteAction {
      (0 until FILE_COUNT).map { i ->
        sourceRoot.createChildData(this, "file$i.txt").also { VfsUtil.saveText(it, blankText(FILE_LENGTH)) }
      }
    }
    IndexingTestUtil.waitUntilIndexesAreReady(project)
    readAction {
      val psiManager = PsiManager.getInstance(project)
      files.mapTo(psiFiles) { vFile: VirtualFile -> psiManager.findFile(vFile)!! }
    }
    assertEquals(FILE_COUNT, psiFiles.size)
  }

  private companion object {
    const val FILE_COUNT: Int = 2_000
    const val FILE_LENGTH: Int = 2

    /** A range shorter than the file, so the range pointer gets a self-pointer info, not a file info. */
    val RANGE: TextRange = TextRange(0, 1)

    /** About 1.5 times the figure with the holder list and the versioned element cache, 456 B. The 256-slot holder map gave 1,704 B. */
    const val MAX_BYTES_PER_FILE_POINTER: Long = 700

    /** About 1.3 times the figure with the versioned state and element cache, 231 B. Two versioned references per pointer gave 312 B. */
    const val MAX_BYTES_PER_RANGE_POINTER: Long = 300

    private val instrumentation: Instrumentation by lazy { ByteBuddyAgent.install() }
    private val instanceFields = HashMap<Class<*>, List<Field>>()

    /**
     * The sum of the shallow sizes of the objects that [roots] own.
     *
     * The walk follows the instance fields and the array elements of an owned object. An owned object
     * is a smart pointer object, a versioned holder, a reference, a collection, an array or a text
     * range. The walk does not follow a [Reference] referent. A PSI element, a virtual file, a project or a string is shared state: the
     * walk stops there and does not count it.
     *
     * The figure does not hold the entry of the tracker in the tracker map, and the cached pointer in
     * the user data of the file.
     */
    fun retainedSize(roots: Collection<Any>): Long {
      val visited = IdentityHashMap<Any, Unit>()
      val queue = ArrayDeque<Any>(roots)
      var total = 0L
      while (true) {
        val value = queue.removeFirstOrNull() ?: return total
        if (visited.put(value, Unit) != null) continue
        total += instrumentation.getObjectSize(value)
        if (value is Array<*>) {
          value.forEach { if (it != null && isOwned(it)) queue += it }
          continue
        }
        for (field in instanceFields(value.javaClass)) {
          val child = field.get(value) ?: continue
          if (isOwned(child)) queue += child
        }
      }
    }

    private fun isOwned(value: Any): Boolean {
      val valueClass = value.javaClass
      val name = valueClass.name
      return valueClass.isArray ||
             value is TextRange ||
             value is SmartList<*> ||
             value is Reference<*> ||
             name.startsWith("com.intellij.psi.impl.smartPointers.") ||
             name.startsWith("com.intellij.psi.impl.source.tree.mvcc.") ||
             name.startsWith("com.intellij.util.containers.") ||
             name.startsWith("java.util.")
    }

    private fun instanceFields(valueClass: Class<*>): List<Field> = instanceFields.getOrPut(valueClass) {
      generateSequence(valueClass) { it.superclass }
        .takeWhile { it != Any::class.java && it != Reference::class.java }
        .flatMap { it.declaredFields.asSequence() }
        .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
        .onEach { it.setAccessible(true) }
        .toList()
    }
  }
}
