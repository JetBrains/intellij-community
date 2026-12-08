// Copyright 2000-2024 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.util.concurrency

import com.intellij.concurrency.TestElement
import com.intellij.concurrency.TestElementKey
import com.intellij.concurrency.currentThreadContext
import com.intellij.ide.IdeEventQueue
import com.intellij.openapi.application.EDT
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.application.runWriteAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiManager
import com.intellij.testFramework.common.timeoutRunBlocking
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean

@TestApplication
class DocumentManagerPropagationTest {
  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  private val project: Project get() = projectFixture.get()

  @TempDir
  lateinit var tempDir: Path

  @Test
  fun testCallbacks(): Unit = runWithContextPropagationEnabled {
    val service = PsiDocumentManager.getInstance(project)
    val element = TestElement("element")
    val performWhenAllCommittedTracker = AtomicBoolean(false)
    val performForCommittedDocumentTracker = AtomicBoolean(false)
    val performLaterWhenAllCommittedTracker = AtomicBoolean(false)
    val ioFile = tempDir.resolve("x.txt")
    Files.writeString(ioFile, "abc", StandardCharsets.UTF_8)
    val vFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(ioFile)!!
    val psiFile = runReadActionBlocking { PsiManager.getInstance(project).findFile(vFile)!! }

    val document = runReadActionBlocking { service.getDocument(psiFile)!! }

    timeoutRunBlocking {
      withContext(Dispatchers.EDT) {
        runWriteAction {
          document.setText("42")
        }
        withContext(element) {
         service.performForCommittedDocument(document) {
           performForCommittedDocumentTracker.set(true)
           assertSame(element, currentThreadContext()[TestElementKey])
         }

         service.performWhenAllCommitted {
           performWhenAllCommittedTracker.set(true)
           assertSame(element, currentThreadContext()[TestElementKey])
         }

         service.performLaterWhenAllCommitted {
           performLaterWhenAllCommittedTracker.set(true)
           assertSame(element, currentThreadContext()[TestElementKey])
         }
        }

        assertFalse(performForCommittedDocumentTracker.get())
        assertFalse(performWhenAllCommittedTracker.get())
        assertFalse(performLaterWhenAllCommittedTracker.get())
        assertNull(currentThreadContext()[TestElementKey])
        service.commitDocument(document)

        assertTrue(performWhenAllCommittedTracker.get())
        assertTrue(performForCommittedDocumentTracker.get())
        IdeEventQueue.getInstance().flushQueue() // forcing events processing
        assertTrue(performLaterWhenAllCommittedTracker.get())
      }
    }
  }

}