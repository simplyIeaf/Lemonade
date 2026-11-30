package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaBuffer
import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaString
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.LuauNative
import com.leaf.lemonade.luau.Varargs

object EncodingApi {
    private const val TABLE = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun base64Encode(input: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream(input.size / 3 * 4 + 4)
        var i = 0
        while (i < input.size) {
            val n = minOf(3, input.size - i)
            val b0 = input[i].toInt() and 0xff
            val b1 = if (n > 1) input[i + 1].toInt() and 0xff else 0
            val b2 = if (n > 2) input[i + 2].toInt() and 0xff else 0
            val v = (b0 shl 16) or (b1 shl 8) or b2
            out.write(TABLE[(v shr 18) and 63].code)
            out.write(TABLE[(v shr 12) and 63].code)
            out.write(if (n > 1) TABLE[(v shr 6) and 63].code else '='.code)
            out.write(if (n > 2) TABLE[v and 63].code else '='.code)
            i += 3
        }
        return out.toByteArray()
    }

    fun base64Decode(input: ByteArray): ByteArray? {
        if (input.size % 4 != 0) return null
        fun value(c: Int): Int = when (c.toChar()) {
            in 'A'..'Z' -> c - 'A'.code
            in 'a'..'z' -> c - 'a'.code + 26
            in '0'..'9' -> c - '0'.code + 52
            '+' -> 62
            '/' -> 63
            else -> -1
        }
        val out = java.io.ByteArrayOutputStream(input.size / 4 * 3)
        val groups = input.size / 4
        for (gi in 0 until groups) {
            val last = gi + 1 == groups
            var pad = 0
            for (k in 3 downTo 0) { if (input[gi * 4 + k] == '='.code.toByte()) pad++ else break }
            if (pad > 2 || (pad > 0 && !last)) return null
            var n = 0
            for (k in 0 until 4) {
                val v = if (k >= 4 - pad) 0 else value(input[gi * 4 + k].toInt() and 0xff)
                if (v < 0) return null
                n = (n shl 6) or v
            }
            out.write((n shr 16) and 0xff)
            if (pad < 2) out.write((n shr 8) and 0xff)
            if (pad < 1) out.write(n and 0xff)
        }
        return out.toByteArray()
    }

    private fun buffer(a: Varargs, i: Int): ByteArray {
        val v = a.arg(i)
        if (v is LuaBuffer) return v.bytes
        if (v.isnil()) throw LuaError("Argument $i missing or nil")
        throw LuaError("Argument $i must be a buffer")
    }

    private fun enumValue(a: Varargs, i: Int, type: String): Int {
        val u = a.arg(i).touserdata()
        if (u is EnumItemV && u.type == type) return u.value
        if (a.arg(i).isnil()) throw LuaError("Argument $i missing or nil")
        throw LuaError("Unable to cast value to Enum.$type")
    }

    fun call(name: String, a: Varargs): Varargs = when (name) {
        "Base64Encode" -> LuaBuffer(base64Encode(buffer(a, 2)))
        "Base64Decode" -> LuaBuffer(base64Decode(buffer(a, 2)) ?: throw LuaError("Base64Decode: input is not a base64 string"))
        "ComputeStringHash" -> {
            val v = a.arg(2)
            val data = when {
                v is LuaString -> v.bytes
                v.isnumber() -> v.tojstring().toByteArray()
                else -> throw LuaError("Argument 1 missing or nil")
            }
            LuaString(LuauNative.hash(enumValue(a, 3, "HashAlgorithm"), data))
        }
        "ComputeBufferHash" -> LuaBuffer(LuauNative.hash(enumValue(a, 3, "HashAlgorithm"), buffer(a, 2)))
        "CompressBuffer" -> {
            val data = buffer(a, 2)
            enumValue(a, 3, "CompressionAlgorithm")
            val level = if (a.arg(4).isnil()) 1 else if (a.arg(4).isnumber()) a.arg(4).todouble().toInt() else throw LuaError("Unable to cast to int")
            LuaBuffer(LuauNative.zstdCompress(data, level))
        }
        "DecompressBuffer" -> {
            val data = buffer(a, 2)
            enumValue(a, 3, "CompressionAlgorithm")
            LuaBuffer(LuauNative.zstdDecompress(data))
        }
        "GetDecompressedBufferSize" -> {
            val data = buffer(a, 2)
            enumValue(a, 3, "CompressionAlgorithm")
            val n = LuauNative.zstdSize(data)
            if (n < 0) LuaValue.NIL else LuaValue.valueOf(n.toDouble())
        }
        else -> throw LuaError("$name is not a valid member of EncodingService")
    }
}
