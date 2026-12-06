package com.mcmobile.server.ui.manage

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import coil.compose.SubcomposeAsyncImage
import coil.compose.SubcomposeAsyncImageContent
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.node.Text as MdText
import org.commonmark.parser.Parser

/** 行内片段：文字（带样式）与图片 */
internal sealed interface MdSegment {
    data class Text(
        val text: String,
        val bold: Boolean = false,
        val italic: Boolean = false,
        val code: Boolean = false,
        val link: String? = null,
    ) : MdSegment

    /** [link] 是图片外面套的链接（徽章常见）；加载失败时用它兜底 */
    data class Image(val url: String, val alt: String = "", val link: String? = null) : MdSegment
}

/** 渲染单元：连续文字合并成一段，图片单独成段（图片不能塞进 AnnotatedString） */
internal sealed interface MdRun {
    data class Texts(val segments: List<MdSegment.Text>) : MdRun
    data class Image(val image: MdSegment.Image) : MdRun
}

internal sealed interface MdBlock {
    data class Heading(val level: Int, val segments: List<MdSegment>) : MdBlock
    data class Paragraph(val segments: List<MdSegment>) : MdBlock
    data class Items(val entries: List<Entry>) : MdBlock
    data class Entry(val marker: String, val blocks: List<MdBlock>) : MdBlock
    data class Quote(val blocks: List<MdBlock>) : MdBlock
    data class Code(val text: String) : MdBlock
    data object Rule : MdBlock
    data class Images(val urls: List<String>) : MdBlock
    data class Table(val rows: List<List<List<MdSegment>>>, val header: Boolean) : MdBlock
}

private val parser: Parser = Parser.builder().extensions(listOf(TablesExtension.create())).build()

internal fun addonWebUrl(value: String?): String? = value?.toHttpUrlOrNull()?.toString()

/**
 * Modrinth 正文（Markdown，且常混 HTML）→ 中间结构。
 * 原始 HTML 块只保留 img 的图片地址，其余标签丢掉，避免把 p align=center 当文字显示。
 */
internal fun mdBlocks(markdown: String): List<MdBlock> {
    if (markdown.isBlank()) return emptyList()
    return blockList(parser.parse(markdown))
}

internal fun mdRuns(segments: List<MdSegment>): List<MdRun> {
    val runs = mutableListOf<MdRun>()
    val pending = mutableListOf<MdSegment.Text>()
    fun flush() {
        if (pending.isNotEmpty()) {
            runs += MdRun.Texts(pending.toList())
            pending.clear()
        }
    }
    segments.forEach { segment ->
        when (segment) {
            is MdSegment.Text -> pending += segment
            is MdSegment.Image -> {
                flush()
                runs += MdRun.Image(segment)
            }
        }
    }
    flush()
    return runs
}

private fun childrenOf(parent: Node): List<Node> {
    val children = mutableListOf<Node>()
    var child = parent.firstChild
    while (child != null) {
        children += child
        child = child.next
    }
    return children
}

private fun blockList(parent: Node): List<MdBlock> = childrenOf(parent).mapNotNull(::blockOf)

private fun blockOf(node: Node): MdBlock? = when (node) {
    is Heading -> MdBlock.Heading(node.level, segmentsOf(node))
    is Paragraph -> MdBlock.Paragraph(segmentsOf(node)).takeIf { it.segments.isNotEmpty() }
    is BulletList -> MdBlock.Items(childrenOf(node).map { MdBlock.Entry("•", blockList(it)) })
    is OrderedList -> MdBlock.Items(
        childrenOf(node).mapIndexed { index, item -> MdBlock.Entry("${node.startNumber + index}.", blockList(item)) },
    )
    is BlockQuote -> MdBlock.Quote(blockList(node))
    is FencedCodeBlock -> MdBlock.Code(node.literal.trimEnd())
    is IndentedCodeBlock -> MdBlock.Code(node.literal.trimEnd())
    is ThematicBreak -> MdBlock.Rule
    is HtmlBlock -> MdBlock.Images(imageUrls(node.literal)).takeIf { it.urls.isNotEmpty() }
    is TableBlock -> tableOf(node)
    else -> null
}

private fun tableOf(node: Node): MdBlock.Table {
    val rows = mutableListOf<List<List<MdSegment>>>()
    var header = false
    childrenOf(node).forEach { section ->
        val head = section is TableHead
        childrenOf(section).forEach { row ->
            if (rows.isEmpty()) header = head
            rows += childrenOf(row).map(::segmentsOf)
        }
    }
    return MdBlock.Table(rows, header)
}

