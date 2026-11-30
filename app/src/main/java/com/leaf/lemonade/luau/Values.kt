package com.leaf.lemonade.luau

import java.math.BigDecimal
import java.math.MathContext
import java.util.concurrent.atomic.AtomicLong

abstract class Varargs {
    abstract fun narg(): Int
    abstract fun arg(i: Int): LuaValue
    fun arg1(): LuaValue = arg(1)
    fun subargs(start: Int): Varargs {
        val n = narg()
        if (start <= 1) return this
        if (start > n) return LuaValue.NONE
        return ArrayVarargs(Array(n - start + 1) { arg(start + it) })
    }
    fun toList(): List<LuaValue> = List(narg()) { arg(it + 1) }
    open fun tojstring(): String = arg1().tojstring()
    open fun eq_b(o: LuaValue): Boolean = arg1().raweq(o)
    open fun toboolean(): Boolean = arg1().toboolean()
    open fun todouble(): Double = arg1().todouble()
    open fun isnil(): Boolean = arg1().isnil()
}

class ArrayVarargs(val items: Array<LuaValue>) : Varargs() {
    override fun narg() = items.size
    override fun arg(i: Int): LuaValue = if (i >= 1 && i <= items.size) items[i - 1] else LuaValue.NIL
}

private object NoneVarargs : Varargs() {
    override fun narg() = 0
    override fun arg(i: Int): LuaValue = LuaValue.NIL
}

private class PairVarargs(val first: LuaValue, val rest: Varargs) : Varargs() {
    override fun narg() = 1 + rest.narg()
    override fun arg(i: Int): LuaValue = if (i == 1) first else if (i > 1) rest.arg(i - 1) else LuaValue.NIL
}

fun fmtNumber(d: Double): String {
    if (d.isNaN()) return "nan"
    if (d == Double.POSITIVE_INFINITY) return "inf"
    if (d == Double.NEGATIVE_INFINITY) return "-inf"
    if (d == Math.floor(d) && Math.abs(d) < 1e15) return if (d == 0.0 && 1.0 / d < 0) "-0" else d.toLong().toString()
    val bd = BigDecimal(d).round(MathContext(14)).stripTrailingZeros()
    val exp = bd.precision() - bd.scale() - 1
    return if (exp < -5 || exp >= 15) {
        val unscaled = bd.unscaledValue().abs().toString()
        val mant = if (unscaled.length > 1) unscaled[0] + "." + unscaled.substring(1) else unscaled
        (if (bd.signum() < 0) "-" else "") + mant + "e" + (if (exp < 0) "-" else "+") + String.format("%02d", Math.abs(exp))
    } else bd.toPlainString()
}

abstract class LuaValue : Varargs() {
    override fun narg() = 1
    override fun arg(i: Int): LuaValue = if (i == 1) this else NIL

    abstract fun type(): Int
    abstract fun typename(): String
    override fun isnil() = false
    open fun isboolean() = false
    open fun isnumber() = false
    open fun isstring() = false
    open fun istable() = false
    open fun isfunction() = false
    open fun isuserdata() = false
    open fun isthread() = false
    override fun toboolean() = true
    override fun todouble(): Double = 0.0
    fun tofloat(): Float = todouble().toFloat()
    fun toint(): Int = todouble().toLong().toInt()
    fun tolong(): Long = todouble().toLong()
    override fun tojstring(): String = typename()
    open fun touserdata(): Any? = null
    open fun getmetatable(): LuaValue? = null
    open fun length(): Int = throw LuaError("attempt to get length of a ${typename()} value")
    open fun raweq(v: LuaValue): Boolean = this === v || this == v

    protected fun argError(expected: String): Nothing = throw LuaError("bad argument: $expected expected, got ${typename()}")

    open fun checkdouble(): Double = argError("number")
    fun checkint(): Int = checkdouble().toLong().toInt()
    fun checklong(): Long = checkdouble().toLong()
    open fun checkjstring(): String = argError("string")
    open fun checkstring(): LuaString = LuaString(checkjstring())
    open fun checktable(): LuaTable = argError("table")
    open fun checkfunction(): LuaValue = argError("function")
    open fun checkboolean(): Boolean = argError("boolean")
    fun optdouble(d: Double): Double = if (isnil()) d else checkdouble()
    fun optint(d: Int): Int = if (isnil()) d else checkint()
    fun optlong(d: Long): Long = if (isnil()) d else checklong()
    fun optjstring(d: String): String = if (isnil()) d else checkjstring()
    fun optboolean(d: Boolean): Boolean = if (isnil()) d else toboolean()
    fun opttable(d: LuaTable?): LuaTable? = if (isnil()) d else checktable()

