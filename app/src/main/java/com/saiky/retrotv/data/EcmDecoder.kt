/*
 * Pure-Kotlin port of UNECM v1.0 (Decoder for Error Code Modeler format).
 * Original C algorithm: Copyright (C) 2002 Neill Corlett (GPL-2.0-or-later).
 * Licensed under GNU General Public License v3.0 as part of RetroTV.
 */
package com.saiky.retrotv.data

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream

object EcmDecoder {

    private val eccFLut = ByteArray(256)
    private val eccBLut = ByteArray(256)
    private val edcLut = IntArray(256)

    init {
        for (i in 0 until 256) {
            val j = (i shl 1) xor if ((i and 0x80) != 0) 0x11D else 0
            eccFLut[i] = (j and 0xFF).toByte()
            eccBLut[(i xor j) and 0xFF] = i.toByte()
            var edc = i
            for (b in 0 until 8) {
                edc = (edc ushr 1) xor if ((edc and 1) != 0) 0xD8018001.toInt() else 0
            }
            edcLut[i] = edc
        }
    }

    fun decode(
        inputFile: File,
        outputFile: File,
        onProgress: ((percent: Int) -> Unit)? = null,
    ) {
        val totalBytes = inputFile.length().coerceAtLeast(1L)
        var lastPct = -1

        try {
            CountingBufferedInputStream(FileInputStream(inputFile), 64 * 1024).use { input ->
                BufferedOutputStream(FileOutputStream(outputFile), 64 * 1024).use { output ->
                    if (
                        input.read() != 'E'.code ||
                        input.read() != 'C'.code ||
                        input.read() != 'M'.code ||
                        input.read() != 0x00
                    ) {
                        error("File ${inputFile.name} không đúng định dạng ECM (thiếu header ECM\\0).")
                    }

                    val sector = ByteArray(2352)
                    var checkEdc = 0

                    while (true) {
                        var c = input.read()
                        if (c == -1) error("File .ecm bị cắt ngang (unexpected EOF).")
                        val type = c and 3
                        var num = ((c ushr 2) and 0x1F).toLong()
                        var bits = 5
                        while ((c and 0x80) != 0) {
                            c = input.read()
                            if (c == -1) error("File .ecm bị cắt ngang (unexpected EOF).")
                            num = num or ((c and 0x7F).toLong() shl bits)
                            bits += 7
                        }
                        if (num == 0xFFFFFFFFL) break
                        num += 1L
                        if (num >= 0x80000000L) error("File .ecm bị hỏng (khối dữ liệu quá lớn).")

                        if (type == 0) {
                            var rem = num
                            while (rem > 0L) {
                                val chunk = minOf(rem, 2352L).toInt()
                                readFully(input, sector, 0, chunk)
                                checkEdc = edcPartial(checkEdc, sector, 0, chunk)
                                output.write(sector, 0, chunk)
                                rem -= chunk
                            }
                        } else {
                            var count = num
                            while (count > 0L) {
                                sector.fill(0)
                                sector.fill(0xFF.toByte(), 1, 11)
                                when (type) {
                                    1 -> {
                                        sector[0x0F] = 0x01
                                        readFully(input, sector, 0x00C, 0x003)
                                        readFully(input, sector, 0x010, 0x800)
                                        eccEdcGenerate(sector, 1)
                                        checkEdc = edcPartial(checkEdc, sector, 0, 2352)
                                        output.write(sector, 0, 2352)
                                    }
                                    2 -> {
                                        sector[0x0F] = 0x02
                                        readFully(input, sector, 0x014, 0x804)
                                        sector[0x10] = sector[0x14]
                                        sector[0x11] = sector[0x15]
                                        sector[0x12] = sector[0x16]
                                        sector[0x13] = sector[0x17]
                                        eccEdcGenerate(sector, 2)
                                        checkEdc = edcPartial(checkEdc, sector, 0x10, 2336)
                                        output.write(sector, 0x10, 2336)
                                    }
                                    3 -> {
                                        sector[0x0F] = 0x02
                                        readFully(input, sector, 0x014, 0x918)
                                        sector[0x10] = sector[0x14]
                                        sector[0x11] = sector[0x15]
                                        sector[0x12] = sector[0x16]
                                        sector[0x13] = sector[0x17]
                                        eccEdcGenerate(sector, 3)
                                        checkEdc = edcPartial(checkEdc, sector, 0x10, 2336)
                                        output.write(sector, 0x10, 2336)
                                    }
                                }
                                count--
                            }
                        }

                        if (onProgress != null) {
                            val pct = ((input.bytesRead * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }

                    readFully(input, sector, 0, 4)
                    val expected0 = checkEdc and 0xFF
                    val expected1 = (checkEdc ushr 8) and 0xFF
                    val expected2 = (checkEdc ushr 16) and 0xFF
                    val expected3 = (checkEdc ushr 24) and 0xFF
                    if (
                        (sector[0].toInt() and 0xFF) != expected0 ||
                        (sector[1].toInt() and 0xFF) != expected1 ||
                        (sector[2].toInt() and 0xFF) != expected2 ||
                        (sector[3].toInt() and 0xFF) != expected3
                    ) {
                        error("File .ecm bị lỗi checksum (EDC mismatch).")
                    }
                    output.flush()
                    onProgress?.invoke(100)
                }
            }
        } catch (err: Throwable) {
            outputFile.delete()
            throw err
        }
    }

    private fun edcPartial(initialEdc: Int, src: ByteArray, offset: Int, size: Int): Int {
        var edc = initialEdc
        val end = offset + size
        var i = offset
        while (i < end) {
            val idx = (edc xor (src[i].toInt() and 0xFF)) and 0xFF
            edc = (edc ushr 8) xor edcLut[idx]
            i++
        }
        return edc
    }

    private fun edcComputeBlock(src: ByteArray, srcOffset: Int, size: Int, destOffset: Int) {
        val edc = edcPartial(0, src, srcOffset, size)
        src[destOffset] = (edc and 0xFF).toByte()
        src[destOffset + 1] = ((edc ushr 8) and 0xFF).toByte()
        src[destOffset + 2] = ((edc ushr 16) and 0xFF).toByte()
        src[destOffset + 3] = ((edc ushr 24) and 0xFF).toByte()
    }

    private fun eccComputeBlock(
        sector: ByteArray,
        srcOffset: Int,
        majorCount: Int,
        minorCount: Int,
        majorMult: Int,
        minorInc: Int,
        destOffset: Int,
    ) {
        val size = majorCount * minorCount
        for (major in 0 until majorCount) {
            var index = (major ushr 1) * majorMult + (major and 1)
            var eccA = 0
            var eccB = 0
            for (minor in 0 until minorCount) {
                val temp = sector[srcOffset + index].toInt() and 0xFF
                index += minorInc
                if (index >= size) index -= size
                eccA = eccA xor temp
                eccB = eccB xor temp
                eccA = eccFLut[eccA].toInt() and 0xFF
            }
            eccA = eccBLut[(eccFLut[eccA].toInt() and 0xFF) xor eccB].toInt() and 0xFF
            sector[destOffset + major] = eccA.toByte()
            sector[destOffset + major + majorCount] = (eccA xor eccB).toByte()
        }
    }

    private fun eccGenerate(sector: ByteArray, zeroAddress: Boolean) {
        val saved0 = sector[12]
        val saved1 = sector[13]
        val saved2 = sector[14]
        val saved3 = sector[15]
        if (zeroAddress) {
            sector[12] = 0
            sector[13] = 0
            sector[14] = 0
            sector[15] = 0
        }
        eccComputeBlock(sector, 0x0C, 86, 24, 2, 86, 0x81C)
        eccComputeBlock(sector, 0x0C, 52, 43, 86, 88, 0x8C8)
        if (zeroAddress) {
            sector[12] = saved0
            sector[13] = saved1
            sector[14] = saved2
            sector[15] = saved3
        }
    }

    private fun eccEdcGenerate(sector: ByteArray, type: Int) {
        when (type) {
            1 -> {
                edcComputeBlock(sector, 0x00, 0x810, 0x810)
                for (i in 0 until 8) sector[0x814 + i] = 0
                eccGenerate(sector, false)
            }
            2 -> {
                edcComputeBlock(sector, 0x10, 0x808, 0x818)
                eccGenerate(sector, true)
            }
            3 -> {
                edcComputeBlock(sector, 0x10, 0x91C, 0x92C)
            }
        }
    }

    private fun readFully(input: InputStream, dest: ByteArray, offset: Int, length: Int) {
        var readTotal = 0
        while (readTotal < length) {
            val n = input.read(dest, offset + readTotal, length - readTotal)
            if (n < 0) error("File .ecm bị cắt ngang (unexpected EOF).")
            readTotal += n
        }
    }

    private class CountingBufferedInputStream(
        input: InputStream,
        bufferSize: Int,
    ) : BufferedInputStream(input, bufferSize) {
        var bytesRead: Long = 0L
            private set

        override fun read(): Int {
            val b = super.read()
            if (b >= 0) bytesRead++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) bytesRead += n.toLong()
            return n
        }
    }
}
