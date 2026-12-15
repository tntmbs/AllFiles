package com.allfiles.app.files

import com.allfiles.app.R

/**
 * The families of files behind the home screen's type buttons. Each one knows every [Kind] that belongs to it
 * (so a picked or listed file can be checked, whatever the picker did) and every MIME type to ask the system
 * picker for.
 */
enum class FileCategory(val label: Int, val icon: Kind, val kinds: Set<Kind>, val mimeTypes: Array<String>) {
    PDF(R.string.cat_pdf, Kind.PDF, setOf(Kind.PDF), arrayOf("application/pdf", "application/x-pdf")),

    DOCUMENTS(
        R.string.cat_documents, Kind.DOCX,
        setOf(Kind.DOCX, Kind.DOC, Kind.ODT, Kind.RTF, Kind.PLAIN_TEXT, Kind.MARKDOWN, Kind.EPUB),
        arrayOf(
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
            "application/vnd.ms-word.document.macroEnabled.12",
            "application/vnd.ms-word.template.macroEnabled.12",
            "application/msword",
            "application/vnd.oasis.opendocument.text",
            "application/vnd.oasis.opendocument.text-template",
            "application/rtf", "text/rtf",
            "text/plain", "text/markdown", "text/x-markdown",
            "application/epub+zip",
        ),
    ),

    SPREADSHEETS(
        R.string.cat_spreadsheets, Kind.XLSX,
        setOf(Kind.XLSX, Kind.XLS, Kind.ODS, Kind.CSV, Kind.TSV),
        arrayOf(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
            "application/vnd.ms-excel.sheet.macroEnabled.12",
            "application/vnd.ms-excel",
            "application/vnd.oasis.opendocument.spreadsheet",
            "application/vnd.oasis.opendocument.spreadsheet-template",
            "text/csv", "text/comma-separated-values", "application/csv", "text/tab-separated-values",
        ),
    ),

    SLIDES(
        R.string.cat_slides, Kind.PPTX,
        setOf(Kind.PPTX, Kind.PPT, Kind.ODP),
        arrayOf(
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
            "application/vnd.openxmlformats-officedocument.presentationml.template",
            "application/vnd.ms-powerpoint.presentation.macroEnabled.12",
            "application/vnd.ms-powerpoint",
            "application/vnd.oasis.opendocument.presentation",
            "application/vnd.oasis.opendocument.presentation-template",
        ),
    ),

    IMAGES(R.string.cat_images, Kind.IMAGE, setOf(Kind.IMAGE), arrayOf("image/*")),

    MEDIA(R.string.cat_media, Kind.AUDIO, setOf(Kind.AUDIO, Kind.VIDEO, Kind.MIDI), arrayOf("audio/*", "video/*", "application/x-midi")),
    ;

    fun matches(kind: Kind) = kind in kinds

    companion object {
        fun of(kind: Kind): FileCategory? = entries.firstOrNull { kind in it.kinds }
    }
}
