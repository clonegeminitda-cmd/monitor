package opm.build

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Compiles a text AndroidManifest.xml into Android binary XML (the format aapt2 emits).
 *
 * Only the subset of value types a manifest needs is supported: strings, booleans,
 * decimal integers, flag/enum attributes from a fixed table, framework references
 * (@android:style/...) and app resource references (@drawable/...).
 */
class AxmlEncoder(
    private val frameworkAttr: (String) -> Int?,
    private val frameworkStyle: (String) -> Int?,
    private val appResources: Map<String, Int>,
) {
    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
        const val TYPE_REFERENCE = 0x01
        const val TYPE_STRING = 0x03
        const val TYPE_INT_DEC = 0x10
        const val TYPE_INT_HEX = 0x11
        const val TYPE_INT_BOOLEAN = 0x12

        val INT_ATTRS = setOf("versionCode", "minSdkVersion", "targetSdkVersion", "compileSdkVersion", "maxSdkVersion")

        /** Flag / enum attributes: values from frameworks/base/core/res/res/values/attrs_manifest.xml. */
        val FLAGS: Map<String, Map<String, Int>> = mapOf(
            "foregroundServiceType" to mapOf(
                "dataSync" to 0x1, "mediaPlayback" to 0x2, "phoneCall" to 0x4, "location" to 0x8,
                "connectedDevice" to 0x10, "mediaProjection" to 0x20, "camera" to 0x40,
                "microphone" to 0x80, "health" to 0x100, "remoteMessaging" to 0x200,
                "systemExempted" to 0x400, "shortService" to 0x800, "specialUse" to 0x40000000,
            ),
            "launchMode" to mapOf("standard" to 0, "singleTop" to 1, "singleTask" to 2, "singleInstance" to 3),
            "configChanges" to mapOf(
                "mcc" to 0x1, "mnc" to 0x2, "locale" to 0x4, "touchscreen" to 0x8, "keyboard" to 0x10,
                "keyboardHidden" to 0x20, "navigation" to 0x40, "orientation" to 0x80,
                "screenLayout" to 0x100, "uiMode" to 0x200, "screenSize" to 0x400,
                "smallestScreenSize" to 0x800, "density" to 0x1000, "layoutDirection" to 0x2000,
            ),
            "windowSoftInputMode" to mapOf(
                "stateUnspecified" to 0, "stateHidden" to 2, "stateAlwaysHidden" to 3,
                "adjustResize" to 0x10, "adjustPan" to 0x20, "adjustNothing" to 0x30,
            ),
            "screenOrientation" to mapOf("unspecified" to -1, "portrait" to 1, "landscape" to 0, "fullUser" to 13),
        )
    }

    private data class Attr(val ns: String?, val name: String, val resId: Int?, val type: Int, val data: Int, val raw: String?)

    private val strings = ArrayList<String>()
    private val stringIndex = HashMap<String, Int>()
    private val resIdStrings = ArrayList<Int>()

    fun encode(manifest: File): ByteArray {
        val dbf = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val root = dbf.newDocumentBuilder().parse(manifest).documentElement

        // Pass 1: collect resource-id-bearing attribute names first (they must lead the pool).
        val resAttrNames = LinkedHashMap<String, Int>()
        walk(root) { el ->
            for (i in 0 until el.attributes.length) {
                val a = el.attributes.item(i)
                if (a.namespaceURI == ANDROID_NS) {
                    val id = frameworkAttr(a.localName) ?: error("Unknown android attribute: ${a.localName}")
                    resAttrNames[a.localName] = id
                }
            }
        }
        resAttrNames.entries.sortedBy { it.value }.forEach { (name, id) ->
            stringIndex[name] = strings.size; strings += name; resIdStrings += id
        }

        val body = LeBuffer()
        val nsPrefix = str("android"); val nsUri = str(ANDROID_NS)
        body.u16(0x0100).u16(16).u32(24).u32(1).u32(-1).u32(nsPrefix).u32(nsUri)
        writeElement(root, body)
        body.u16(0x0101).u16(16).u32(24).u32(1).u32(-1).u32(nsPrefix).u32(nsUri)

        val pool = StringPool.encode(strings)
        val resMap = LeBuffer().u16(0x0180).u16(8).u32(8 + resIdStrings.size * 4).also { b -> resIdStrings.forEach { b.u32(it) } }
        val bodyBytes = body.toByteArray()
        val resMapBytes = resMap.toByteArray()
        val total = 8 + pool.size + resMapBytes.size + bodyBytes.size
        return LeBuffer().u16(0x0003).u16(8).u32(total).bytes(pool).bytes(resMapBytes).bytes(bodyBytes).toByteArray()
    }

    private fun walk(el: Element, f: (Element) -> Unit) {
        f(el)
        val kids = el.childNodes
        for (i in 0 until kids.length) (kids.item(i) as? Element)?.let { walk(it, f) }
    }

    private fun str(s: String): Int = stringIndex.getOrPut(s) { strings += s; strings.size - 1 }

    private fun writeElement(el: Element, out: LeBuffer) {
        val attrs = ArrayList<Attr>()
        for (i in 0 until el.attributes.length) {
            val a = el.attributes.item(i)
            if (a.nodeName.startsWith("xmlns")) continue
            attrs += buildAttr(a)
        }
        // aapt orders attributes by resource id; attributes without id come last, by name.
        attrs.sortWith(compareBy<Attr>({ it.resId == null }, { it.resId ?: 0 }, { it.name }))
        val nameIdx = str(el.tagName)
        val attrBytes = LeBuffer()
        for (a in attrs) {
            attrBytes.u32(if (a.ns != null) str(a.ns) else -1)
            attrBytes.u32(str(a.name))
            attrBytes.u32(if (a.raw != null) str(a.raw) else -1)
            attrBytes.u16(8).u8(0).u8(a.type).u32(a.data)
        }
        val chunkSize = 16 + 20 + attrs.size * 20
        out.u16(0x0102).u16(16).u32(chunkSize).u32(1).u32(-1)
        out.u32(-1).u32(nameIdx).u16(20).u16(20).u16(attrs.size).u16(0).u16(0).u16(0)
        out.bytes(attrBytes.toByteArray())

        val kids = el.childNodes
        for (i in 0 until kids.length) {
            val k = kids.item(i)
            if (k.nodeType == Node.ELEMENT_NODE) writeElement(k as Element, out)
        }
        out.u16(0x0103).u16(16).u32(24).u32(1).u32(-1).u32(-1).u32(nameIdx)
    }

    private fun buildAttr(a: Node): Attr {
        val isAndroid = a.namespaceURI == ANDROID_NS
        val name = if (isAndroid) a.localName else a.nodeName
        val v = a.nodeValue
        val ns = if (isAndroid) ANDROID_NS else null
        val resId = if (isAndroid) frameworkAttr(name) else null
        if (isAndroid) {
            FLAGS[name]?.let { table ->
                val bits = v.split('|').map { p -> table[p.trim()] ?: error("Unknown value '$p' for $name") }
                    .fold(0) { acc, x -> acc or x }
                return Attr(ns, name, resId, TYPE_INT_HEX, bits, null)
            }
            if (name in INT_ATTRS) return Attr(ns, name, resId, TYPE_INT_DEC, v.toInt(), null)
            if (v == "true" || v == "false") return Attr(ns, name, resId, TYPE_INT_BOOLEAN, if (v == "true") -1 else 0, null)
            if (v.startsWith("@android:style/")) {
                val id = frameworkStyle(v.removePrefix("@android:style/").replace('.', '_')) ?: error("Unknown style $v")
                return Attr(ns, name, resId, TYPE_REFERENCE, id, null)
            }
            if (v.startsWith("@")) {
                val id = appResources[v.removePrefix("@")] ?: error("Unknown app resource $v")
                return Attr(ns, name, resId, TYPE_REFERENCE, id, null)
            }
        }
        if (!isAndroid && name in INT_ATTRS) return Attr(ns, name, resId, TYPE_INT_DEC, v.toInt(), null)
        val idx = str(v)
        return Attr(ns, name, resId, TYPE_STRING, idx, v)
    }
}
