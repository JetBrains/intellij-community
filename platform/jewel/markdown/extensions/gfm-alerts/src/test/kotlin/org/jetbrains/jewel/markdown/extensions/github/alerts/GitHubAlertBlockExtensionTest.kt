package org.jetbrains.jewel.markdown.extensions.github.alerts

import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Document
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.parser.Parser
import org.commonmark.renderer.text.TextContentRenderer
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertBlock.Caution
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertBlock.Important
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertBlock.Note
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertBlock.Tip
import org.jetbrains.jewel.markdown.extensions.github.alerts.AlertBlock.Warning
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

public class GitHubAlertBlockExtensionTest {
    private val parser = Parser.builder().extensions(listOf(GitHubAlertProcessorExtension.parserExtension)).build()

    private val renderer =
        TextContentRenderer.builder().extensions(listOf(GitHubAlertProcessorExtension.textRendererExtension)).build()

    @Test
    public fun `should parse note alert`() {
        val rawMarkdown =
            """
            |> [!NOTE]
            |> Highlights information that users should take into account, even when skimming.
            """
                .trimMargin()
        val parsed = parser.parse(rawMarkdown)

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Note, "Parsed node should be a Note node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        (firstContent as Paragraph)
        assertEquals(
            "Highlights information that users should take into account, even when skimming.",
            renderer.render(firstContent),
            "Content text should be parsed correctly\n",
        )
    }

