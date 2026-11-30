package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.Instance

object StyleApi {
    private class Attr(val key: String, val value: String?)

    private class Compound {
        var cls: String? = null
        var name: String? = null
        val tags = ArrayList<String>()
        val attrs = ArrayList<Attr>()
        var comb = ' '
    }

    private fun isWord(c: Char) = c.isLetterOrDigit() || c == '_'
    private fun isWordDash(c: Char) = isWord(c) || c == '-'

    private fun parseCompound(s: String, start: Int): Pair<Compound, Int>? {
        val c = Compound()
        var i = start
        var any = false
        while (i < s.length) {
            val ch = s[i]
            if (ch.isLetter() || ch == '_') {
                var j = i
                while (j < s.length && isWord(s[j])) j++
                c.cls = s.substring(i, j); i = j; any = true
            } else if (ch == '.') {
                var j = i + 1
                while (j < s.length && isWordDash(s[j])) j++
                if (j == i + 1) return null
                c.tags.add(s.substring(i + 1, j)); i = j; any = true
            } else if (ch == '#') {
                var j = i + 1
                while (j < s.length && isWordDash(s[j])) j++
                if (j == i + 1) return null
                c.name = s.substring(i + 1, j); i = j; any = true
            } else if (ch == '[') {
                val close = s.indexOf(']', i)
                if (close < 0) return null
                val body = s.substring(i + 1, close)
                val m = Regex("^\\s*(\\$?[A-Za-z0-9_]+)\\s*(=?)\\s*(.*?)\\s*$").matchEntire(body) ?: return null
                val key = m.groupValues[1]
                val op = m.groupValues[2]
                var v: String? = null
                if (op.isNotEmpty()) {
                    v = m.groupValues[3]
                    if (v.length >= 2 && ((v.first() == '"' && v.last() == '"') || (v.first() == '\'' && v.last() == '\''))) v = v.substring(1, v.length - 1)
                }
                c.attrs.add(Attr(key, v)); i = close + 1; any = true
            } else break
        }
        return if (any) c to i else null
    }

    private fun parseSelector(sel: String): List<List<Compound>>? {
        val alts = ArrayList<List<Compound>>()
        for (part in (sel + ",").split(',').dropLast(1).ifEmpty { listOf("") }) {
            val steps = ArrayList<Compound>()
            var i = 0
            var comb = ' '
            while (true) {
                while (i < part.length && part[i].isWhitespace()) i++
                if (i >= part.length) break
                if (part[i] == '>') {
                    comb = '>'; i++
                    while (i < part.length && part[i].isWhitespace()) i++
                }
                val (c, j) = parseCompound(part, i) ?: return null
                c.comb = comb
                steps.add(c)
                comb = ' '
                i = j
            }
            if (steps.isEmpty()) return null
            alts.add(steps)
        }
        return alts
    }

    fun str(v: LuaValue): String {
        if (v.isuserdata()) {
            val mt = v.getmetatable()
            val f = mt?.get(LuaValue.TOSTRING)
            if (f != null && f.isfunction()) return f.call(v).tojstring()
        }
        return v.tojstring()
    }

    private fun matches(rt: LuaRuntime, inst: Instance, c: Compound): Boolean {
        c.cls?.let { if (!inst.isA(it)) return false }
        c.name?.let { if (inst.name != it) return false }
        for (t in c.tags) if (!rt.api.callMethod("HasTag", LuaValue.varargsOf(listOf(rt.wrap(inst), LuaValue.valueOf(t)))).arg1().toboolean()) return false
        for (a in c.attrs) {
            val v: LuaValue = if (a.key.startsWith("$")) {
                rt.api.callMethod("GetAttribute", LuaValue.varargsOf(listOf(rt.wrap(inst), LuaValue.valueOf(a.key.substring(1))))).arg1()
            } else {
                try {
                    val pv = rt.api.index(inst, a.key)
                    if (pv.isfunction() || LuaTypes.typeOf(pv) == "RBXScriptSignal") LuaValue.NIL else pv
                } catch (_: LuaError) { LuaValue.NIL }
            }
            if (a.value == null) {
                if (v.isnil() || (v.isboolean() && !v.toboolean())) return false
            } else {
                val e = v.touserdata() as? EnumItemV
                if (str(v) != a.value && !(e != null && e.name == a.value)) return false
            }
        }
        return true
    }

    private fun matchSteps(rt: LuaRuntime, inst: Instance, steps: List<Compound>, k: Int, root: Instance): Boolean {
        val c = steps[k]
        if (!matches(rt, inst, c)) return false
        if (k == 0) return if (c.comb == '>') inst.parent === root else true
        if (c.comb == '>') {
            val p = inst.parent
            return p != null && p !== root && matchSteps(rt, p, steps, k - 1, root)
        }
        var p = inst.parent
        while (p != null && p !== root) {
            if (matchSteps(rt, p, steps, k - 1, root)) return true
            p = p.parent
        }
        return false
    }