private fun segmentsOf(parent: Node): List<MdSegment> {
    val segments = mutableListOf<MdSegment>()
    fun walk(node: Node, bold: Boolean, italic: Boolean, code: Boolean, link: String?) {
        childrenOf(node).forEach { child ->
            when (child) {
                is MdText -> segments += MdSegment.Text(decodeEntities(child.literal), bold, italic, code, link)
                is Code -> segments += MdSegment.Text(child.literal, bold, italic, true, link)
                is Emphasis -> walk(child, bold, true, code, link)
                is StrongEmphasis -> walk(child, true, italic, code, link)
                is Link -> walk(child, bold, italic, code, addonWebUrl(child.destination))
                is Image -> addonWebUrl(child.destination)?.let { segments += MdSegment.Image(it, plainOf(child), link) }
                is SoftLineBreak -> segments += MdSegment.Text(" ", bold, italic, code, link)
                is HardLineBreak -> segments += MdSegment.Text("\n", bold, italic, code, link)
                is HtmlInline -> {
                    val literal = child.literal
                    when {
                        literal.startsWith("<br", ignoreCase = true) ->
                            segments += MdSegment.Text("\n", bold, italic, code, link)
                        // 行内 <img>（Modrinth 的徽章几乎都这么写）也当图片渲染，否则整段只剩空白
                        else -> inlineImage(literal)?.let { segments += it.copy(link = link) }
                    }
                }
                else -> walk(child, bold, italic, code, link)
            }
        }
    }
    walk(parent, false, false, false, null)
    return merge(segments)
}

private fun merge(segments: List<MdSegment>): List<MdSegment> {
    val out = mutableListOf<MdSegment>()
    segments.forEach { segment ->
        val last = out.lastOrNull()
        if (segment is MdSegment.Text && last is MdSegment.Text &&
            last.bold == segment.bold && last.italic == segment.italic &&
            last.code == segment.code && last.link == segment.link
        ) {
            out[out.lastIndex] = last.copy(text = last.text + segment.text)
        } else {
            out += segment
        }
    }
    return out
}

private fun plainOf(node: Node): String {
    val builder = StringBuilder()
    fun walk(current: Node) {
        childrenOf(current).forEach { child ->
            if (child is MdText) builder.append(child.literal)
            walk(child)
        }
    }
    walk(node)
    return builder.toString()
}

private val IMG_SRC = Regex("""<img[^>]*\ssrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

private fun imageUrls(html: String): List<String> = IMG_SRC.findAll(html).mapNotNull { addonWebUrl(it.groupValues[1]) }.toList()

private val IMG_ALT = Regex("""<img[^>]*\salt\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)

private fun inlineImage(html: String): MdSegment.Image? {
    val url = addonWebUrl(IMG_SRC.find(html)?.groupValues?.get(1)) ?: return null
    return MdSegment.Image(url, IMG_ALT.find(html)?.groupValues?.get(1).orEmpty())
}

private fun decodeEntities(text: String): String = text
    .replace("&nbsp;", " ")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&apos;", "'")
    .replace("&amp;", "&")

/** Modrinth 正文渲染：标题、段落、列表、引用、代码、表格、分隔线、图片；链接可点 */
@Composable
fun AddonMarkdown(markdown: String, modifier: Modifier = Modifier, onLink: (String) -> Unit) {
    val blocks = remember(markdown) { mdBlocks(markdown) }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        blocks.forEach { MdBlockView(it, onLink) }
    }
}

