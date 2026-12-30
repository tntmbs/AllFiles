package com.allfiles.app.files

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocLook
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.DocxIO.BodyItem
import com.allfiles.app.files.office.ListKind
import com.allfiles.app.files.office.ParaAlign
import com.allfiles.app.ui.viewers.EditSteps
import com.allfiles.app.ui.viewers.office.Mark
import com.allfiles.app.ui.viewers.office.RichPara
import org.apache.poi.xwpf.usermodel.XWPFDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

class WordFormatTest {
    init { WordEditTest.stax() }

    private fun bytes(doc: XWPFDocument) = ByteArrayOutputStream().also { doc.write(it) }.toByteArray()
    private fun paras(b: ByteArray) = DocxIO.read(b).filterIsInstance<DocBlock.Para>()
    private fun rich(b: ByteArray) = paras(b).map { RichPara.from(it) }
    private fun save(b: ByteArray, p: List<RichPara>, originals: Set<Int> = p.mapNotNull { it.origIndex }.toSet()) =
        DocxIO.write(b, p.map { it.toEdit() }, originals)
    private fun RichPara.pick(word: String) = value.text.indexOf(word).let { select(TextRange(it, it + word.length)) }

    private fun doc(vararg lines: String) = XWPFDocument().let { d ->
        for (l in lines) d.createParagraph().createRun().let { it.setText(l); it.fontFamily = "Arial" }
        bytes(d)
    }

    @Test fun sizeColourAndStrikeSurviveSaving() {
        val b = doc("one two שלוש")
        val p = rich(b)
        p[0].pick("two")
        p[0].change { it.copy(size = 20f, color = "FF0000") }
        p[0].toggle(Mark.STRIKE)
        val out = save(b, p)
        val runs = paras(out)[0].runs
        assertEquals("one two שלוש", paras(out)[0].text)
        val two = runs.single { it.text == "two" }
        assertEquals(20f, two.size); assertEquals("FF0000", two.color); assertTrue(two.strike)
        assertNull(runs.first().size)
        // The font, which the app doesn't show, is kept on every part.
        XWPFDocument(ByteArrayInputStream(out)).use { d -> assertTrue(d.paragraphs[0].runs.all { it.fontFamily == "Arial" }) }
        // And back to normal.
        val again = rich(out)
        again[0].select(TextRange(0, 12))
        again[0].change { it.copy(size = null, color = null, strike = false) }
        assertTrue(paras(save(out, again))[0].runs.all { it.size == null && it.color == null && !it.strike })
    }

    @Test fun alignment() {
        val b = doc("a", "b", "c", "d")
        val p = rich(b)
        p[1].changeAlign(ParaAlign.CENTER); p[2].changeAlign(ParaAlign.END); p[3].changeAlign(ParaAlign.JUSTIFY)
        assertTrue(p[1].anyChange); assertFalse(p[0].anyChange)
        assertEquals(listOf(ParaAlign.START, ParaAlign.CENTER, ParaAlign.END, ParaAlign.JUSTIFY), paras(save(b, p)).map { it.align })
    }

    @Test fun lists() {
        val b = doc("a", "b", "c", "text", "x", "y")
        val p = rich(b)
        p[0].changeList(ListKind.NUMBER); p[1].changeList(ListKind.NUMBER); p[2].changeList(ListKind.NUMBER, 1)
        p[4].changeList(ListKind.BULLET); p[5].changeList(ListKind.NUMBER)
        assertEquals(listOf("1.", "2.", "1.", null, "•", "1."), RichPara.prefixes(p))
        val out = save(b, p)
        val back = paras(out)
        assertEquals(listOf("1.", "2.", "1.", null, "•", "1."), back.map { it.listPrefix })
        assertEquals(1, back[2].listLevel)
        // Out of the list again.
        val q = rich(out)
        q[0].changeList(ListKind.NONE)
        assertNull(paras(save(out, q))[0].listPrefix)
        assertEquals("1.", paras(save(out, q))[1].listPrefix)
    }

    @Test fun linksCanBeAddedChangedAndRemoved() {
        val b = doc("see our site now")
        val p = rich(b)
        p[0].pick("our site")
        p[0].setLink("our site", "https://example.com/a?b=1&c=2")
        val out = save(b, p)
        val back = paras(out)[0]
        assertEquals("see our site now", back.text)
        assertEquals("https://example.com/a?b=1&c=2", back.runs.single { it.link != null }.link)
        assertNotNull(back.editIndex)
        val q = RichPara.from(back)
        q.select(TextRange(7))
        assertEquals("our site", q.linkText())
        q.setLink("the page", "mailto:a@example.com")
        val out2 = save(out, listOf(q))
        assertEquals("see the page now", paras(out2)[0].text)
        assertEquals("mailto:a@example.com", paras(out2)[0].runs.single { it.link != null }.link)
        val r = rich(out2)[0]
        r.select(TextRange(7))
        r.setLink(r.linkText(), "")
        val last = paras(save(out2, listOf(r)))[0]
        assertEquals("see the page now", last.text)
        assertTrue(last.runs.all { it.link == null && !it.underline && it.color == null })
    }