    open fun get(key: LuaValue): LuaValue = throw LuaError("attempt to index a ${typename()} value")
    fun get(key: String): LuaValue = get(LuaString(key))
    fun get(key: Int): LuaValue = get(LuaNumber(key.toDouble()))
    open fun set(key: LuaValue, value: LuaValue): Unit = throw LuaError("attempt to index a ${typename()} value")
    fun set(key: String, value: LuaValue) = set(LuaString(key), value)
    fun set(key: String, value: String) = set(LuaString(key), LuaString(value))
    fun set(key: String, value: Double) = set(LuaString(key), LuaNumber(value))
    fun set(key: String, value: Int) = set(LuaString(key), LuaNumber(value.toDouble()))
    fun set(key: String, value: Boolean) = set(LuaString(key), valueOf(value))
    fun set(key: Int, value: LuaValue) = set(LuaNumber(key.toDouble()), value)
    fun set(key: Int, value: String) = set(LuaNumber(key.toDouble()), LuaString(value))
    fun set(key: Int, value: Double) = set(LuaNumber(key.toDouble()), LuaNumber(value))
    fun rawget(key: LuaValue): LuaValue = get(key)
    fun rawget(key: String): LuaValue = get(key)
    fun rawget(key: Int): LuaValue = get(key)
    fun rawset(key: LuaValue, value: LuaValue) = set(key, value)
    fun rawset(key: String, value: LuaValue) = set(key, value)
    fun rawset(key: Int, value: LuaValue) = set(key, value)

    open fun next(key: LuaValue): Varargs = throw LuaError("attempt to iterate over a ${typename()} value")
    open fun setmetatable(mt: LuaValue?): LuaValue = throw LuaError("cannot set metatable of a ${typename()} value")
    open fun insert(pos: Int, value: LuaValue): Unit = throw LuaError("attempt to index a ${typename()} value")
    open fun remove(pos: Int): LuaValue = throw LuaError("attempt to index a ${typename()} value")
    open fun invoke(args: Varargs): Varargs = throw LuaError("attempt to call a ${typename()} value")
    fun invoke(): Varargs = invoke(NONE)
    fun invoke(a: LuaValue, b: Varargs): Varargs = invoke(varargsOf(a, b))
    open fun call(): LuaValue = invoke(NONE).arg1()
    open fun call(a: LuaValue): LuaValue = invoke(a as Varargs).arg1()
    open fun call(a: LuaValue, b: LuaValue): LuaValue = invoke(ArrayVarargs(arrayOf(a, b))).arg1()
    open fun call(a: LuaValue, b: LuaValue, c: LuaValue): LuaValue = invoke(ArrayVarargs(arrayOf(a, b, c))).arg1()

    companion object {
        const val TNIL = 0
        const val TBOOLEAN = 1
        const val TLIGHTUSERDATA = 2
        const val TNUMBER = 3
        const val TSTRING = 4
        const val TTABLE = 5
        const val TFUNCTION = 6
        const val TUSERDATA = 7
        const val TTHREAD = 8

        val NONE: Varargs = NoneVarargs
        val NIL: LuaValue = LuaNil
        val TRUE: LuaValue = LuaBoolean(true)
        val FALSE: LuaValue = LuaBoolean(false)
        val ZERO: LuaValue = LuaNumber(0.0)
        val INDEX: LuaValue = LuaString("__index")
        val NEWINDEX: LuaValue = LuaString("__newindex")
        val CALL: LuaValue = LuaString("__call")
        val TOSTRING: LuaValue = LuaString("__tostring")
        val EQ: LuaValue = LuaString("__eq")
        val ADD: LuaValue = LuaString("__add")
        val SUB: LuaValue = LuaString("__sub")
        val MUL: LuaValue = LuaString("__mul")
        val DIV: LuaValue = LuaString("__div")
        val MOD: LuaValue = LuaString("__mod")
        val POW: LuaValue = LuaString("__pow")
        val UNM: LuaValue = LuaString("__unm")
        val LT: LuaValue = LuaString("__lt")
        val LE: LuaValue = LuaString("__le")
        val LEN: LuaValue = LuaString("__len")
        val CONCAT: LuaValue = LuaString("__concat")

        fun userdataOf(o: Any?): LuaValue = LuaUserdata(o, null)
        fun valueOf(b: Boolean): LuaValue = if (b) TRUE else FALSE
        fun valueOf(i: Int): LuaValue = LuaNumber(i.toDouble())
        fun valueOf(l: Long): LuaValue = LuaNumber(l.toDouble())
        fun valueOf(d: Double): LuaValue = LuaNumber(d)
        fun valueOf(s: String): LuaValue = LuaString(s)
        fun valueOf(b: ByteArray): LuaValue = LuaString(b)

        @JvmName("varargsOfArray")
        fun varargsOf(a: Array<LuaValue>): Varargs = ArrayVarargs(a)
        fun varargsOf(vararg a: LuaValue): Varargs = ArrayVarargs(arrayOf(*a))
        fun varargsOf(a: LuaValue, rest: Varargs): Varargs = PairVarargs(a, rest)
        fun varargsOf(list: List<LuaValue>): Varargs = ArrayVarargs(list.toTypedArray())
    }
}