@Composable
private fun MdBlockView(block: MdBlock, onLink: (String) -> Unit) {
    when (block) {
        is MdBlock.Heading -> Text(
            annotated(block.segments),
            style = when (block.level) {
                1 -> MaterialTheme.typography.titleLarge
                2 -> MaterialTheme.typography.titleMedium
                else -> MaterialTheme.typography.titleSmall
            },
            fontWeight = FontWeight.SemiBold,
        )
        is MdBlock.Paragraph -> Runs(block.segments, MaterialTheme.typography.bodyMedium, onLink)
        is MdBlock.Items -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.entries.forEach { entry ->
                Row(Modifier.fillMaxWidth()) {
                    Text(entry.marker, Modifier.width(22.dp), style = MaterialTheme.typography.bodyMedium)
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        entry.blocks.forEach { MdBlockView(it, onLink) }
                    }
                }
            }
        }
        is MdBlock.Quote -> Row(Modifier.fillMaxWidth()) {
            Box(
                Modifier
                    .width(3.dp)
                    .heightIn(min = 18.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                block.blocks.forEach { MdBlockView(it, onLink) }
            }
        }
        is MdBlock.Code -> Text(
            block.text,
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .horizontalScroll(rememberScrollState())
                .padding(8.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        )
        MdBlock.Rule -> HorizontalDivider()
        is MdBlock.Images -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            block.urls.forEach { RemoteImage(MdSegment.Image(it), onLink) }
        }
        is MdBlock.Entry -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            block.blocks.forEach { MdBlockView(it, onLink) }
        }
        is MdBlock.Table -> Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            block.rows.forEachIndexed { index, cells ->
                Row(Modifier.fillMaxWidth()) {
                    cells.forEach { cell ->
                        Text(
                            annotated(cell),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = if (block.header && index == 0) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun Runs(segments: List<MdSegment>, style: TextStyle, onLink: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        mdRuns(segments).forEach { run ->
            when (run) {
                is MdRun.Texts -> if (run.segments.any { it.text.isNotBlank() }) {
                    LinkedText(run.segments, style, onLink)
                }
                is MdRun.Image -> RemoteImage(run.image, onLink)
            }
        }
    }
}

@Composable
private fun LinkedText(segments: List<MdSegment.Text>, style: TextStyle, onLink: (String) -> Unit) {
    val text = annotated(segments)
    if (text.getStringAnnotations("url", 0, text.length).isEmpty()) {
        Text(text, style = style)
        return
    }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    Text(
        text = text,
        style = style,
        onTextLayout = { layout = it },
        modifier = Modifier.pointerInput(text) {
            detectTapGestures { position ->
                val result = layout ?: return@detectTapGestures
                val offset = result.getOffsetForPosition(position)
                val end = (offset + 1).coerceAtMost(text.length)
                text.getStringAnnotations("url", offset, end).firstOrNull()?.let { onLink(it.item) }
            }
        },
    )
}

@Composable
private fun annotated(segments: List<MdSegment>): AnnotatedString = buildAnnotatedString {
    segments.forEach { segment ->
        if (segment !is MdSegment.Text) return@forEach
        val style = SpanStyle(
            fontWeight = if (segment.bold) FontWeight.Bold else null,
            fontStyle = if (segment.italic) FontStyle.Italic else null,
            fontFamily = if (segment.code) FontFamily.Monospace else null,
            textDecoration = if (segment.link != null) TextDecoration.Underline else null,
            color = if (segment.link != null) MaterialTheme.colorScheme.primary else Color.Unspecified,
        )
        if (segment.link != null) {
            pushStringAnnotation(tag = "url", annotation = segment.link)
            withStyle(style) { append(segment.text) }
            pop()
        } else {
            withStyle(style) { append(segment.text) }
        }
    }
}

/**
 * 正文图片：加载中不占位（否则失败时会留下一大块空白），失败给一个可点的兜底链接。
 * Modrinth 正文大量引用 imgur，国内网络多半加载不出来，所以兜底必须能跳到浏览器。
 */
@Composable
private fun RemoteImage(image: MdSegment.Image, onLink: (String) -> Unit) {
    SubcomposeAsyncImage(
        model = image.url,
        contentDescription = image.alt.ifBlank { null },
        imageLoader = AddonIcons.loader(LocalContext.current),
        modifier = Modifier.fillMaxWidth().heightIn(max = 220.dp),
        contentScale = ContentScale.Inside,
        loading = {},
        error = { ImageFallback(image, onLink) },
        success = { SubcomposeAsyncImageContent(Modifier.clickable { onLink(image.link ?: image.url) }) },
    )
}

@Composable
private fun ImageFallback(image: MdSegment.Image, onLink: (String) -> Unit) {
    val target = image.link ?: image.url
    val host = image.link?.let { Uri.parse(it).host }
    Text(
        text = image.alt.ifBlank {
            if (host != null) "图片链接（$host）" else "图片加载失败，点此在浏览器打开"
        },
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        textDecoration = TextDecoration.Underline,
        modifier = Modifier.clickable { onLink(target) },
    )
}
