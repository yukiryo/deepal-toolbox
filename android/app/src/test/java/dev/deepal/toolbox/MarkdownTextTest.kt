package dev.deepal.toolbox

import dev.deepal.toolbox.ui.MarkdownBlock
import dev.deepal.toolbox.ui.MarkdownInline
import dev.deepal.toolbox.ui.MarkdownParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownTextTest {

    @Test
    fun testHeadingsAndRulesAndQuotes() {
        val md = """
            # 一级标题
            ## 二级标题
            ### 三级标题
            ---
            > 第一行引用
            > 第二行引用
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(5, blocks.size)
        assertEquals(MarkdownBlock.Heading(1, listOf(MarkdownInline.Text("一级标题"))), blocks[0])
        assertEquals(MarkdownBlock.Heading(2, listOf(MarkdownInline.Text("二级标题"))), blocks[1])
        assertEquals(MarkdownBlock.Heading(3, listOf(MarkdownInline.Text("三级标题"))), blocks[2])
        assertEquals(MarkdownBlock.HorizontalRule, blocks[3])
        assertEquals(MarkdownBlock.Quote(listOf(MarkdownInline.Text("第一行引用\n第二行引用"))), blocks[4])
    }

    @Test
    fun testListsAndCodeBlock() {
        val md = """
            - 第一项
              - 嵌套项
            1. 步骤一
            2. 步骤二
            ```kotlin
            val x = 1
            ```
        """.trimIndent()

        val blocks = MarkdownParser.parse(md)
        assertEquals(5, blocks.size)
        assertEquals(MarkdownBlock.BulletItem(0, listOf(MarkdownInline.Text("第一项"))), blocks[0])
        assertEquals(MarkdownBlock.BulletItem(1, listOf(MarkdownInline.Text("嵌套项"))), blocks[1])
        assertEquals(MarkdownBlock.OrderedItem("1", 0, listOf(MarkdownInline.Text("步骤一"))), blocks[2])
        assertEquals(MarkdownBlock.OrderedItem("2", 0, listOf(MarkdownInline.Text("步骤二"))), blocks[3])
        assertEquals(MarkdownBlock.CodeBlock("kotlin", "val x = 1"), blocks[4])
    }

    @Test
    fun testInlineFormattingAndLinks() {
        val md = "- **新增功能**：支持 `Markdown`、*斜体*、~~旧版~~ 与 [发布页](https://github.com/yukiryo/deepal-toolbox/releases)"
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val item = blocks[0] as MarkdownBlock.BulletItem
        assertEquals(
            listOf(
                MarkdownInline.Bold(listOf(MarkdownInline.Text("新增功能"))),
                MarkdownInline.Text("：支持 "),
                MarkdownInline.InlineCode("Markdown"),
                MarkdownInline.Text("、"),
                MarkdownInline.Italic(listOf(MarkdownInline.Text("斜体"))),
                MarkdownInline.Text("、"),
                MarkdownInline.Strikethrough(listOf(MarkdownInline.Text("旧版"))),
                MarkdownInline.Text(" 与 "),
                MarkdownInline.Link("发布页", "https://github.com/yukiryo/deepal-toolbox/releases")
            ),
            item.inlines
        )
    }

    @Test
    fun testSafeUrlValidation() {
        assertTrue(MarkdownParser.isSafeWebUrl("https://github.com/yukiryo/deepal-toolbox"))
        assertTrue(MarkdownParser.isSafeWebUrl("http://example.com/a"))
        assertFalse(MarkdownParser.isSafeWebUrl("javascript:alert(1)"))
        assertFalse(MarkdownParser.isSafeWebUrl("file:///etc/passwd"))
        assertFalse(MarkdownParser.isSafeWebUrl("intent://scan/#Intent;end"))
    }

    @Test
    fun testUnclosedDelimitersAndBracesDoNotCrash() {
        val md = "普通文本 *未闭合 `未闭合代码 [未闭合链接(https://a.com) {a}{b}"
        val blocks = MarkdownParser.parse(md)
        assertEquals(1, blocks.size)
        val paragraph = blocks[0] as MarkdownBlock.Paragraph
        assertEquals(listOf(MarkdownInline.Text(md)), paragraph.inlines)
    }

    @Test
    fun testChangelogReleaseFormat() {
        val releaseNotes = """
            ### 新增
            
            - **首次安装新用户引导**：全新安装首次打开自动展示 3 步引导。
            
            ### 修复
            
            - 修正「应用自动缩放」运行状态文案中的多余空格。
            
            > 提示：下载后请核对 SHA256。
        """.trimIndent()

        val blocks = MarkdownParser.parse(releaseNotes)
        assertEquals(5, blocks.size)
        assertTrue(blocks[0] is MarkdownBlock.Heading)
        assertTrue(blocks[1] is MarkdownBlock.BulletItem)
        assertTrue(blocks[2] is MarkdownBlock.Heading)
        assertTrue(blocks[3] is MarkdownBlock.BulletItem)
        assertTrue(blocks[4] is MarkdownBlock.Quote)
    }
}
