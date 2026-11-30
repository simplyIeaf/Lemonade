package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.CFrame
import com.leaf.lemonade.model.Instance
import com.leaf.lemonade.model.Vector2
import com.leaf.lemonade.model.Vector3
import java.util.IdentityHashMap
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

object StepApi {
    private fun decay(omega: Float, dt: Float): Float {
        val x = omega * dt
        return 1f / (((x * 0.235f + 0.48f) * x + 1f) * x + 1f)
    }

    private fun scalar(cur: Float, target: Float, vel: Float, smooth: Float, maxSpeed: Float, dt: Float): Pair<Float, Float> {
        val omega = 2f / smooth
        val maxChange = smooth * maxSpeed
        val change = (cur - target).coerceIn(-maxChange, maxChange)
        val temp = (change * omega + vel) * dt
        val e = decay(omega, dt)
        val out = (temp + change) * e + (cur - change)
        val nv = (vel - temp * omega) * e
        if ((out - target) * (target - cur) > 0f) return target to 0f
        return out to nv
    }

    private fun vec(cur: FloatArray, target: FloatArray, vel: FloatArray, smooth: Float, maxSpeed: Float, dt: Float): Pair<FloatArray, FloatArray> {
        val omega = 2f / smooth
        val maxChange = smooth * maxSpeed
        var ch = floatArrayOf(cur[0] - target[0], cur[1] - target[1], cur[2] - target[2])
        val len2 = ch[0] * ch[0] + ch[1] * ch[1] + ch[2] * ch[2]
        if (maxChange * maxChange < len2) {
            val k = maxChange / sqrt(len2)
            ch = floatArrayOf(ch[0] * k, ch[1] * k, ch[2] * k)
        }
        val e = decay(omega, dt)
        val out = FloatArray(3)
        val nv = FloatArray(3)
        for (i in 0..2) {
            val temp = (ch[i] * omega + vel[i]) * dt
            out[i] = (temp + ch[i]) * e + (cur[i] - ch[i])
            nv[i] = (vel[i] - temp * omega) * e
        }
        val over = (out[0] - target[0]) * (target[0] - cur[0]) + (target[1] - cur[1]) * (out[1] - target[1]) + (out[2] - target[2]) * (target[2] - cur[2])
        if (over > 0f) return floatArrayOf(target[0], target[1], target[2]) to floatArrayOf(0f, 0f, 0f)
        return out to nv
    }

    private fun qmul(a: FloatArray, b: FloatArray) = floatArrayOf(
        a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
        a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
        a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
        a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
    )

