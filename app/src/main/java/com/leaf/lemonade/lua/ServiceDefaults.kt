package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaValue

object ServiceDefaults {
    private fun n(v: Double): () -> LuaValue = { LuaValue.valueOf(v) }
    private fun b(v: Boolean): () -> LuaValue = { LuaValue.valueOf(v) }

    private val table: Map<String, Map<String, () -> LuaValue>> = mapOf(
        "Workspace" to mapOf(
            "AirDensity" to n(0.0012), "FallHeightEnabled" to b(true), "TouchesUseCollisionGroups" to b(false),
            "TouchEventsUseCollisionGroups" to b(false), "UseFixedSimulation" to b(false), "AllowThirdPartySales" to b(false),
            "ExpandedTerrain" to b(false), "StreamingAdaptiveRadius" to b(false),
        ),
        "Lighting" to mapOf("ExtendLightRangeTo120" to b(false), "PrioritizeLightingQuality" to b(true)),
        "Players" to mapOf(
            "BanningEnabled" to b(true), "BubbleChat" to b(false), "ClassicChat" to b(false),
            "UseStrafingAnimations" to b(false), "PreferredPlayers" to n(12.0),
        ),
        "StarterPlayer" to mapOf(
            "AllowCustomAnimations" to b(true), "CharacterBreakJointsOnDeath" to b(true), "CharacterJumpHeight" to n(7.2),
            "CharacterJumpPower" to n(50.0), "CharacterMaxSlopeAngle" to n(89.0), "CharacterUseJumpPower" to b(true),
            "CharacterWalkSpeed" to n(16.0), "ClassicDeath" to b(true), "NameDisplayDistance" to n(100.0),
            "HealthDisplayDistance" to n(100.0), "UserEmotesEnabled" to b(true),
        ),
        "SoundService" to mapOf(
            "DistanceFactor" to n(3.33), "DopplerScale" to n(1.0), "RolloffScale" to n(1.0), "RespectFilteringEnabled" to b(false),
            "AcousticSimulationEnabled" to b(false), "DiffractionEnabled" to b(false), "OcclusionEnabled" to b(false), "ReverbEnabled" to b(false),
        ),
        "TextChatService" to mapOf("CreateDefaultCommands" to b(true), "CreateDefaultTextChannels" to b(true), "ChatTranslationEnabled" to b(false)),
        "MaterialService" to mapOf("Use2022Materials" to b(false)),
        "StarterGui" to mapOf("ShowDevelopmentGui" to b(true)),
    )

    fun get(cls: String, prop: String): LuaValue? = table[cls]?.get(prop)?.invoke()
}
