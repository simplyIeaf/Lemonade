package com.leaf.lemonade.render

import com.leaf.lemonade.core.OutputLog
import com.leaf.lemonade.net.AssetFetcher
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * A decoded Roblox mesh: interleaved triangles of position(3) + normal(3) + uv(2), plus its
 * bounding box (in mesh units). UV v follows Roblox (0 = top of the texture).
 */
class MeshData(val verts: FloatArray, val min: FloatArray, val max: FloatArray, val colors: FloatArray? = null) {
    val triangles get() = verts.size / 24
    fun size(i: Int) = max[i] - min[i]
    fun center(i: Int) = (max[i] + min[i]) / 2f
}

object RbxMesh {
    class UnsupportedMesh(msg: String) : Exception(msg)

    private class Vtx(val n: Int) {
        val pos = FloatArray(n * 3)
        val nrm = FloatArray(n * 3)
        val uv = FloatArray(n * 2)
        val col = ByteArray(n * 4) { -1 }
    }

    private fun u8(b: ByteArray, o: Int) = b[o].toInt() and 0xFF
    private fun u16(b: ByteArray, o: Int) = u8(b, o) or (u8(b, o + 1) shl 8)
    private fun i32(b: ByteArray, o: Int) = u8(b, o) or (u8(b, o + 1) shl 8) or (u8(b, o + 2) shl 16) or (u8(b, o + 3) shl 24)
    private fun f32(b: ByteArray, o: Int) = java.lang.Float.intBitsToFloat(i32(b, o))

    private class Rd(val b: ByteArray, var pos: Int = 0) {
        fun need(n: Int) { if (n < 0 || pos + n > b.size) throw UnsupportedMesh("mesh: truncated header") }
        fun u8(): Int { need(1); return b[pos++].toInt() and 0xFF }
        fun u16(): Int { need(2); val v = RbxMesh.u16(b, pos); pos += 2; return v }
        fun u32(): Long { need(4); val v = RbxMesh.i32(b, pos).toLong() and 0xFFFFFFFFL; pos += 4; return v }
        fun take(n: Int): Int { need(n); val p = pos; pos += n; return p }
    }

    private fun checkHeader(declared: Int, min: Int, bodyLen: Int) {
        if (declared < min) throw UnsupportedMesh("mesh: header size $declared smaller than required $min")
        if (declared > bodyLen) throw UnsupportedMesh("mesh: truncated header")
    }

    private fun spanEnd(b: ByteArray, off: Int, count: Long, stride: Int, what: String): Int {
        val end = off.toLong() + count * stride
        if (count < 0 || end > b.size) throw UnsupportedMesh("mesh: truncated $what ($count x $stride bytes at offset $off)")
        return end.toInt()
    }

    fun parse(bytes: ByteArray): MeshData = parseImpl(bytes)

    private fun parseImpl(bytes: ByteArray): MeshData {
        if (bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()) {
            val out = java.io.ByteArrayOutputStream()
            java.util.zip.GZIPInputStream(java.io.ByteArrayInputStream(bytes)).use { zin ->
                val buf = ByteArray(65536)
                var total = 0
                while (total < 64 * 1024 * 1024) {
                    val n = zin.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    total += n
                }
            }
            return parseImpl(out.toByteArray())
        }
        val head = String(bytes, 0, minOf(bytes.size, 8), Charsets.ISO_8859_1)
        if (!head.startsWith("version ")) throw UnsupportedMesh("not a mesh file")
        val nl = bytes.indexOf('\n'.code.toByte())
        if (nl < 0) throw UnsupportedMesh("mesh: missing newline after version header")
        val version = String(bytes, 8, nl - 8, Charsets.ISO_8859_1).trim()
        val body = bytes.copyOfRange(nl + 1, bytes.size)
        return when (version) {
            "1.00" -> parseV1(body, 0.5f)
            "1.01" -> parseV1(body, 1f)
            "2.00" -> parseV2(body)
            "3.00", "3.01" -> parseV3(body)
            "4.00", "4.01" -> parseV4(body, 24)
            "5.00" -> parseV4(body, 32)
            "6.00", "7.00" -> parseChunked(body)
            else -> throw UnsupportedMesh("mesh: unsupported version \"$version\"")
        }
    }

