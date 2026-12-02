package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.model.Vector2

object ServiceDefaults {
    private fun n(v: Double): () -> LuaValue = { LuaValue.valueOf(v) }
    private fun b(v: Boolean): () -> LuaValue = { LuaValue.valueOf(v) }

    private fun s(v: String): () -> LuaValue = { LuaValue.valueOf(v) }
    private fun e(type: String, name: String): () -> LuaValue = { LuaTypes.enumItem(type, name) ?: LuaValue.NIL }
    private fun v2(x: Float, y: Float): () -> LuaValue = { LuaTypes.wrap(Vector2(x, y)) }

    private val userGameSettings: Map<String, () -> LuaValue> = mapOf(
        "MouseSensitivity" to n(0.52), "MouseSensitivityFirstPerson" to v2(1f, 1f), "MouseSensitivityThirdPerson" to v2(1f, 1f),
        "ComputerCameraMovementMode" to e("ComputerCameraMovementMode", "Default"), "ComputerMovementMode" to e("ComputerMovementMode", "Default"),
        "TouchCameraMovementMode" to e("TouchCameraMovementMode", "Default"), "TouchMovementMode" to e("TouchMovementMode", "Default"),
        "ControlMode" to e("ControlMode", "MouseLockSwitch"), "RotationType" to e("RotationType", "MovementRelative"),
        "SavedQualityLevel" to e("SavedQualitySetting", "QualityLevel10"), "GraphicsQualityLevel" to n(0.0), "QualityResetLevel" to n(0.0),
        "FramerateCap" to n(0.0), "MasterVolume" to n(1.0), "MasterVolumeStudio" to n(1.0), "PartyVoiceVolume" to n(1.0), "VoiceChatVolume" to n(1.0),
        "Fullscreen" to b(false), "GamepadCameraSensitivity" to n(0.2), "CameraYInverted" to b(false), "IsUsingCameraYInverted" to b(false),
        "IsUsingGamepadCameraSensitivity" to b(false), "VREnabled" to b(false), "VRSmoothRotationEnabled" to b(false),
        "VRThirdPersonFollowCamEnabled" to b(false), "VRRotationIntensity" to n(1.0), "VignetteEnabled" to b(true), "HasEverUsedVR" to b(false),
        "ChatVisible" to b(true), "PlayerListVisible" to b(true), "PerformanceStatsVisible" to b(false), "BadgeVisible" to b(true),
        "AllTutorialsDisabled" to b(false), "ChatTranslationEnabled" to b(true), "ChatTranslationFTUXShown" to b(false),
        "ChatTranslationToggleEnabled" to b(true), "ChatTranslationLocale" to s("en-us"), "DefaultCameraID" to s(""), "HapticStrength" to n(0.0),
        "MaxQualityEnabled" to b(false), "MicroProfilerWebServerEnabled" to b(false), "MicroProfilerWebServerIP" to s(""),
        "MicroProfilerWebServerPort" to n(0.0), "OnScreenProfilerEnabled" to b(false), "OnboardingsCompleted" to s(""), "PlayerHeight" to n(5.0),
        "PlayerNamesEnabled" to b(true), "PreferredTextSize" to e("PreferredTextSize", "Medium"), "StudioPreferredTextSize" to e("PreferredTextSize", "Medium"),
        "PreferredTransparency" to n(1.0), "ReadAloud" to b(false), "ReducedMotion" to b(false), "StartMaximized" to b(false),
        "StartScreenPosition" to v2(0f, 0f), "StartScreenSize" to v2(1280f, 720f), "UIScaleMultiplierHundredths" to n(100.0),
        "UiNavigationKeyBindEnabled" to b(true), "UsedCoreGuiIsVisibleToggle" to b(false), "UsedCustomGuiIsVisibleToggle" to b(false),
        "UsedHideHudShortcut" to b(false),
    )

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
        "UserGameSettings" to userGameSettings,
    )

    fun get(cls: String, prop: String): LuaValue? = table[cls]?.get(prop)?.invoke()
}
