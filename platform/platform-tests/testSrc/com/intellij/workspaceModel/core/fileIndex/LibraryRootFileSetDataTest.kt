// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package com.intellij.workspaceModel.core.fileIndex

import com.intellij.platform.workspace.jps.entities.LibraryId
import com.intellij.platform.workspace.jps.entities.LibraryTableId
import com.intellij.workspaceModel.core.fileIndex.impl.LibraryRootFileSetData
import com.intellij.workspaceModel.core.fileIndex.impl.LibrarySourceRootFileSetData
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

internal class LibraryRootFileSetDataTest {
  @Test
  fun `equality uses library ID and root data class`() {
    val table = LibraryTableId.ProjectLibraryTableId
    val libraryId = LibraryId("library", table)
    val binary = LibraryRootFileSetData(libraryId)
    val sameBinary = LibraryRootFileSetData(LibraryId("library", table))
    val source = LibrarySourceRootFileSetData(libraryId)
    val sameSource = LibrarySourceRootFileSetData(LibraryId("library", table))

    assertEquals(binary, sameBinary)
    assertEquals(binary.hashCode(), sameBinary.hashCode())
    assertEquals(source, sameSource)
    assertEquals(source.hashCode(), sameSource.hashCode())
    assertNotEquals(binary, LibraryRootFileSetData(LibraryId("other", table)))
    assertNotEquals(binary, source)
    assertNotEquals<LibraryRootFileSetData>(source, binary)
  }
}
