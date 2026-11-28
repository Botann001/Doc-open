package com.example.docopen.parser

import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipInputStream
import javax.xml.parsers.DocumentBuilderFactory

internal object ZipXmlHelper {

    fun unzipAll(bytes: ByteArray, maxTotalBytes: Long = 64L * 1024L * 1024L): Map<String, ByteArray> {
        val entries = LinkedHashMap<String, ByteArray>()
        var total = 0L
        ZipInputStream(ByteArrayInputStream(bytes)).use { zis ->
            val buffer = ByteArray(8192)
            while (true) {
                val entry = zis.nextEntry ?: break
                if (!entry.isDirectory) {
                    val out = ByteArrayOutputStream()
                    while (true) {
                        val read = zis.read(buffer)
                        if (read <= 0) break
                        total += read
                        if (total > maxTotalBytes) {
                            throw IllegalArgumentException("Ukuran isi arsip dokumen terlalu besar")
                        }
                        out.write(buffer, 0, read)
                    }
                    entries[entry.name.replace('\\', '/').trimStart('/')] = out.toByteArray()
                }
                zis.closeEntry()
            }
        }
        return entries
    }

    fun parseXml(bytes: ByteArray): Document {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        return factory.newDocumentBuilder().parse(ByteArrayInputStream(bytes))
    }

    fun parseRelationships(relsBytes: ByteArray?): Map<String, String> {
        if (relsBytes == null) return emptyMap()
        val doc = parseXml(relsBytes)
        val map = LinkedHashMap<String, String>()
        val nodes = doc.documentElement.childElements("Relationship")
        for (el in nodes) {
            val id = el.getAttribute("Id")
            val target = el.getAttribute("Target")
            if (id.isNotBlank() && target.isNotBlank()) {
                map[id] = target
            }
        }
        return map
    }

    fun resolveZipTarget(baseFolder: String, target: String): String {
        val cleanTarget = target.replace('\\', '/')
        if (cleanTarget.startsWith("/")) return cleanTarget.trimStart('/')
        val baseParts = if (baseFolder.isBlank()) mutableListOf() else baseFolder.split('/').filter { it.isNotEmpty() }.toMutableList()
        for (part in cleanTarget.split('/')) {
            when (part) {
                "", "." -> Unit
                ".." -> if (baseParts.isNotEmpty()) baseParts.removeAt(baseParts.lastIndex)
                else -> baseParts.add(part)
            }
        }
        return baseParts.joinToString("/")
    }
}

internal fun Element.localTagName(): String = localName ?: tagName.substringAfter(':')

internal fun Element.childElements(localNameFilter: String? = null): List<Element> {
    val result = ArrayList<Element>()
    var node: Node? = firstChild
    while (node != null) {
        if (node is Element) {
            if (localNameFilter == null || node.localTagName() == localNameFilter) {
                result.add(node)
            }
        }
        node = node.nextSibling
    }
    return result
}

internal fun Element.firstChildElement(localNameFilter: String): Element? {
    var node: Node? = firstChild
    while (node != null) {
        if (node is Element && node.localTagName() == localNameFilter) return node
        node = node.nextSibling
    }
    return null
}

internal fun Element.attrAnyNs(localAttrName: String): String? {
    val attrs = attributes
    for (i in 0 until attrs.length) {
        val item = attrs.item(i)
        val itemLocal = item.localName ?: item.nodeName.substringAfter(':')
        if (itemLocal == localAttrName) return item.nodeValue
    }
    return null
}
