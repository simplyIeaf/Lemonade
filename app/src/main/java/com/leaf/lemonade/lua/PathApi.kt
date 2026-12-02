package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.Instance
import com.leaf.lemonade.model.Rect
import com.leaf.lemonade.model.UDim2
import com.leaf.lemonade.model.Vector2
import com.leaf.lemonade.model.Vector3
import java.util.WeakHashMap
import kotlin.math.sqrt

data class Path2DControlPointV(val position: UDim2, val left: UDim2, val right: UDim2) {
    override fun toString() = "$position, $left, $right"
}

open class CurveKeyV(val typeName: String, val fields: LinkedHashMap<String, LuaValue>)
class FloatCurveKeyV(f: LinkedHashMap<String, LuaValue>) : CurveKeyV("FloatCurveKey", f)
class RotationCurveKeyV(f: LinkedHashMap<String, LuaValue>) : CurveKeyV("RotationCurveKey", f)

class SecurityCapabilitiesV

object PathApi {
    private val zero2 = UDim2(0f, 0, 0f, 0)
    private val points2 = WeakHashMap<Instance, MutableList<Path2DControlPointV>>()
    private val points3 = WeakHashMap<Instance, MutableList<Array<Vector3>>>()

    private fun n(v: Float): LuaValue = LuaValue.valueOf(v.toDouble())

    fun register() {
        LuaTypes.meta(Path2DControlPointV::class.java, "Path2DControlPoint", { o, k ->
            val p = o as Path2DControlPointV
            when (k) {
                "Position" -> LuaTypes.wrap(p.position)
                "LeftTangent" -> LuaTypes.wrap(p.left)
                "RightTangent" -> LuaTypes.wrap(p.right)
                else -> null
            }
        }) {
            set(LuaValue.EQ, fn2 { a, b -> LuaValue.valueOf(a.touserdata() == b.touserdata()) })
        }
        for ((cls, tn) in listOf<Pair<Class<*>, String>>(FloatCurveKeyV::class.java to "FloatCurveKey", RotationCurveKeyV::class.java to "RotationCurveKey")) {
            LuaTypes.meta(cls, tn, { o, k -> (o as CurveKeyV).fields[k] }) {
                set(LuaValue.NEWINDEX, fnv { a ->
                    val c = a.arg(1).ud<CurveKeyV>(tn)
                    val k = a.arg(2).tojstring()
                    if (k !in c.fields) throw LuaError("$k cannot be assigned to")
                    c.fields[k] = a.arg(3)
                    LuaValue.NONE
                })
                set(LuaValue.TOSTRING, fn1 { LuaValue.valueOf(tn) })
            }
        }
        LuaTypes.meta(SecurityCapabilitiesV::class.java, "SecurityCapabilities", { _, _ -> null })
    }

    fun install(g: LuaTable) {
        g.set("Path2DControlPoint", LuaTable().apply {
            set("new", fnv { a ->
                val pos = a.arg(1).udOrNull<UDim2>() ?: zero2
                val l = a.arg(2).udOrNull<UDim2>() ?: zero2
                val r = a.arg(3).udOrNull<UDim2>() ?: zero2
                LuaTypes.wrap(Path2DControlPointV(pos, l, r))
            })
        })
        fun curveKey(name: String, rotation: Boolean) = LuaTable().apply {
            set("new", fnv { a ->
                val f = LinkedHashMap<String, LuaValue>()
                f["Time"] = a.arg(1)
                f["Value"] = a.arg(2)
                f["Interpolation"] = if (a.arg(3).isnil()) (LuaTypes.enumItem("KeyInterpolationMode", "Linear") ?: LuaValue.NIL) else a.arg(3)
                f["LeftTangent"] = LuaValue.NIL
                f["RightTangent"] = LuaValue.NIL
                if (rotation && a.arg(2).isnil()) throw LuaError("invalid argument #2 to 'new' (CFrame expected, got nil)")
                LuaTypes.wrap(if (rotation) RotationCurveKeyV(f) else FloatCurveKeyV(f))
            })
        }
        g.set("FloatCurveKey", curveKey("FloatCurveKey", false))
        g.set("RotationCurveKey", curveKey("RotationCurveKey", true))
        g.set("SecurityCapabilities", LuaTable().apply {
            set("new", fnv { LuaTypes.wrap(SecurityCapabilitiesV()) })
            set("fromCurrent", fnv { LuaTypes.wrap(SecurityCapabilitiesV()) })
        })
    }