    private class Builder(tris: Int) {
        var pos = FloatArray(minOf(tris * 9, 1 shl 20))
        var nrm = FloatArray(pos.size)
        var uv = FloatArray(minOf(tris * 6, 1 shl 20))
        var col = FloatArray(0)
        var colN = 0
        var n = 0

        private fun grow() {
            if ((n + 3) * 3 > pos.size) {
                val sz = maxOf(pos.size * 2, 9 * 64)
                pos = pos.copyOf(sz); nrm = nrm.copyOf(sz); uv = uv.copyOf(sz / 3 * 2)
            }
        }

        fun push(p: FloatArray, nn: FloatArray?, t: FloatArray) {
            grow()
            var fx = (p[4] - p[1]) * (p[8] - p[2]) - (p[5] - p[2]) * (p[7] - p[1])
            var fy = (p[5] - p[2]) * (p[6] - p[0]) - (p[3] - p[0]) * (p[8] - p[2])
            var fz = (p[3] - p[0]) * (p[7] - p[1]) - (p[4] - p[1]) * (p[6] - p[0])
            val fl = Math.sqrt((fx * fx + fy * fy + fz * fz).toDouble()).toFloat()
            if (fl.isFinite() && fl > 0f && 1f / fl > 0f && (1f / fl).isFinite()) { fx /= fl; fy /= fl; fz /= fl } else { fx = 0f; fy = 1f; fz = 0f }
            for (k in 0 until 3) {
                val o = (n + k) * 3
                pos[o] = p[k * 3]; pos[o + 1] = p[k * 3 + 1]; pos[o + 2] = p[k * 3 + 2]
                var x = fx; var y = fy; var z = fz
                if (nn != null) {
                    val nx = nn[k * 3]; val ny = nn[k * 3 + 1]; val nz = nn[k * 3 + 2]
                    val l = Math.sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
                    if (l.isFinite() && l > 0f && (1f / l).isFinite()) { x = nx / l; y = ny / l; z = nz / l }
                }
                nrm[o] = x; nrm[o + 1] = y; nrm[o + 2] = z
                uv[(n + k) * 2] = t[k * 2]; uv[(n + k) * 2 + 1] = t[k * 2 + 1]
            }
            n += 3
        }

        fun colors(c: FloatArray) {
            if (col.size < (colN + 12)) col = col.copyOf(maxOf(col.size * 2, colN + 12, 4096))
            System.arraycopy(c, 0, col, colN, 12)
            colN += 12
        }

        fun finish(): MeshData {
            val out = FloatArray(n * 8)
            val mn = floatArrayOf(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
            val mx = floatArrayOf(Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY, Float.NEGATIVE_INFINITY)
            for (i in 0 until n) {
                val o = i * 8
                out[o] = pos[i * 3]; out[o + 1] = pos[i * 3 + 1]; out[o + 2] = pos[i * 3 + 2]
                out[o + 3] = nrm[i * 3]; out[o + 4] = nrm[i * 3 + 1]; out[o + 5] = nrm[i * 3 + 2]
                out[o + 6] = uv[i * 2]; out[o + 7] = uv[i * 2 + 1]
                if (pos[i * 3].isFinite() && pos[i * 3 + 1].isFinite() && pos[i * 3 + 2].isFinite()) {
                    for (c in 0 until 3) { val v = pos[i * 3 + c]; if (v < mn[c]) mn[c] = v; if (v > mx[c]) mx[c] = v }
                }
            }
            if (!(mn[0].isFinite() && mn[1].isFinite() && mn[2].isFinite() && mx[0].isFinite() && mx[1].isFinite() && mx[2].isFinite())) { mn.fill(0f); mx.fill(0f) }
            var colors: FloatArray? = null
            if (colN == n * 4 && colN > 0) {
                var any = false
                for (i in 0 until colN) if (col[i] != 1f) { any = true; break }
                if (any) colors = col.copyOf(colN)
            }
            return MeshData(out, mn, mx, colors)
        }
    }

