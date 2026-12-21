// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.psi.impl.file.impl

import com.intellij.lang.Language
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileTypes.PlainTextLanguage
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.LanguageSubstitutor
import com.intellij.psi.LanguageSubstitutors
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal object EagerViewProviderRevalidationTestLanguage : Language("EagerViewProviderRevalidationTestLanguage")

/**
 * Counts the validity evaluations of the plain text file [fileName]: each evaluation creates a view provider and asks for its language.
 * When [substitute] is set, the file gets [EagerViewProviderRevalidationTestLanguage], so the evaluation finds a changed file.
 * When [gate] is set, an evaluation waits for it on a thread that is not the test thread.
 * A call in a non-cancelable section skips [entered] and [gate].
 */
internal class CountingLanguageSubstitutor(private val fileName: String) : LanguageSubstitutor() {
  val calls: AtomicInteger = AtomicInteger()
  private val callingThreads = ConcurrentHashMap.newKeySet<Thread>()

  @Volatile
  var substitute: Boolean = false

  @Volatile
  var gate: CountDownLatch? = null

  @Volatile
  var entered: CountDownLatch = CountDownLatch(1)

  override fun getLanguage(file: VirtualFile, project: Project): Language? {
    if (file.name != fileName) return null
    calls.incrementAndGet()
    callingThreads.add(Thread.currentThread())
    if (!ProgressManager.getInstance().isInNonCancelableSection()) {
      entered.countDown()
      val gate = gate
      if (gate != null) {
        while (!gate.await(10, TimeUnit.MILLISECONDS)) {
          ProgressManager.checkCanceled()
        }
      }
    }
    return if (substitute) EagerViewProviderRevalidationTestLanguage else null
  }

  fun wasCalledOn(thread: Thread): Boolean = thread in callingThreads

  fun resetCalls() {
    calls.set(0)
    callingThreads.clear()
  }

  fun register(disposable: Disposable) {
    LanguageSubstitutors.getInstance().addExplicitExtension(PlainTextLanguage.INSTANCE, this, disposable)
  }
}
