package com.leaf.lemonade.engine

import com.leaf.lemonade.core.Studio
import com.leaf.lemonade.model.*
import java.util.IdentityHashMap
import kotlin.math.max
import kotlin.math.sqrt

class Streaming(private val play: PlaySession, private val studio: Studio, private val dm: DataModel) {
    private class Unit(val parts: List<Instance>, val persistent: Boolean, val dynamic: Boolean) {
        val cx = FloatArray(parts.size)
        val cy = FloatArray(parts.size)
        val cz = FloatArray(parts.size)
        val cr = FloatArray(parts.size)
        var loaded = true
        var dist = 0f
    }

    private val unitOf = IdentityHashMap<Instance, Unit>()
    private val units = ArrayList<Unit>()
    private var rebuild = true
    private var acc = 0f
    private var started = false
    private var wasActive = false
    private val temporary = ArrayList<Triple<Float, Float, Float>>()
    private val temporaryUntil = ArrayList<Double>()
    private val extraFoci = ArrayList<Instance>()
    private var clock = 0.0
    var persistentLoadedFired = false

    val enabled: Boolean get() = dm.workspace["StreamingEnabled"] == true
    val active: Boolean get() = enabled && started

    fun markTreeChanged() { rebuild = true }

    fun addFocus(part: Instance) { if (part !in extraFoci) extraFoci.add(part) }
    fun removeFocus(part: Instance) { extraFoci.remove(part) }

    fun streamAround(x: Float, y: Float, z: Float, seconds: Double = 5.0) {
        temporary.add(Triple(x, y, z)); temporaryUntil.add(clock + seconds)
        acc = 10f
    }

    fun isLoaded(inst: Instance): Boolean {
        if (!active) return true
        var p: Instance? = inst
        while (p != null && p !== dm) {
            val u = unitOf[p]
            if (u != null) return u.loaded
            if (p.isA("BasePart")) return true
            p = p.parent
        }
        return true
    }

    private fun num(name: String, def: Float): Float = (dm.workspace[name] as? Number)?.toFloat() ?: def

    private fun enumValue(inst: Instance, name: String): Int = (inst[name] as? EnumValue)?.value ?: 0

    private fun isMemoryLow(): Boolean {
        val rt = Runtime.getRuntime()
        return (rt.totalMemory() - rt.freeMemory()).toDouble() / rt.maxMemory().toDouble() > 0.65
    }

    private fun modeOf(model: Instance, legacy: Boolean): Int {
        val m = enumValue(model, "ModelStreamingMode")
        return if (m == 0) (if (legacy) 1 else 4) else m
    }

    private fun buildUnits() {
        rebuild = false
        val prev = IdentityHashMap<Instance, Boolean>()
        for ((k, u) in unitOf) prev[k] = u.loaded
        unitOf.clear(); units.clear()
        val ws = dm.workspace
        val legacy = enumValue(ws, "ModelStreamingBehavior") != 2
        val character = play.character
        val groups = LinkedHashMap<Instance, ArrayList<Instance>>()
        val single = ArrayList<Instance>()
        val persistentRoots = java.util.Collections.newSetFromMap(IdentityHashMap<Instance, Boolean>())
        for (d in ws.descendants()) {
            if (!d.isA("BasePart") || d.className == "Terrain") continue
            if (character != null && d.isDescendantOf(character)) continue
            if (generateSequence(d.parent) { it.parent }.any { it.isA("PartOperation") }) continue
            val chain = ArrayList<Instance>()
            var p = d.parent
            while (p != null && p !== ws) { if (p.isA("Model")) chain.add(p); p = p.parent }
            var root: Instance? = null
            for (m in chain.asReversed()) {
                val mode = modeOf(m, legacy)
                if (mode != 4) { root = m; if (mode == 2 || mode == 3) persistentRoots.add(m); break }
            }
            if (root == null) single.add(d) else groups.getOrPut(root) { ArrayList() }.add(d)
        }
        fun add(parts: List<Instance>, persistent: Boolean) {
            val dynamic = parts.any { it["Anchored"] != true }
            val u = Unit(parts, persistent, dynamic)
            u.loaded = prev[parts[0]] ?: false
            for ((i, p) in parts.withIndex()) {
                val cf = PartData.cframe(p); val s = PartData.size(p)
                u.cx[i] = cf.x; u.cy[i] = cf.y; u.cz[i] = cf.z
                u.cr[i] = 0.5f * sqrt(s.x * s.x + s.y * s.y + s.z * s.z)
                unitOf[p] = u
            }
            units.add(u)
        }
        for (p in single) add(listOf(p), false)
        for ((root, parts) in groups) add(parts, root in persistentRoots)
    }