    private fun parseV1(body: ByteArray, scale: Float): MeshData {
        val text = String(body, Charsets.UTF_8)
        val nl = text.indexOf('\n')
        val countLine = if (nl < 0) text else text.substring(0, nl)
        val rest = if (nl < 0) "" else text.substring(nl + 1)
        val faceCount = countLine.trim().toIntOrNull() ?: throw UnsupportedMesh("mesh v1: bad face count \"${countLine.trim()}\"")
        val needed = faceCount.toLong() * 9
        val groups = ArrayList<FloatArray>()
        var at = 0
        while (groups.size < needed) {
            val s = rest.indexOf('[', at)
            if (s < 0) break
            val e = rest.indexOf(']', s + 1)
            if (e < 0) throw UnsupportedMesh("mesh v1: unterminated '['")
            val parts = rest.substring(s + 1, e).split(',')
            groups.add(FloatArray(parts.size) { parts[it].trim().toFloatOrNull() ?: throw UnsupportedMesh("mesh v1: bad number in [${rest.substring(s + 1, e)}]") })
            at = e + 1
        }
        if (groups.size < needed) throw UnsupportedMesh("mesh v1: truncated, expected $needed vector groups, found ${groups.size}")
        val b = Builder(faceCount)
        val p = FloatArray(9); val nn = FloatArray(9); val t = FloatArray(6)
        for (f in 0 until faceCount) {
            for (k in 0 until 3) {
                val gp = groups[f * 9 + k * 3]; val gn = groups[f * 9 + k * 3 + 1]; val gt = groups[f * 9 + k * 3 + 2]
                if (gp.size < 3 || gn.size < 3 || gt.size < 3) throw UnsupportedMesh("mesh v1: vector with fewer than 3 components")
                for (c in 0 until 3) { p[k * 3 + c] = gp[c] * scale; nn[k * 3 + c] = gn[c] }
                t[k * 2] = gt[0]; t[k * 2 + 1] = 1f - gt[1]
            }
            b.push(p, nn, t)
        }
        return b.finish()
    }

    private fun readVertices(b: ByteArray, off: Int, count: Long, stride: Int): Pair<Vtx, Int> {
        if (stride < 24) throw UnsupportedMesh("mesh: vertex size $stride too small (need >= 24)")
        val end = spanEnd(b, off, count, stride, "vertices")
        val v = Vtx(count.toInt())
        for (i in 0 until count.toInt()) {
            val o = off + i * stride
            v.pos[i * 3] = f32(b, o); v.pos[i * 3 + 1] = f32(b, o + 4); v.pos[i * 3 + 2] = f32(b, o + 8)
            v.nrm[i * 3] = f32(b, o + 12); v.nrm[i * 3 + 1] = f32(b, o + 16); v.nrm[i * 3 + 2] = f32(b, o + 20)
            if (stride >= 32) { v.uv[i * 2] = f32(b, o + 24); v.uv[i * 2 + 1] = f32(b, o + 28) }
            if (stride >= 40) for (k in 0 until 4) v.col[i * 4 + k] = b[o + 36 + k]
        }
        return v to end
    }

    private fun readFaces(b: ByteArray, off: Int, count: Long, stride: Int): Pair<IntArray, Int> {
        if (stride < 12) throw UnsupportedMesh("mesh: face size $stride too small (need >= 12)")
        val end = spanEnd(b, off, count, stride, "faces")
        val f = IntArray(count.toInt() * 3)
        for (i in 0 until count.toInt()) {
            val o = off + i * stride
            f[i * 3] = i32(b, o); f[i * 3 + 1] = i32(b, o + 4); f[i * 3 + 2] = i32(b, o + 8)
        }
        return f to end
    }

    private fun readLods(b: ByteArray, off: Int, count: Int, stride: Int): LongArray {
        if (count == 0) return LongArray(0)
        if (stride < 4) throw UnsupportedMesh("mesh: LOD entry size $stride too small (need >= 4)")
        spanEnd(b, off, count.toLong(), stride, "LOD offsets")
        return LongArray(count) { i -> i32(b, off + i * stride).toLong() and 0xFFFFFFFFL }
    }

    private fun buildLod0(v: Vtx, faces: IntArray, lods: LongArray): MeshData {
        val nf = faces.size / 3
        var start = 0; var end = nf
        if (lods.size >= 2) {
            val a = minOf(lods[0], nf.toLong()).toInt(); val c = minOf(lods[1], nf.toLong()).toInt()
            if (a < c) { start = a; end = c }
        }
        return buildIndexed(v, faces, start, end)
    }