    private fun qlog(q0: FloatArray): FloatArray {
        val q = if (q0[3] < 0f) floatArrayOf(-q0[0], -q0[1], -q0[2], -q0[3]) else q0
        val s = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2])
        if (s < 1e-12f) return floatArrayOf(2 * q[0], 2 * q[1], 2 * q[2])
        val k = 2f * atan2(s, q[3].coerceIn(-1f, 1f)) / s
        return floatArrayOf(q[0] * k, q[1] * k, q[2] * k)
    }

    private fun qexp(v: FloatArray): FloatArray {
        val a = sqrt(v[0] * v[0] + v[1] * v[1] + v[2] * v[2])
        if (a < 1e-12f) return floatArrayOf(v[0] * 0.5f, v[1] * 0.5f, v[2] * 0.5f, 1f)
        val k = sin(a / 2f) / a
        return floatArrayOf(v[0] * k, v[1] * k, v[2] * k, cos(a / 2f))
    }

    private fun typeName(v: LuaValue) = LuaTypes.typeOf(v)

    private fun check(v: LuaValue, ty: String) {
        if (typeName(v) != ty) {
            val from = if (v.isnumber()) "double" else if (v.isnil()) "nil" else typeName(v)
            throw LuaError("Unable to cast $from to ${if (ty == "number") "float" else ty}")
        }
    }

    fun smoothDamp(rt: LuaRuntime, a: Varargs): Varargs {
        val cur = a.arg(2)
        val target = a.arg(3)
        val vel = a.arg(4)
        val ty = typeName(cur)
        if (ty != "number" && ty != "Vector2" && ty != "Vector3" && ty != "CFrame") {
            throw LuaError("Unsupported type ($ty) for argument #1 in TweenService.SmoothDamp. SmoothDamp supports number, Vector2, Vector3, and CFrame.")
        }
        check(target, ty)
        check(vel, ty)
        if (!a.arg(5).isnumber()) throw LuaError("Argument 4 missing or nil")
        val smooth = a.arg(5).todouble().toFloat()
        val maxSpeed = if (a.arg(6).isnil()) Float.POSITIVE_INFINITY else a.arg(6).checkdouble().toFloat()
        val dt = if (a.arg(7).isnil()) rt.frameDt.toFloat() else a.arg(7).checkdouble().toFloat()
        if (smooth < 1e-4f) {
            val zero = when (ty) {
                "number" -> LuaValue.valueOf(0.0)
                "Vector2" -> LuaTypes.wrap(Vector2(0f, 0f))
                "Vector3" -> LuaTypes.wrap(Vector3.ZERO)
                else -> LuaTypes.wrap(CFrame.IDENTITY)
            }
            return LuaValue.varargsOf(target, zero)
        }
        if (dt < 1e-5f) return LuaValue.varargsOf(cur, vel)
        when (ty) {
            "number" -> {
                val (o, v) = scalar(cur.todouble().toFloat(), target.todouble().toFloat(), vel.todouble().toFloat(), smooth, maxSpeed, dt)
                return LuaValue.varargsOf(LuaValue.valueOf(o.toDouble()), LuaValue.valueOf(v.toDouble()))
            }
            "Vector2" -> {
                val c = cur.ud<Vector2>("Vector2"); val t = target.ud<Vector2>("Vector2"); val v = vel.ud<Vector2>("Vector2")
                val (o, nv) = vec(floatArrayOf(c.x, c.y, 0f), floatArrayOf(t.x, t.y, 0f), floatArrayOf(v.x, v.y, 0f), smooth, maxSpeed, dt)
                return LuaValue.varargsOf(LuaTypes.wrap(Vector2(o[0], o[1])), LuaTypes.wrap(Vector2(nv[0], nv[1])))
            }
            "Vector3" -> {
                val c = cur.ud<Vector3>("Vector3"); val t = target.ud<Vector3>("Vector3"); val v = vel.ud<Vector3>("Vector3")
                val (o, nv) = vec(floatArrayOf(c.x, c.y, c.z), floatArrayOf(t.x, t.y, t.z), floatArrayOf(v.x, v.y, v.z), smooth, maxSpeed, dt)
                return LuaValue.varargsOf(LuaTypes.wrap(Vector3(o[0], o[1], o[2])), LuaTypes.wrap(Vector3(nv[0], nv[1], nv[2])))
            }
        }
        val c = cur.ud<CFrame>("CFrame"); val t = target.ud<CFrame>("CFrame"); val v = vel.ud<CFrame>("CFrame")
        val tq = t.toQuaternion()
        val cq = c.toQuaternion()
        val rel = qmul(cq, floatArrayOf(-tq[0], -tq[1], -tq[2], tq[3]))
        val (rv, av) = vec(qlog(rel), floatArrayOf(0f, 0f, 0f), floatArrayOf(v.x, v.y, v.z), smooth, maxSpeed, dt)
        val q = qmul(qexp(rv), tq)
        val n = sqrt(q[0] * q[0] + q[1] * q[1] + q[2] * q[2] + q[3] * q[3])
        val (po, pv) = vec(floatArrayOf(c.x, c.y, c.z), floatArrayOf(t.x, t.y, t.z), floatArrayOf(v.r00, v.r01, v.r02), smooth, maxSpeed, dt)
        val out = CFrame.fromQuaternion(Vector3(po[0], po[1], po[2]), q[0] / n, q[1] / n, q[2] / n, q[3] / n)
        val nvel = CFrame(pv[0], pv[1], pv[2], av[0], av[1], av[2], v.r10, v.r11, v.r12, v.r20, v.r21, v.r22)
        return LuaValue.varargsOf(LuaTypes.wrap(out), LuaTypes.wrap(nvel))
    }

    private class Bind(val fn: LuaValue, val hz: Int, val priority: Int, val seq: Int, val conn: Connection) {
        var acc = 1.0 / hz
    }

    private class RtState {
        val anim = ArrayList<Bind>()
        val sim = ArrayList<Bind>()
        var seq = 0
        var hooked = false
    }

    private val states = IdentityHashMap<LuaRuntime, RtState>()
    private val hz = mapOf(0 to 60, 1 to 30, 2 to 15, 3 to 10, 4 to 5, 5 to 1)

    private fun run(rt: LuaRuntime, list: ArrayList<Bind>, dt: Double) {
        for (b in list.toList()) {
            if (!b.conn.connected) { list.remove(b); continue }
            b.acc += dt
            val period = 1.0 / b.hz
            if (b.acc + 1e-6 >= period) {
                b.acc = min(b.acc - period, period)
                rt.spawn(b.fn, LuaValue.varargsOf(LuaValue.valueOf(period)))
            }
        }
    }

    fun bind(rt: LuaRuntime, inst: Instance, name: String, a: Varargs): LuaValue {
        val fn = a.arg(2)
        if (!fn.isfunction()) {
            val from = if (fn.isnil()) "nil" else if (fn.isnumber()) "double" else typeName(fn)
            throw LuaError("Unable to cast $from to Function")
        }
        var rate = 30
        val freq = a.arg(3)
        if (!freq.isnil()) {
            val v: Int = when {
                freq.touserdata() is EnumItemV -> {
                    val e = freq.touserdata() as EnumItemV
                    if (e.type != "StepFrequency") throw LuaError("Unable to cast EnumItem to StepFrequency")
                    e.value
                }
                freq.isnumber() -> freq.toint()
                freq.isstring() -> enumValue("StepFrequency", freq.tojstring()) ?: throw LuaError("Unable to cast string \"${freq.tojstring()}\" to StepFrequency")
                else -> throw LuaError("Unable to cast ${typeName(freq)} to StepFrequency")
            }
            rate = hz[v] ?: throw LuaError("Unable to cast double to StepFrequency")
        }
        var priority = 2000
        val pr = a.arg(4)
        if (!pr.isnil()) {
            if (!pr.isnumber()) throw LuaError("Unable to cast ${typeName(pr)} to int")
            priority = Math.floor(pr.todouble()).toInt()
        }
        val st = states.getOrPut(rt) { RtState() }
        if (!st.hooked) {
            st.hooked = true
            rt.connect(inst, "PreAnimation", object : com.leaf.lemonade.luau.OneArgFunction() {
                override fun call(a: LuaValue): LuaValue { run(rt, st.anim, a.todouble().takeIf { it > 0.0 } ?: rt.frameDt); return LuaValue.NONE }
            }, false)
            rt.connect(inst, "PreSimulation", object : com.leaf.lemonade.luau.OneArgFunction() {
                override fun call(a: LuaValue): LuaValue { run(rt, st.sim, a.todouble().takeIf { it > 0.0 } ?: rt.frameDt); return LuaValue.NONE }
            }, false)
        }
        st.seq += 1
        val conn = rt.connect(Any(), "__bind" + st.seq, fnv { LuaValue.NONE }, false)
        val b = Bind(fn, rate, priority, st.seq, conn)
        val list = if (name == "BindToAnimation") st.anim else st.sim
        list.add(b)
        list.sortWith(compareBy<Bind>({ it.priority }, { it.seq }))
        return rt.api.connectionValue(conn)
    }

    private fun enumValue(type: String, item: String): Int? = com.leaf.lemonade.model.Enums.types[type]?.get(item)
}
