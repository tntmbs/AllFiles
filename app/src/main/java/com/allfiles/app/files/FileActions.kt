package com.allfiles.app.files

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.content.FileProvider
import androidx.core.net.toFile
import androidx.print.PrintHelper
import com.allfiles.app.R
import java.io.FileOutputStream

/** Share, "Open with", and Print. */
object FileActions {

    fun authority(context: Context) = "${context.packageName}.fileprovider"

    /**
     * The URI to hand to another app. Files in our own storage go through FileProvider; content:// URIs
     * from the picker (or a temporary grant) are passed on directly.
     */
    fun shareableUri(context: Context, uri: Uri): Uri =
        if (uri.scheme == ContentResolver.SCHEME_FILE) FileProvider.getUriForFile(context, authority(context), uri.toFile())
        else uri

    /** Returns false if no app could handle it. */
    fun share(context: Context, uri: Uri, mime: String?, name: String): Boolean {
        val shareUri = shareableUri(context, uri)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mime ?: "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, shareUri)
            putExtra(Intent.EXTRA_TITLE, name)
            clipData = ClipData.newRawUri(name, shareUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return start(context, Intent.createChooser(send, context.getString(R.string.action_share)))
    }

    fun openWith(context: Context, uri: Uri, mime: String?): Boolean {
        val shareUri = shareableUri(context, uri)
        val view = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(shareUri, mime ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            clipData = ClipData.newRawUri("", shareUri)
        }
        // Always show the chooser and leave AllFiles out of it (the user is already here).
        val chooser = Intent.createChooser(view, context.getString(R.string.action_open_with)).apply {
            putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, arrayOf(android.content.ComponentName(context, com.allfiles.app.MainActivity::class.java)))
        }
        return start(context, chooser)
    }

    private fun start(context: Context, intent: Intent): Boolean = try {
        context.startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    }

    // ------------------------------------------------------------------ printing

    private fun printManager(context: Context) = context.getSystemService(Context.PRINT_SERVICE) as PrintManager

    /** Prints a PDF by streaming it directly to the print system. */
    fun printPdf(context: Context, uri: Uri, name: String) {
        val adapter = object : PrintDocumentAdapter() {
            override fun onLayout(
                oldAttributes: PrintAttributes?, newAttributes: PrintAttributes, cancellationSignal: CancellationSignal?,
                callback: LayoutResultCallback, extras: Bundle?,
            ) {
                if (cancellationSignal?.isCanceled == true) { callback.onLayoutCancelled(); return }
                val info = PrintDocumentInfo.Builder(name).setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).build()
                callback.onLayoutFinished(info, oldAttributes != newAttributes)
            }

            override fun onWrite(
                pages: Array<out PageRange>?, destination: ParcelFileDescriptor, cancellationSignal: CancellationSignal?,
                callback: WriteResultCallback,
            ) {
                try {
                    context.contentResolver.openInputStream(uri)!!.use { input ->
                        FileOutputStream(destination.fileDescriptor).use { input.copyTo(it) }
                    }
                    callback.onWriteFinished(arrayOf(PageRange.ALL_PAGES))
                } catch (e: Exception) {
                    callback.onWriteFailed(e.message)
                }
            }
        }
        printManager(context).print(name, adapter, null)
    }

    /** Prints an image with PrintHelper (scaled to fit the page). Returns false if it can't be decoded. */
    fun printImage(context: Context, uri: Uri, name: String): Boolean {
        val bitmap = try {
            // Decode at a sensible size so very large photos don't run out of memory.
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 4000 || bounds.outHeight / sample > 4000) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        } catch (_: Exception) {
            null
        } ?: return false
        PrintHelper(context).apply { scaleMode = PrintHelper.SCALE_MODE_FIT }.printBitmap(name, bitmap)
        return true
    }

    // Keeps the WebView alive until the print job has been handed over.
    private var printWebView: WebView? = null

    /** Prints HTML (text, code, tables, documents...) through a WebView. Must be called on the main thread. */
    fun printHtml(context: Context, html: String, name: String) {
        val webView = WebView(context)
        webView.settings.javaScriptEnabled = false
        webView.settings.blockNetworkLoads = true
        webView.settings.allowFileAccess = false
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String?) {
                val adapter = view.createPrintDocumentAdapter(name)
                printManager(context).print(name, adapter, PrintAttributes.Builder().build())
                printWebView = null
            }
        }
        webView.loadDataWithBaseURL(null, html, "text/html", "utf-8", null)
        printWebView = webView
    }
}