    @Test
    public fun `should parse tip alert`() {
        val parsed =
            parser.parse(
                """
            |> [!TIP]
            |> Optional information to help a user be more successful.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Tip, "Parsed node should be a Tip node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Optional information to help a user be more successful.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse important alert`() {
        val parsed =
            parser.parse(
                """
            |> [!IMPORTANT]
            |> Crucial information necessary for users to succeed.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is Important,
            "Parsed node should be a Important node, but was ${firstChild.javaClass.name}",
        )

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Crucial information necessary for users to succeed.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse warning alert`() {
        val parsed =
            parser.parse(
                """
            |> [!WARNING]
            |> Critical content demanding immediate user attention due to potential risks.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Warning, "Parsed node should be a Warning node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Critical content demanding immediate user attention due to potential risks.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse caution alert`() {
        val parsed =
            parser.parse(
                """
            |> [!CAUTION]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Caution, "Parsed node should be a Caution node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Negative potential consequences of an action.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse lowercase note alert`() {
        val parsed =
            parser.parse(
                """
            |> [!note]
            |> Highlights information that users should take into account, even when skimming.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Note, "Parsed node should be a Note node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Highlights information that users should take into account, even when skimming.",
            renderer.render(firstContent),
            "Content text should be parsed correctly\n",
        )
    }

    @Test
    public fun `should parse lowercase tip alert`() {
        val parsed =
            parser.parse(
                """
            |> [!tip]
            |> Optional information to help a user be more successful.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Tip, "Parsed node should be a Tip node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Optional information to help a user be more successful.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse lowercase important alert`() {
        val parsed =
            parser.parse(
                """
            |> [!important]
            |> Crucial information necessary for users to succeed.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is Important,
            "Parsed node should be a Important node, but was ${firstChild.javaClass.name}",
        )

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Crucial information necessary for users to succeed.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse lowercase warning alert`() {
        val parsed =
            parser.parse(
                """
            |> [!warning]
            |> Critical content demanding immediate user attention due to potential risks.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Warning, "Parsed node should be a Warning node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Critical content demanding immediate user attention due to potential risks.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse lowercase caution alert`() {
        val parsed =
            parser.parse(
                """
            |> [!caution]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Caution, "Parsed node should be a Caution node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Negative potential consequences of an action.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should trim trailing and leading empty lines`() {
        val parsed =
            parser.parse(
                """
            |> [!CAUTION]
            |>
            |> Negative potential consequences of an action.
            |>
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(firstChild is Caution, "Parsed node should be a Caution node, but was ${firstChild.javaClass.name}")

        val contents = firstChild.children
        assertEquals(1, contents.size, "Parsed node should only have one direct child")

        val firstContent = contents.first()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals(
            "Negative potential consequences of an action.",
            renderer.render(firstContent),
            "Content text should be parsed correctly.\n",
        )
    }

    @Test
    public fun `should parse malformed entry as blockquote - space after exclamation mark`() {
        val parsed =
            parser.parse(
                """
            |> [! CAUTION]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is BlockQuote,
            "Parsed node should be a BlockQuote node, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should parse malformed entry as blockquote - type not on first line`() {
        val parsed =
            parser.parse(
                """
            |>
            |> [! CAUTION]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is BlockQuote,
            "Parsed node should be a BlockQuote node, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should parse malformed entry as blockquote - space before exclamation mark`() {
        val parsed =
            parser.parse(
                """
            |> [ !CAUTION]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is BlockQuote,
            "Parsed node should be a BlockQuote node, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should parse malformed entry as blockquote - space after type`() {
        val parsed =
            parser.parse(
                """
            |> [!CAUTION ]
            |> Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is BlockQuote,
            "Parsed node should be a BlockQuote node, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should parse malformed entry as blockquote - missing newline`() {
        val parsed =
            parser.parse(
                """
            |> [!CAUTION] Negative potential consequences of an action.
            """
                    .trimMargin()
            )

        assertTrue(parsed is Document, "Parse result is not a document")

        val children = parsed.children
        assertEquals(1, children.size, "Parsed document should only have one direct child")

        val firstChild = children.first()
        assertTrue(
            firstChild is BlockQuote,
            "Parsed node should be a BlockQuote node, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should not fail on container markers followed by tab and non-letter character`() {
        val bulletInputs = listOf("+\t}", "-\t}", "*\t}")
        for (input in bulletInputs) {
            val parsed = parser.parse(input)
            val firstChild = parsed.children.single()
            assertTrue(
                firstChild is BulletList,
                "Expected BulletList for '$input', but was ${firstChild.javaClass.name}",
            )
            val listItem = firstChild.children.single()
            assertTrue(listItem is ListItem, "Expected ListItem, but was ${listItem.javaClass.name}")
            val paragraph = listItem.children.single()
            assertEquals("}", renderer.render(paragraph))
        }

        val orderedParsed = parser.parse("1.\t}")
        val orderedList = orderedParsed.children.single()
        assertTrue(orderedList is OrderedList, "Expected OrderedList, but was ${orderedList.javaClass.name}")
        assertEquals("}", renderer.render(orderedList.children.single().children.single()))

        val quoteParsed = parser.parse(">\t}")
        val blockQuote = quoteParsed.children.single()
        assertTrue(blockQuote is BlockQuote, "Expected BlockQuote, but was ${blockQuote.javaClass.name}")
        assertEquals("}", renderer.render(blockQuote.children.single()))
    }

    @Test
    public fun `should parse alert indented with up to three spaces`() {
        val parsed =
            parser.parse(
                """
            |   > [!NOTE]
            |   > Indented alert content.
            """
                    .trimMargin()
            )

        val firstChild = parsed.children.single()
        assertTrue(firstChild is Note, "Parsed node should be a Note node, but was ${firstChild.javaClass.name}")

        val firstContent = firstChild.children.single()
        assertTrue(
            firstContent is Paragraph,
            "Parsed content should be a Paragraph, but was ${firstContent.javaClass.name}",
        )
        assertEquals("Indented alert content.", renderer.render(firstContent))
    }

    @Test
    public fun `should parse alert indented with four spaces as code block`() {
        val parsed =
            parser.parse(
                """
            |    > [!NOTE]
            |    > Indented code block.
            """
                    .trimMargin()
            )

        val firstChild = parsed.children.single()
        assertTrue(
            firstChild is IndentedCodeBlock,
            "Parsed node should be an IndentedCodeBlock, but was ${firstChild.javaClass.name}",
        )
    }

    @Test
    public fun `should parse alert inside tab-indented list item`() {
        val parsed = parser.parse("-\t> [!NOTE]\n \t> Alert inside list item.")

        val bulletList = parsed.children.single()
        assertTrue(bulletList is BulletList, "Expected BulletList, but was ${bulletList.javaClass.name}")

        val listItem = bulletList.children.single()
        assertTrue(listItem is ListItem, "Expected ListItem, but was ${listItem.javaClass.name}")

        val alert = listItem.children.single()
        assertTrue(alert is Note, "Expected Note, but was ${alert.javaClass.name}")

        val paragraph = alert.children.single()
        assertEquals("Alert inside list item.", renderer.render(paragraph))
    }
}

private val Node.children: List<Node>
    get() = buildList {
        var nextChild = firstChild
        while (nextChild != null) {
            add(nextChild)
            nextChild = nextChild.next
        }
    }
