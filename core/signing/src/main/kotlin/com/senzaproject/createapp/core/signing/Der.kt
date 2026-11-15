package com.senzaproject.createapp.core.signing

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Penulis DER minimal untuk X.509 dan PKCS#7. Hanya yang dibutuhkan; tidak ada pembaca.
 * Hasilnya selalu divalidasi ulang oleh parser platform (CertificateFactory / JarFile) di tes.
 */
internal object Der {
    const val TAG_INTEGER = 0x02
    const val TAG_BIT_STRING = 0x03
    const val TAG_OCTET_STRING = 0x04
    const val TAG_NULL = 0x05
    const val TAG_OID = 0x06
    const val TAG_UTF8 = 0x0C
    const val TAG_PRINTABLE = 0x13
    const val TAG_UTC_TIME = 0x17
    const val TAG_GENERALIZED_TIME = 0x18
    const val TAG_SEQUENCE = 0x30
    const val TAG_SET = 0x31

    fun tlv(tag: Int, content: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(content.size + 6)
        out.write(tag)
        writeLength(out, content.size)
        out.write(content)
        return out.toByteArray()
    }

    private fun writeLength(out: ByteArrayOutputStream, length: Int) {
        require(length >= 0)
        if (length < 0x80) {
            out.write(length)
            return
        }
        val bytes = BigInteger.valueOf(length.toLong()).toByteArray().let {
            if (it.size > 1 && it[0] == 0.toByte()) it.copyOfRange(1, it.size) else it
        }
        out.write(0x80 or bytes.size)
        out.write(bytes)
    }

    fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (p in parts) out.write(p)
        return out.toByteArray()
    }

    fun sequence(vararg parts: ByteArray): ByteArray = tlv(TAG_SEQUENCE, concat(*parts))

    fun set(vararg parts: ByteArray): ByteArray = tlv(TAG_SET, concat(*parts))

    fun integer(value: BigInteger): ByteArray = tlv(TAG_INTEGER, value.toByteArray())

    fun integer(value: Long): ByteArray = integer(BigInteger.valueOf(value))

    fun octetString(bytes: ByteArray): ByteArray = tlv(TAG_OCTET_STRING, bytes)

    fun bitString(bytes: ByteArray): ByteArray = tlv(TAG_BIT_STRING, byteArrayOf(0) + bytes)

    fun nullValue(): ByteArray = byteArrayOf(TAG_NULL.toByte(), 0)

    fun utf8(text: String): ByteArray = tlv(TAG_UTF8, text.toByteArray(Charsets.UTF_8))

    fun printable(text: String): ByteArray = tlv(TAG_PRINTABLE, text.toByteArray(Charsets.US_ASCII))

    /** [0] EXPLICIT dan sejenisnya: pembungkus konteks-spesifik yang berisi satu elemen. */
    fun explicit(number: Int, content: ByteArray): ByteArray = tlv(0xA0 or number, content)

    /** [n] IMPLICIT untuk tipe konstruktif (mis. SET OF): tag diganti, isi tetap. */
    fun implicitConstructed(number: Int, content: ByteArray): ByteArray = tlv(0xA0 or number, content)

    fun oid(dotted: String): ByteArray {
        val parts = dotted.split('.').map { BigInteger(it) }
        require(parts.size >= 2) { "OID tidak valid: $dotted" }
        val out = ByteArrayOutputStream()
        out.write((parts[0].toInt() * 40) + parts[1].toInt())
        for (i in 2 until parts.size) writeBase128(out, parts[i])
        return tlv(TAG_OID, out.toByteArray())
    }

    private fun writeBase128(out: ByteArrayOutputStream, value: BigInteger) {
        if (value.signum() == 0) {
            out.write(0)
            return
        }
        val groups = ArrayList<Int>()
        var v = value
        while (v.signum() > 0) {
            groups.add(v.and(BigInteger.valueOf(0x7F)).toInt())
            v = v.shiftRight(7)
        }
        for (i in groups.indices.reversed()) {
            out.write(if (i == 0) groups[i] else groups[i] or 0x80)
        }
    }

    private val utcFormat = DateTimeFormatter.ofPattern("yyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)
    private val generalizedFormat = DateTimeFormatter.ofPattern("yyyyMMddHHmmss'Z'").withZone(ZoneOffset.UTC)

    /** RFC 5280: UTCTime sampai tahun 2049, setelah itu GeneralizedTime. */
    fun time(instant: Instant): ByteArray {
        val year = instant.atZone(ZoneOffset.UTC).year
        return if (year in 1950..2049) {
            tlv(TAG_UTC_TIME, utcFormat.format(instant).toByteArray(Charsets.US_ASCII))
        } else {
            tlv(TAG_GENERALIZED_TIME, generalizedFormat.format(instant).toByteArray(Charsets.US_ASCII))
        }
    }
}
