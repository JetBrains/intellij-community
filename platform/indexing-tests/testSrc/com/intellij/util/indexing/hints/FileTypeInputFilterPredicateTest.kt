package com.intellij.util.indexing.hints

import com.intellij.openapi.fileTypes.PlainTextFileType
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.util.ThreeState
import com.intellij.util.indexing.IndexedFileImpl
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

@TestApplication
class FileTypeInputFilterPredicateTest {

  private val tempDir = tempPathFixture()

  companion object {
    private val projectFixture = projectFixture(openAfterCreation = true)
  }

  @Test
  fun acceptNothing() {
    val hint = FileTypeInputFilterPredicate { false }
    assertEquals(ThreeState.NO, hint.acceptFileType(PlainTextFileType.INSTANCE))
  }

  @Test
  fun acceptFileTypeConstructor() {
    val hint = FileTypeInputFilterPredicate(PlainTextFileType.INSTANCE)
    assertEquals(ThreeState.YES, hint.acceptFileType(PlainTextFileType.INSTANCE))
    assertEquals(ThreeState.NO, hint.acceptFileType(FakeFileType.INSTANCE))
  }

  @Test
  fun testHitFallbackForDirectory() {
    val hint = FileTypeInputFilterPredicate(PlainTextFileType.INSTANCE)
    val someDir = VfsUtil.findFile(tempDir.get(), true)!!
    assertFalse(hint.slowPathIfFileTypeHintUnsure(IndexedFileImpl(someDir, projectFixture.get())))
  }
}