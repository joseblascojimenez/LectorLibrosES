package com.lectorlibros.es

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.Charset
import java.util.zip.ZipFile

object BookParser {

    data class ParsedBook(
        val title: String,
        val format: String,
        val sentences: List<String>
    )

    fun parseUri(context: Context, uri: Uri): ParsedBook {
        val fileName = getFileName(context, uri) ?: "Libro"
        val lower = fileName.lowercase()
        val cleanTitle = fileName.substringBeforeLast('.').ifBlank { "Libro sin título" }

        val rawText = when {
            lower.endsWith(".epub") -> extractEpub(context, uri)
            lower.endsWith(".pdf") -> extractPdf(context, uri)
            else -> extractTxt(context, uri)
        }

        val format = when {
            lower.endsWith(".epub") -> "EPUB"
            lower.endsWith(".pdf") -> "PDF"
            else -> "TXT"
        }

        val sentences = TextChunker.splitIntoSentences(rawText)
        return ParsedBook(cleanTitle, format, sentences)
    }

    private fun getFileName(context: Context, uri: Uri): String? {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (nameIdx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(nameIdx)
            }
        }
        return uri.lastPathSegment
    }

    private fun extractTxt(context: Context, uri: Uri): String {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IllegalStateException("No se pudo abrir el archivo TXT")
        val utf8 = String(bytes, Charsets.UTF_8)
        return if (utf8.contains('�')) {
            String(bytes, Charset.forName("ISO-8859-1"))
        } else {
            utf8
        }
    }

    private fun extractPdf(context: Context, uri: Uri): String {
        PDFBoxResourceLoader.init(context.applicationContext)
        context.contentResolver.openInputStream(uri)?.use { input ->
            PDDocument.load(input).use { document ->
                val stripper = PDFTextStripper()
                stripper.sortByPosition = true
                return stripper.getText(document)
            }
        } ?: throw IllegalStateException("No se pudo abrir el archivo PDF")
    }

    private fun extractEpub(context: Context, uri: Uri): String {
        val tempFile = File(context.cacheDir, "temp_import_${System.currentTimeMillis()}.epub")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    input.copyTo(output)
                }
            } ?: throw IllegalStateException("No se pudo abrir el archivo EPUB")

            val sb = StringBuilder()
            ZipFile(tempFile).use { zip ->
                val containerEntry = zip.getEntry("META-INF/container.xml")
                val orderedPaths = mutableListOf<String>()

                if (containerEntry != null) {
                    val containerXml = zip.getInputStream(containerEntry).bufferedReader().use { it.readText() }
                    val containerDoc = Jsoup.parse(containerXml, "", Parser.xmlParser())
                    val opfPath = containerDoc.selectFirst("rootfile")?.attr("full-path")

                    if (!opfPath.isNullOrBlank()) {
                        val opfEntry = zip.getEntry(opfPath)
                        if (opfEntry != null) {
                            val opfDir = if (opfPath.contains('/')) opfPath.substringBeforeLast('/') + "/" else ""
                            val opfXml = zip.getInputStream(opfEntry).bufferedReader().use { it.readText() }
                            val opfDoc = Jsoup.parse(opfXml, "", Parser.xmlParser())

                            val manifestMap = mutableMapOf<String, String>()
                            for (item in opfDoc.select("manifest > item")) {
                                val id = item.attr("id")
                                val href = item.attr("href")
                                if (id.isNotBlank() && href.isNotBlank()) {
                                    manifestMap[id] = opfDir + href.substringBefore('#')
                                }
                            }

                            for (itemref in opfDoc.select("spine > itemref")) {
                                val idref = itemref.attr("idref")
                                val path = manifestMap[idref]
                                if (!path.isNullOrBlank()) {
                                    orderedPaths.add(path)
                                }
                            }
                        }
                    }
                }

                if (orderedPaths.isEmpty()) {
                    val entries = zip.entries()
                    while (entries.hasMoreElements()) {
                        val entry = entries.nextElement()
                        val name = entry.name.lowercase()
                        if (!entry.isDirectory && (name.endsWith(".xhtml") || name.endsWith(".html") || name.endsWith(".htm"))) {
                            orderedPaths.add(entry.name)
                        }
                    }
                    orderedPaths.sort()
                }

                for (path in orderedPaths) {
                    val entry = zip.getEntry(path) ?: continue
                    val html = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    val doc = Jsoup.parse(html)
                    doc.select("script, style, nav").remove()
                    val blocks = doc.select("h1, h2, h3, h4, p, div, li")
                    if (blocks.isNotEmpty()) {
                        for (el in blocks) {
                            if (el.tagName() == "div" && el.select("p, div").size > 1) continue
                            val text = el.text().trim()
                            if (text.isNotEmpty()) {
                                sb.append(text).append("

")
                            }
                        }
                    } else {
                        val bodyText = doc.body()?.text()?.trim().orEmpty()
                        if (bodyText.isNotEmpty()) {
                            sb.append(bodyText).append("

")
                        }
                    }
                }
            }
            return sb.toString()
        } finally {
            if (tempFile.exists()) tempFile.delete()
        }
    }
}
