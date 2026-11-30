package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaBuffer
import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaNumber
import com.leaf.lemonade.luau.LuaString
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaUserdata
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.LuaVector

class SharedTableV(val map: LinkedHashMap<LuaValue, LuaValue> = LinkedHashMap(), var frozen: Boolean = false)

object SharedTableApi {
    private val meta = LuaTable()

    private fun self(v: LuaValue): SharedTableV =
        (v.touserdata() as? SharedTableV) ?: throw LuaError("Argument 1 must be a SharedTable")

    private fun checkKey(k: LuaValue) {
        if (k !is LuaString && k !is LuaNumber) throw LuaError("Invalid key type for SharedTable: ${LuaTypes.typeOf(k)}")
    }

    private fun store(v: LuaValue): LuaValue = when {
        v.isnil() || v.isboolean() || v is LuaNumber || v is LuaString || v is LuaVector || v is LuaBuffer -> v
        v.touserdata() is SharedTableV -> v
        v is LuaTable -> fromTable(v)
        else -> throw LuaError("Cannot store ${LuaTypes.typeOf(v)} in SharedTable")
    }

    private fun fromTable(t: LuaTable): LuaValue {
        val st = SharedTableV()
        var k: LuaValue = LuaValue.NIL
        while (true) {
            val n = t.next(k)
            k = n.arg1()
            if (k.isnil()) break
            checkKey(k)
            val v = store(n.arg(2))
            if (!v.isnil()) st.map[k] = v
        }
        return LuaUserdata(st, meta)
    }

    private fun copy(st: SharedTableV, deep: Boolean, freeze: Boolean): LuaValue {
        val out = SharedTableV()
        for ((k, v) in st.map) {
            val sub = v.touserdata() as? SharedTableV
            out.map[k] = if (deep && sub != null) copy(sub, true, freeze) else v
        }
        out.frozen = freeze
        return LuaUserdata(out, meta)
    }

    private fun writable(st: SharedTableV) {
        if (st.frozen) throw LuaError("Attempt to modify a readonly SharedTable")
    }

    init {
        meta.set("__type", "SharedTable")
        meta.set(LuaValue.INDEX, fn2 { s, k -> checkKey(k); self(s).map[k] ?: LuaValue.NIL })
        meta.set(LuaValue.NEWINDEX, fnv { a ->
            val st = self(a.arg(1))
            writable(st)
            val k = a.arg(2)
            checkKey(k)
            val v = store(a.arg(3))
            if (v.isnil()) st.map.remove(k) else st.map[k] = v
            LuaValue.NONE
        })
        meta.set(LuaValue.TOSTRING, fn1 { LuaValue.valueOf("SharedTable: 0x" + Integer.toHexString(System.identityHashCode(it.touserdata()))) })
        meta.set("__iter", fn1 { s ->
            val entries = self(s).map.entries.map { it.key to it.value }
            var i = 0
            fnv { _ -> if (i < entries.size) { val e = entries[i++]; LuaValue.varargsOf(e.first, e.second) } else LuaValue.NIL }
        })
    }

    fun install(g: LuaTable) {
        val lib = LuaTable()
        lib.set("new", fnv { a -> if (a.arg(1).isnil()) LuaUserdata(SharedTableV(), meta) else fromTable(a.arg(1).checktable()) })
        lib.set("clone", fnv { a -> copy(self(a.arg(1)), a.arg(2).optboolean(false), false) })
        lib.set("cloneAndFreeze", fnv { a -> copy(self(a.arg(1)), a.arg(2).optboolean(false), true) })
        lib.set("isFrozen", fn1 { LuaValue.valueOf(self(it).frozen) })
        lib.set("size", fn1 { LuaValue.valueOf(self(it).map.size) })
        lib.set("clear", fnv { a -> val st = self(a.arg(1)); writable(st); st.map.clear(); LuaValue.NONE })
        lib.set("increment", fnv { a ->
            val st = self(a.arg(1)); writable(st)
            val k = a.arg(2); checkKey(k)
            val cur = st.map[k] ?: LuaValue.NIL
            if (!cur.isnil() && cur !is LuaNumber) throw LuaError("Cannot increment a non-number value in SharedTable")
            val nv = LuaValue.valueOf(cur.todouble() + a.arg(3).checkdouble())
            st.map[k] = nv
            nv
        })
        lib.set("update", fnv { a ->
            val st = self(a.arg(1)); writable(st)
            val k = a.arg(2); checkKey(k)
            val r = a.arg(3).checkfunction().call(st.map[k] ?: LuaValue.NIL)
            val v = store(r)
            if (v.isnil()) st.map.remove(k) else st.map[k] = v
            LuaValue.NONE
        })
        g.set("SharedTable", lib)
    }
}
