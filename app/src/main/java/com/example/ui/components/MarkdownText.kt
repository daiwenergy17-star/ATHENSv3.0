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
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.ObsidianVoid
import com.example.ui.theme.SovereignAmber
import com.example.ui.theme.TextSecondary
import kotlinx.coroutines.delay

private val MarkdownGoldAccent = Color(0xFFE6C687)
private val MarkdownBoldEmphasis = Color(0xFFF7EFE2)
private val MarkdownQuoteText = Color(0xFFA89E92)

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
                            textColor = MarkdownGoldAccent,
                            codeColor = MarkdownGoldAccent,
                            codeBackground = HighSurface
                        ),
                        style = baseStyle.copy(fontSize = 13.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold),
                        color = MarkdownGoldAccent
                    )
                }
                trimmed.startsWith("## ") -> {
                    Text(
                        text = parseInlineMarkdown(
                            trimmed.removePrefix("## ").trim(),
                            textColor = MarkdownGoldAccent,
                            codeColor = MarkdownGoldAccent,
                            codeBackground = HighSurface
                        ),
                        style = baseStyle.copy(fontSize = 14.5.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold),
                        color = MarkdownGoldAccent
                    )
                }
                trimmed.startsWith("# ") -> {
                    Text(
                        text = parseInlineMarkdown(
                            trimmed.removePrefix("# ").trim(),
                            textColor = MarkdownGoldAccent,
                            codeColor = MarkdownGoldAccent,
                            codeBackground = HighSurface
                        ),
                        style = baseStyle.copy(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold),
                        color = MarkdownGoldAccent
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
                                .width(2.5.dp)
                                .height(18.dp)
                                .background(SovereignAmber.copy(alpha = 0.75f), RoundedCornerShape(2.dp))
                        )
                        Text(
                            text = parseInlineMarkdown(
                                trimmed.removePrefix("> ").trim(),
                                textColor = MarkdownQuoteText,
                                codeColor = MarkdownGoldAccent,
                                codeBackground = HighSurface
                            ),
                            style = baseStyle.copy(fontStyle = FontStyle.Italic),
                            color = MarkdownQuoteText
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
                            color = MarkdownGoldAccent
                        )
                        Text(
                            text = parseInlineMarkdown(
                                content,
                                textColor = textColor,
                                codeColor = MarkdownGoldAccent,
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
                                fontWeight = FontWeight.Bold
                            ),
                            color = MarkdownGoldAccent
                        )
                        Text(
                            text = parseInlineMarkdown(
                                content,
                                textColor = textColor,
                                codeColor = MarkdownGoldAccent,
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
                            .background(SovereignAmber.copy(alpha = 0.20f))
                    )
                }
                else -> {
                    Text(
                        text = parseInlineMarkdown(
                            rawLine,
                            textColor = textColor,
                            codeColor = MarkdownGoldAccent,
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
        border = BorderStroke(0.9.dp, BorderHologram),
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
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color = MarkdownGoldAccent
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
                    val boldColor = if (textColor == MarkdownGoldAccent) textColor else MarkdownBoldEmphasis
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = boldColor)) {
                        append(
                            parseInlineMarkdown(
                                input.substring(i + 2, end),
                                boldColor,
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
                    val boldColor = if (textColor == MarkdownGoldAccent) textColor else MarkdownBoldEmphasis
                    withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = boldColor)) {
                        append(
                            parseInlineMarkdown(
                                input.substring(i + 2, end),
                                boldColor,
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
    private val codeFenceHeaderRegex = Regex("```[a-zA-Z0-9_+-]*\\s*")
    private val codeFenceRegex = Regex("```[\\s\\S]*?```")
    private val unclosedFenceRegex = Regex("```[\\s\\S]*$")
    private val markdownLinkRegex = Regex("\\[([^\\]]+)]\\([^)]+\\)")
    private val inlineCodeRegex = Regex("`([^`]+)`")
    private val headingRegex = Regex("(?m)^\\s*#{1,6}\\s*")
    private val bulletDashRegex = Regex("(?m)^\\s*[-*+]\\s+")
    private val blockquoteRegex = Regex("(?m)^\\s*>\\s?")
    private val italicUnderscoreRegex = Regex("(?<!\\w)_([^_]+)_(?!\\w)")
    private val horizontalRuleRegex = Regex("(?m)^\\s*(?:---|\\*\\*\\*|___)\\s*$")
    private val strayMarkdownCharsRegex = Regex("[*`#]")
    private val multiBlankLinesRegex = Regex("\\n{3,}")
    private val multiSpaceRegex = Regex("\\s+")
    private val emojiAndSymbolRegex = Regex("[\\p{So}\\p{Sk}\\p{Sm}\\uFE0F\\u200D]")

    fun stripForDisplay(markdown: String): String {
        return markdown
            .replace("\r\n", "\n")
            .replace(markdownLinkRegex, "$1")
            .replace(horizontalRuleRegex, "")
            .replace(codeFenceHeaderRegex, "")
            .replace("```", "")
            .replace(inlineCodeRegex, "$1")
            .replace(headingRegex, "")
            .replace(bulletDashRegex, "• ")
            .replace(blockquoteRegex, "")
            .replace(italicUnderscoreRegex, "$1")
            .replace("**", "")
            .replace("__", "")
            .replace(strayMarkdownCharsRegex, "")
            .replace(multiBlankLinesRegex, "\n\n")
            .trim()
    }

    fun stripForSpeech(markdown: String): String {
        return markdown
            // แปลงชื่อ ATHENS (ทุกกรณี) เป็นการอ่านออกเสียงภาษาไทยก่อนตัด markup อื่น
            .replace(Regex("(?i)\\bATHENS\\b"), "เอเธนส์")
            .replace(Regex("(?i)\\bviral\\b"), "ไวรัล")
            .replace(Regex("(?i)\\btools?\\b"), "ทูล")
            .replace(Regex("(?i)\\bswarm\\b"), "สวอร์ม")
            .replace(Regex("(?i)\\bshizuku\\b"), "ชิซูกุ")
            .replace(markdownLinkRegex, "$1")
            .replace(codeFenceRegex, " ")
            .replace(unclosedFenceRegex, " ")
            .replace(inlineCodeRegex, "$1")
            .replace(headingRegex, "")
            .replace(bulletDashRegex, " ")
            .replace(blockquoteRegex, "")
            .replace(italicUnderscoreRegex, "$1")
            .replace("**", "")
            .replace("__", "")
            // ตัดสตริงต่อท้ายชื่อไฟล์โมデルเทคนิค เช่น _multi-prefill-seq, _q8, _ekv4096
            .replace(Regex("(_(multi-prefill-seq|q8|ekv4096))\\b"), "")
            // ตัดโทเคน identifier แบบ snake_case ทั้งก้อน (เช่น get_device_telemetry, run_protocol)
            .replace(Regex("\\b[a-zA-Z][a-zA-Z0-9]*(?:_[a-zA-Z0-9]+)+\\b"), " ")
            // แปลงเครื่องหมาย _ ที่เหลือเป็นช่องว่างก่อนส่งอ่านออกเสียง
            .replace("_", " ")
            .replace(strayMarkdownCharsRegex, "")
            .replace("•", " ")
            .replace(emojiAndSymbolRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }
}