    private fun buildIndexed(v: Vtx, faces: IntArray, f0: Int, f1: Int): MeshData {
        val b = Builder(f1 - f0)
        val p = FloatArray(9); val nn = FloatArray(9); val t = FloatArray(6); val c = FloatArray(12)
        for (f in f0 until f1) {
            for (k in 0 until 3) {
                val i = faces[f * 3 + k]
                if (i < 0 || i >= v.n) throw UnsupportedMesh("mesh: face index ${i.toLong() and 0xFFFFFFFFL} out of range (${v.n} vertices)")
                for (q in 0 until 3) { p[k * 3 + q] = v.pos[i * 3 + q]; nn[k * 3 + q] = v.nrm[i * 3 + q] }
                t[k * 2] = v.uv[i * 2]; t[k * 2 + 1] = v.uv[i * 2 + 1]
                for (q in 0 until 4) c[k * 4 + q] = (v.col[i * 4 + q].toInt() and 0xFF) / 255f
            }
            b.push(p, nn, t)
            b.colors(c)
        }
        return b.finish()
    }

    private fun parseV2(b: ByteArray): MeshData {
        val r = Rd(b)
        val hs = r.u16(); val vs = r.u8(); val fs = r.u8()
        val nv = r.u32(); val nf = r.u32()
        checkHeader(hs, 12, b.size)
        val (v, off) = readVertices(b, hs, nv, vs)
        val (f, _) = readFaces(b, off, nf, fs)
        return buildIndexed(v, f, 0, f.size / 3)
    }

    private fun parseV3(b: ByteArray): MeshData {
        val r = Rd(b)
        val hs = r.u16(); val vs = r.u8(); val fs = r.u8()
        val ls = r.u16(); val nl = r.u16()
        val nv = r.u32(); val nf = r.u32()
        checkHeader(hs, 16, b.size)
        val (v, o1) = readVertices(b, hs, nv, vs)
        val (f, o2) = readFaces(b, o1, nf, fs)
        val lods = readLods(b, o2, nl, ls)
        return buildLod0(v, f, lods)
    }

    private fun parseV4(b: ByteArray, minHeader: Int): MeshData {
        val r = Rd(b)
        val hs = r.u16(); r.u16()
        val nv = r.u32(); val nf = r.u32()
        val nl = r.u16(); val nb = r.u16()
        checkHeader(hs, minHeader, b.size)
        var (v, off) = readVertices(b, hs, nv, 40)
        if (nb > 0) off = spanEnd(b, off, nv, 8, "skinning data")
        val (f, o2) = readFaces(b, off, nf, 12)
        val lods = readLods(b, o2, nl, 4)
        return buildLod0(v, f, lods)
    }

    private fun parseChunked(b: ByteArray): MeshData {
        val r = Rd(b)
        var core: Pair<Vtx, IntArray>? = null
        var lods = LongArray(0)
        while (r.pos < b.size) {
            val h = try { r.take(16) } catch (e: UnsupportedMesh) { throw UnsupportedMesh("mesh: truncated chunk header") }
            val kind = String(b, h, 8, Charsets.ISO_8859_1).trimEnd('\u0000')
            val version = i32(b, h + 8)
            val size = i32(b, h + 12).toLong() and 0xFFFFFFFFL
            if (size > b.size - r.pos) throw UnsupportedMesh("mesh: truncated $kind chunk ($size bytes declared)")
            val dataAt = r.pos
            r.pos += size.toInt()
            val data = b.copyOfRange(dataAt, dataAt + size.toInt())
            when {
                kind == "COREMESH" -> when (version) {
                    1 -> {
                        if (core != null) throw UnsupportedMesh("mesh: duplicate COREMESH chunk")
                        val c = Rd(data)
                        val nv = c.u32()
                        val (v, off) = readVertices(data, c.pos, nv, 40)
                        val c2 = Rd(data, off)
                        val nf = try { c2.u32() } catch (e: UnsupportedMesh) { throw UnsupportedMesh("mesh: truncated COREMESH face count") }
                        val (f, _) = readFaces(data, c2.pos, nf, 12)
                        core = v to f
                    }
                    2 -> {
                        if (core != null) throw UnsupportedMesh("mesh: duplicate COREMESH chunk")
                        core = decodeDraco(data)
                    }
                    else -> throw UnsupportedMesh("mesh: unsupported COREMESH chunk version $version")
                }
                kind == "LODS" && version == 1 -> {
                    val c = Rd(data)
                    c.u16(); c.u8()
                    val n = c.u32().toInt()
                    lods = readLods(data, c.pos, n, 4)
                }
            }
        }
        val (v, f) = core ?: throw UnsupportedMesh("mesh: no COREMESH chunk")
        return buildLod0(v, f, lods)
    }

