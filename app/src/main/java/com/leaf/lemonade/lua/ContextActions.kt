package com.leaf.lemonade.lua

import com.leaf.lemonade.core.OutputLog
import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs

class ContextActions(private val rt: LuaRuntime) {
    class Binding(
        val name: String,
        val fn: LuaValue,
        val inputs: List<LuaValue>,
        val priority: Int,
        val touchButton: Boolean,
        val seq: Long,
    ) {
        var title = ""
        var description = ""
        var image = ""
        var position: LuaValue = LuaValue.NIL
    }

    private val bindings = LinkedHashMap<String, Binding>()
    private val coreBindings = LinkedHashMap<String, Binding>()
    private val taken = HashMap<String, MutableSet<String>>()
    private var counter = 0L

    val sink: LuaValue get() = LuaTypes.enumItem("ContextActionResult", "Sink") ?: LuaValue.NIL

    fun bind(a: Varargs, atPriority: Boolean, core: Boolean = false): Binding {
        val name = a.arg(2).let { if (it.isstring()) it.tojstring() else throw LuaError("bad argument #1 to 'BindAction' (string expected, got ${LuaTypes.typeOf(it)})") }
        val fn = a.arg(3)
        if (!fn.isfunction()) throw LuaError("bad argument #2 to 'BindAction' (function expected, got ${LuaTypes.typeOf(fn)})")
        val touch = a.arg(4).toboolean()
        val first = if (atPriority) 6 else 5
        val priority = if (atPriority) a.arg(5).checkint() else 2000
        val inputs = ArrayList<LuaValue>()
        for (i in first..a.narg()) {
            val v = a.arg(i)
            if (v.istable()) { for (k in 1..v.length()) inputs.add(v.get(k)) } else if (!v.isnil()) inputs.add(v)
        }
        val b = Binding(name, fn, inputs, priority, touch, ++counter)
        (if (core) coreBindings else bindings)[name] = b
        return b
    }

    fun unbind(name: String) { bindings.remove(name) }

    fun unbindAll() { bindings.clear() }
    fun unbindCore(name: String) { coreBindings.remove(name) }
    fun getCore(name: String): Binding? = coreBindings[name]
    fun allCoreInfo(): LuaTable = LuaTable().also { t -> for (b in coreBindings.values) t.set(b.name, info(b)) }
    fun get(name: String): Binding? = bindings[name]
    fun all(): Collection<Binding> = bindings.values

    fun info(b: Binding): LuaTable = LuaTable().also { t ->
        t.set("stackOrder", LuaValue.valueOf(b.seq.toDouble()))
        t.set("priorityLevel", LuaValue.valueOf(b.priority.toDouble()))
        t.set("createTouchButton", LuaValue.valueOf(b.touchButton))
        val types = LuaTable()
        for (v in b.inputs) types.insert(0, v)
        t.set("inputTypes", types)
        t.set("description", LuaValue.valueOf(b.description))
        t.set("title", LuaValue.valueOf(b.title))
        t.set("image", LuaValue.valueOf(b.image))
        t.set("position", b.position)
    }

    fun allInfo(): LuaTable = LuaTable().also { t -> for (b in bindings.values) t.set(b.name, info(b)) }

    private fun matches(b: Binding, input: LuaTable): Boolean {
        val kc = input.get("KeyCode").udOrNull<EnumItemV>()
        val ut = input.get("UserInputType").udOrNull<EnumItemV>()
        for (v in b.inputs) {
            val e = v.udOrNull<EnumItemV>() ?: continue
            if (e.type == "KeyCode" && kc != null && kc.name == e.name) return true
            if (e.type == "UserInputType" && ut != null && ut.name == e.name) return true
            if (e.type == "PlayerActions" && playerAction(e.name, kc)) return true
        }
        return false
    }

    private fun playerAction(action: String, kc: EnumItemV?): Boolean {
        val n = kc?.name ?: return false
        return when (action) {
            "CharacterForward" -> n == "W" || n == "Up"
            "CharacterBackward" -> n == "S" || n == "Down"
            "CharacterLeft" -> n == "A"
            "CharacterRight" -> n == "D"
            "CharacterJump" -> n == "Space"
            else -> false
        }
    }

    private fun isSink(r: Varargs): Boolean {
        val v = r.arg(1)
        if (v.isnil()) return true
        val e = v.udOrNull<EnumItemV>() ?: return false
        return e.type == "ContextActionResult" && e.name == "Sink"
    }

    fun dispatch(input: LuaTable): Boolean {
        val state = input.get("UserInputState")
        val order = coreBindings.values.filter { matches(it, input) }.sortedWith(compareByDescending<Binding> { it.priority }.thenByDescending { it.seq }) +
            bindings.values.filter { matches(it, input) }.sortedWith(compareByDescending<Binding> { it.priority }.thenByDescending { it.seq })
        val stateName = state.udOrNull<EnumItemV>()?.name
        for (b in order) {
            val key = (input.get("KeyCode").udOrNull<EnumItemV>()?.name ?: "") + "/" + (input.get("UserInputType").udOrNull<EnumItemV>()?.name ?: "")
            if (stateName == "Begin") taken.getOrPut(b.name) { HashSet() }.add(key)
            else if (taken[b.name]?.contains(key) != true) continue
            if (stateName == "End") taken[b.name]?.remove(key)
            val result = try {
                b.fn.invoke(LuaValue.varargsOf(arrayOf(LuaValue.valueOf(b.name), state, input)))
            } catch (e: LuaError) {
                OutputLog.error(e.message ?: "error in action '${b.name}'")
                LuaValue.NONE
            }
            if (isSink(result)) return true
        }
        return false
    }

    fun clear() { bindings.clear(); coreBindings.clear(); taken.clear() }
}
