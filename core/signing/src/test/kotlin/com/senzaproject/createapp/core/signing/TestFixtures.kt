package com.senzaproject.createapp.core.signing

import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Pembuat berkas uji: APK minimal dengan AndroidManifest biner sungguhan (AXML), dan AAB sintetis. */
object TestFixtures {

    /** AndroidManifest.xml biner paling sederhana: `<manifest package="..."/>`. Cukup untuk parser apksig. */
    fun binaryManifest(packageName: String, minSdk: Int? = null): ByteArray {
        // Pool string UTF-16: [0] "package" [1] nilai package [2] "manifest" [3] "minSdkVersion" [4] "uses-sdk" [5] namespace uri [6] "android"
        val strings = mutableListOf("package", packageName, "manifest")
        if (minSdk != null) strings += listOf("minSdkVersion", "uses-sdk", "http://schemas.android.com/apk/res/android", "android")
        val pool = stringPool(strings)

        val body = ByteArrayOutputStream()
        if (minSdk != null) {
            // Peta resource id: "minSdkVersion" (indeks 3) = 0x0101020c
            val map = ByteBuffer.allocate(8 + 4 * 4).order(ByteOrder.LITTLE_ENDIAN)
            map.putShort(0x0180).putShort(8).putInt(8 + 4 * 4)
            map.putInt(0).putInt(0).putInt(0).putInt(0x0101020c)
            body.write(map.array())
            body.write(namespace(true, 6, 5))
        }
        // <manifest package="...">
        body.write(startElement(-1, 2, listOf(Attr(-1, 0, 1, 3, 1))))
        if (minSdk != null) {
            body.write(startElement(-1, 4, listOf(Attr(5, 3, -1, 0x10, minSdk))))
            body.write(endElement(-1, 4))
        }
        body.write(endElement(-1, 2))
        if (minSdk != null) body.write(namespace(false, 6, 5))

        val total = 8 + pool.size + body.size()
        val out = ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN)
        out.putShort(0x0003).putShort(8).putInt(total)
        out.put(pool)
        out.put(body.toByteArray())
        return out.array()
    }

    private class Attr(val ns: Int, val name: Int, val raw: Int, val type: Int, val data: Int)

    private fun stringPool(strings: List<String>): ByteArray {
        val data = ByteArrayOutputStream()
        val offsets = ArrayList<Int>()
        for (s in strings) {
            offsets.add(data.size())
            val len = s.length
            data.write(len and 0xFF); data.write((len shr 8) and 0xFF)
            for (ch in s) { data.write(ch.code and 0xFF); data.write((ch.code shr 8) and 0xFF) }
            data.write(0); data.write(0)
        }
        while (data.size() % 4 != 0) data.write(0)
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val size = stringsStart + data.size()
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0x0001).putShort(headerSize.toShort()).putInt(size)
        b.putInt(strings.size).putInt(0).putInt(0).putInt(stringsStart).putInt(0)
        for (o in offsets) b.putInt(o)
        b.put(data.toByteArray())
        return b.array()
    }

    private fun namespace(start: Boolean, prefix: Int, uri: Int): ByteArray {
        val b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(if (start) 0x0100 else 0x0101).putShort(16).putInt(24)
        b.putInt(1).putInt(-1).putInt(prefix).putInt(uri)
        return b.array()
    }

    private fun startElement(ns: Int, name: Int, attrs: List<Attr>): ByteArray {
        val size = 16 + 20 + attrs.size * 20
        val b = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0x0102).putShort(16).putInt(size)
        b.putInt(1).putInt(-1)
        b.putInt(ns).putInt(name)
        b.putShort(0x14).putShort(0x14).putShort(attrs.size.toShort()).putShort(0).putShort(0).putShort(0)
        for (a in attrs) {
            b.putInt(a.ns).putInt(a.name).putInt(a.raw)
            b.putShort(8).put(0).put(a.type.toByte()).putInt(a.data)
        }
        return b.array()
    }

    private fun endElement(ns: Int, name: Int): ByteArray {
        val b = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
        b.putShort(0x0103).putShort(16).putInt(24)
        b.putInt(1).putInt(-1).putInt(ns).putInt(name)
        return b.array()
    }

    /** APK tak bertanda tangan: manifest biner + dex dan resource sintetis (satu berkas disimpan tanpa kompresi). */
    fun unsignedApk(file: File, minSdk: Int? = null, extraBytes: Int = 4096) {
        ZipOutputStream(file.outputStream()).use { zip ->
            put(zip, "AndroidManifest.xml", binaryManifest("com.example.test", minSdk))
            put(zip, "classes.dex", ByteArray(extraBytes) { (it * 31).toByte() })
            putStored(zip, "resources.arsc", ByteArray(2048) { (it % 251).toByte() })
            put(zip, "res/raw/data.bin", ByteArray(1024) { (it % 7).toByte() })
        }
    }

    /** AAB sintetis: BundleConfig.pb + modul base; termasuk nama sangat panjang, nama unicode, dan entri tanpa kompresi. */
    fun unsignedAab(file: File, withOldSignature: Boolean = false) {
        ZipOutputStream(file.outputStream()).use { zip ->
            put(zip, "BundleConfig.pb", ByteArray(64) { it.toByte() })
            put(zip, "base/manifest/AndroidManifest.xml", binaryManifest("com.example.test"))
            put(zip, "base/dex/classes.dex", ByteArray(5000) { (it * 13).toByte() })
            put(zip, "base/assets/" + "panjang-sekali-".repeat(12) + "nama.txt", "isi panjang".toByteArray())
            put(zip, "base/assets/berkas-unik-é-日本.txt", "unicode".toByteArray())
            putStored(zip, "base/lib/arm64-v8a/libtest.so", ByteArray(3000) { (it % 199).toByte() })
            if (withOldSignature) {
                put(zip, "META-INF/MANIFEST.MF", "Manifest-Version: 1.0\r\n\r\n".toByteArray())
                put(zip, "META-INF/OLD.SF", "Signature-Version: 1.0\r\n\r\n".toByteArray())
                put(zip, "META-INF/OLD.RSA", ByteArray(10))
            }
        }
    }

    private fun put(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val e = ZipEntry(name)
        e.method = ZipEntry.DEFLATED
        zip.putNextEntry(e); zip.write(bytes); zip.closeEntry()
    }

    private fun putStored(zip: ZipOutputStream, name: String, bytes: ByteArray) {
        val e = ZipEntry(name)
        e.method = ZipEntry.STORED
        e.size = bytes.size.toLong(); e.compressedSize = bytes.size.toLong()
        val crc = CRC32(); crc.update(bytes); e.crc = crc.value
        zip.putNextEntry(e); zip.write(bytes); zip.closeEntry()
    }

    val password = "senza-test-pass-123".toCharArray()

    fun newSpec(alias: String = "upload", cn: String = "Senza Test", bits: Int = 2048) = NewKeystoreSpec(
        alias = alias,
        password = password.copyOf(),
        dn = DistinguishedName(commonName = cn, organization = "SenzaProject", country = "ID"),
        keySizeBits = bits,
        validityYears = 30,
    )

    fun material(alias: String = "upload", cn: String = "Senza Test"): SigningMaterial {
        val bytes = (Keystores.create(newSpec(alias, cn)) as SigningResult.Ok).value
        return (Keystores.loadSigner(bytes, password, alias) as SigningResult.Ok).value
    }
}