    fun query(rt: LuaRuntime, self: Instance, a: Varargs): LuaValue {
        val sel = a.arg(2)
        if (!sel.isstring()) throw LuaError("Argument 1 missing or nil")
        val alts = parseSelector(sel.tojstring()) ?: throw LuaError("Expected at least one filter")
        val out = LuaTable()
        for (d in self.descendants()) {
            if (alts.any { matchSteps(rt, d, it, it.size - 1, self) }) out.insert(0, rt.wrap(d))
        }
        return out
    }
}

object PropertyApi {
    private fun check(rt: LuaRuntime, inst: Instance, fname: String, a: Varargs): Pair<String, Boolean> {
        val p = a.arg(2)
        if (!p.isstring()) throw LuaError("Argument 1 missing or nil")
        val name = p.tojstring()
        val info = DumpApi.property(rt, inst.className, name)
        if (info == null && DumpApi.classes(rt).containsKey(inst.className)) {
            throw LuaError("Invalid argument to $fname(): Class ${inst.className} has no property named `$name`")
        }
        val tags = info?.optJSONArray("Tags")
        var readOnly = false
        if (tags != null) for (i in 0 until tags.length()) if (tags.getString(i) == "ReadOnly") readOnly = true
        return name to readOnly
    }

    fun isModified(rt: LuaRuntime, inst: Instance, a: Varargs): LuaValue {
        val (name, _) = check(rt, inst, "IsPropertyModified", a)
        val def = com.leaf.lemonade.model.InstanceFactory.create(inst.className)
        if (name == "Name") return LuaValue.valueOf(inst.name != def.name)
        if (name == "Parent") return LuaValue.valueOf(inst.parent != null)
        return try {
            val cur = rt.api.index(inst, name)
            val dv = rt.api.index(def, name)
            LuaValue.valueOf(StyleApi.str(cur) != StyleApi.str(dv) || LuaTypes.typeOf(cur) != LuaTypes.typeOf(dv))
        } catch (_: LuaError) { LuaValue.FALSE }
    }

    fun reset(rt: LuaRuntime, inst: Instance, a: Varargs): LuaValue {
        val (name, readOnly) = check(rt, inst, "ResetPropertyToDefault", a)
        if (readOnly) throw LuaError("Invalid argument to ResetPropertyToDefault(): ${inst.className}.$name is read-only")
        if (name == "Parent") { inst.setParent(null); return LuaValue.NONE }
        val def = com.leaf.lemonade.model.InstanceFactory.create(inst.className)
        try { rt.api.newIndex(inst, name, rt.api.index(def, name)) } catch (_: LuaError) {}
        return LuaValue.NONE
    }
}

object LogApi {
    private val hooked = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<LuaRuntime, Boolean>())

    private fun level(l: com.leaf.lemonade.core.OutputLog.Level): Int = when (l) {
        com.leaf.lemonade.core.OutputLog.Level.PRINT -> 0
        com.leaf.lemonade.core.OutputLog.Level.INFO -> 1
        com.leaf.lemonade.core.OutputLog.Level.WARN -> 2
        com.leaf.lemonade.core.OutputLog.Level.ERROR -> 3
    }

    private fun typeValue(l: Int): LuaValue {
        val names = listOf("MessageOutput", "MessageInfo", "MessageWarning", "MessageError")
        return LuaTypes.enumItem("MessageType", names[l]) ?: LuaValue.NIL
    }

    fun hook(rt: LuaRuntime, inst: Instance) {
        if (!hooked.add(rt)) return
        com.leaf.lemonade.core.OutputLog.listeners.add { e ->
            if (e != null && !rt.stopped) rt.mainQueue.add {
                if (!inst.destroyed) rt.fire(inst, "MessageOut", LuaValue.valueOf(e.text), typeValue(level(e.level)))
            }
        }
    }

    fun call(rt: LuaRuntime, name: String): LuaValue? = when (name) {
        "GetLogHistory" -> {
            val out = LuaTable()
            for (e in com.leaf.lemonade.core.OutputLog.snapshot()) {
                val row = LuaTable()
                row.set("message", e.text)
                row.set("messageType", typeValue(level(e.level)))
                row.set("timestamp", LuaValue.valueOf(e.time / 1000.0))
                out.insert(0, row)
            }
            out
        }
        "ClearOutput" -> { com.leaf.lemonade.core.OutputLog.clear(); LuaValue.NONE }
        else -> null
    }
}
