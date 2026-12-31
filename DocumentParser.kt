package com.example.docreader

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.jsoup.Jsoup
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.zip.ZipInputStream

object DocumentParser {

    fun extractText(context: Context, uri: Uri): List<String> {
        val mimeType = context.contentResolver.getType(uri) ?: ""
        val path = uri.toString().lowercase()

        val rawText = when {
            mimeType == "application/pdf" || path.endsWith(".pdf") -> parsePdf(context, uri)
            mimeType == "application/epub+zip" || path.endsWith(".epub") -> parseEpub(context, uri)
            else -> parsePlainText(context, uri)
        }

        return rawText
            .split(Regex("(?<=[.!?])\\s+|\\n+"))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    private fun parsePdf(context: Context, uri: Uri): String {
        PDFBoxResourceLoader.init(context)
        context.contentResolver.openInputStream(uri)?.use { stream ->
            PDDocument.load(stream).use { document ->
                return PDFTextStripper().getText(document)
            }
        }
        return ""
    }

    private fun parseEpub(context: Context, uri: Uri): String {
        val sb = StringBuilder()
        context.contentResolver.openInputStream(uri)?.use { stream ->
            ZipInputStream(stream).use { zis ->
                var entry = zis.nextEntry
                while (entry != null) {
                    val name = entry.name.lowercase()
                    if (!entry.isDirectory && (name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm"))) {
                        val html = zis.readBytes().toString(Charsets.UTF_8)
                        sb.append(Jsoup.parse(html).text()).append("\n")
                    }
                    entry = zis.nextEntry
                }
            }
        }
        return sb.toString()
    }

    private fun parsePlainText(context: Context, uri: Uri): String {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            return BufferedReader(InputStreamReader(stream)).readText()
        }
        return ""
    }
}