    @Test fun typingNextToALinkDoesntExtendIt() {
        val p = RichPara(0, "ab", listOf(DocLook(link = "https://x.y"), DocLook(link = "https://x.y")), 0)
        p.onValueChange(TextFieldValue("ab!", TextRange(3)))
        assertNull(p.looks[2].link)
        p.onValueChange(TextFieldValue("a-b!", TextRange(2)))
        assertEquals("https://x.y", p.looks[1].link)
    }

    @Test fun newPicturesAndTablesGoWhereTheyWerePut() {
        val b = doc("first", "second")
        val p = rich(b)
        val gap = RichPara.empty()
        val items = listOf(
            BodyItem.NewTable(listOf(listOf("a", "ב"), listOf("c", ""))), BodyItem.Para(gap.toEdit()),
            BodyItem.Para(p[0].toEdit()), BodyItem.NewPicture(WordEditTest.PNG, "image/png", 0.5f), BodyItem.Para(p[1].toEdit()),
            BodyItem.NewTable(listOf(listOf("z"))), BodyItem.Para(RichPara.empty().toEdit()),
        )
        val out = DocxIO.writeBody(b, items, setOf(0, 1))
        val shape = DocxIO.read(out).map { when (it) { is DocBlock.Para -> it.text; is DocBlock.Table -> it.rows.toString(); is DocBlock.Picture -> "picture" } }.filter { it.isNotEmpty() }
        assertEquals(listOf("[[a, ב], [c, ]]", "first", "picture", "second", "[[z]]"), shape)
        assertTrue(DocxIO.read(out).filterIsInstance<DocBlock.Table>().all { it.editIndex != null })
        // Saving again leaves it as it is, and a paragraph can go right after the first table.
        val placed = DocxIO.readPlaced(out)
        val table = placed.first { it.block is DocBlock.Table }
        val rest = placed.filter { it !== table }.map { (block, at) -> if (block is DocBlock.Para && block.editIndex != null) BodyItem.Para(RichPara.from(block).toEdit()) else BodyItem.Kept(at) }
        val added = RichPara.empty().also { it.onValueChange(TextFieldValue("after table")) }
        val originals = placed.mapNotNull { (it.block as? DocBlock.Para)?.editIndex }.toSet()
        val out2 = DocxIO.writeBody(out, listOf(BodyItem.Kept(table.body), BodyItem.Para(added.toEdit())) + rest, originals)
        val back = DocxIO.read(out2)
        assertEquals("after table", (back[1] as DocBlock.Para).text)
        assertEquals(2, back.count { it is DocBlock.Table })
    }

    @Test fun newListItemContinuesTheList() {
        val b = doc("a", "b")
        val p = rich(b)
        p[0].changeList(ListKind.NUMBER); p[1].changeList(ListKind.NUMBER)
        val out = save(b, p)
        val q = rich(out)
        val added = RichPara.empty(q[1]).also { it.onValueChange(TextFieldValue("c")) }
        assertEquals(listOf("1.", "2.", "3."), RichPara.prefixes(q + added))
        assertEquals(listOf("1.", "2.", "3."), paras(save(out, q + added)).map { it.listPrefix })
    }

    @Test fun undoAndRedo() {
        var text = "a"
        var clock = 0L
        val steps = EditSteps(now = { clock }, capture = { text }, restore = { text = it })
        fun type(t: String, tag: Any? = "x") { steps.before(tag); text = t }
        type("ab"); clock += 100; type("abc") // one step
        clock += 5000; type("abcd")
        type("AI", null)
        val ai = steps.last
        type("AI!")
        steps.undoTo(ai)
        assertEquals("abcd", text)
        steps.redo(); steps.redo(); assertEquals("AI!", text); assertFalse(steps.canRedo)
        repeat(3) { steps.undo() }
        assertEquals("abc", text)
        steps.undo(); assertEquals("a", text); assertFalse(steps.canUndo)
        type("new"); assertFalse(steps.canRedo)
        steps.undoTo("something else"); assertEquals("new", text)
    }
}
