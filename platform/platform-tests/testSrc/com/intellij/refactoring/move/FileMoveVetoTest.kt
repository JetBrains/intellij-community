// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package com.intellij.refactoring.move

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightFixture
import com.intellij.platform.testFramework.junit5.codeInsight.fixture.codeInsightProjectFixture
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFileSystemItem
import com.intellij.psi.PsiManager
import com.intellij.refactoring.move.moveFilesOrDirectories.MoveFilesOrDirectoriesUtil
import com.intellij.testFramework.ExtensionTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.TestDisposable
import com.intellij.util.IncorrectOperationException
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@TestApplication
class FileMoveVetoTest {
  private val projectFixture = codeInsightProjectFixture()
  private val myFixture by codeInsightFixture(projectFixture)

  @TestDisposable
  lateinit var disposable: Disposable

  private fun directoryOf(path: String): PsiDirectory {
    myFixture.addFileToProject("$path/file.txt", "")
    val directory = myFixture.tempDirFixture.getFile(path)!!
    return runReadActionBlocking { PsiManager.getInstance(myFixture.project).findDirectory(directory)!! }
  }

  /** Forbids a move of the directory `locked` into the directory `closed`. */
  private fun forbidLockedIntoClosed() {
    val veto = object : FileMoveVeto {
      override fun getProblem(item: PsiFileSystemItem, targetDirectory: PsiDirectory): String? =
        if (item.name == "locked" && targetDirectory.name == "closed") "locked stays out of closed" else null
    }
    ExtensionTestUtil.maskExtensions(FileMoveVeto.EP_NAME, listOf(veto), disposable)
  }

  private fun canMove(item: PsiElement, target: PsiDirectory): Boolean =
    runReadActionBlocking { MoveHandler.canMove(arrayOf(item), target) }

  private fun checkMove(item: PsiElement, target: PsiDirectory) {
    runReadActionBlocking { MoveFilesOrDirectoriesUtil.checkMove(item, target) }
  }

  @Test
  fun `test a move that no extension forbids passes the check and is offered`() {
    val locked = directoryOf("locked")
    val closed = directoryOf("closed")

    checkMove(locked, closed)
    assertTrue(canMove(locked, closed))
  }

  @Test
  fun `test a forbidden move fails the check with the text of the extension`() {
    val locked = directoryOf("locked")
    val closed = directoryOf("closed")
    forbidLockedIntoClosed()

    assertThatThrownBy { checkMove(locked, closed) }.isInstanceOf(IncorrectOperationException::class.java).hasMessageContaining("locked stays out of closed")
  }

  @Test
  fun `test a forbidden move is not offered for its target, and the item moves to another target`() {
    val locked = directoryOf("locked")
    val closed = directoryOf("closed")
    val open = directoryOf("open")
    forbidLockedIntoClosed()

    assertFalse(canMove(locked, closed))
    assertTrue(canMove(locked, open))
    assertTrue(runReadActionBlocking { MoveHandler.canMove(arrayOf<PsiElement>(locked), null) })
    checkMove(locked, open)
  }

  @Test
  fun `test another item moves into the target of a forbidden move`() {
    directoryOf("locked")
    val closed = directoryOf("closed")
    val other = directoryOf("other")
    forbidLockedIntoClosed()

    assertTrue(canMove(other, closed))
    checkMove(other, closed)
  }
}