object LuaNil : LuaValue() {
    override fun type() = TNIL
    override fun typename() = "nil"
    override fun isnil() = true
    override fun toboolean() = false
    override fun tojstring() = "nil"
}

class LuaBoolean(val v: Boolean) : LuaValue() {
    override fun type() = TBOOLEAN
    override fun typename() = "boolean"
    override fun isboolean() = true
    override fun toboolean() = v
    override fun tojstring() = if (v) "true" else "false"
    override fun checkboolean() = v
    override fun equals(other: Any?) = other is LuaBoolean && other.v == v
    override fun hashCode() = if (v) 1 else 0
}

class LuaNumber(val v: Double) : LuaValue() {
    override fun type() = TNUMBER
    override fun typename() = "number"
    override fun isnumber() = true
    override fun isstring() = true
    override fun todouble() = v
    override fun checkdouble() = v
    override fun checkjstring() = fmtNumber(v)
    override fun tojstring() = fmtNumber(v)
    override fun equals(other: Any?) = other is LuaNumber && other.v == v
    override fun hashCode() = v.hashCode()
}

class LuaString : LuaValue {
    private var bytesField: ByteArray?
    private var strField: String?

    constructor(s: String) : super() { strField = s; bytesField = null }
    constructor(b: ByteArray) : super() { bytesField = b; strField = null }

    val bytes: ByteArray get() = bytesField ?: strField!!.toByteArray(Charsets.UTF_8).also { bytesField = it }
    private val str: String get() = strField ?: String(bytesField!!, Charsets.UTF_8).also { strField = it }

    override fun type() = TSTRING
    override fun typename() = "string"
    override fun isstring() = true
    override fun isnumber() = str.trim().toDoubleOrNull() != null
    override fun todouble() = str.trim().toDoubleOrNull() ?: 0.0
    override fun checkdouble() = str.trim().toDoubleOrNull() ?: argError("number")
    override fun checkjstring() = str
    override fun checkstring() = this
    override fun tojstring() = str
    override fun length() = bytes.size
    override fun equals(other: Any?) = other is LuaString && (if (strField != null && other.strField != null) strField == other.strField else bytes.contentEquals(other.bytes))
    override fun hashCode() = str.hashCode()
    fun luaByte(i: Int): Int = bytes[i].toInt() and 0xff
    fun substring(a: Int, b: Int) = LuaString(bytes.copyOfRange(a, b))
}

abstract class LuaFunction : LuaValue() {
    var kid = 0L
    override fun type() = TFUNCTION
    override fun typename() = "function"
    override fun isfunction() = true
    override fun checkfunction(): LuaValue = this
    override fun tojstring() = "function: 0x" + Integer.toHexString(System.identityHashCode(this))
}

abstract class VarArgFunction : LuaFunction() {
    abstract override fun invoke(args: Varargs): Varargs
}

abstract class ZeroArgFunction : LuaFunction() {
    abstract override fun call(): LuaValue
    override fun invoke(args: Varargs): Varargs = call()
}

abstract class OneArgFunction : LuaFunction() {
    abstract override fun call(a: LuaValue): LuaValue
    override fun invoke(args: Varargs): Varargs = call(args.arg1())
}

abstract class TwoArgFunction : LuaFunction() {
    abstract override fun call(a: LuaValue, b: LuaValue): LuaValue
    override fun invoke(args: Varargs): Varargs = call(args.arg(1), args.arg(2))
}

abstract class ThreeArgFunction : LuaFunction() {
    abstract override fun call(a: LuaValue, b: LuaValue, c: LuaValue): LuaValue
    override fun invoke(args: Varargs): Varargs = call(args.arg(1), args.arg(2), args.arg(3))
}

