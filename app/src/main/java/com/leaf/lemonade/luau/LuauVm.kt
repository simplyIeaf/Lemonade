package com.leaf.lemonade.luau

import java.util.concurrent.ConcurrentLinkedQueue

open class LuaTable : LuaValue {
    internal var vm: LuauVm? = null
    internal var id = 0L
    private var local: LinkedHashMap<LuaValue, LuaValue>? = LinkedHashMap()
    private var localMeta: LuaValue? = null
    private var snapKeys: List<LuaValue> = emptyList()
    private var snapVals: List<LuaValue> = emptyList()
    private var snapIndex: HashMap<LuaValue, Int> = HashMap()

    constructor() : super()

    internal constructor(vm: LuauVm, id: Long) : super() {
        this.vm = vm
        this.id = id
        local = null
    }

    override fun type() = TTABLE
    override fun typename() = "table"
    override fun istable() = true
    override fun checktable(): LuaTable = this
    override fun getmetatable(): LuaValue? {
        val v = vm ?: return localMeta
        return v.fromObj(LuauNative.tgetmeta(v.h, id)).takeIf { !it.isnil() }
    }

    override fun tojstring(): String {
        val v = vm ?: return "table: 0x" + Integer.toHexString(System.identityHashCode(this))
        return String(LuauNative.tostr(v.h, v.toObj(this)), Charsets.UTF_8)
    }

    internal fun bind(target: LuauVm): Long {
        val cur = vm
        if (cur != null) {
            if (cur !== target) throw LuaError("table belongs to another Lua state")
            return id
        }
        val loc = local!!
        val newId = LuauNative.newTable(target.h)
        vm = target
        id = newId
        local = null
        for ((k, v) in loc) LuauNative.tset(target.h, newId, target.toObj(k), target.toObj(v), true)
        val m = localMeta
        if (m is LuaTable) LuauNative.tsetmeta(target.h, newId, m.bind(target))
        localMeta = null
        return newId
    }

    protected fun finalize() {
        val v = vm ?: return
        if (id != 0L) v.pending.add(id)
    }

    private fun normKey(key: LuaValue): LuaValue {
        if (key.isnil()) throw LuaError("table index is nil")
        return key
    }

    override fun get(key: LuaValue): LuaValue {
        val v = vm
        if (v != null) return v.fromObj(LuauNative.tget(v.h, id, v.toObj(key), false))
        val r = local!![key]
        if (r != null) return r
        val m = localMeta
        if (m != null && m.istable()) {
            val h = m.get("__index")
            if (h.isfunction()) return h.call(this, key)
            if (h.istable()) return h.get(key)
        }
        return NIL
    }

    override fun set(key: LuaValue, value: LuaValue) {
        val v = vm
        if (v != null) {
            LuauNative.tset(v.h, id, v.toObj(normKey(key)), v.toObj(value), false)
            return
        }
        val m = localMeta
        if (m != null && m.istable() && !local!!.containsKey(key)) {
            val h = m.get("__newindex")
            if (h.isfunction()) { h.call(this, key, value); return }
            if (h.istable()) { h.set(key, value); return }
        }
        if (value.isnil()) local!!.remove(normKey(key)) else local!![normKey(key)] = value
    }

    fun rawgetRaw(key: LuaValue): LuaValue {
        val v = vm ?: return local!![key] ?: NIL
        return v.fromObj(LuauNative.tget(v.h, id, v.toObj(key), true))
    }

    override fun length(): Int {
        val v = vm
        if (v != null) return LuauNative.tlen(v.h, id).toInt()
        val loc = local!!
        var n = 0
        while (loc.containsKey(LuaNumber((n + 1).toDouble()))) n++
        return n
    }

    override fun insert(pos: Int, value: LuaValue) {
        val n = length()
        if (pos == 0 || pos > n) { set(n + 1, value); return }
        for (i in n downTo pos) set(i + 1, get(i))
        set(pos, value)
    }

    override fun remove(pos: Int): LuaValue {
        val n = length()
        if (n == 0) return NIL
        val p = if (pos == 0) n else pos
        val r = get(p)
        for (i in p until n) set(i, get(i + 1))
        set(n, NIL)
        return r
    }

    override fun setmetatable(mt: LuaValue?): LuaValue {
        val v = vm
        if (v == null) { localMeta = mt; return this }
        val mid = if (mt is LuaTable) mt.bind(v) else 0L
        LuauNative.tsetmeta(v.h, id, mid)
        return this
    }

    override fun next(key: LuaValue): Varargs {
        if (key.isnil()) refreshSnapshot()
        val idx = if (key.isnil()) -1 else (snapIndex[key] ?: return NIL)
        val n = idx + 1
        if (n >= snapKeys.size) return NIL
        return varargsOf(snapKeys[n], snapVals[n])
    }

