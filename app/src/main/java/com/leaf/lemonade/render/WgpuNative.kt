package com.leaf.lemonade.render

import android.view.Surface
import com.leaf.lemonade.format.RbxDomNative

object WgpuNative {
    val available: Boolean get() = RbxDomNative.available

    @JvmStatic external fun init(surface: Surface, width: Int, height: Int): String
    @JvmStatic external fun resize(width: Int, height: Int)
    @JvmStatic external fun uploadMesh(id: Int, data: FloatArray, stride: Int)
    @JvmStatic external fun clearMeshes()
    @JvmStatic external fun uploadTerrain(key: Long, solid: IntArray, solidVerts: Int, water: FloatArray, waterVerts: Int)
    @JvmStatic external fun dropTerrain(key: Long)
    @JvmStatic external fun frame(scene: FloatArray, inst: FloatArray, mesh: IntArray, tex: IntArray, counts: IntArray, terrain: LongArray, lines: FloatArray, shadow: Boolean): Boolean
    @JvmStatic external fun uploadTexture(id: Int, width: Int, height: Int, rgba: ByteArray)
    @JvmStatic external fun clearTextures()
    @JvmStatic external fun lastError(): String
    @JvmStatic external fun destroy()
}
