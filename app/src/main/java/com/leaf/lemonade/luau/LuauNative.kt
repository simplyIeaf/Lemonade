package com.leaf.lemonade.luau

class LuaBufferBox(@JvmField val data: ByteArray)

class LuaRef(@JvmField val kind: Int, @JvmField val id: Long)

class LuaError : RuntimeException {
    constructor(msg: String?) : super(msg)
    constructor(t: Throwable) : super(t.toString())
}

class YieldSignal(val cont: ((Varargs) -> Varargs)?) : Error(null, null, false, false)

class CallSignal(val fn: LuaValue, val args: Varargs, val cont: (Varargs) -> Varargs) : Error(null, null, false, false)

object LuauNative {
    @Volatile var loadError: String? = null

    init {
        try {
            System.loadLibrary("luau")
        } catch (t: Throwable) {
            loadError = t.toString()
        }
    }

    @JvmStatic external fun create(host: Any): Long
    @JvmStatic external fun destroy(h: Long)
    @JvmStatic external fun setDeadline(h: Long, ms: Long)
    @JvmStatic external fun setStopped(h: Long, stopped: Boolean)
    @JvmStatic external fun now(): Long
    @JvmStatic external fun globals(h: Long): Long
    @JvmStatic external fun newTable(h: Long): Long
    @JvmStatic external fun tget(h: Long, id: Long, key: Any?, raw: Boolean): Any?
    @JvmStatic external fun tset(h: Long, id: Long, key: Any?, value: Any?, raw: Boolean)
    @JvmStatic external fun tlen(h: Long, id: Long): Long
    @JvmStatic external fun tpairs(h: Long, id: Long): Array<Any?>
    @JvmStatic external fun tsetmeta(h: Long, id: Long, meta: Long)
    @JvmStatic external fun tgetmeta(h: Long, id: Long): Any?
    @JvmStatic external fun call(h: Long, id: Long, args: Array<Any?>): Array<Any?>
    @JvmStatic external fun newThread(h: Long, fn: Any?): Long
    @JvmStatic external fun resume(h: Long, id: Long, args: Array<Any?>): Array<Any?>
    @JvmStatic external fun pointer(h: Long, id: Long): Long
    @JvmStatic external fun status(h: Long, id: Long): Long
    @JvmStatic external fun closeThread(h: Long, id: Long)
    @JvmStatic external fun running(h: Long): Any?
    @JvmStatic external fun load(h: Long, src: ByteArray, name: String, env: Long): Any?
    @JvmStatic external fun release(h: Long, ids: LongArray)
    @JvmStatic external fun drain(h: Long): LongArray
    @JvmStatic external fun tostr(h: Long, v: Any?): ByteArray
    @JvmStatic external fun rawEq(h: Long, a: Any?, b: Any?): Boolean
    @JvmStatic external fun memory(h: Long): Long
    @JvmStatic external fun gc(h: Long)
    @JvmStatic external fun hash(alg: Int, data: ByteArray): ByteArray
    @JvmStatic external fun zstdCompress(data: ByteArray, level: Int): ByteArray
    @JvmStatic external fun zstdDecompress(data: ByteArray): ByteArray
    @JvmStatic external fun zstdSize(data: ByteArray): Long
    @JvmStatic external fun check(src: ByteArray, name: String): String?
}