    private fun foci(): List<FloatArray> {
        val out = ArrayList<FloatArray>()
        val player = play.player
        val focus = player?.get("ReplicationFocus") as? Instance
        val base = focus ?: play.character?.let { c ->
            (c["PrimaryPart"] as? Instance) ?: c.findFirstChild("HumanoidRootPart")
        }
        if (base != null && base.isA("BasePart")) { val cf = PartData.cframe(base); out.add(floatArrayOf(cf.x, cf.y, cf.z)) }
        for (f in extraFoci) if (f.parent != null && f.isA("BasePart")) { val cf = PartData.cframe(f); out.add(floatArrayOf(cf.x, cf.y, cf.z)) }
        for (t in temporary) out.add(floatArrayOf(t.first, t.second, t.third))
        if (out.isEmpty()) {
            val cam = dm.workspace["CurrentCamera"] as? Instance
            val cf = cam?.get("CFrame") as? CFrame
            if (cf != null) out.add(floatArrayOf(cf.x, cf.y, cf.z))
        }
        return out
    }

    fun update(dt: Float, time: Double, force: Boolean = false) {
        clock = time
        if (!enabled) {
            if (wasActive) {
                wasActive = false; started = false
                for (u in units) u.loaded = true
                invalidate()
            }
            return
        }
        acc += dt
        if (!force && started && acc < 0.5f) return
        acc = 0f
        var i = 0
        while (i < temporary.size) { if (temporaryUntil[i] < time) { temporary.removeAt(i); temporaryUntil.removeAt(i) } else i++ }
        if (rebuild || !started) buildUnits()
        val fs = foci()
        if (fs.isEmpty()) return
        val minR = max(0f, num("StreamingMinRadius", 64f))
        val target = max(minR, num("StreamingTargetRadius", 1024f))
        val opportunistic = enumValue(dm.workspace, "StreamOutBehavior") == 2
        var changed = false
        val outCandidates = ArrayList<Unit>()
        for (u in units) {
            if (u.persistent || u.dynamic) { if (!u.loaded) { u.loaded = true; changed = true }; continue }
            var best = Float.MAX_VALUE
            for (f in fs) for (k in u.parts.indices) {
                val dx = u.cx[k] - f[0]; val dy = u.cy[k] - f[1]; val dz = u.cz[k] - f[2]
                val d = sqrt(dx * dx + dy * dy + dz * dz) - u.cr[k]
                if (d < best) best = d
            }
            u.dist = best
            if (best <= target) { if (!u.loaded) { u.loaded = true; changed = true } }
            else if (u.loaded && best > target * 1.1f + 16f) outCandidates.add(u)
        }
        if (outCandidates.isNotEmpty() && (opportunistic || isMemoryLow())) {
            outCandidates.sortByDescending { it.dist }
            val n = if (opportunistic) outCandidates.size else max(1, outCandidates.size / 4)
            for (k in 0 until n) { outCandidates[k].loaded = false; changed = true }
        }
        started = true
        wasActive = true
        if (changed) invalidate()
    }

    private fun invalidate() { studio.invalidateParts(); play.physicsRebuild() }
}
