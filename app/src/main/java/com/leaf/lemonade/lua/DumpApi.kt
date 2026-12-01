package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.CFrame
import com.leaf.lemonade.model.ClassDb
import com.leaf.lemonade.model.Color3
import com.leaf.lemonade.model.Enums
import com.leaf.lemonade.model.UDim2
import com.leaf.lemonade.model.Vector2
import com.leaf.lemonade.model.Vector3
import org.json.JSONArray
import org.json.JSONObject

object DumpApi {
    class ClassInfo(val name: String, val raw: JSONObject) {
        val methods = HashMap<String, JSONObject>()
        val callbacks = HashMap<String, JSONObject>()
        val events = HashMap<String, JSONObject>()
        val properties = HashMap<String, JSONObject>()

        init {
            val members = raw.optJSONArray("Members") ?: JSONArray()
            for (i in 0 until members.length()) {
                val m = members.getJSONObject(i)
                val n = m.optString("Name")
                when (m.optString("MemberType")) {
                    "Function" -> methods[n] = m
                    "Callback" -> callbacks[n] = m
                    "Event" -> events[n] = m
                    "Property" -> properties[n] = m
                }
            }
        }
    }

    private var infos: Map<String, ClassInfo>? = null
    private val methodLookup = HashMap<String, JSONObject?>()
    private val eventLookup = HashMap<String, Boolean>()
    private val propertyLookup = HashMap<String, JSONObject?>()

    @Synchronized
    fun classes(rt: LuaRuntime): Map<String, ClassInfo> {
        infos?.let { return it }
        val text = rt.studio.app.assets.open("api-dump.json").use { String(it.readBytes(), Charsets.UTF_8) }
        val arr = JSONObject(text).getJSONArray("Classes")
        val out = HashMap<String, ClassInfo>(arr.length() * 2)
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            val n = c.optString("Name")
            out[n] = ClassInfo(n, c)
        }
        infos = out
        return out
    }

    private fun chain(rt: LuaRuntime, cls: String): List<ClassInfo> {
        val all = classes(rt)
        val out = ArrayList<ClassInfo>()
        var cur: String? = cls
        var guard = 0
        while (cur != null && guard++ < 32) {
            all[cur]?.let { out.add(it) }
            cur = if (cur == "Instance") null else ClassDb.superclass(cur)
        }
        return out
    }

    fun method(rt: LuaRuntime, cls: String, name: String): JSONObject? {
        val key = "$cls.$name"
        if (methodLookup.containsKey(key)) return methodLookup[key]
        var found: JSONObject? = null
        for (c in chain(rt, cls)) { c.methods[name]?.let { found = it; break } }
        methodLookup[key] = found
        return found
    }

    fun hasEvent(rt: LuaRuntime, cls: String, name: String): Boolean {
        val key = "$cls.$name"
        eventLookup[key]?.let { return it }
        val r = chain(rt, cls).any { name in it.events }
        eventLookup[key] = r
        return r
    }

    fun property(rt: LuaRuntime, cls: String, name: String): JSONObject? {
        val key = "$cls.$name"
        if (propertyLookup.containsKey(key)) return propertyLookup[key]
        var found: JSONObject? = null
        for (c in chain(rt, cls)) { c.properties[name]?.let { found = it; break } }
        propertyLookup[key] = found
        return found
    }

    fun isCallback(rt: LuaRuntime, cls: String, name: String) = chain(rt, cls).any { name in it.callbacks }

    fun defaultFor(type: JSONObject?): LuaValue {
        if (type == null) return LuaValue.NIL
        val cat = type.optString("Category")
        val name = type.optString("Name")
        return when (cat) {
            "Primitive" -> when (name) {
                "bool" -> LuaValue.FALSE
                "int", "int64", "float", "double" -> LuaValue.valueOf(0)
                "string" -> LuaValue.valueOf("")
                "null" -> LuaValue.NIL
                else -> LuaValue.NIL
            }
            "Enum" -> {
                val t = Enums.types[name]
                val first = t?.entries?.minByOrNull { it.value }?.key
                if (first != null) LuaTypes.enumItem(name, first) ?: LuaValue.NIL else LuaValue.NIL
            }
            "Group" -> when (name.removeSuffix("?")) {
                "Array", "Dictionary", "Map", "Objects" -> LuaTable()
                "Tuple" -> LuaValue.NIL
                else -> LuaValue.NIL
            }
            "DataType" -> when (name) {
                "Vector3" -> LuaTypes.wrap(Vector3.ZERO)
                "Vector2" -> LuaTypes.wrap(Vector2(0f, 0f))
                "CFrame" -> LuaTypes.wrap(CFrame.IDENTITY)
                "Color3" -> LuaTypes.wrap(Color3(0f, 0f, 0f))
                "UDim2" -> LuaTypes.wrap(UDim2(0f, 0, 0f, 0))
                "Variant", "Function", "Content", "Font" -> LuaValue.NIL
                else -> LuaValue.NIL
            }
            else -> LuaValue.NIL
        }
    }

    fun methodResult(m: JSONObject): Varargs {
        val t = m.optJSONObject("ReturnType")
        if (t == null || t.optString("Name") == "null" || t.optString("Name") == "Tuple") return LuaValue.NONE
        return defaultFor(t)
    }

    private fun parseDefault(p: JSONObject): LuaValue? {
        val raw = p.opt("Default") as? String ?: return null
        val type = p.optJSONObject("ValueType") ?: return null
        val name = type.optString("Name")
        return when (type.optString("Category")) {
            "Primitive" -> when (name) {
                "bool" -> when (raw) { "true" -> LuaValue.TRUE; "false" -> LuaValue.FALSE; else -> null }
                "int", "int64", "float", "double" -> raw.toDoubleOrNull()?.let { LuaValue.valueOf(it) }
                "string" -> LuaValue.valueOf(raw)
                else -> null
            }
            "Enum" -> {
                val t = Enums.types[name] ?: return null
                val tail = raw.substringAfterLast('.')
                val item = if (t.containsKey(tail)) tail else tail.toIntOrNull()?.let { n -> t.entries.firstOrNull { it.value == n }?.key }
                item?.let { LuaTypes.enumItem(name, it) }
            }
            "DataType" -> {
                val nums = raw.split(',').map { it.trim().toFloatOrNull() ?: return null }
                when (name) {
                    "Vector3" -> if (nums.size == 3) LuaTypes.wrap(Vector3(nums[0], nums[1], nums[2])) else null
                    "Vector2" -> if (nums.size == 2) LuaTypes.wrap(Vector2(nums[0], nums[1])) else null
                    "Color3" -> if (nums.size == 3) {
                        val scale = if (nums.any { it > 1f }) 255f else 1f
                        LuaTypes.wrap(Color3(nums[0] / scale, nums[1] / scale, nums[2] / scale))
                    } else null
                    else -> null
                }
            }
            else -> null
        }
    }

    fun propertyDefault(p: JSONObject): LuaValue = parseDefault(p) ?: defaultFor(p.optJSONObject("ValueType"))
}