object UdIds {
    val next = AtomicLong(1)
}

class LuaUserdata(val obj: Any?, var meta: LuaValue?) : LuaValue() {
    val kid: Long = UdIds.next.incrementAndGet()
    override fun type() = TUSERDATA
    override fun typename() = "userdata"
    override fun isuserdata() = true
    override fun touserdata(): Any? = obj
    override fun getmetatable(): LuaValue? = meta

    private fun handler(name: String): LuaValue? = meta?.takeIf { it.istable() }?.get(name)?.takeIf { !it.isnil() }

    override fun tojstring(): String {
        val h = handler("__tostring")
        return if (h != null) h.call(this).tojstring() else "userdata: 0x" + Integer.toHexString(System.identityHashCode(obj))
    }

    override fun get(key: LuaValue): LuaValue = dispatch(this, 0, arrayOf(this, key))
    override fun set(key: LuaValue, value: LuaValue) { dispatch(this, 1, arrayOf(this, key, value)) }
    override fun invoke(args: Varargs): Varargs {
        val h = handler("__call") ?: throw LuaError("attempt to call a userdata value")
        return h.invoke(varargsOf(this, args))
    }

    companion object {
        private val names = arrayOf("__index", "__newindex", "__call", "__tostring", "__eq", "__add", "__sub", "__mul", "__div", "__mod", "__pow", "__unm", "__lt", "__le", "__len", "__concat", "__idiv", "__iter")

        fun dispatch(ud: LuaUserdata, op: Int, a: Array<LuaValue>): LuaValue = dispatchAll(op, a).arg1()

        fun dispatchAll(op: Int, a: Array<LuaValue>): Varargs {
            val owner = (a.getOrNull(0) as? LuaUserdata) ?: (a.getOrNull(1) as? LuaUserdata) ?: throw LuaError("userdata expected")
            val name = names[op]
            val h = owner.handler(name)
            when (op) {
                0 -> {
                    val key = a[1]
                    return when {
                        h == null -> throw LuaError("attempt to index a userdata value")
                        h.isfunction() -> h.invoke(varargsOf(owner, key)).arg1()
                        h.istable() -> h.get(key)
                        else -> LuaValue.NIL
                    }
                }
                1 -> {
                    when {
                        h == null -> throw LuaError("attempt to modify a userdata value")
                        h.isfunction() -> h.invoke(varargsOf(a[0], varargsOf(a[1], a[2])))
                        h.istable() -> h.set(a[1], a[2])
                    }
                    return NONE
                }
                2 -> {
                    val f = h ?: throw LuaError("attempt to call a userdata value")
                    return f.invoke(ArrayVarargs(a))
                }
                3 -> return LuaString(if (h != null) h.call(owner).tojstring() else "userdata: 0x" + Integer.toHexString(System.identityHashCode(owner.obj)))
                4 -> {
                    if (h != null && h.isfunction()) return valueOf(h.call(a[0], a[1]).toboolean())
                    val x = (a[0] as? LuaUserdata)?.obj
                    val y = (a[1] as? LuaUserdata)?.obj
                    return valueOf(x === y || (x != null && x == y))
                }
                12, 13 -> {
                    val f = h ?: throw LuaError("attempt to compare userdata")
                    return valueOf(f.call(a[0], a[1]).toboolean())
                }
                17 -> {
                    if (h != null && h.isfunction()) return h.invoke(owner as Varargs)
                    if (owner.handler("__call") != null) return varargsOf(owner, NIL, NIL)
                    throw LuaError("attempt to iterate over a userdata value")
                }
                else -> {
                    val f = h ?: throw LuaError("attempt to perform operation ${names[op]} on a userdata value")
                    return f.invoke(ArrayVarargs(a))
                }
            }
        }
    }
}

class LuaBuffer(var bytes: ByteArray) : LuaValue() {
    override fun type() = TUSERDATA
    override fun typename() = "buffer"
    override fun tojstring() = "buffer"
    override fun length() = bytes.size
}

class LuaVector(val x: Float, val y: Float, val z: Float) : LuaValue() {
    override fun type() = TUSERDATA
    override fun typename() = "vector"
    override fun tojstring() = "${fmtNumber(x.toDouble())}, ${fmtNumber(y.toDouble())}, ${fmtNumber(z.toDouble())}"
    override fun equals(other: Any?) = other is LuaVector && other.x == x && other.y == y && other.z == z
    override fun hashCode() = (x.hashCode() * 31 + y.hashCode()) * 31 + z.hashCode()
}
