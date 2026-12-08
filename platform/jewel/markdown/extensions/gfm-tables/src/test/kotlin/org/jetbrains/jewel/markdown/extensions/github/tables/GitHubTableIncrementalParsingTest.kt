// Copyright 2000-2026 JetBrains s.r.o. and contributors. Use of this source code is governed by the Apache 2.0 license.
package org.jetbrains.jewel.markdown.extensions.github.tables

import org.jetbrains.jewel.markdown.MarkdownBlock
import org.jetbrains.jewel.markdown.MarkdownMode
import org.jetbrains.jewel.markdown.processing.MarkdownProcessor
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class GitHubTableIncrementalParsingTest {
    @Test
    public fun `paragraph after table header becomes table row when edited`() {
        val processor = MarkdownProcessor(listOf(GitHubTableProcessorExtension), MarkdownMode.EditorPreview(null))

        val initialMarkdown =
            """
            | A | B |
            |---|---|
            |
            """
                .trimIndent()

        val initialBlocks = processor.processMarkdownDocument(initialMarkdown)

        assertEquals(2, initialBlocks.size, "Initial state should have 2 blocks")
        assertTrue(initialBlocks[0] is TableBlock, "First block should be a table")
        assertTrue(initialBlocks[1] is MarkdownBlock.Paragraph, "Second block should be a paragraph")

        val initialTable = initialBlocks[0] as TableBlock
        assertEquals(0, initialTable.rows.size, "Initial table should have no body rows")

        val updatedMarkdown =
            """
            | A | B |
            |---|---|
            | X | Y |
            """
                .trimIndent()

        val updatedBlocks = processor.processMarkdownDocument(updatedMarkdown)

        assertEquals(1, updatedBlocks.size, "Updated state should have 1 block")
        assertTrue(updatedBlocks[0] is TableBlock, "Block should be a table")

        val updatedTable = updatedBlocks[0] as TableBlock
        assertEquals(1, updatedTable.rows.size, "Updated table should have 1 body row")
    }

    @Test
    public fun `typing after pipe character completes table row`() {
        val processor = MarkdownProcessor(listOf(GitHubTableProcessorExtension), MarkdownMode.EditorPreview(null))

        val step1 =
            """
            | Col1 | Col2 |
            |------|------|
            |
            """
                .trimIndent()

        processor.processMarkdownDocument(step1)

        val step2 =
            """
            | Col1 | Col2 |
            |------|------|
            | A
            """
                .trimIndent()

        val step2Blocks = processor.processMarkdownDocument(step2)
        assertEquals(1, step2Blocks.size, "After typing 'A', should have 1 block (table)")
        assertTrue(step2Blocks[0] is TableBlock, "Block should be a table")

        val step3 =
            """
            | Col1 | Col2 |
            |------|------|
            | A | B |
            """
                .trimIndent()

        val step3Blocks = processor.processMarkdownDocument(step3)
        assertEquals(1, step3Blocks.size, "After completing row, should have 1 block (table)")

        val table = step3Blocks[0] as TableBlock
        assertEquals(1, table.rows.size, "Table should have 1 body row")
    }

    @Test
    public fun `editing paragraph after complete table does not break parsing`() {
        val processor = MarkdownProcessor(listOf(GitHubTableProcessorExtension), MarkdownMode.EditorPreview(null))

        val initialMarkdown =
            """
            | A | B |
            |---|---|
            | 1 | 2 |
            
            Some paragraph text
            """
                .trimIndent()

        val initialBlocks = processor.processMarkdownDocument(initialMarkdown)
        assertEquals(2, initialBlocks.size, "Should have 2 blocks")
        assertTrue(initialBlocks[0] is TableBlock, "First block should be a table")
        assertTrue(initialBlocks[1] is MarkdownBlock.Paragraph, "Second block should be a paragraph")

        val updatedMarkdown =
            """
            | A | B |
            |---|---|
            | 1 | 2 |
            
            Some edited paragraph text
            """
                .trimIndent()

        val updatedBlocks = processor.processMarkdownDocument(updatedMarkdown)
        assertEquals(2, updatedBlocks.size, "Should still have 2 blocks")
        assertTrue(updatedBlocks[0] is TableBlock, "First block should still be a table")
        assertTrue(updatedBlocks[1] is MarkdownBlock.Paragraph, "Second block should still be a paragraph")
    }
}
