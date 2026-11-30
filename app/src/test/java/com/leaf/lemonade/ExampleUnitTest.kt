package com.leaf.lemonade

import com.leaf.lemonade.format.Lz4
import com.leaf.lemonade.format.RbxBinaryReader
import com.leaf.lemonade.format.RbxBinaryWriter
import com.leaf.lemonade.model.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun lz4_decodesOverlappingMatch() {
        val src = byteArrayOf(0x35, 'a'.code.toByte(), 'b'.code.toByte(), 'c'.code.toByte(), 0x03, 0x00)
        assertEquals("abcabcabcabc", String(Lz4.decompress(src, 0, src.size, 12)))
    }

    @Test
    fun binary_roundTrip() {
        val ws = Instance("Workspace").apply { isService = true; set("Name", "Workspace", false) }
        val part = InstanceFactory.create("Part")
        part.name = "Brick"
        part.set("CFrame", CFrame.angles(0.3f, 1.2f, -0.4f).withPosition(Vector3(1.5f, -2f, 300f)), false)
        part.set("Transparency", 0.25f, false)
        part.set("Color3uint8", Color3.fromRGB(10, 200, 30), false)
        part.attachRaw(ws)
        val script = InstanceFactory.create("Script")
        script.set("Source", "print('héllo')\n", false)
        script.attachRaw(part)
        val model = InstanceFactory.create("Model")
        model.set("PrimaryPart", part, false)
        model.set("WorldPivotData", OptionalCFrame(CFrame(1f, 2f, 3f)), false)
        model.set("Big", 1234567890123L, false)
        model.set("Seq", NumberSequence(listOf(NumberKey(0f, 1f, 0f), NumberKey(1f, 5f, 0.5f))), false)
        model.set("Gui", UDim2(0.5f, -10, 1f, 20), false)
        model.set("Id", UniqueId(ByteArray(16) { it.toByte() }), false)
        model.attachRaw(ws)

        val bytes = RbxBinaryWriter.write(listOf(ws), mapOf("ExplicitAutoJoints" to "true"))
        val doc = RbxBinaryReader(bytes).read()
        assertEquals(emptyList<String>(), doc.warnings)
        assertEquals("true", doc.meta["ExplicitAutoJoints"])
        val ws2 = doc.roots.single()
        assertTrue(ws2.isService)
        val p2 = ws2.findFirstChild("Brick")!!
        assertEquals(part["CFrame"], p2["CFrame"])
        assertEquals(0.25f, p2["Transparency"])
        assertEquals(Color3.fromRGB(10, 200, 30).toString(), p2["Color3uint8"].toString())
        assertEquals(PropType.COLOR3U8, p2.propTypes["Color3uint8"])
        assertEquals("print('héllo')\n", p2.children.single()["Source"])
        val m2 = ws2.children.first { it.className == "Model" }
        assertTrue(m2["PrimaryPart"] === p2)
        assertEquals(OptionalCFrame(CFrame(1f, 2f, 3f)), m2["WorldPivotData"])
        assertEquals(1234567890123L, m2["Big"])
        assertEquals(model["Seq"], m2["Seq"])
        assertEquals(UDim2(0.5f, -10, 1f, 20), m2["Gui"])
        assertEquals(model["Id"], m2["Id"])
    }

}
