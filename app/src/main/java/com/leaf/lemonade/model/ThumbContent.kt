package com.leaf.lemonade.model

object ThumbContent {
    private val plain = Regex(
        """^\s*(?:rbxassetid://|https?://(?:www\.)?roblox\.com/asset/?\?id=|https?://assetdelivery\.roblox\.com/v1/asset/?\?id=)?(\d+)\s*$""",
        RegexOption.IGNORE_CASE
    )

    fun of(id: Long): String = "rbxthumb://type=Asset&id=$id&w=420&h=420"

    fun convert(value: String): String {
        val m = plain.find(value) ?: return value
        val id = m.groupValues[1].toLongOrNull() ?: return value
        return of(id)
    }

    fun applies(inst: Instance, prop: String): Boolean = when (prop) {
        "Image", "HoverImage", "PressedImage" -> inst.isA("ImageLabel") || inst.isA("ImageButton")
        "Texture" -> inst.isA("Decal")
        else -> false
    }

    fun forProperty(inst: Instance, prop: String, value: Any?): Any? =
        if (value is String && applies(inst, prop)) convert(value) else value
}
