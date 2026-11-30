package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.Instance
import java.util.IdentityHashMap

object ExtraServices {
    val names = setOf(
        "JointsService", "UserService", "MemStorageService", "PointsService", "PlayerViewService", "ThirdPartyUserService",
        "AdService", "SessionService", "StudioPublishService", "TelemetryService", "EventIngestService", "AchievementService",
        "LocalStorageService", "MessageBusService", "CaptureService", "GenerationService", "PlayerDataService", "SafetyService",
        "ModerationService", "ConfigService", "IXPService", "OpenCloudService", "HttpRbxApiService", "RemoteCommandService",
        "MicroProfilerService", "StudioTestService", "TestCoordinatorService", "UniqueIdLookupService", "LiveSyncService",
        "AvatarChatService", "AudioFocusService", "ExperienceService", "MatchmakingService", "QueueService", "EncodingService", "ReflectionService",
    )

    val methods: Map<String, Set<String>> = mapOf(
        "EncodingService" to setOf("Base64Encode", "Base64Decode", "ComputeStringHash", "ComputeBufferHash", "CompressBuffer", "DecompressBuffer", "GetDecompressedBufferSize"),
        "ReflectionService" to setOf("GetClass", "GetClasses", "GetPropertiesOfClass", "GetMethodsOfClass", "GetEventsOfClass"),
        "UserService" to setOf("GetUserInfosByUserIdsAsync"),
        "MemStorageService" to setOf("SetItem", "GetItem", "HasItem", "RemoveItem", "BindAndFireCallback"),
        "LocalStorageService" to setOf("GetItem", "SetItem", "RemoveItem"),
        "PointsService" to setOf("GetPointBalance", "GetGamePointBalance", "AwardPoints"),
        "ThirdPartyUserService" to setOf("GetUserLocale"),
    )

    val noop = setOf(
        "AdService", "SessionService", "StudioPublishService", "TelemetryService", "EventIngestService", "AchievementService",
        "MessageBusService", "CaptureService", "GenerationService", "PlayerDataService", "SafetyService", "ModerationService",
        "ConfigService", "IXPService", "OpenCloudService", "HttpRbxApiService", "RemoteCommandService", "MicroProfilerService",
        "StudioTestService", "TestCoordinatorService", "UniqueIdLookupService", "LiveSyncService", "AvatarChatService",
        "AudioFocusService", "ExperienceService", "MatchmakingService", "QueueService", "JointsService", "PlayerViewService",
    )

    private val memory = IdentityHashMap<LuaRuntime, LinkedHashMap<String, String>>()
    private val local = LinkedHashMap<String, String>()

    fun call(rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        val cls = inst.className
        if (cls !in names) return null
        val a2 = a.arg(2)
        return when (cls) {
            "EncodingService" -> EncodingApi.call(name, a)
            "ReflectionService" -> ReflectionApi.call(rt, name, a)
            "UserService" -> when (name) {
                "GetUserInfosByUserIdsAsync" -> {
                    val ids = a2.checktable()
                    val out = LuaTable()
                    for (i in 1..ids.length()) {
                        val id = ids.get(i).todouble()
                        val e = LuaTable()
                        e.set("Id", id)
                        e.set("Username", "Player" + id.toLong())
                        e.set("DisplayName", "Player" + id.toLong())
                        e.set("HasVerifiedBadge", LuaValue.FALSE)
                        out.insert(0, e)
                    }
                    out
                }
                else -> LuaValue.NONE
            }
            "MemStorageService" -> {
                val m = memory.getOrPut(rt) { LinkedHashMap() }
                when (name) {
                    "SetItem" -> {
                        val k = a2.checkjstring()
                        m[k] = a.arg(3).checkjstring()
                        rt.fire(inst, "Mem:$k", LuaValue.valueOf(m[k]!!))
                        LuaValue.NONE
                    }
                    "GetItem" -> m[a2.checkjstring()]?.let { LuaValue.valueOf(it) } ?: LuaValue.NIL
                    "HasItem" -> LuaValue.valueOf(m.containsKey(a2.checkjstring()))
                    "RemoveItem" -> { m.remove(a2.checkjstring()); LuaValue.NONE }
                    "BindAndFireCallback" -> {
                        val k = a2.checkjstring()
                        val fn = a.arg(3).checkfunction()
                        val c = rt.connect(inst, "Mem:$k", fn, false)
                        m[k]?.let { rt.callDirect(fn, LuaValue.valueOf(it)) }
                        rt.api.connectionValue(c)
                    }
                    else -> LuaValue.NONE
                }
            }
            "LocalStorageService" -> when (name) {
                "GetItem" -> local[a2.checkjstring()]?.let { LuaValue.valueOf(it) } ?: LuaValue.NIL
                "SetItem" -> { local[a2.checkjstring()] = a.arg(3).checkjstring(); LuaValue.NONE }
                "RemoveItem" -> { local.remove(a2.checkjstring()); LuaValue.NONE }
                else -> LuaValue.NONE
            }
            "PointsService" -> when (name) {
                "GetPointBalance", "GetGamePointBalance" -> LuaValue.valueOf(0)
                "AwardPoints" -> LuaValue.varargsOf(LuaValue.valueOf(0), LuaValue.valueOf(0), LuaValue.valueOf(0), LuaValue.valueOf(0))
                else -> LuaValue.NONE
            }
            "ThirdPartyUserService" -> when (name) {
                "GetUserLocale" -> LuaValue.valueOf("en-us")
                else -> LuaValue.NONE
            }
            else -> if (cls in noop) LuaValue.NONE else throw LuaError("$name is not a valid member of $cls")
        }
    }
}
