package com.mcmobile.server.ui.manage

import org.junit.Assert.*
import org.junit.Test

class AddonMarkdownTest {
    @Test fun htmlBlocksKeepOnlyImages() {
        val blocks = mdBlocks(
            """
            ![banner](https://cdn.modrinth.com/data/cached_images/x.png)

            <p align="center">
              <a href="https://ko-fi.com/x"><img src="https://cdn.jsdelivr.net/npm/badge.svg"></a>
            </p>
            """.trimIndent(),
        )
        val urls = blocks.flatMap { block ->
            when (block) {
                is MdBlock.Paragraph -> block.segments.filterIsInstance<MdSegment.Image>().map { it.url }
                is MdBlock.Images -> block.urls
                else -> emptyList()
            }
        }
        assertEquals(
            listOf("https://cdn.modrinth.com/data/cached_images/x.png", "https://cdn.jsdelivr.net/npm/badge.svg"),
            urls,
        )
        val text = blocks.filterIsInstance<MdBlock.Paragraph>()
            .flatMap { it.segments }.filterIsInstance<MdSegment.Text>().joinToString("") { it.text }
        assertFalse("原始 HTML 标签不应作为文字显示", text.contains("<"))
    }

    @Test fun linksKeepTheirTextAndDestination() {
        val paragraph = mdBlocks("见 [说明](https://example.invalid/docs) 与 **加粗**")
            .filterIsInstance<MdBlock.Paragraph>().single()
        val texts = paragraph.segments.filterIsInstance<MdSegment.Text>()
        assertTrue(texts.any { it.text == "说明" && it.link == "https://example.invalid/docs" })
        assertTrue(texts.any { it.text == "加粗" && it.bold })
        assertFalse(texts.any { it.text.contains("](") })
    }

    @Test fun nonWebLinksKeepTheirTextAndNonWebImagesAreIgnored() {
        val blocks = mdBlocks(
            """
            [说明](nonweb://example.invalid/info) ![图片](nonweb://example.invalid/image)

            <img src="nonweb://example.invalid/banner">
            """.trimIndent(),
        )
        val paragraph = blocks.single() as MdBlock.Paragraph
        assertTrue(paragraph.segments.none { it is MdSegment.Image })
        val text = paragraph.segments.filterIsInstance<MdSegment.Text>().single()
        assertEquals("说明", text.text.trim())
        assertNull(text.link)
    }

    @Test fun headingsListsQuotesAndCodeBecomeBlocks() {
        val blocks = mdBlocks(
            listOf(
                "## 功能",
                "- 第一项",
                "- 第二项",
                "> 提示",
                "",
                "    code()",
            ).joinToString("\n"),
        )
        assertTrue(blocks.any { it is MdBlock.Heading && it.level == 2 })
        val items = blocks.filterIsInstance<MdBlock.Items>().single()
        assertEquals(2, items.entries.size)
        assertEquals("•", items.entries.first().marker)
        assertTrue(blocks.any { it is MdBlock.Quote })
        assertTrue(blocks.filterIsInstance<MdBlock.Code>().single().text.contains("code()"))
    }

    @Test fun runsGroupConsecutiveTextAndSplitOnImages() {
        val runs = mdRuns(
            listOf(
                MdSegment.Text("a"),
                MdSegment.Text("b", bold = true),
                MdSegment.Image("https://x/y.png"),
                MdSegment.Text("c"),
            ),
        )
        assertEquals(3, runs.size)
        assertEquals(2, (runs[0] as MdRun.Texts).segments.size)
        assertTrue(runs[1] is MdRun.Image)
        assertEquals(listOf("c"), (runs[2] as MdRun.Texts).segments.map { it.text })
    }

    @Test fun blankBodyProducesNoBlocks() {
        assertTrue(mdBlocks("   ").isEmpty())
    }

    @Test fun inlineHtmlImagesKeepTheirLink() {
        val paragraph = mdBlocks("""[<img src="https://i.imgur.com/a.png" alt="Discord" width="225"/>](https://discord.gg/x)""")
            .filterIsInstance<MdBlock.Paragraph>().single()
        val image = paragraph.segments.filterIsInstance<MdSegment.Image>().single()
        assertEquals("https://i.imgur.com/a.png", image.url)
        assertEquals("Discord", image.alt)
        assertEquals("https://discord.gg/x", image.link)
    }

    @Test fun runsCarryTheWholeImageSegment() {
        val runs = mdRuns(listOf(MdSegment.Image("https://x/y.png", "图", "https://z")))
        val run = runs.single() as MdRun.Image
        assertEquals("https://z", run.image.link)
    }
}
