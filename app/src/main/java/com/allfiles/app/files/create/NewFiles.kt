package com.allfiles.app.files.create

import com.allfiles.app.files.Kind
import com.allfiles.app.files.office.DocBlock
import com.allfiles.app.files.office.DocRun
import com.allfiles.app.files.office.DocxIO
import com.allfiles.app.files.office.SheetIO
import com.allfiles.app.files.office.SlideModel
import com.allfiles.app.files.office.SlidesIO
import com.allfiles.app.files.office.TextBoxModel
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import org.apache.poi.ss.usermodel.BorderStyle
import org.apache.poi.ss.usermodel.FillPatternType
import org.apache.poi.ss.usermodel.IndexedColors
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** The empty files the app can make. Each one opens in the app's own editor right away. */
enum class NewType(val ext: String, val mime: String, val kind: Kind) {
    DOCUMENT("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", Kind.DOCX),
    SPREADSHEET("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", Kind.XLSX),
    PRESENTATION("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation", Kind.PPTX),
    TEXT("txt", "text/plain", Kind.PLAIN_TEXT),
    PDF("pdf", "application/pdf", Kind.PDF),
    MARKDOWN("md", "text/markdown", Kind.MARKDOWN),
    CSV("csv", "text/csv", Kind.CSV),
    HTML("html", "text/html", Kind.HTML),
    CONTACT("vcf", "text/x-vcard", Kind.VCARD),
    CALENDAR("ics", "text/calendar", Kind.ICALENDAR),
}

enum class Template(val type: NewType) {
    ASSIGNMENT(NewType.DOCUMENT),
    RESUME(NewType.DOCUMENT),
    LETTER(NewType.DOCUMENT),
    LAB_REPORT(NewType.DOCUMENT),
    MEETING_NOTES(NewType.DOCUMENT),
    WEEKLY_SCHEDULE(NewType.SPREADSHEET),
    SHOPPING_LIST(NewType.SPREADSHEET),
    BUDGET(NewType.SPREADSHEET),
    GRADES(NewType.SPREADSHEET),
    CLASS_PRESENTATION(NewType.PRESENTATION),
}

object NewFiles {