    private fun decodeDraco(data: ByteArray): Pair<Vtx, IntArray> {
        if (data.size < 4) throw UnsupportedMesh("mesh: truncated Draco length (COREMESH chunk too small to hold the compressed mesh data size)")
        val len = i32(data, 0).toLong() and 0xFFFFFFFFL
        if (4 + len > data.size) throw UnsupportedMesh("mesh: truncated Draco data (Compressed mesh data size exceeds COREMESH chunk size)")
        val m = try { Draco.decode(data, 4, len.toInt()) } catch (e: Draco.DracoException) { throw UnsupportedMesh("mesh: Draco decode failed: ${e.message}") }
        val n = m.numPoints
        fun att(id: Long, comps: Int) = m.attributes.firstOrNull { it.uniqueId == id }?.takeIf { it.components == comps }
        val pa = att(0, 3); val na = att(1, 3); val ua = att(2, 2); val ca = att(4, 4)
        if (pa == null || na == null || ua == null || ca == null) throw UnsupportedMesh("mesh: Decoded Draco mesh is missing or has malformed attributes")
        val v = Vtx(n)
        for (i in 0 until n) {
            for (c in 0 until 3) { v.pos[i * 3 + c] = pa.values[i * 3 + c]; v.nrm[i * 3 + c] = na.values[i * 3 + c] }
            v.uv[i * 2] = ua.values[i * 2]; v.uv[i * 2 + 1] = ua.values[i * 2 + 1]
            for (k in 0 until 4) v.col[i * 4 + k] = ca.values[i * 4 + k].toInt().toByte()
        }
        for (x in m.faces) if (x < 0 || x >= n) throw UnsupportedMesh("mesh: Decoded Draco attribute value out of range")
        return v to m.faces
    }
}

/** Downloads and decodes meshes in the background; [get] never blocks. */
object MeshLoader {
    private val ready = ConcurrentHashMap<Long, MeshData>()
    private val bad = ConcurrentHashMap.newKeySet<Long>()
    private val pending = ConcurrentHashMap.newKeySet<Long>()
    private val pool = Executors.newSingleThreadExecutor()
    val listeners = CopyOnWriteArrayList<(Long) -> Unit>()
    @Volatile var epoch = 0
        private set

    fun get(id: Long): MeshData? {
        ready[id]?.let { return it }
        if (id in bad) return null
        if (!pending.add(id)) return null
        val bytes = AssetFetcher.request(id)
        if (bytes == null) {
            // Not cached: AssetFetcher is downloading it; try again once it has.
            pending.remove(id)
            if (!waiting) {
                waiting = true
                AssetFetcher.listeners.add { done -> if (!ready.containsKey(done) && !bad.contains(done)) epoch++ }
            }
            return null
        }
        pool.execute {
            try {
                ready[id] = try { RbxMesh.parse(bytes) } catch (e: Exception) { meshInsideModel(id, bytes) ?: throw e }
            } catch (e: Exception) {
                bad.add(id)
                if (e !is RbxMesh.UnsupportedMesh || !e.message.orEmpty().startsWith("not a")) OutputLog.warn("Mesh $id: ${e.message ?: e}")
            } finally {
                pending.remove(id)
                epoch++
                listeners.forEach { it(id) }
            }
        }
        return null
    }

    @Volatile private var waiting = false

    fun isBad(id: Long) = id in bad

    /**
     * A MeshPart asset (what the Creator Store's Meshes category holds) is a model file wrapping a
     * MeshPart; a MeshId pointing at one means "that MeshPart's mesh". Follows it (one level).
     */
    private fun meshInsideModel(id: Long, bytes: ByteArray): MeshData? {
        val doc = try { com.leaf.lemonade.format.RbxFile.read(bytes) } catch (_: Exception) { return null }
        for (r in doc.roots) for (i in listOf(r) + r.descendants()) {
            val inner = AssetFetcher.idOf(com.leaf.lemonade.model.PartData.meshContent(i)) ?: continue
            if (inner == id) continue
            return try { RbxMesh.parse(AssetFetcher.load(inner)) } catch (_: Exception) { null }
        }
        return null
    }
}