    private class Seg(val p: Array<DoubleArray>)

    private fun bez(s: Seg, u: Double): DoubleArray {
        val d = s.p[0].size
        val o = DoubleArray(d)
        val v = 1 - u
        val b0 = v * v * v; val b1 = 3 * v * v * u; val b2 = 3 * v * u * u; val b3 = u * u * u
        for (i in 0 until d) o[i] = b0 * s.p[0][i] + b1 * s.p[1][i] + b2 * s.p[2][i] + b3 * s.p[3][i]
        return o
    }

    private fun bezD(s: Seg, u: Double): DoubleArray {
        val d = s.p[0].size
        val o = DoubleArray(d)
        val v = 1 - u
        for (i in 0 until d) o[i] = 3 * v * v * (s.p[1][i] - s.p[0][i]) + 6 * v * u * (s.p[2][i] - s.p[1][i]) + 3 * u * u * (s.p[3][i] - s.p[2][i])
        return o
    }

    private fun metric(v: DoubleArray, dims: IntArray): Double {
        var s = 0.0
        for (i in dims) s += v[i] * v[i]
        return sqrt(s)
    }

    private fun flat(u: UDim2) = doubleArrayOf(u.xs.toDouble(), u.xo.toDouble(), u.ys.toDouble(), u.yo.toDouble())

    private fun segs2(pts: List<Path2DControlPointV>, closed: Boolean): List<Seg> {
        if (pts.size < 2) return emptyList()
        val out = ArrayList<Seg>()
        val cnt = if (closed && pts.size > 2) pts.size else pts.size - 1
        for (i in 0 until cnt) {
            val a = pts[i]; val b = pts[(i + 1) % pts.size]
            val pa = flat(a.position); val pb = flat(b.position); val ra = flat(a.right); val lb = flat(b.left)
            out.add(Seg(arrayOf(pa, DoubleArray(4) { pa[it] + ra[it] }, DoubleArray(4) { pb[it] + lb[it] }, pb)))
        }
        return out
    }

    private fun segs3(pts: List<Array<Vector3>>): List<Seg> {
        val out = ArrayList<Seg>()
        fun f(v: Vector3) = doubleArrayOf(v.x.toDouble(), v.y.toDouble(), v.z.toDouble())
        for (i in 0 until pts.size - 1) {
            val pa = f(pts[i][0]); val pb = f(pts[i + 1][0]); val ra = f(pts[i][2]); val lb = f(pts[i + 1][1])
            out.add(Seg(arrayOf(pa, DoubleArray(3) { pa[it] + ra[it] }, DoubleArray(3) { pb[it] + lb[it] }, pb)))
        }
        return out
    }

    private const val STEPS = 64

    private class Curve(val segs: List<Seg>, val dims: IntArray) {
        val segLen = DoubleArray(segs.size)
        val cumulative = ArrayList<DoubleArray>()
        var total = 0.0

        init {
            for ((i, s) in segs.withIndex()) {
                val tab = DoubleArray(STEPS + 1)
                var prev = bez(s, 0.0)
                for (k in 1..STEPS) {
                    val cur = bez(s, k.toDouble() / STEPS)
                    val diff = DoubleArray(prev.size) { cur[it] - prev[it] }
                    tab[k] = tab[k - 1] + metric(diff, dims)
                    prev = cur
                }
                cumulative.add(tab)
                segLen[i] = tab[STEPS]
                total += segLen[i]
            }
        }

        fun locate(t: Double): Pair<Int, Double> {
            val c = t.coerceIn(0.0, 1.0)
            val x = c * segs.size
            val i = minOf(x.toInt(), segs.size - 1)
            return i to (x - i)
        }

        fun locateArc(t: Double): Pair<Int, Double> {
            var target = t.coerceIn(0.0, 1.0) * total
            for (i in segs.indices) {
                if (target <= segLen[i] || i == segs.size - 1) {
                    val tab = cumulative[i]
                    val want = target.coerceIn(0.0, segLen[i])
                    var k = 0
                    while (k < STEPS - 1 && tab[k + 1] < want) k++
                    val span = tab[k + 1] - tab[k]
                    val frac = if (span <= 1e-12) 0.0 else (want - tab[k]) / span
                    return i to (k + frac) / STEPS
                }
                target -= segLen[i]
            }
            return 0 to 0.0
        }
    }

