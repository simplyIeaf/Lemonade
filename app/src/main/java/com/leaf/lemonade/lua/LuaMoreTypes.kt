package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.model.Vector3
import com.leaf.lemonade.model.Vector3int16

data class Vector2int16(val x: Int, val y: Int) {
    override fun toString() = "$x, $y"
}

class FacesV(val set: MutableSet<String> = linkedSetOf()) {
    override fun toString() = FACE_ORDER.filter { it in set }.joinToString(", ")
    override fun equals(other: Any?) = other is FacesV && other.set == set
    override fun hashCode() = set.hashCode()

    companion object {
        val FACE_ORDER = listOf("Top", "Bottom", "Left", "Right", "Back", "Front")
    }
}

class AxesV(val set: MutableSet<String> = linkedSetOf()) {
    override fun toString(): String {
        val out = ArrayList<String>()
        for (a in AXIS_ORDER) if (a in set) out.add(a)
        for (a in FACE_ORDER) if (a in set) out.add(a)
        return out.joinToString(", ")
    }
    override fun equals(other: Any?) = other is AxesV && other.set == set
    override fun hashCode() = set.hashCode()

    companion object {
        val AXIS_ORDER = listOf("X", "Y", "Z")
        val FACE_ORDER = listOf("Top", "Bottom", "Left", "Right", "Back", "Front")
    }
}

class CatalogSearchParamsV {
    val fields = linkedMapOf<String, LuaValue>(
        "SearchKeyword" to LuaValue.valueOf(""),
        "MinPrice" to LuaValue.NIL,
        "MaxPrice" to LuaValue.NIL,
        "SortType" to LuaValue.NIL,
        "CategoryFilter" to LuaValue.NIL,
        "SalesTypeFilter" to LuaValue.NIL,
        "BundleTypes" to LuaTable(),
        "AssetTypes" to LuaTable(),
        "IncludeOffSale" to LuaValue.FALSE,
        "CreatorName" to LuaValue.valueOf(""),
        "CreatorType" to LuaValue.NIL,
        "CreatorId" to LuaValue.valueOf(0),
        "Limit" to LuaValue.valueOf(30),
    )
}

class PathWaypointV(val position: Vector3, val action: LuaValue, val label: String)

object LuaMoreTypes {
    private fun n(v: Int): LuaValue = LuaValue.valueOf(v.toDouble())

    private fun normalIdName(v: LuaValue): String? = v.udOrNull<EnumItemV>()?.takeIf { it.type == "NormalId" }?.name
    private fun axisName(v: LuaValue): String? = v.udOrNull<EnumItemV>()?.takeIf { it.type == "Axis" }?.name

    private fun i16(v: Int): Int = v.toShort().toInt()

