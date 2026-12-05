package com.simaigateway.companion.dialer.search

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Extracts plain text from PDF and Word (.docx) documents for Library import & RAG indexing.
 */
object DocumentExtractor {
    private val pdfInitialized = AtomicBoolean(false)

    fun extractPdf(context: Context, input: InputStream): String {
        if (pdfInitialized.compareAndSet(false, true)) {
            PDFBoxResourceLoader.init(context.applicationContext)
        }
        PDDocument.load(input).use { doc ->
            val stripper = PDFTextStripper().apply { sortByPosition = true }
            val text = stripper.getText(doc).orEmpty().trim()
            return text.ifBlank { "[Empty or scanned PDF: no selectable text found]" }
        }
    }

    fun extractDocx(input: InputStream): String {
        var documentXml: ByteArray? = null
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "word/document.xml") {
                    documentXml = zip.readBytes()
                    break
                }
            }
        }
        val xmlBytes = documentXml ?: error("Invalid .docx file: word/document.xml not found.")
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(ByteArrayInputStream(xmlBytes))
        val out = StringBuilder()
        val paragraphs = doc.getElementsByTagNameNS("*", "p")
        for (i in 0 until paragraphs.length) {
            val p = paragraphs.item(i)
            val line = collectText(p).trim()
            if (line.isNotEmpty()) {
                if (out.isNotEmpty()) out.append('\n')
                out.append(line)
            }
        }
        val result = out.toString().trim()
        return result.ifBlank { "[Empty Word document]" }
    }

    private fun collectText(node: Node): String {
        val sb = StringBuilder()
        val children = node.childNodes
        for (i in 0 until children.length) {
            val child = children.item(i)
            val local = child.localName ?: child.nodeName
            when {
                child.nodeType == Node.TEXT_NODE -> sb.append(child.nodeValue.orEmpty())
                local == "tab" -> sb.append('\t')
                local == "br" || local == "cr" -> sb.append('\n')
                else -> sb.append(collectText(child))
            }
        }
        return sb.toString()
    }
}