    private fun dims2(pts: List<Path2DControlPointV>): IntArray {
        val anyOffset = pts.any { it.position.xo != 0 || it.position.yo != 0 || it.left.xo != 0 || it.left.yo != 0 || it.right.xo != 0 || it.right.yo != 0 }
        return if (anyOffset) intArrayOf(1, 3) else intArrayOf(0, 2)
    }

    private fun toUDim2(v: DoubleArray) = UDim2(v[0].toFloat(), Math.round(v[1]).toInt(), v[2].toFloat(), Math.round(v[3]).toInt())

    private fun idx(a: Varargs, i: Int, size: Int, extra: Int = 0): Int {
        val v = a.arg(i).checkint()
        if (v < 1 || v > size + extra) throw LuaError("Index $v is out of range")
        return v - 1
    }

    private fun cpTable(p: Array<Vector3>) = LuaTable().also {
        it.set("Position", LuaTypes.wrap(p[0])); it.set("LeftTangent", LuaTypes.wrap(p[1])); it.set("RightTangent", LuaTypes.wrap(p[2]))
    }

    private fun cpFrom(v: LuaValue): Array<Vector3> {
        if (!v.istable()) throw LuaError("invalid argument (table expected)")
        val pos = v.get("Position").udOrNull<Vector3>() ?: Vector3.ZERO
        val l = v.get("LeftTangent").udOrNull<Vector3>() ?: Vector3.ZERO
        val r = v.get("RightTangent").udOrNull<Vector3>() ?: Vector3.ZERO
        return arrayOf(pos, l, r)
    }

    fun call(rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        if (inst.className == "Path2D") return call2(rt, inst, name, a)
        if (inst.className == "Path3D") return call3(rt, inst, name, a)
        return null
    }

    private fun call2(rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        val pts = points2.getOrPut(inst) { ArrayList() }
        val closed = inst["Closed"] == true
        fun curve() = Curve(segs2(pts, closed), dims2(pts))
        fun changed() = rt.fire(inst, "ControlPointChanged")
        fun cp(v: LuaValue) = v.udOrNull<Path2DControlPointV>() ?: throw LuaError("invalid argument (Path2DControlPoint expected)")
        when (name) {
            "GetControlPoints" -> return LuaTable().also { t -> pts.forEach { t.insert(0, LuaTypes.wrap(it)) } }
            "GetControlPoint" -> return LuaTypes.wrap(pts[idx(a, 2, pts.size)])
            "SetControlPoints" -> {
                val src = a.arg(2)
                pts.clear()
                for (i in 1..src.length()) pts.add(cp(src.get(i)))
                changed(); return LuaValue.NONE
            }
            "InsertControlPoint" -> { pts.add(idx(a, 2, pts.size, 1), cp(a.arg(3))); changed(); return LuaValue.NONE }
            "UpdateControlPoint" -> { pts[idx(a, 2, pts.size)] = cp(a.arg(3)); changed(); return LuaValue.NONE }
            "RemoveControlPoint" -> { pts.removeAt(idx(a, 2, pts.size)); changed(); return LuaValue.NONE }
            "GetMaxControlPoints" -> return LuaValue.valueOf(1000.0)
            "GetSegmentCount" -> return LuaValue.valueOf(segs2(pts, closed).size.toDouble())
            "GetLength" -> return LuaValue.valueOf(curve().total)
            "GetPositionOnCurve", "GetPositionOnCurveArcLength" -> {
                val c = curve()
                if (c.segs.isEmpty()) return LuaTypes.wrap(pts.firstOrNull()?.position ?: zero2)
                val (i, u) = if (name.endsWith("ArcLength")) c.locateArc(a.arg(2).checkdouble()) else c.locate(a.arg(2).checkdouble())
                return LuaTypes.wrap(toUDim2(bez(c.segs[i], u)))
            }
            "GetTangentOnCurve", "GetTangentOnCurveArcLength" -> {
                val c = curve()
                if (c.segs.isEmpty()) return LuaTypes.wrap(Vector2(0f, 0f))
                val (i, u) = if (name.endsWith("ArcLength")) c.locateArc(a.arg(2).checkdouble()) else c.locate(a.arg(2).checkdouble())
                val d = bezD(c.segs[i], u)
                val m = metric(d, c.dims)
                val x = if (m < 1e-9) 0.0 else d[c.dims[0]] / m
                val y = if (m < 1e-9) 0.0 else d[c.dims[1]] / m
                return LuaTypes.wrap(Vector2(x.toFloat(), y.toFloat()))
            }
            "GetBoundingRect" -> {
                val c = curve()
                val d = dims2(pts)
                var minX = Double.MAX_VALUE; var minY = Double.MAX_VALUE; var maxX = -Double.MAX_VALUE; var maxY = -Double.MAX_VALUE
                if (c.segs.isEmpty()) {
                    for (p in pts) { val f = flat(p.position); minX = minOf(minX, f[d[0]]); maxX = maxOf(maxX, f[d[0]]); minY = minOf(minY, f[d[1]]); maxY = maxOf(maxY, f[d[1]]) }
                } else for (s in c.segs) for (k in 0..STEPS) {
                    val v = bez(s, k.toDouble() / STEPS)
                    minX = minOf(minX, v[d[0]]); maxX = maxOf(maxX, v[d[0]]); minY = minOf(minY, v[d[1]]); maxY = maxOf(maxY, v[d[1]])
                }
                if (minX == Double.MAX_VALUE) return LuaTypes.wrap(Rect(0f, 0f, 0f, 0f))
                return LuaTypes.wrap(Rect(minX.toFloat(), minY.toFloat(), maxX.toFloat(), maxY.toFloat()))
            }
        }
        return null
    }

