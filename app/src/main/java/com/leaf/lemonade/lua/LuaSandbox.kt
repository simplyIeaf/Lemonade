package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.Globals
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue

/**
 * Restricts Luau's standard globals to the APIs Lemonade intends to expose.
 *
 * Roblox-specific `require` and `loadstring` are installed separately by
 * RobloxGlobals, after this lockdown is applied.
 */
object LuaSandbox {
    private val blockedGlobals = listOf(
        "package",
        "luajava",
        "io",
        "dofile",
        "loadfile",
        "module"
    )

    fun lockDown(globals: Globals) {
        // These are not Roblox APIs and must not be available to user scripts.
        for (name in blockedGlobals) {
            globals.set(name, LuaValue.NIL)
        }

        // Keep only the harmless date/time helpers if an os table is present.
        val originalOs = globals.get("os")
        if (originalOs.istable()) {
            val safeOs = LuaTable()
            for (name in listOf("time", "clock", "date", "difftime")) {
                val value = originalOs.get(name)
                if (!value.isnil()) {
                    safeOs.set(name, value)
                }
            }
            globals.set("os", safeOs)
        }

        // Luau does not need bytecode dumping for Roblox script execution.
        val stringLibrary = globals.get("string")
        if (stringLibrary.istable()) {
            stringLibrary.set("dump", LuaValue.NIL)
        }
    }
}