    /** An empty file of [type]. [he]: Hebrew layout (right-to-left sheet, Hebrew placeholders). */
    fun blank(type: NewType, he: Boolean): ByteArray = when (type) {
        NewType.DOCUMENT -> DocxIO.create(emptyList())
        NewType.SPREADSHEET -> sheet(if (he) "גיליון 1" else "Sheet1", he, emptyList())
        NewType.PRESENTATION -> SlidesIO.create(listOf(slide(1, if (he) "כותרת" else "Title", emptyList())))
        NewType.TEXT, NewType.MARKDOWN -> ByteArray(0)
        // A byte order mark, so Excel shows Hebrew typed later correctly.
        NewType.CSV -> ("﻿" + if (he) "עמודה 1,עמודה 2,עמודה 3\r\n,,\r\n" else "Column 1,Column 2,Column 3\r\n,,\r\n").toByteArray()
        NewType.HTML -> {
            val title = if (he) "דף חדש" else "New page"
            val lang = if (he) "lang=\"he\" dir=\"rtl\"" else "lang=\"en\" dir=\"ltr\""
            "<!DOCTYPE html>\n<html $lang>\n<head>\n  <meta charset=\"utf-8\">\n  <title>$title</title>\n</head>\n<body>\n  <h1>$title</h1>\n  <p></p>\n</body>\n</html>\n".toByteArray()
        }
        NewType.PDF -> PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle.A4))
            ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
        }
        NewType.CONTACT -> {
            val name = if (he) "איש קשר חדש" else "New contact"
            "BEGIN:VCARD\r\nVERSION:3.0\r\nN:;$name;;;\r\nFN:$name\r\nEND:VCARD\r\n".toByteArray()
        }
        NewType.CALENDAR -> {
            val day = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
            listOf(
                "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//AllFiles//EN", "BEGIN:VEVENT", "UID:${UUID.randomUUID()}", "DTSTAMP:${day}T000000Z",
                "DTSTART:${day}T090000", "DTEND:${day}T100000", "SUMMARY:" + (if (he) "אירוע חדש" else "New event"), "END:VEVENT", "END:VCALENDAR", "",
            ).joinToString("\r\n").toByteArray()
        }
    }

    fun fromTemplate(t: Template, he: Boolean): ByteArray {
        fun s(en: String, heb: String) = if (he) heb else en
        return when (t) {
            Template.ASSIGNMENT -> DocxIO.create(
                listOf(
                    h(1, s("Assignment title", "כותרת העבודה")),
                    field(s("Name", "שם")), field(s("Class", "כיתה")), field(s("Subject", "מקצוע")),
                    field(s("Teacher", "שם המורה")), field(s("Date", "תאריך")),
                    h(2, s("Introduction", "מבוא")),
                    p(s("What is this assignment about, and why does it matter?", "על מה העבודה, ולמה זה חשוב?")),
                    h(2, s("Main part", "גוף העבודה")),
                    p(s("First point, with examples.", "נקודה ראשונה, עם דוגמאות.")),
                    p(s("Second point, with examples.", "נקודה שנייה, עם דוגמאות.")),
                    h(2, s("Conclusion", "סיכום")), p(s("What did you find out?", "מה המסקנה?")),
                    h(2, s("Sources", "מקורות")), li("1.", s("Author, title, year.", "שם המחבר, שם המקור, שנה.")),
                ),
            )
            Template.RESUME -> DocxIO.create(
                listOf(
                    h(1, s("Full name", "שם מלא")), p(s("Phone  |  Email  |  City", "טלפון  |  אימייל  |  עיר")),
                    h(2, s("About me", "קצת עליי")),
                    p(s("Two or three sentences about you and what you're looking for.", "שניים-שלושה משפטים על עצמך ועל העבודה הרצויה.")),
                    h(2, s("Experience", "ניסיון")), bold(s("Role, workplace (2024–today)", "תפקיד, מקום עבודה (2024–היום)")),
                    li("•", s("What you did and achieved", "תחומי אחריות והישגים")),
                    h(2, s("Education", "השכלה")), bold(s("School, years", "בית ספר, שנים")), li("•", s("Main subjects", "מקצועות עיקריים")),
                    h(2, s("Skills", "כישורים")), li("•", s("Languages", "שפות")), li("•", s("Computer skills", "ידע במחשבים")),
                    h(2, s("Volunteering", "התנדבות")), li("•", s("Where and what", "איפה ובמה")),
                ),
            )
            Template.LETTER -> DocxIO.create(
                listOf(
                    p(s("Date", "תאריך")), p(s("To: ", "לכבוד: ")), p(""), bold(s("Subject: ", "הנדון: ")), p(""),
                    p(s("Hello,", "שלום רב,")), p(""), p(s("Write your letter here.", "כאן כותבים את המכתב.")), p(""),
                    p(s("Thank you,", "בברכה,")), p(s("Your name", "השם שלך")),
                ),
            )
            Template.LAB_REPORT -> DocxIO.create(
                listOf(
                    h(1, s("Lab report", "דוח מעבדה")), field(s("Names", "שמות")), field(s("Date", "תאריך")),
                    h(2, s("Research question", "שאלת החקר")), p(""), h(2, s("Hypothesis", "השערה")), p(""),
                    h(2, s("Materials", "חומרים וציוד")), li("•", " "), h(2, s("Method", "מהלך הניסוי")), li("1.", " "), li("2.", " "),
                    h(2, s("Results", "תוצאות")),
                    DocBlock.Table(
                        listOf(
                            listOf(s("Measurement", "מדידה"), s("Value", "ערך"), s("Notes", "הערות")),
                            listOf("1", "", ""), listOf("2", "", ""), listOf("3", "", ""),
                        ),
                    ),
                    h(2, s("Conclusions", "מסקנות")), p(""),
                ),
            )
            Template.MEETING_NOTES -> DocxIO.create(
                listOf(
                    h(1, s("Meeting notes", "סיכום פגישה")), field(s("Date", "תאריך")), field(s("People", "משתתפים")),
                    h(2, s("Topics", "נושאים")), li("•", " "), h(2, s("Decisions", "החלטות")), li("•", " "), h(2, s("To do", "משימות")),
                    DocBlock.Table(listOf(listOf(s("Task", "משימה"), s("Who", "אחראי"), s("Until", "עד מתי")), listOf("", "", ""), listOf("", "", ""))),
                ),
            )
            Template.WEEKLY_SCHEDULE -> {
                val days = if (he) listOf("ראשון", "שני", "שלישי", "רביעי", "חמישי", "שישי", "שבת")
                else listOf("Sunday", "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday")
                val hours = (8..20).map { listOf("%02d:00".format(Locale.US, it)) + List(7) { "" } }
                sheet(s("Week", "שבוע"), he, listOf(listOf(s("Time", "שעה")) + days) + hours)
            }
            Template.SHOPPING_LIST -> sheet(
                s("Shopping", "קניות"), he,
                listOf(listOf(s("Item", "מוצר"), s("Amount", "כמות"), s("Price", "מחיר"), s("Total", "סה\"כ"), s("Bought", "נקנה"))) +
                    (2..16).map { listOf("", "", "", "=IF(B$it=\"\",\"\",B$it*C$it)", "") } +
                    listOf(listOf(s("Total", "סה\"כ"), "", "", "=SUM(D2:D16)", "")),
                totalRow = true,
            )
            Template.BUDGET -> {
                val head = listOf(s("Planned", "מתוכנן"), s("Actual", "בפועל"), s("Difference", "הפרש"))
                fun row(name: String, r: Int) = listOf(name, "", "", "=C$r-B$r")
                sheet(
                    s("Budget", "תקציב"), he,
                    listOf(
                        listOf(s("Income", "הכנסות")) + head,
                        row(s("Allowance", "דמי כיס"), 2), row(s("Work", "עבודה"), 3), row(s("Other", "אחר"), 4),
                        listOf(s("Total income", "סך ההכנסות"), "=SUM(B2:B4)", "=SUM(C2:C4)", "=C5-B5"),
                        emptyList(),
                        listOf(s("Expenses", "הוצאות")) + head,
                        row(s("Food", "אוכל"), 8), row(s("Transport", "נסיעות"), 9), row(s("Fun", "בילויים"), 10), row(s("Other", "אחר"), 11),
                        listOf(s("Total expenses", "סך ההוצאות"), "=SUM(B8:B11)", "=SUM(C8:C11)", "=C12-B12"),
                        emptyList(),
                        listOf(s("Left over", "נשאר"), "=B5-B12", "=C5-C12", "=C14-B14"),
                    ),
                    totalRow = true, boldRows = setOf(4, 6, 11),
                )
            }
            Template.GRADES -> sheet(
                s("Grades", "ציונים"), he,
                listOf(listOf(s("Subject", "מקצוע"), s("Test 1", "מבחן 1"), s("Test 2", "מבחן 2"), s("Test 3", "מבחן 3"), s("Assignments", "עבודות"), s("Average", "ממוצע"))) +
                    (2..13).map { listOf("", "", "", "", "", "=IF(COUNT(B$it:E$it)=0,\"\",AVERAGE(B$it:E$it))") } +
                    listOf(listOf(s("Overall average", "ממוצע כללי"), "", "", "", "", "=IF(COUNT(F2:F13)=0,\"\",AVERAGE(F2:F13))")),
                totalRow = true,
            )
            Template.CLASS_PRESENTATION -> SlidesIO.create(
                listOf(
                    slide(1, s("Presentation title", "כותרת המצגת"), listOf(s("Your name, class, date", "שם, כיתה, תאריך"))),
                    slide(2, s("What we'll talk about", "על מה נדבר"), listOf(s("First topic", "נושא ראשון"), s("Second topic", "נושא שני"), s("Summary", "סיכום"))),
                    slide(3, s("First topic", "נושא ראשון"), listOf(s("Main idea", "הרעיון המרכזי"), s("Example", "דוגמה"))),
                    slide(4, s("Second topic", "נושא שני"), listOf(s("Main idea", "הרעיון המרכזי"), s("Example", "דוגמה"))),
                    slide(5, s("Summary", "סיכום"), listOf(s("What to remember", "מה חשוב לזכור"))),
                    slide(6, s("Questions?", "שאלות?"), listOf(s("Thank you for listening", "תודה על ההקשבה"))),
                ),
            )
        }
    }

    /** A formatted one-sheet workbook; cells starting with "=" are formulas. */
    fun sheet(
        name: String, rtl: Boolean, rows: List<List<String>>,
        totalRow: Boolean = false, boldRows: Set<Int> = emptySet(),
    ): ByteArray = XSSFWorkbook().use { wb ->
        val sh = wb.createSheet(org.apache.poi.ss.util.WorkbookUtil.createSafeSheetName(name))
        sh.isRightToLeft = rtl
        val boldFont = wb.createFont().apply { bold = true }
        val headStyle = wb.createCellStyle().apply {
            setFont(boldFont)
            fillForegroundColor = IndexedColors.LIGHT_CORNFLOWER_BLUE.index
            fillPattern = FillPatternType.SOLID_FOREGROUND
            borderBottom = BorderStyle.THIN
        }
        val boldStyle = wb.createCellStyle().apply { setFont(boldFont); borderTop = BorderStyle.THIN }
        rows.forEachIndexed { r, row ->
            row.forEachIndexed { c, v ->
                if (v.isNotEmpty()) SheetIO.setCell(wb, sh, r, c, v)
                val style = when {
                    r == 0 -> headStyle
                    r in boldRows || (totalRow && r == rows.lastIndex) -> boldStyle
                    else -> null
                }
                if (style != null) {
                    val xr = sh.getRow(r) ?: sh.createRow(r)
                    (xr.getCell(c) ?: xr.createCell(c)).cellStyle = style
                }
            }
        }
        // Widths by the longest text (in 1/256 of a character).
        for (c in 0 until (rows.maxOfOrNull { it.size } ?: 0)) {
            val longest = rows.maxOf { row -> row.getOrNull(c)?.takeIf { !it.startsWith("=") }?.length ?: 0 }
            sh.setColumnWidth(c, (longest + 4).coerceIn(10, 50) * 256)
        }
        SheetIO.recalc(wb)
        ByteArrayOutputStream().also { wb.write(it) }.toByteArray()
    }

    private fun p(text: String) = DocBlock.Para(listOf(DocRun(text)))
    private fun bold(text: String) = DocBlock.Para(listOf(DocRun(text, bold = true)))
    private fun h(level: Int, text: String) = DocBlock.Para(listOf(DocRun(text)), heading = level)
    private fun li(marker: String, text: String) = DocBlock.Para(listOf(DocRun(text)), listPrefix = marker)
    private fun field(label: String) = DocBlock.Para(listOf(DocRun("$label: ", bold = true)))
    private fun slide(n: Int, title: String, lines: List<String>) = SlideModel(n, title, listOf(TextBoxModel(lines)), emptyList())
}
