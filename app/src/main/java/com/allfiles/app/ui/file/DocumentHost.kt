package com.allfiles.app.ui.file

/**
 * What a viewer offers to the file screen's top bar: printing its content, and (for editable viewers)
 * entering edit mode and producing the bytes to save.
 */
interface DocumentHost {
    /** HTML for printing, or null if this viewer prints through the file URI (PDF, images) or can't print. */
    fun printHtml(): String? = null

    /** True when [printHtml] returns something (cheap to check, unlike building the HTML). */
    val canPrintHtml: Boolean get() = false

    val canEdit: Boolean get() = false
    val isEditing: Boolean get() = false
    val isDirty: Boolean get() = false

    fun startEditing() {}

    /** Leaves edit mode and throws away unsaved changes. */
    fun discardChanges() {}

    /** The file's new content in its original format. */
    suspend fun serialize(): ByteArray = throw UnsupportedOperationException()

    /**
     * Checks [bytes] from [serialize] before they are written: re-reads them in the file's own format and makes
     * sure nothing was lost. Returns null when they are fine, or a string resource explaining the problem (then
     * nothing is written and the user's file stays as it was).
     */
    suspend fun verify(bytes: ByteArray): Int? = null

    /** Called after a successful Save: the current content is now the saved content. */
    fun markSaved() {}

    /**
     * False when [serialize] produces a different format than the file has (e.g. an edited HEIC photo saved as
     * JPG): then only "Save as copy" is offered, so a file never gets content that doesn't match its name.
     */
    val canOverwrite: Boolean get() = true

    /** Suggested name and type for "Save as copy" (lets an editor change the extension). */
    fun copyTarget(name: String, mime: String?): Pair<String, String> = name to (mime ?: "application/octet-stream")

    // ---------------------------------------------------------------- AI editing

    /** True when this viewer can send its content to the AI and take the answer back. */
    val supportsAi: Boolean get() = false

    /** The content to send to the AI (from the editor if editing), or null if it can't be sent. */
    fun aiPayload(): com.allfiles.app.ai.AiPayload? = null

    /** Puts the AI's answer into the editor (entering edit mode). False if it doesn't fit this file. */
    suspend fun applyAi(result: com.allfiles.app.ai.AiPayload): Boolean = false

    /** Puts back what the editor had just before [applyAi]. */
    fun undoAi() {}

    /** True when the AI chat can at least answer questions about this file (it may not be able to change it). */
    val supportsAiChat: Boolean get() = supportsAi

    /**
     * The content the AI chat reads to answer questions (by default the same as [aiPayload]). While [supportsAi]
     * is true it must be complete and in the same shape as [applyAi] takes back.
     */
    fun aiContext(): com.allfiles.app.ai.AiPayload? = aiPayload()

    /**
     * What is sent with a question. The same as [aiContext] (it must be while [supportsAi] is true), but may take its
     * time: viewers whose text has to be read from the file first (PDF, EPUB, databases) do it here. Any size is
     * fine: of a large file only the parts that fit the question are sent.
     */
    suspend fun aiRead(): com.allfiles.app.ai.AiPayload? = aiContext()

    /** More of the file that helps to answer questions but isn't part of what [applyAi] takes: other sheets, notes... */
    suspend fun aiExtra(): String? = null

    /** Which part of the file [aiContext] is about (the open sheet's name), or null when it is the whole file. */
    val aiPart: String? get() = null

    /** Shows the part a suggested change was made for. False when the file doesn't have it any more. */
    suspend fun showAiPart(part: String?): Boolean = true
}
