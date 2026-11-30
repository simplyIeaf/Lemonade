package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaUserdata
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import org.json.JSONArray
import org.json.JSONObject

class CapsV(val list: MutableList<String>)

object ReflectionApi {
    private val capsMeta = LuaTable()
    private var classes: List<JSONObject>? = null
    private var byName: Map<String, JSONObject> = emptyMap()

    private fun caps(list: List<String>): LuaValue = LuaUserdata(CapsV(list.toMutableList()), capsMeta)

    private fun capName(v: LuaValue): String {
        val u = v.touserdata()
        if (u is EnumItemV && u.type == "SecurityCapability") return u.name
        if (v.isstring()) return v.tojstring()
        throw LuaError("Expected Enum.SecurityCapability")
    }

    init {
        capsMeta.set("__type", "SecurityCapabilities")
        capsMeta.set(LuaValue.TOSTRING, fn1 { LuaValue.valueOf((it.touserdata() as CapsV).list.joinToString(" | ")) })
        capsMeta.set(LuaValue.EQ, fn2 { a, b ->
            val x = (a.touserdata() as? CapsV)?.list
            val y = (b.touserdata() as? CapsV)?.list
            LuaValue.valueOf(x != null && y != null && x.size == y.size && x.all { it in y })
        })
        capsMeta.set(LuaValue.INDEX, fn2 { self, key ->
            val c = self.touserdata() as CapsV
            val k = key.tojstring()
            when (k) {
                "Contains" -> fnv { a ->
                    var ok = true
                    for (i in 2..a.narg()) {
                        val o = a.arg(i).touserdata() as? CapsV
                        ok = ok && if (o != null) c.list.containsAll(o.list) else capName(a.arg(i)) in c.list
                    }
                    LuaValue.valueOf(ok)
                }
                "Add" -> fnv { a -> for (i in 2..a.narg()) { val n = capName(a.arg(i)); if (n !in c.list) c.list.add(n) }; LuaValue.NONE }
                "Remove" -> fnv { a -> for (i in 2..a.narg()) c.list.remove(capName(a.arg(i))); LuaValue.NONE }
                else -> LuaValue.valueOf(k in c.list)
            }
        })
        capsMeta.set(LuaValue.NEWINDEX, fnv { a ->
            val c = a.arg(1).touserdata() as CapsV
            val k = a.arg(2).tojstring()
            if (a.arg(3).toboolean()) { if (k !in c.list) c.list.add(k) } else c.list.remove(k)
            LuaValue.NONE
        })
    }

    private fun load(rt: LuaRuntime): Map<String, JSONObject> {
        if (classes == null) {
            val text = rt.studio.app.assets.open("api-dump.json").use { String(it.readBytes(), Charsets.UTF_8) }
            val arr = JSONObject(text).getJSONArray("Classes")
            val list = ArrayList<JSONObject>(arr.length())
            for (i in 0 until arr.length()) list.add(arr.getJSONObject(i))
            list.sortBy { it.optString("Name") }
            classes = list
            byName = list.associateBy { it.optString("Name") }
        }
        return byName
    }

    private fun tags(m: JSONObject): List<String> {
        val a = m.optJSONArray("Tags") ?: return emptyList()
        return List(a.length()) { a.getString(it) }
    }

    private fun strings(a: JSONArray?): List<String> = if (a == null) emptyList() else List(a.length()) { a.getString(it) }

    private fun typeTable(t: JSONObject?, prop: Boolean): LuaTable {
        val out = LuaTable()
        val cat = t?.optString("Category") ?: ""
        val name = t?.optString("Name") ?: ""
        when {
            cat == "Enum" -> { out.set("EngineType", "Enum"); out.set("EnumType", name); out.set("ScriptType", "EnumItem") }
            cat == "Class" -> { out.set("EngineType", if (prop) "RefType" else "Instance"); out.set("InstanceType", name); out.set("ScriptType", "Instance") }
            cat == "Group" && name == "Objects" -> { out.set("EngineType", "Instances"); out.set("InstanceType", "Instance"); out.set("ScriptType", "Instances") }
            else -> {
                val engine = when (name) {
                    "CFrame" -> "CoordinateFrame"
                    "null" -> "Void"
                    "buffer" -> "Buffer"
                    "Dictionary" -> "ValueTable"
                    "Array" -> "ValueArray"
                    "Function" -> "WeakFunctionRef"
                    else -> name
                }
                out.set("EngineType", engine)
                val script: String? = when (engine) {
                    "bool" -> "boolean"
                    "float", "double", "int", "int64" -> "number"
                    "string", "ContentId" -> "string"
                    "Buffer" -> "buffer"
                    "ValueTable", "ValueArray", "Dictionary", "Array", "Map" -> "table"
                    "Function", "WeakFunctionRef" -> "Function"
                    "Void", "Variant", "Tuple", "Color3uint8" -> null
                    else -> name
                }
                if (script != null) out.set("ScriptType", script)
            }
        }
        return out
    }

    private fun defaultValue(s: String): LuaValue = when (s) {
        "true" -> LuaValue.TRUE
        "false" -> LuaValue.FALSE
        "nil" -> LuaValue.NIL
        else -> s.toDoubleOrNull()?.let { LuaValue.valueOf(it) } ?: LuaValue.valueOf(s)
    }

    private fun display(m: JSONObject, withCategory: Boolean): LuaTable {
        val d = LuaTable()
        if (withCategory && m.has("Category")) d.set("Category", m.getString("Category"))
        if ("Deprecated" in tags(m)) {
            m.optJSONObject("PreferredDescriptor")?.optString("Name")?.takeIf { it.isNotEmpty() }?.let { d.set("DeprecationMessage", "Use `$it` instead.") }
        }
        return d
    }