    private fun refreshSnapshot() {
        val ks = ArrayList<LuaValue>()
        val vs = ArrayList<LuaValue>()
        val v = vm
        if (v != null) {
            val flat = LuauNative.tpairs(v.h, id)
            var i = 0
            while (i + 1 < flat.size) { ks.add(v.fromObj(flat[i])); vs.add(v.fromObj(flat[i + 1])); i += 2 }
        } else for ((k, x) in local!!) { ks.add(k); vs.add(x) }
        snapKeys = ks
        snapVals = vs
        val idx = HashMap<LuaValue, Int>(ks.size * 2)
        for (i in ks.indices) idx[ks[i]] = i
        snapIndex = idx
    }

    override fun raweq(v: LuaValue): Boolean {
        if (this === v) return true
        val a = vm
        val b = (v as? LuaTable)?.vm
        if (a != null && a === b) return LuauNative.rawEq(a.h, a.toObj(this), a.toObj(v))
        return false
    }

    override fun invoke(args: Varargs): Varargs {
        val m = getmetatable()
        val h = m?.get("__call")
        if (h == null || h.isnil()) throw LuaError("attempt to call a table value")
        return h.invoke(varargsOf(this, args))
    }
}

class Globals internal constructor(vm: LuauVm, id: Long) : LuaTable(vm, id)

class LuaRefFunction internal constructor(val vm: LuauVm, val id: Long) : LuaFunction() {
    override fun invoke(args: Varargs): Varargs = vm.callRef(id, args)
    protected fun finalize() { vm.pending.add(id) }
    override fun raweq(v: LuaValue): Boolean = this === v || (v is LuaRefFunction && v.vm === vm && LuauNative.rawEq(vm.h, vm.toObj(this), vm.toObj(v)))
}

class LuaThread internal constructor(val vm: LuauVm, val id: Long) : LuaValue() {
    override fun type() = TTHREAD
    override fun typename() = "thread"
    override fun isthread() = true
    override fun tojstring() = "thread: 0x" + java.lang.Long.toHexString(id)

    val status: String
        get() = when (LuauNative.status(vm.h, id).toInt()) {
            0 -> "suspended"
            1 -> "running"
            2 -> "normal"
            else -> "dead"
        }

    fun resume(args: Varargs): Varargs {
        val out = LuauNative.resume(vm.h, id, vm.pack(args))
        val ok = out.getOrNull(0) == true
        val rest = vm.unpack(out, 1)
        return LuaValue.varargsOf(LuaValue.valueOf(ok), rest)
    }

    fun close() { LuauNative.closeThread(vm.h, id) }

    protected fun finalize() { vm.pending.add(id) }

    private val ptr: Long by lazy { LuauNative.pointer(vm.h, id) }

    override fun raweq(v: LuaValue): Boolean = equals(v)
    override fun equals(other: Any?): Boolean = this === other || (other is LuaThread && other.vm === vm && other.ptr == ptr)
    override fun hashCode(): Int = ptr.hashCode()
}

class LuauVm {
    private val handle: Long
    val h: Long get() = if (closed) throw LuaError("Lua state is closed") else handle
    val globals: Globals
    internal val pending = ConcurrentLinkedQueue<Long>()
    private val fns = HashMap<Long, LuaFunction>()
    private val uds = HashMap<Long, LuaUserdata>()
    private val conts = HashMap<Long, (Varargs) -> Varargs>()
    private var nextCont = 0L
    private var closed = false
    var currentFn: LuaFunction? = null
    var currentArgs: Varargs? = null

    init {
        val err = LuauNative.loadError
        if (err != null) throw LuaError("libluau.so could not be loaded: $err")
        handle = LuauNative.create(this)
        globals = Globals(this, LuauNative.globals(handle))
    }

    fun destroy() {
        if (closed) return
        closed = true
        LuauNative.setStopped(handle, true)
        LuauNative.destroy(handle)
        fns.clear(); uds.clear(); conts.clear()
    }

    fun setDeadline(ms: Long) { if (!closed) LuauNative.setDeadline(handle, ms) }
    fun stop() { if (!closed) LuauNative.setStopped(handle, true) }

    fun maintenance() {
        if (closed) return
        var n = 0
        val ids = LongArray(pending.size.coerceAtMost(4096))
        while (n < ids.size) { ids[n++] = pending.poll() ?: break }
        if (n > 0) LuauNative.release(handle, ids.copyOf(n))
        for (id in LuauNative.drain(handle)) { fns.remove(id); uds.remove(id) }
    }

    fun memory(): Long = if (closed) 0L else LuauNative.memory(handle)

