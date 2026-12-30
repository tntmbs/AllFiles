package com.allfiles.app.files

/**
 * What kind of file something is. Each kind says which viewer opens it and what the user may do with it
 * (Edit / AI / Print), exactly as in the spec's section 5.
 */
enum class Kind(
    val group: Group,
    val editable: Boolean = false,
    val aiEditable: Boolean = false,
    val printable: Boolean = false,
) {
    // A. Text and code
    PLAIN_TEXT(Group.TEXT, editable = true, aiEditable = true, printable = true),
    MARKDOWN(Group.TEXT, editable = true, aiEditable = true, printable = true),
    HTML(Group.TEXT, editable = true, aiEditable = true, printable = true),
    CODE(Group.TEXT, editable = true, aiEditable = true, printable = true),
    DATA(Group.TEXT, editable = true, aiEditable = true, printable = true),

    // B. Tables
    CSV(Group.TABLE, editable = true, aiEditable = true, printable = true),
    TSV(Group.TABLE, editable = true, aiEditable = true, printable = true),

    // C. Office (new)
    DOCX(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    XLSX(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    PPTX(Group.OFFICE, editable = true, aiEditable = true, printable = true),

    // D. Old Office / OpenDocument / RTF
    XLS(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    DOC(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    PPT(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    ODT(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    ODS(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    ODP(Group.OFFICE, editable = true, aiEditable = true, printable = true),
    RTF(Group.OFFICE, editable = true, aiEditable = true, printable = true),

    // E. PDF
    PDF(Group.PDF, editable = true, printable = true),

    // F. Images (edit only for some extensions, see FileType.canEdit)
    IMAGE(Group.IMAGE, editable = true, printable = true),

    // G. Media
    VIDEO(Group.MEDIA),
    AUDIO(Group.MEDIA),
    MIDI(Group.MEDIA, editable = true),

    // H. Archives
    ARCHIVE(Group.ARCHIVE, editable = true),

    // I. Databases
    ACCESS_DB(Group.DATABASE, editable = true),
    SQLITE_DB(Group.DATABASE, editable = true),

    // J. Other types
    EPUB(Group.OTHER, editable = true, printable = true),
    VCARD(Group.OTHER, editable = true, printable = true),
    ICALENDAR(Group.OTHER, editable = true, printable = true),
    FONT(Group.OTHER),

    // K. Known but not supported
    GOOGLE_SHORTCUT(Group.UNSUPPORTED),
    UNSUPPORTED(Group.UNSUPPORTED),

    /** Not recognised: offer "Open as text" and the hex viewer. */
    UNKNOWN(Group.UNKNOWN),
}

enum class Group { TEXT, TABLE, OFFICE, PDF, IMAGE, MEDIA, ARCHIVE, DATABASE, OTHER, UNSUPPORTED, UNKNOWN }

/** Programming / data language, used by the syntax highlighter. */
enum class CodeLang {
    NONE, JAVA, KOTLIN, PYTHON, JAVASCRIPT, TYPESCRIPT, HTML, CSS, C, CPP, CSHARP, GO, RUST, PHP, RUBY,
    SWIFT, DART, LUA, SHELL, BATCH, POWERSHELL, SQL, R, JSON, XML, YAML, TOML, INI, PROPERTIES, GRADLE, MARKDOWN,
}

data class FileType(
    val kind: Kind,
    /** Lower-case extension without the dot, or "" when the name has none. */
    val extension: String,
    val lang: CodeLang = CodeLang.NONE,
) {
    val canEdit: Boolean
        get() = when (kind) {
            Kind.IMAGE -> extension in EDITABLE_IMAGE_EXTENSIONS
            Kind.AUDIO -> extension in com.allfiles.app.files.media.SongTags.EXTENSIONS
            else -> kind.editable
        }

    /** An SVG picture is text inside. */
    val isSvg: Boolean get() = kind == Kind.IMAGE && extension == "svg"
    val canAiEdit: Boolean get() = kind.aiEditable || isSvg
    val canPrint: Boolean get() = kind.printable

    companion object {
        val EDITABLE_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "bmp", "heic", "heif", "gif", "ico", "dng", "svg")
    }
}
