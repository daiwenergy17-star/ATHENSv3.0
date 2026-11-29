package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.ui.theme.BorderHologram
import com.example.ui.theme.DeepNavySurface
import com.example.ui.theme.EmeraldNominal
import com.example.ui.theme.HighSurface
import com.example.ui.theme.HolographicCyan
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay

private sealed interface MarkdownBlock {
    data class TextSection(val lines: List<String>) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
}

@Composable
fun MarkdownText(
    markdown: String,
    modifier: Modifier = Modifier,
    baseStyle: TextStyle = MaterialTheme.typography.bodyLarge,
    textColor: Color = MaterialTheme.colorScheme.onSurface
) {
    val blocks = remember(markdown) { splitMarkdownBlocks(markdown) }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.CodeBlock -> {
                    CodeBlockCard(language = block.language, code = block.code)
                }
                is MarkdownBlock.TextSection -> {
                    MarkdownLinesSection(
                        lines = block.lines,
                        baseStyle = baseStyle,
                        textColor = textColor
                    )
                }
            }
        }
    }
}

@Composable
private fun MarkdownLinesSection(
    lines: List<String>,
    baseStyle: TextStyle,
    textColor: Color
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        lines.forEach { rawLine ->
            val trimmed = rawLine.trimStart()
            when {
                trimmed.isEmpty() -> {
                    Spacer(modifier = Modifier.height(2.dp))
                }
                trimmed.startsWith("### ") -> {
                    Text(
                        text = parseInlineMarkdown(
                            trimmed.removePrefix("### ").trim(),
                            textColor = HolographicCyan,
                            codeColor = HolographicCyan,
                            codeBackground = HighSurface
                        ),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = HolographicCyan
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        text = parseInlineMarkdown(
                            trimmed.removePrefix("## ").trim(),
                            textColor = HolographicCyan,
                            codeColor = HolographicCyan,
                            codeBackground = HighSurface
                        ),
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = HolographicCyan
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        text = parseInlineMarkdown(
                            trimmed.removePrefix("# ").trim(),
                            textColor = HolographicCyan,
                            codeColor = HolographicCyan,
                            codeBackground = HighSurface
                        ),
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                        color = HolographicCyan
                    )
                }
                trimmed.startsWith("> ") -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(HighSurface.copy(alpha = 0.55f), RoundedCornerShape(6.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(18.dp)
                                .background(HolographicCyan, RoundedCornerShape(2.dp))
                        )
                        Text(
                            text = parseInlineMarkdown(
                                trimmed.removePrefix("> ").trim(),
                                textColor = TextSecondary,
                                codeColor = HolographicCyan,
                                codeBackground = HighSurface
                            ),
                            style = baseStyle.copy(fontStyle = FontStyle.Italic),
                            color = TextSecondary
                        )
                    }
                }
                trimmed.startsWith("- ") || trimmed.startsWith("* ") -> {
                    val content = trimmed.drop(2).trimStart()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = "•",
                            style = baseStyle.copy(fontWeight = FontWeight.Bold),
                            color = HolographicCyan
                        )
                        Text(
                            text = parseInlineMarkdown(
                                content,
                                textColor = textColor,
                                codeColor = HolographicCyan,
                                codeBackground = HighSurface
                            ),
                            style = baseStyle,
                            color = textColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                isNumberedListItem(trimmed) -> {
                    val dotIndex = trimmed.indexOf(". ")
                    val prefix = trimmed.substring(0, dotIndex + 1)
                    val content = trimmed.substring(dotIndex + 2).trimStart()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = prefix,
                            style = baseStyle.copy(
                                fontFamily = JetBrainsMonoFontFamily,
                                fontWeight = FontWeight.SemiBold
                            ),
                            color = HolographicCyan
                        )
                        Text(
                            text = parseInlineMarkdown(
                                content,
                                textColor = textColor,
                                codeColor = HolographicCyan,
                                codeBackground = HighSurface
                            ),
                            style = baseStyle,
                            color = textColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                trimmed == "---" || trimmed == "***" -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(1.dp)
                            .background(BorderHologram)
                    )
                }
                else -> {
                    Text(
                        text = parseInlineMarkdown(
                            rawLine,
                            textColor = textColor,
                            codeColor = HolographicCyan,
                            codeBackground = HighSurface
                        ),
                        style = baseStyle,
                        color = textColor
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlockCard(
    language: String,
    code: String
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(code) { mutableStateOf(false) }

    LaunchedEffect(copied) {
        if (copied) {
            delay(1600L)
            copied = false
        }
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = ObsidianVoid,
        border = BorderStroke(1.dp, BorderHologram),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(DeepNavySurface)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = language.ifBlank { "CODE" }.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    color = HolographicCyan
                )
                IconButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(code))
                        copied = true
                    },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = if (copied) Icons.Default.Check else Icons.Default.ContentCopy,
                        contentDescription = stringResource(R.string.cd_copy_code),
                        tint = if (copied) EmeraldNominal else TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(12.dp)
            ) {
                Text(
                    text = code,
                    style = MaterialTheme.typography.bodySmall.copy(
                        fontFamily = JetBrainsMonoFontFamily,
                        lineHeight = 18.sp
                    ),
                    color = MaterialTheme.colorScheme.onSurface
                )
            }
        }
    }
}

private fun isNumberedListItem(line: String): Boolean {
    val dotIdx = line.indexOf(". ")
    if (dotIdx <= 0 || dotIdx > 4) return false
    return line.substring(0, dotIdx).all { it.isDigit() }
}