    fun toObj(v: LuaValue): Any? = when (v) {
        is LuaNil -> null
        is LuaBoolean -> v.v
        is LuaNumber -> v.v
        is LuaString -> v.bytes
        is LuaBuffer -> LuaBufferBox(v.bytes)
        is LuaVector -> floatArrayOf(v.x, v.y, v.z)
        is LuaTable -> LuaRef(1, v.bind(this))
        is LuaRefFunction -> { if (v.vm !== this) throw LuaError("function belongs to another Lua state"); LuaRef(2, v.id) }
        is LuaThread -> LuaRef(3, v.id)
        is LuaUserdata -> { uds[v.kid] = v; LuaRef(4, v.kid) }
        is LuaFunction -> {
            if (v.kid == 0L) v.kid = UdIds.next.incrementAndGet()
            fns[v.kid] = v
            LuaRef(5, v.kid)
        }
        else -> null
    }

    fun fromObj(o: Any?): LuaValue = when (o) {
        null -> LuaValue.NIL
        is Boolean -> LuaValue.valueOf(o)
        is Double -> LuaNumber(o)
        is ByteArray -> LuaString(o)
        is LuaBufferBox -> LuaBuffer(o.data)
        is FloatArray -> LuaVector(o[0], o[1], o[2])
        is LuaRef -> when (o.kind) {
            1 -> LuaTable(this, o.id)
            2 -> LuaRefFunction(this, o.id)
            3 -> LuaThread(this, o.id)
            4 -> uds[o.id] ?: LuaValue.NIL
            else -> LuaValue.NIL
        }
        else -> LuaValue.NIL
    }

    fun pack(v: Varargs): Array<Any?> = Array(v.narg()) { toObj(v.arg(it + 1)) }

    fun unpack(a: Array<Any?>?, from: Int = 0): Varargs {
        if (a == null || a.size <= from) return LuaValue.NONE
        if (a.size - from == 1) return fromObj(a[from])
        return ArrayVarargs(Array(a.size - from) { fromObj(a[from + it]) })
    }

    fun callRef(id: Long, args: Varargs): Varargs = unpack(LuauNative.call(h, id, pack(args)))

    fun newThread(fn: LuaValue): LuaThread {
        val id = LuauNative.newThread(h, toObj(fn))
        return LuaThread(this, id)
    }

    fun running(): LuaThread? {
        val o = LuauNative.running(h) as? LuaRef ?: return null
        return LuaThread(this, o.id)
    }

    fun load(source: String, chunk: String, env: LuaTable?): LuaValue {
        val envId = env?.bind(this) ?: 0L
        return fromObj(LuauNative.load(h, source.toByteArray(Charsets.UTF_8), chunk, envId))
    }

    private fun errorResult(msg: String?): Array<Any?> = arrayOf(LuaRef(7, 0), (msg ?: "error").toByteArray(Charsets.UTF_8))

    private fun results(v: Varargs): Array<Any?> = pack(v)

    fun callFn(id: Long, args: Array<Any?>): Array<Any?> = try {
        val a = Array(args.size) { fromObj(args[it]) }
        if (id == 0L) {
            val token = a[0].tolong()
            val c = conts.remove(token) ?: throw LuaError("continuation expired")
            results(c(ArrayVarargs(Array(a.size - 1) { a[it + 1] })))
        } else {
            val f = fns[id] ?: throw LuaError("function was released")
            val av = ArrayVarargs(a)
            currentFn = f
            currentArgs = av
            results(f.invoke(av))
        }
    } catch (y: YieldSignal) {
        val c = y.cont
        if (c == null) arrayOf(LuaRef(6, 0)) else {
            val t = ++nextCont
            conts[t] = c
            arrayOf(LuaRef(6, t))
        }
    } catch (c: CallSignal) {
        val t = ++nextCont
        conts[t] = c.cont
        val rest = pack(c.args)
        val out = arrayOfNulls<Any?>(2 + rest.size)
        out[0] = LuaRef(8, t)
        out[1] = toObj(c.fn)
        for (i in rest.indices) out[2 + i] = rest[i]
        out
    } catch (e: LuaError) {
        errorResult(e.message)
    } catch (e: StackOverflowError) {
        errorResult("stack overflow")
    } catch (e: Throwable) {
        errorResult(e.toString())
    }

    fun meta(op: Int, args: Array<Any?>): Array<Any?> = try {
        val a = Array(args.size) { fromObj(args[it]) }
        results(LuaUserdata.dispatchAll(op, a))
    } catch (e: LuaError) {
        errorResult(e.message)
    } catch (e: StackOverflowError) {
        errorResult("stack overflow")
    } catch (e: Throwable) {
        errorResult(e.toString())
    }
}

fun yieldNow(): Nothing = throw YieldSignal(null)

fun callThen(fn: LuaValue, args: Varargs, cont: (Varargs) -> Varargs): Nothing = throw CallSignal(fn, args, cont)

fun yieldThen(cont: (Varargs) -> Varargs): Nothing = throw YieldSignal(cont)

object LuauSyntax {
    fun check(source: String, name: String): String? = try {
        if (LuauNative.loadError != null) null else LuauNative.check(source.toByteArray(Charsets.UTF_8), name)
    } catch (_: Throwable) { null }
}