    fun register() {
        PathApi.register()
        LuaTypes.meta(Vector3int16::class.java, "Vector3int16", { o, k ->
            val v = o as Vector3int16
            when (k) { "X" -> n(v.x); "Y" -> n(v.y); "Z" -> n(v.z); else -> null }
        }) {
            set(LuaValue.ADD, fn2 { a, b -> val x = a.ud<Vector3int16>("Vector3int16"); val y = b.ud<Vector3int16>("Vector3int16"); LuaTypes.wrap(Vector3int16(i16(x.x + y.x), i16(x.y + y.y), i16(x.z + y.z))) })
            set(LuaValue.SUB, fn2 { a, b -> val x = a.ud<Vector3int16>("Vector3int16"); val y = b.ud<Vector3int16>("Vector3int16"); LuaTypes.wrap(Vector3int16(i16(x.x - y.x), i16(x.y - y.y), i16(x.z - y.z))) })
            set(LuaValue.MUL, fn2 { a, b -> val x = a.ud<Vector3int16>("Vector3int16"); val y = b.ud<Vector3int16>("Vector3int16"); LuaTypes.wrap(Vector3int16(i16(x.x * y.x), i16(x.y * y.y), i16(x.z * y.z))) })
            set(LuaValue.DIV, fn2 { a, b ->
                val x = a.ud<Vector3int16>("Vector3int16"); val y = b.ud<Vector3int16>("Vector3int16")
                fun d(p: Int, q: Int) = if (q == 0) 0 else Math.floorDiv(p, q)
                LuaTypes.wrap(Vector3int16(d(x.x, y.x), d(x.y, y.y), d(x.z, y.z)))
            })
            set(LuaValue.UNM, fn1 { a -> val x = a.ud<Vector3int16>("Vector3int16"); LuaTypes.wrap(Vector3int16(i16(-x.x), i16(-x.y), i16(-x.z))) })
            set(LuaValue.EQ, fn2 { a, b -> LuaValue.valueOf(a.touserdata() == b.touserdata()) })
        }

        LuaTypes.meta(Vector2int16::class.java, "Vector2int16", { o, k ->
            val v = o as Vector2int16
            when (k) { "X" -> n(v.x); "Y" -> n(v.y); else -> null }
        }) {
            set(LuaValue.ADD, fn2 { a, b -> val x = a.ud<Vector2int16>("Vector2int16"); val y = b.ud<Vector2int16>("Vector2int16"); LuaTypes.wrap(Vector2int16(i16(x.x + y.x), i16(x.y + y.y))) })
            set(LuaValue.SUB, fn2 { a, b -> val x = a.ud<Vector2int16>("Vector2int16"); val y = b.ud<Vector2int16>("Vector2int16"); LuaTypes.wrap(Vector2int16(i16(x.x - y.x), i16(x.y - y.y))) })
            set(LuaValue.MUL, fn2 { a, b -> val x = a.ud<Vector2int16>("Vector2int16"); val y = b.ud<Vector2int16>("Vector2int16"); LuaTypes.wrap(Vector2int16(i16(x.x * y.x), i16(x.y * y.y))) })
            set(LuaValue.DIV, fn2 { a, b ->
                val x = a.ud<Vector2int16>("Vector2int16"); val y = b.ud<Vector2int16>("Vector2int16")
                fun d(p: Int, q: Int) = if (q == 0) 0 else Math.floorDiv(p, q)
                LuaTypes.wrap(Vector2int16(d(x.x, y.x), d(x.y, y.y)))
            })
            set(LuaValue.UNM, fn1 { a -> val x = a.ud<Vector2int16>("Vector2int16"); LuaTypes.wrap(Vector2int16(i16(-x.x), i16(-x.y))) })
            set(LuaValue.EQ, fn2 { a, b -> LuaValue.valueOf(a.touserdata() == b.touserdata()) })
        }

        LuaTypes.meta(FacesV::class.java, "Faces", { o, k ->
            val f = o as FacesV
            if (k in FacesV.FACE_ORDER) LuaValue.valueOf(k in f.set) else null
        }) {
            set(LuaValue.NEWINDEX, fnv { a ->
                val f = a.arg(1).ud<FacesV>("Faces")
                val k = a.arg(2).tojstring()
                if (k !in FacesV.FACE_ORDER) throw LuaError("$k cannot be assigned to")
                if (a.arg(3).toboolean()) f.set.add(k) else f.set.remove(k)
                LuaValue.NONE
            })
            set(LuaValue.EQ, fn2 { a, b -> LuaValue.valueOf(a.touserdata() == b.touserdata()) })
        }

        LuaTypes.meta(AxesV::class.java, "Axes", { o, k ->
            val f = o as AxesV
            if (k in AxesV.AXIS_ORDER || k in AxesV.FACE_ORDER) LuaValue.valueOf(k in f.set) else null
        }) {
            set(LuaValue.NEWINDEX, fnv { a ->
                val f = a.arg(1).ud<AxesV>("Axes")
                val k = a.arg(2).tojstring()
                if (k !in AxesV.AXIS_ORDER && k !in AxesV.FACE_ORDER) throw LuaError("$k cannot be assigned to")
                if (a.arg(3).toboolean()) f.set.add(k) else f.set.remove(k)
                LuaValue.NONE
            })
            set(LuaValue.EQ, fn2 { a, b -> LuaValue.valueOf(a.touserdata() == b.touserdata()) })
        }

        LuaTypes.meta(CatalogSearchParamsV::class.java, "CatalogSearchParams", { o, k ->
            (o as CatalogSearchParamsV).fields[k]
        }) {
            set(LuaValue.NEWINDEX, fnv { a ->
                val p = a.arg(1).ud<CatalogSearchParamsV>("CatalogSearchParams")
                val k = a.arg(2).tojstring()
                if (k !in p.fields) throw LuaError("$k cannot be assigned to")
                p.fields[k] = a.arg(3)
                LuaValue.NONE
            })
        }

        LuaTypes.meta(PathWaypointV::class.java, "PathWaypoint", { o, k ->
            val w = o as PathWaypointV
            when (k) {
                "Position" -> LuaTypes.wrap(w.position)
                "Action" -> w.action
                "Label" -> LuaValue.valueOf(w.label)
                else -> null
            }
        })
    }

    fun install(g: LuaTable) {
        PathApi.install(g)
        fun lib(name: String, build: LuaTable.() -> Unit) { g.set(name, LuaTable().apply(build)) }

        lib("Vector3int16") {
            set("new", fnv { a -> LuaTypes.wrap(Vector3int16(i16(a.arg(1).optint(0)), i16(a.arg(2).optint(0)), i16(a.arg(3).optint(0)))) })
        }
        lib("Vector2int16") {
            set("new", fnv { a -> LuaTypes.wrap(Vector2int16(i16(a.arg(1).optint(0)), i16(a.arg(2).optint(0)))) })
        }
        lib("Faces") {
            set("new", fnv { a ->
                val f = FacesV()
                for (i in 1..a.narg()) {
                    val nm = normalIdName(a.arg(i)) ?: throw LuaError("Faces.new: Enum.NormalId expected")
                    f.set.add(nm)
                }
                LuaTypes.wrap(f)
            })
        }
        lib("Axes") {
            set("new", fnv { a ->
                val f = AxesV()
                for (i in 1..a.narg()) {
                    val nm = normalIdName(a.arg(i)) ?: axisName(a.arg(i)) ?: throw LuaError("Axes.new: Enum.Axis or Enum.NormalId expected")
                    f.set.add(nm)
                }
                LuaTypes.wrap(f)
            })
        }
        lib("CatalogSearchParams") { set("new", fnv { LuaTypes.wrap(CatalogSearchParamsV()) }) }
        lib("PathWaypoint") {
            set("new", fnv { a ->
                val pos = a.arg(1).udOrNull<Vector3>() ?: Vector3.ZERO
                val act = if (a.arg(2).isnil()) (LuaTypes.enumItem("PathWaypointAction", "Walk") ?: LuaValue.NIL) else a.arg(2)
                LuaTypes.wrap(PathWaypointV(pos, act, a.arg(3).optjstring("")))
            })
        }
    }
}