    private fun params(m: JSONObject): LuaTable {
        val t = LuaTable()
        val a = m.optJSONArray("Parameters") ?: return t
        for (i in 0 until a.length()) {
            val p = a.getJSONObject(i)
            val e = LuaTable()
            e.set("Name", p.optString("Name"))
            e.set("Type", typeTable(p.optJSONObject("Type"), false))
            if (p.has("Default")) e.set("DefaultValue", defaultValue(p.getString("Default")))
            t.set(i + 1, e)
        }
        return t
    }

    private fun secOk(m: JSONObject, key: String): Boolean {
        val s = m.opt("Security")
        return when (s) {
            is String -> s == "None"
            is JSONObject -> s.optString(key) == "None"
            else -> true
        }
    }

    private fun capList(m: JSONObject, key: String): List<String> {
        val c = m.opt("Capabilities")
        return when (c) {
            is JSONArray -> strings(c)
            is JSONObject -> strings(c.optJSONArray(key))
            else -> emptyList()
        }
    }

    private fun member(owner: String, m: JSONObject): LuaTable? {
        val kind = m.optString("MemberType")
        val t = LuaTable()
        t.set("Name", m.optString("Name"))
        t.set("Owner", owner)
        val permits = LuaTable()
        val safe = m.optString("ThreadSafety") in setOf("Safe", "ReadSafe")
        when (kind) {
            "Property" -> {
                val tg = tags(m)
                t.set("Type", typeTable(m.optJSONObject("ValueType"), true))
                t.set("Display", display(m, true))
                t.set("Serialized", m.optJSONObject("Serialization")?.optBoolean("CanSave", false) ?: false)
                if ("NotScriptable" !in tg) {
                    if (secOk(m, "Read")) permits.set("Read", caps(capList(m, "Read")))
                    if (secOk(m, "Write") && "ReadOnly" !in tg) permits.set("Write", caps(capList(m, "Write")))
                }
            }
            "Function" -> {
                val r = m.opt("ReturnType")
                val ret = if (r is JSONArray) r.optJSONObject(0) else r as? JSONObject
                t.set("ReturnType", typeTable(ret, false))
                t.set("Parameters", params(m))
                t.set("Display", display(m, false))
                if (secOk(m, "Call")) {
                    permits.set("Call", caps(capList(m, "Call")))
                    if (safe) permits.set("CallParallel", caps(capList(m, "Call")))
                }
            }
            "Event" -> {
                t.set("Parameters", params(m))
                t.set("Display", display(m, false))
                if (secOk(m, "Listen")) permits.set("Listen", caps(capList(m, "Listen")))
            }
            else -> return null
        }
        t.set("Permits", permits)
        return t
    }

    private fun filter(v: LuaValue, what: String): Boolean {
        if (!v.istable()) return false
        val sec = v.get("Security")
        if (!sec.isnil() && sec.touserdata() !is CapsV) throw LuaError("$what's Security field is expected to be type SecurityCapabilities")
        return v.get("ExcludeInherited").let { it.isboolean() && it.toboolean() }
    }

    private fun classTable(c: JSONObject): LuaTable {
        val t = LuaTable()
        val name = c.optString("Name")
        t.set("Name", name)
        c.optString("Superclass").takeIf { it.isNotEmpty() && it != "<<<ROOT>>>" }?.let { t.set("Superclass", it) }
        val subs = classes!!.filter { it.optString("Superclass") == name }.map { it.optString("Name") }
        if (subs.isNotEmpty()) {
            val st = LuaTable()
            subs.forEachIndexed { i, s -> st.set(i + 1, s) }
            t.set("Subclasses", st)
        }
        t.set("Serialized", true)
        val disp = LuaTable()
        disp.set("Category", "General")
        t.set("Display", disp)
        val permits = LuaTable()
        val tg = tags(c)
        if ("Service" in tg) permits.set("GetService", caps(emptyList()))
        else if ("NotCreatable" !in tg) permits.set("New", caps(emptyList()))
        t.set("Permits", permits)
        return t
    }

    fun call(rt: LuaRuntime, name: String, a: Varargs): Varargs {
        val map = load(rt)
        return when (name) {
            "GetClass" -> {
                filter(a.arg(3), "ReflectionClassFilter")
                map[a.arg(2).checkjstring()]?.let { classTable(it) } ?: LuaValue.NIL
            }
            "GetClasses" -> {
                filter(a.arg(2), "ReflectionClassFilter")
                val out = LuaTable()
                classes!!.forEachIndexed { i, c -> out.set(i + 1, classTable(c)) }
                out
            }
            "GetPropertiesOfClass", "GetMethodsOfClass", "GetEventsOfClass" -> {
                val kind = when (name) { "GetPropertiesOfClass" -> "Property"; "GetMethodsOfClass" -> "Function"; else -> "Event" }
                val own = filter(a.arg(3), "ReflectionMemberFilter")
                var c: JSONObject = map[a.arg(2).checkjstring()] ?: return LuaValue.NIL
                val out = LuaTable()
                var n = 0
                while (true) {
                    val owner = c.optString("Name")
                    val arr = c.optJSONArray("Members")
                    val ms = ArrayList<JSONObject>()
                    if (arr != null) for (i in 0 until arr.length()) arr.getJSONObject(i).takeIf { it.optString("MemberType") == kind }?.let { ms.add(it) }
                    ms.sortBy { it.optString("Name") }
                    for (m in ms) member(owner, m)?.let { out.set(++n, it) }
                    if (own) break
                    c = map[c.optString("Superclass")] ?: break
                }
                out
            }
            else -> throw LuaError("$name is not a valid member of ReflectionService")
        }
    }
}
