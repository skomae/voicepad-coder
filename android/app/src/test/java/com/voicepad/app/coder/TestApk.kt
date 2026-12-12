package com.voicepad.app.coder

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A tiny but genuine APK for tests: a real binary AndroidManifest.xml (with a
 * uses-sdk/minSdkVersion attribute), a dex and a resource table, zipped.
 *
 * apksig's verifier reads the compiled manifest, so a zip with a text manifest
 * is rejected as "malformed binary resource". Encoding the manifest by hand
 * keeps the check honest without checking a binary blob into git.
 */
internal object TestApk {

    fun bytes(minSdk: Int = 26): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun entry(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("AndroidManifest.xml", manifest(minSdk))
            entry("classes.dex", ByteArray(4096) { (it % 251).toByte() })
            entry("resources.arsc", ByteArray(512))
        }
        return out.toByteArray()
    }

    private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    private const val MIN_SDK_VERSION_ATTR_ID = 0x0101020c // android:minSdkVersion

    private fun manifest(minSdk: Int): ByteArray {
        val strings = listOf("android", ANDROID_NS, "manifest", "uses-sdk", "minSdkVersion")
        val index = strings.withIndex().associate { it.value to it.index }

        val body = ByteArrayOutputStream().apply {
            write(stringPool(strings))
            write(resourceMap(intArrayOf(0, 0, 0, 0, MIN_SDK_VERSION_ATTR_ID)))
            write(namespace(0x0100, index.getValue("android"), index.getValue(ANDROID_NS)))
            write(element(0x0102, index.getValue("manifest"), emptyList()))
            write(
                element(
                    0x0102,
                    index.getValue("uses-sdk"),
                    listOf(Attribute(index.getValue(ANDROID_NS), index.getValue("minSdkVersion"), minSdk)),
                )
            )
            write(element(0x0103, index.getValue("uses-sdk"), emptyList()))
            write(element(0x0103, index.getValue("manifest"), emptyList()))
            write(namespace(0x0101, index.getValue("android"), index.getValue(ANDROID_NS)))
        }.toByteArray()

        return Writer().apply {
            u16(0x0003) // RES_XML_TYPE
            u16(8)
            u32(8 + body.size)
            write(body)
        }.toByteArray()
    }

    private class Attribute(val namespaceIndex: Int, val nameIndex: Int, val intValue: Int)

    private fun stringPool(strings: List<String>): ByteArray {
        val data = Writer()
        val offsets = strings.map { value ->
            val start = data.size()
            data.u16(value.length)
            value.forEach { data.u16(it.code) }
            data.u16(0)
            start
        }
        val headerSize = 28
        return Writer().apply {
            u16(0x0001) // RES_STRING_POOL_TYPE
            u16(headerSize)
            u32(headerSize + 4 * strings.size + data.size())
            u32(strings.size)
            u32(0) // style count
            u32(0) // UTF-16
            u32(headerSize + 4 * strings.size) // stringsStart
            u32(0) // stylesStart
            offsets.forEach { u32(it) }
            write(data.toByteArray())
        }.toByteArray()
    }

    /** Chunk that maps attribute-name string indexes to android: resource ids. */
    private fun resourceMap(ids: IntArray): ByteArray = Writer().apply {
        u16(0x0180) // RES_XML_RESOURCE_MAP_TYPE
        u16(8)
        u32(8 + 4 * ids.size)
        ids.forEach { u32(it) }
    }.toByteArray()

    private fun namespace(type: Int, prefix: Int, uri: Int): ByteArray = Writer().apply {
        u16(type) // RES_XML_START_NAMESPACE_TYPE / END
        u16(16)
        u32(24)
        u32(1) // line number
        u32(-1) // comment
        u32(prefix)
        u32(uri)
    }.toByteArray()

    private fun element(type: Int, nameIndex: Int, attributes: List<Attribute>): ByteArray = Writer().apply {
        u16(type) // RES_XML_START_ELEMENT_TYPE / END
        u16(16)
        u32(16 + 20 + 20 * attributes.size)
        u32(1) // line number
        u32(-1) // comment
        u32(-1) // namespace: elements live in no namespace
        u32(nameIndex)
        u16(20) // attributeStart
        u16(20) // attributeSize
        u16(attributes.size)
        u16(0) // idIndex
        u16(0) // classIndex
        u16(0) // styleIndex
        attributes.forEach { attribute ->
            u32(attribute.namespaceIndex)
            u32(attribute.nameIndex)
            u32(-1) // rawValue: use the typed value
            u16(8) // Res_value size
            u8(0) // res0
            u8(0x10) // TYPE_INT_DEC
            u32(attribute.intValue)
        }
    }.toByteArray()

    private class Writer {
        private val out = ByteArrayOutputStream()

        fun size(): Int = out.size()

        fun u8(value: Int) = out.write(value and 0xFF)

        fun u16(value: Int) {
            u8(value)
            u8(value ushr 8)
        }

        fun u32(value: Int) {
            u16(value)
            u16(value ushr 16)
        }

        fun write(bytes: ByteArray) = out.write(bytes)

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