private fun splitMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val normalized = markdown.replace("\r\n", "\n")
    val lines = normalized.split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    val currentTextLines = mutableListOf<String>()
    val currentCodeLines = mutableListOf<String>()
    var inCodeBlock = false
    var codeLang = ""

    fun flushText() {
        if (currentTextLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.TextSection(currentTextLines.toList()))
            currentTextLines.clear()
        }
    }

    for (line in lines) {
        val trimmed = line.trimStart()
        if (trimmed.startsWith("```")) {
            if (!inCodeBlock) {
                flushText()
                inCodeBlock = true
                codeLang = trimmed.removePrefix("```").trim()
            } else {
                blocks.add(MarkdownBlock.CodeBlock(codeLang, currentCodeLines.joinToString("\n")))
                currentCodeLines.clear()
                inCodeBlock = false
                codeLang = ""
            }
        } else if (inCodeBlock) {
            currentCodeLines.add(line)
        } else {
            currentTextLines.add(line)
        }
    }

    if (inCodeBlock) {
        blocks.add(MarkdownBlock.CodeBlock(codeLang, currentCodeLines.joinToString("\n")))
    } else {
        flushText()
    }
    return blocks
}

internal fun parseInlineMarkdown(
    input: String,
    textColor: Color,
    codeColor: Color,
    codeBackground: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = input.length
    while (i < n) {
        when {
            input.startsWith("`", i) -> {
                val end = input.indexOf('`', i + 1)
                if (end != -1) {
                    withStyle(
                        SpanStyle(
                            fontFamily = JetBrainsMonoFontFamily,
                            color = codeColor,
                            background = codeBackground
                        )
                    ) {
                        append(input.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append('`')
                    i++
                }
            }
            input.startsWith("**", i) -> {
                val end = input.indexOf("**", i + 2)
                if (end != -1) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = textColor)) {
                        append(
                            parseInlineMarkdown(
                                input.substring(i + 2, end),
                                textColor,
                                codeColor,
                                codeBackground
                            )
                        )
                    }
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            input.startsWith("__", i) -> {
                val end = input.indexOf("__", i + 2)
                if (end != -1) {
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = textColor)) {
                        append(
                            parseInlineMarkdown(
                                input.substring(i + 2, end),
                                textColor,
                                codeColor,
                                codeBackground
                            )
                        )
                    }
                    i = end + 2
                } else {
                    append("__")
                    i += 2
                }
            }
            input[i] == '*' -> {
                val end = input.indexOf('*', i + 1)
                if (end != -1 && end > i + 1 && !input[i + 1].isWhitespace()) {
                    withStyle(SpanStyle(fontStyle = FontStyle.Italic, color = textColor)) {
                        append(input.substring(i + 1, end))
                    }
                    i = end + 1
                } else {
                    append('*')
                    i++
                }
            }
            else -> {
                append(input[i])
                i++
            }
        }
    }
}

object MarkdownSanitizer {
    private val codeFenceRegex = Regex("\\x60{3}[\\s\\S]*?\\x60{3}")
    private val unclosedFenceRegex = Regex("\\x60{3}[\\s\\S]*$")
    private val markdownLinkRegex = Regex("!?\\[([^\\]]+)]\\([^)]+\\)")
    private val referenceLinkRegex = Regex("\\[([^\\]]+)]\\[[^]]*]")
    private val inlineCodeRegex = Regex("\\x60([^\\x60]+)\\x60")
    private val headingRegex = Regex("(?m)^\\s*#{1,6}\\s*")
    private val bulletRegex = Regex("(?m)^\\s*[-*+]\\s+")
    private val orderedListRegex = Regex("(?m)^\\s*\\d+[.)]\\s+")
    private val blockquoteRegex = Regex("(?m)^\\s*>\\s?")
    private val italicUnderscoreRegex = Regex("(?<!\\w)_([^_]+)_(?!\\w)")
    private val strikeRegex = Regex("~~([^~]+)~~")
    private val htmlTagRegex = Regex("</?[A-Za-z][^>]*>")
    private val horizontalRuleRegex = Regex("(?m)^\\s*(?:---+|\\*\\*\\*+|___+)\\s*$")
    private val tableDividerRegex = Regex("(?m)^\\s*\\|?\\s*:?-{3,}:?\\s*(?:\\|\\s*:?-{3,}:?\\s*)+\\|?\\s*$")
    private val strayMarkdownCharsRegex = Regex("[*_\\x60#~]")
    private val multiBlankLinesRegex = Regex("\\n{3,}")
    private val multiSpaceRegex = Regex("[ \\t]{2,}")

    private fun normalize(markdown: String, forSpeech: Boolean): String {
        var text = markdown.replace("\\r\\n", "\\n")
        text = text.replace(codeFenceRegex, if (forSpeech) " " else "\\n")
        text = text.replace(unclosedFenceRegex, " ")
        text = text
            .replace(markdownLinkRegex, "$1")
            .replace(referenceLinkRegex, "$1")
            .replace(inlineCodeRegex, "$1")
            .replace(htmlTagRegex, "")
            .replace(horizontalRuleRegex, "")
            .replace(tableDividerRegex, "")
            .replace(headingRegex, "")
            .replace(bulletRegex, if (forSpeech) " " else "• ")
            .replace(orderedListRegex, if (forSpeech) " " else "• ")
            .replace(blockquoteRegex, "")
            .replace(italicUnderscoreRegex, "$1")
            .replace(strikeRegex, "$1")
            .replace("**", "")
            .replace("__", "")
            .replace(strayMarkdownCharsRegex, "")
            .replace("|", " ")
            .replace("•", if (forSpeech) " " else "•")
        text = text.replace(multiBlankLinesRegex, "\\n\\n")
        text = text.replace(multiSpaceRegex, " ")
        return text.trim()
    }

    fun stripForDisplay(markdown: String): String = normalize(markdown, forSpeech = false)

    fun stripForSpeech(markdown: String): String = normalize(markdown, forSpeech = true)
}