    private fun call3(rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        val pts = points3.getOrPut(inst) { ArrayList() }
        fun curve() = Curve(segs3(pts), intArrayOf(0, 1, 2))
        fun changed() = rt.fire(inst, "ControlPointChanged")
        when (name) {
            "GetControlPoints" -> return LuaTable().also { t -> pts.forEach { t.insert(0, cpTable(it)) } }
            "GetControlPoint" -> return cpTable(pts[idx(a, 2, pts.size)])
            "SetControlPoints" -> {
                val src = a.arg(2)
                pts.clear()
                for (i in 1..src.length()) pts.add(cpFrom(src.get(i)))
                changed(); return LuaValue.NONE
            }
            "InsertControlPoint" -> { pts.add(idx(a, 2, pts.size, 1), cpFrom(a.arg(3))); changed(); return LuaValue.NONE }
            "UpdateControlPoint" -> { pts[idx(a, 2, pts.size)] = cpFrom(a.arg(3)); changed(); return LuaValue.NONE }
            "RemoveControlPoint" -> { pts.removeAt(idx(a, 2, pts.size)); changed(); return LuaValue.NONE }
            "GetMaxControlPoints" -> return LuaValue.valueOf(1000.0)
            "GetSegmentCount" -> return LuaValue.valueOf(maxOf(pts.size - 1, 0).toDouble())
            "GetLength" -> return LuaValue.valueOf(curve().total)
            "GetPositionOnCurve", "GetPositionOnCurveArcLength" -> {
                val c = curve()
                if (c.segs.isEmpty()) return LuaTypes.wrap(pts.firstOrNull()?.get(0) ?: Vector3.ZERO)
                val (i, u) = if (name.endsWith("ArcLength")) c.locateArc(a.arg(2).checkdouble()) else c.locate(a.arg(2).checkdouble())
                val v = bez(c.segs[i], u)
                return LuaTypes.wrap(Vector3(v[0].toFloat(), v[1].toFloat(), v[2].toFloat()))
            }
            "GetTangentOnCurve", "GetTangentOnCurveArcLength" -> {
                val c = curve()
                if (c.segs.isEmpty()) return LuaTypes.wrap(Vector3.ZERO)
                val (i, u) = if (name.endsWith("ArcLength")) c.locateArc(a.arg(2).checkdouble()) else c.locate(a.arg(2).checkdouble())
                val d = bezD(c.segs[i], u)
                val m = metric(d, c.dims)
                return LuaTypes.wrap(if (m < 1e-9) Vector3.ZERO else Vector3((d[0] / m).toFloat(), (d[1] / m).toFloat(), (d[2] / m).toFloat()))
            }
        }
        return null
    }

    val methods = setOf("GetControlPoints", "GetControlPoint", "SetControlPoints", "InsertControlPoint", "UpdateControlPoint", "RemoveControlPoint",
        "GetMaxControlPoints", "GetSegmentCount", "GetLength", "GetPositionOnCurve", "GetPositionOnCurveArcLength", "GetTangentOnCurve",
        "GetTangentOnCurveArcLength", "GetBoundingRect")
}
