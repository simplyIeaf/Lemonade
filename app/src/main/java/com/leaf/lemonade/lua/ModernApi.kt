package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.luau.yieldThen
import com.leaf.lemonade.model.CFrame
import com.leaf.lemonade.model.Enums
import com.leaf.lemonade.model.Instance
import com.leaf.lemonade.model.PartData
import com.leaf.lemonade.model.Vector2
import com.leaf.lemonade.model.Vector3
import org.json.JSONObject
import java.util.UUID
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

object ModernApi {
    private val aliases: List<Triple<String, String, String>> = listOf(
        Triple("MarketplaceService", "GetProductInfoAsync", "GetProductInfo"),
        Triple("MarketplaceService", "PlayerOwnsAssetAsync", "PlayerOwnsAsset"),
        Triple("BadgeService", "AwardBadgeAsync", "AwardBadge"),
        Triple("Player", "IsFriendsWithAsync", "IsFriendsWith"),
        Triple("Player", "LoadCharacterAsync", "LoadCharacter"),
        Triple("Players", "GetHumanoidDescriptionFromUserIdAsync", "GetHumanoidDescriptionFromUserId"),
        Triple("Humanoid", "ApplyDescriptionAsync", "ApplyDescription"),
        Triple("Humanoid", "ApplyDescriptionResetAsync", "ApplyDescription"),
        Triple("WorldRoot", "findPartOnRay", "FindPartOnRay"),
        Triple("WorldRoot", "findPartsInRegion3", "FindPartsInRegion3"),
        Triple("Model", "breakJoints", "BreakJoints"),
        Triple("Model", "makeJoints", "MakeJoints"),
        Triple("Model", "moveTo", "MoveTo"),
        Triple("Lighting", "getMinutesAfterMidnight", "GetMinutesAfterMidnight"),
        Triple("Lighting", "setMinutesAfterMidnight", "SetMinutesAfterMidnight"),
        Triple("Players", "getPlayers", "GetPlayers"),
        Triple("Players", "players", "GetPlayers"),
        Triple("Players", "playerFromCharacter", "GetPlayerFromCharacter"),
        Triple("Players", "CreateHumanoidModelFromUserId", "CreateHumanoidModelFromUserIdAsync"),
        Triple("Players", "CreateHumanoidModelFromDescription", "CreateHumanoidModelFromDescriptionAsync"),
        Triple("Players", "GetHumanoidDescriptionFromOutfitId", "GetHumanoidDescriptionFromOutfitIdAsync"),
    )

    private val own: List<Pair<String, Set<String>>> = listOf(
        "Player" to setOf("IsInGroup", "IsInGroupAsync", "GetRankInGroup", "GetRoleInGroup", "GetFriendsOnlineAsync"),
        "Players" to setOf("GetFriendsAsync"),
        "GroupService" to setOf("GetGroupInfoAsync", "GetGroupsAsync"),
        "UserInputService" to setOf("GetMouseDelta", "GetMouseButtonsPressed", "GetStringForKeyCode", "GetImageForKeyCode", "IsGamepadButtonDown",
            "GetGamepadConnected", "GamepadSupports", "GetGamepadState", "GetNavigationGamepads", "IsNavigationGamepad", "GetSupportedGamepadKeyCodes"),
        "Camera" to setOf("GetRoll", "GetRenderCFrame"),
        "BasePart" to setOf("ApplyImpulseAtPosition", "CanCollideWith", "GetClosestPointOnSurface", "GetNoCollisionConstraints", "SetNetworkOwnershipAuto", "GetNetworkOwnershipAuto"),
        "Attachment" to setOf("GetConstraints"),
        "Model" to setOf("AddPersistentPlayer", "RemovePersistentPlayer", "GetPersistentPlayers"),
        "ScrollingFrame" to setOf("GetScrollVelocity", "ResetScrollVelocity"),
        "Stats" to setOf("GetTotalMemoryUsageMb", "GetMemoryUsageMbForTag", "GetMemoryUsageMbAllCategories", "GetMemoryCategoryNames"),
        "TeleportService" to setOf("GetTeleportSetting", "SetTeleportSetting", "GetLocalPlayerTeleportData", "GetArrivingTeleportGui", "SetTeleportGui", "ReserveServerAsync"),
        "Humanoid" to setOf("GetLimb", "GetBodyPartR15", "RemoveAccessories", "PlayEmoteAsync", "GetMoveVelocity"),
        "TextService" to setOf("GetTextBoundsAsync"),
        "ContentProvider" to setOf("PreloadAsync", "GetAssetFetchStatus"),
        "SoundService" to setOf("GetListener", "SetListener"),
        "GuiService" to setOf("GetEmotesMenuOpen", "SetEmotesMenuOpen", "GetInspectMenuEnabled", "SetInspectMenuEnabled", "GetGameplayPausedNotificationEnabled", "SetGameplayPausedNotificationEnabled"),
        "TextChatService" to setOf("CanUserChatAsync"),
        "Chat" to setOf("CanUserChatAsync"),
        "Model" to setOf("ResetOrientationToIdentity", "SetIdentityOrientation"),
        "Players" to setOf("BanAsync", "UnbanAsync", "GetBanHistoryAsync", "CreateHumanoidModelFromUserIdAsync", "CreateHumanoidModelFromDescriptionAsync",
            "GetCharacterAppearanceAsync", "GetCharacterAppearanceInfoAsync", "GetHumanoidDescriptionFromOutfitIdAsync", "GetProfileConfigurationFromUserIdAsync"),
        "MaterialService" to setOf("GetBaseMaterialOverride", "SetBaseMaterialOverride", "GetMaterialVariant"),
        "ReplicatedFirst" to setOf("RemoveDefaultLoadingScreen"),
        "Teams" to setOf("RebalanceTeams"),
        "StarterGui" to setOf("GetCore"),
        "SoundService" to setOf("GetMixerTime", "SetInputDevice"),
        "TextChatService" to setOf("DisplayBubble", "CanUsersChatAsync", "CanUsersDirectChatAsync", "GetChatGroupsAsync"),
    )

    private val coreSettings = HashMap<String, Any?>()
    private val coreDefaults: Map<String, Any?> = mapOf(
        "PointsNotificationsActive" to true, "BadgesNotificationsActive" to true, "ChatActive" to true, "TopbarEnabled" to true,
        "ResetButtonCallback" to true, "DevConsoleVisible" to false, "DeveloperConsoleVisible" to false, "AvatarContextMenuEnabled" to true,
        "VREnabled" to false, "OverrideInGameMenu" to false,
    )
    private val materialOverrides = java.util.IdentityHashMap<Instance, HashMap<String, String>>()

    fun storeCore(name: String, value: Any?) { coreSettings[name] = value }

    private fun pagesOf(rows: List<LuaValue>): LuaTable {
        val page = LuaTable()
        val list = tableOf(rows)
        page.set("GetCurrentPage", fnv { list })
        page.set("AdvanceToNextPageAsync", fnv { LuaValue.NONE })
        page.set("IsFinished", LuaValue.TRUE)
        return page
    }

    private fun newModel(name: String, r15: Boolean): Instance =
        if (r15) com.leaf.lemonade.engine.Avatar.buildR15(name, com.leaf.lemonade.engine.Avatar.Spec(com.leaf.lemonade.engine.Avatar.CLASSIC_COLORS, null, null, null, null, emptyList(), "Default", r15 = true))
        else com.leaf.lemonade.engine.PlaySession.buildR6Rig(name)

    private class UserInfo(val name: String, val r15: Boolean)

    private fun userInfo(uid: Long): UserInfo {
        var name = "Player"
        var r15 = false
        val (c1, b1) = com.leaf.lemonade.net.Http.request("https://users.roblox.com/v1/users/$uid")
        if (c1 in 200..299) name = JSONObject(String(b1)).optString("name", name)
        val (c2, b2) = com.leaf.lemonade.net.Http.request("https://avatar.roblox.com/v1/users/$uid/avatar")
        if (c2 in 200..299) r15 = JSONObject(String(b2)).optString("playerAvatarType") == "R15"
        return UserInfo(name, r15)
    }

    private fun <T> asyncThen(rt: LuaRuntime, work: () -> T, finish: (T?) -> Varargs): Varargs {
        val co = rt.currentCoroutine() ?: return finish(try { work() } catch (_: Exception) { null })
        val box = arrayOfNulls<Any>(1)
        Thread {
            box[0] = try { work() } catch (_: Exception) { null }
            rt.mainQueue.add { rt.resume(co, LuaValue.NONE) }
        }.start()
        yieldThen { _ ->
            @Suppress("UNCHECKED_CAST")
            finish(box[0] as T?)
        }
    }

    private fun jsonRows(o: JSONObject?, key: String): List<JSONObject> {
        val arr = o?.optJSONArray(key) ?: return emptyList()
        return (0 until arr.length()).map { arr.getJSONObject(it) }
    }

    private val teleportSettings = HashMap<String, Any?>()
    private val guiFlags = HashMap<String, Boolean>()
    private val groupCache = HashMap<Long, List<GroupRole>>()

    private class GroupRole(val id: Long, val name: String, val roleId: Long, val role: String, val rank: Int, val emblem: String)

    fun canonical(inst: Instance, name: String): String {
        for ((c, from, to) in aliases) if (name == from && inst.isA(c)) return to
        return name
    }

    fun handles(inst: Instance, name: String): Boolean {
        if (aliases.any { it.second == name && inst.isA(it.first) }) return true
        return own.any { name in it.second && inst.isA(it.first) } || ScriptExtras.handles(inst, name)
    }

    private fun tableOf(items: List<LuaValue>): LuaTable = LuaTable().also { t -> items.forEach { t.insert(0, it) } }

    private fun userGroups(uid: Long): List<GroupRole> {
        groupCache[uid]?.let { return it }
        val (code, bytes) = com.leaf.lemonade.net.Http.request("https://groups.roblox.com/v2/users/$uid/groups/roles")
        if (code !in 200..299) return emptyList()
        val arr = JSONObject(String(bytes)).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<GroupRole>()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val g = o.optJSONObject("group") ?: continue
            val r = o.optJSONObject("role") ?: continue
            out.add(GroupRole(g.optLong("id"), g.optString("name"), r.optLong("id"), r.optString("name"), r.optInt("rank"), ""))
        }
        groupCache[uid] = out
        return out
    }

    private fun userId(player: Instance): Long = (player["UserId"] as? Number)?.toLong() ?: 0L

    private fun keyName(v: LuaValue): String = (v.touserdata() as? EnumItemV)?.name ?: v.tojstring()

    private fun enumOrNil(type: String, name: String): LuaValue = LuaTypes.enumItem(type, name) ?: LuaValue.NIL

    private fun limbFor(n: String): String {
        val l = n.startsWith("Left"); val r = n.startsWith("Right")
        return when {
            n.contains("Head") -> "Head"
            l && (n.contains("Arm") || n.contains("Hand")) -> "LeftArm"
            r && (n.contains("Arm") || n.contains("Hand")) -> "RightArm"
            l && (n.contains("Leg") || n.contains("Foot")) -> "LeftLeg"
            r && (n.contains("Leg") || n.contains("Foot")) -> "RightLeg"
            n.contains("Torso") || n == "HumanoidRootPart" -> "Torso"
            else -> "Unknown"
        }
    }

    private fun friendsPage(rows: List<JSONObject>): LuaTable {
        val page = LuaTable()
        val list = LuaTable()
        for (o in rows) {
            val row = LuaTable()
            row.set("Id", o.optLong("id").toDouble()); row.set("Username", o.optString("name")); row.set("DisplayName", o.optString("displayName")); row.set("IsOnline", LuaValue.FALSE)
            list.insert(0, row)
        }
        page.set("GetCurrentPage", fnv { list })
        page.set("AdvanceToNextPageAsync", fnv { LuaValue.NONE })
        page.set("IsFinished", LuaValue.TRUE)
        return page
    }

    private fun friendsPages(rt: LuaRuntime, uid: Long): LuaValue = RobloxServices.webLookup(rt, {
        val (code, bytes) = com.leaf.lemonade.net.Http.request("https://friends.roblox.com/v1/users/$uid/friends")
        if (code !in 200..299) null else {
            val arr = JSONObject(String(bytes)).optJSONArray("data")
            friendsPage(if (arr == null) emptyList() else (0 until arr.length()).map { arr.getJSONObject(it) })
        }
    }) { friendsPage(emptyList()) }

    fun call(api: InstanceApi, rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        val a2 = a.arg(2)
        when (name) {
            "IsInGroup", "IsInGroupAsync" -> {
                val gid = a2.tolong(); val uid = userId(inst)
                return RobloxServices.webLookup(rt, { LuaValue.valueOf(userGroups(uid).any { it.id == gid }) }) { LuaValue.FALSE }
            }
            "GetRankInGroup" -> {
                val gid = a2.tolong(); val uid = userId(inst)
                return RobloxServices.webLookup(rt, { LuaValue.valueOf((userGroups(uid).firstOrNull { it.id == gid }?.rank ?: 0).toDouble()) }) { LuaValue.valueOf(0) }
            }
            "GetRoleInGroup" -> {
                val gid = a2.tolong(); val uid = userId(inst)
                return RobloxServices.webLookup(rt, { LuaValue.valueOf(userGroups(uid).firstOrNull { it.id == gid }?.role ?: "Guest") }) { LuaValue.valueOf("Guest") }
            }
            "GetFriendsOnlineAsync" -> return LuaTable()
            "GetFriendsAsync" -> return friendsPages(rt, a2.tolong())
            "GetGroupInfoAsync" -> {
                val gid = a2.tolong()
                return RobloxServices.webLookup(rt, {
                    val (code, bytes) = com.leaf.lemonade.net.Http.request("https://groups.roblox.com/v1/groups/$gid")
                    if (code !in 200..299) null else {
                        val o = JSONObject(String(bytes))
                        LuaTable().also { t ->
                            t.set("Id", gid.toDouble()); t.set("Name", o.optString("name")); t.set("Description", o.optString("description"))
                            val owner = LuaTable()
                            val ow = o.optJSONObject("owner")
                            owner.set("Name", ow?.optString("username") ?: ""); owner.set("Id", (ow?.optLong("userId") ?: 0L).toDouble())
                            t.set("Owner", owner)
                            t.set("EmblemUrl", ""); t.set("IsPublic", LuaValue.valueOf(o.optBoolean("publicEntryAllowed", true)))
                            t.set("Roles", LuaTable())
                        }
                    }
                }) { throw LuaError("GroupService:GetGroupInfoAsync() failed because group $gid does not exist") }
            }
            "GetGroupsAsync" -> {
                val uid = a2.tolong()
                return RobloxServices.webLookup(rt, {
                    tableOf(userGroups(uid).map { g ->
                        LuaTable().also { t ->
                            t.set("Name", g.name); t.set("Id", g.id.toDouble()); t.set("Rank", g.rank); t.set("Role", g.role)
                            t.set("IsPrimary", LuaValue.FALSE); t.set("IsInClan", LuaValue.FALSE); t.set("EmblemUrl", g.emblem)
                        }
                    })
                }) { LuaTable() }
            }
            "GetMouseDelta" -> return LuaTypes.wrap(Vector2(0f, 0f))
            "GetMouseButtonsPressed", "GetNavigationGamepads", "GetSupportedGamepadKeyCodes", "GetGamepadState" -> return LuaTable()
            "GetStringForKeyCode" -> {
                val n = keyName(a2)
                val digits = mapOf("Zero" to "0", "One" to "1", "Two" to "2", "Three" to "3", "Four" to "4", "Five" to "5", "Six" to "6", "Seven" to "7", "Eight" to "8", "Nine" to "9")
                return LuaValue.valueOf(digits[n] ?: if (n == "Space") " " else n)
            }
            "GetImageForKeyCode" -> return LuaValue.valueOf("")
            "IsGamepadButtonDown", "GetGamepadConnected", "GamepadSupports", "IsNavigationGamepad" -> return LuaValue.FALSE
            "GetRoll" -> {
                val cf = inst["CFrame"] as? CFrame ?: CFrame.IDENTITY
                return LuaValue.valueOf(atan2(cf.r10, cf.r11).toDouble())
            }
            "GetRenderCFrame" -> return LuaTypes.wrap(inst["CFrame"] as? CFrame ?: CFrame.IDENTITY)
            "ApplyImpulseAtPosition" -> return api.partCall(inst, "ApplyImpulse", LuaValue.varargsOf(a.arg(1), a2))
            "CanCollideWith" -> {
                val o = a2.udOrNull<Instance>() ?: throw LuaError("Argument 1 missing or nil")
                return LuaValue.valueOf(inst["CanCollide"] != false && o["CanCollide"] != false)
            }
            "GetClosestPointOnSurface" -> {
                val p = a2.udOrNull<Vector3>() ?: throw LuaError("Argument 1 missing or nil")
                val cf = PartData.cframe(inst); val s = PartData.size(inst)
                val l = cf.inverse() * p
                val hx = s.x / 2; val hy = s.y / 2; val hz = s.z / 2
                var x = l.x.coerceIn(-hx, hx); var y = l.y.coerceIn(-hy, hy); var z = l.z.coerceIn(-hz, hz)
                if (l.x == x && l.y == y && l.z == z) {
                    val dx = hx - kotlin.math.abs(x); val dy = hy - kotlin.math.abs(y); val dz = hz - kotlin.math.abs(z)
                    val m = min(dx, min(dy, dz))
                    if (m == dx) x = if (x >= 0) hx else -hx else if (m == dy) y = if (y >= 0) hy else -hy else z = if (z >= 0) hz else -hz
                }
                return LuaTypes.wrap(cf * Vector3(x, y, z))
            }
            "GetNoCollisionConstraints" -> return LuaTable()
            "SetNetworkOwnershipAuto" -> return LuaValue.NONE
            "GetNetworkOwnershipAuto" -> return LuaValue.TRUE
            "GetConstraints" -> {
                val out = LuaTable()
                for (d in rt.dm.workspace.descendants()) if (d.isA("Constraint") && (d["Attachment0"] === inst || d["Attachment1"] === inst)) out.insert(0, rt.wrap(d))
                return out
            }
            "AddPersistentPlayer", "RemovePersistentPlayer" -> return LuaValue.NONE
            "GetPersistentPlayers" -> return LuaTable()
            "GetScrollVelocity" -> return LuaTypes.wrap(Vector2(0f, 0f))
            "ResetScrollVelocity" -> return LuaValue.NONE
            "GetTotalMemoryUsageMb" -> {
                val r = Runtime.getRuntime()
                return LuaValue.valueOf((r.totalMemory() - r.freeMemory()).toDouble() / 1048576.0)
            }
            "GetMemoryUsageMbForTag" -> return LuaValue.valueOf(0.0)
            "GetMemoryUsageMbAllCategories" -> {
                val r = Runtime.getRuntime()
                return LuaTable().also { it.set("Instances", (r.totalMemory() - r.freeMemory()).toDouble() / 1048576.0) }
            }
            "GetMemoryCategoryNames" -> return tableOf(listOf("Instances", "Textures", "Meshes", "Sounds", "Scripts").map { LuaValue.valueOf(it) })
            "GetTeleportSetting" -> return rt.toLua(teleportSettings[a2.tojstring()])
            "SetTeleportSetting" -> { teleportSettings[a2.tojstring()] = rt.fromLua(a.arg(3), null); return LuaValue.NONE }
            "GetLocalPlayerTeleportData", "GetArrivingTeleportGui" -> return LuaValue.NIL
            "SetTeleportGui" -> return LuaValue.NONE
            "ReserveServerAsync" -> return LuaValue.varargsOf(LuaValue.valueOf(UUID.randomUUID().toString().replace("-", "")), LuaValue.valueOf(UUID.randomUUID().toString()))
            "GetLimb" -> return enumOrNil("Limb", limbFor(a2.udOrNull<Instance>()?.name ?: ""))
            "GetBodyPartR15" -> {
                val n = a2.udOrNull<Instance>()?.name ?: ""
                return enumOrNil("BodyPartR15", if (n == "HumanoidRootPart") "RootPart" else n).let { if (it.isnil()) enumOrNil("BodyPartR15", "Unknown") else it }
            }
            "RemoveAccessories" -> { inst.parent?.children?.toList()?.forEach { if (it.isA("Accoutrement")) it.destroy() }; return LuaValue.NONE }
            "PlayEmoteAsync" -> return LuaValue.TRUE
            "GetMoveVelocity" -> {
                val dir = rt.play?.moveDirection(inst) ?: Vector3.ZERO
                return LuaTypes.wrap(dir * ((inst["WalkSpeed"] as? Number)?.toFloat() ?: 16f))
            }
            "GetTextBoundsAsync" -> {
                val p = a2.udOrNull<Instance>() ?: throw LuaError("Argument 1 missing or nil")
                val text = p["Text"] as? String ?: ""
                val size = (p["Size"] as? Number)?.toFloat() ?: 14f
                val width = (p["Width"] as? Number)?.toFloat() ?: 0f
                val cw = size * 0.5f
                val lines = text.split('\n')
                var w = 0f; var h = 0f
                for (l in lines) {
                    if (width > 0f) {
                        val per = max(1, (width / cw).toInt())
                        val n = max(1, ceil(l.length.toFloat() / per).toInt())
                        w = max(w, min(width, l.length * cw)); h += n * size
                    } else { w = max(w, l.length * cw); h += size }
                }
                return LuaTypes.wrap(Vector2(w, h))
            }
            "PreloadAsync" -> {
                val cb = a.arg(3)
                if (cb.isfunction() && a2.istable()) {
                    val ok = enumOrNil("AssetFetchStatus", "Success")
                    for (i in 1..a2.length()) {
                        val v = a2.get(i)
                        val id = v.udOrNull<Instance>()?.let { it.name } ?: v.tojstring()
                        try { cb.call(LuaValue.valueOf(id), ok) } catch (_: LuaError) {}
                    }
                }
                return LuaValue.NONE
            }
            "GetAssetFetchStatus" -> return enumOrNil("AssetFetchStatus", "Success")
            "GetListener" -> return LuaValue.varargsOf(enumOrNil("ListenerType", "Camera"), LuaValue.NIL)
            "SetListener" -> return LuaValue.NONE
            "GetEmotesMenuOpen", "GetInspectMenuEnabled", "GetGameplayPausedNotificationEnabled" -> return LuaValue.valueOf(guiFlags[name] ?: (name == "GetInspectMenuEnabled"))
            "SetEmotesMenuOpen" -> { guiFlags["GetEmotesMenuOpen"] = a2.toboolean(); return LuaValue.NONE }
            "SetInspectMenuEnabled" -> { guiFlags["GetInspectMenuEnabled"] = a2.toboolean(); return LuaValue.NONE }
            "SetGameplayPausedNotificationEnabled" -> { guiFlags["GetGameplayPausedNotificationEnabled"] = a2.toboolean(); return LuaValue.NONE }
            "CanUserChatAsync" -> return LuaValue.TRUE
            "ResetOrientationToIdentity", "SetIdentityOrientation" -> {
                val pv = api.callMethod("GetPivot", LuaValue.varargsOf(a.arg(1))).arg1().udOrNull<CFrame>() ?: return LuaValue.NONE
                api.callMethod("PivotTo", LuaValue.varargsOf(a.arg(1), LuaTypes.wrap(CFrame(pv.x, pv.y, pv.z))))
                return LuaValue.NONE
            }
            "BanAsync" -> {
                val cfg = a2
                if (!cfg.istable()) throw LuaError("Argument 1 missing or nil")
                val ids = cfg.get("UserIds")
                val me = rt.play?.player?.let { userId(it) }
                var hit = false
                if (ids.istable()) for (i in 1..ids.length()) if (ids.get(i).tolong() == me) hit = true
                val dur = cfg.get("Duration")
                com.leaf.lemonade.core.OutputLog.warn("Players:BanAsync applied" + if (hit) " (you were banned)" else "")
                if (hit && !(dur.isnumber() && dur.todouble() == 0.0)) rt.studio.main.post { rt.studio.stopPlay() }
                return LuaValue.NONE
            }
            "UnbanAsync" -> return LuaValue.NONE
            "GetBanHistoryAsync" -> return pagesOf(emptyList())
            "CreateHumanoidModelFromUserIdAsync" -> {
                val uid = a2.tolong()
                return asyncThen(rt, { userInfo(uid) }) { i -> rt.wrap(newModel(i?.name ?: "Player", i?.r15 ?: false)) }
            }
            "CreateHumanoidModelFromDescriptionAsync" -> {
                val r15 = ((a.arg(3).touserdata() as? EnumItemV)?.name ?: "R15") == "R15"
                return rt.wrap(newModel("Rig", r15))
            }
            "GetCharacterAppearanceAsync" -> return rt.wrap(com.leaf.lemonade.model.InstanceFactory.create("Model").also { it.name = "Appearance" })
            "GetHumanoidDescriptionFromOutfitIdAsync" -> return rt.wrap(com.leaf.lemonade.model.InstanceFactory.create("HumanoidDescription"))
            "GetProfileConfigurationFromUserIdAsync" -> return LuaTable()
            "GetCharacterAppearanceInfoAsync" -> {
                val uid = a2.tolong()
                return RobloxServices.webLookup(rt, {
                    val (code, bytes) = com.leaf.lemonade.net.Http.request("https://avatar.roblox.com/v1/users/$uid/avatar")
                    if (code !in 200..299) null else {
                        val o = JSONObject(String(bytes))
                        LuaTable().also { t ->
                            t.set("assets", tableOf(jsonRows(o, "assets").map { r ->
                                LuaTable().also { x ->
                                    x.set("id", r.optLong("id").toDouble()); x.set("name", r.optString("name"))
                                    val at = r.optJSONObject("assetType")
                                    x.set("assetType", LuaTable().also { y -> y.set("id", (at?.optLong("id") ?: 0L).toDouble()); y.set("name", at?.optString("name") ?: "") })
                                }
                            }))
                            val bc = LuaTable()
                            o.optJSONObject("bodyColors")?.let { j -> for (k in j.keys()) bc.set(k, j.optDouble(k)) }
                            t.set("bodyColors", bc)
                            val sc = LuaTable()
                            o.optJSONObject("scales")?.let { j -> for (k in j.keys()) sc.set(k, j.optDouble(k)) }
                            t.set("scales", sc)
                            t.set("playerAvatarType", o.optString("playerAvatarType", "R15"))
                            t.set("defaultPantsApplied", LuaValue.valueOf(o.optBoolean("defaultPantsApplied")))
                            t.set("defaultShirtApplied", LuaValue.valueOf(o.optBoolean("defaultShirtApplied")))
                            t.set("emotes", LuaTable())
                        }
                    }
                }) { throw LuaError("Players:GetCharacterAppearanceInfoAsync() failed because \"$uid\" is not a valid UserId") }
            }
            "GetBaseMaterialOverride" -> {
                val m = (a2.touserdata() as? EnumItemV)?.name ?: a2.tojstring()
                return LuaValue.valueOf(materialOverrides[inst]?.get(m) ?: "")
            }
            "SetBaseMaterialOverride" -> {
                val m = (a2.touserdata() as? EnumItemV)?.name ?: a2.tojstring()
                val v = a.arg(3).tojstring()
                val map = materialOverrides.getOrPut(inst) { HashMap() }
                if (v.isEmpty()) map.remove(m) else map[m] = v
                return LuaValue.NONE
            }
            "GetMaterialVariant" -> {
                val m = (a2.touserdata() as? EnumItemV)?.name ?: a2.tojstring()
                val n = a.arg(3).tojstring()
                val v = inst.children.firstOrNull { it.className == "MaterialVariant" && it.name == n && Enums.itemName("Material", (it["BaseMaterial"] as? com.leaf.lemonade.model.EnumValue)?.value ?: -1) == m }
                return rt.wrap(v)
            }
            "RemoveDefaultLoadingScreen", "RebalanceTeams", "SetInputDevice" -> return LuaValue.NONE
            "GetMixerTime" -> return LuaValue.valueOf(System.nanoTime() / 1e9)
            "GetCore" -> {
                val k = a2.tojstring()
                val v = if (coreSettings.containsKey(k)) coreSettings[k] else coreDefaults[k]
                return rt.toLua(v)
            }
            "DisplayBubble" -> {
                val target = a2.udOrNull<Instance>() ?: throw LuaError("Argument 1 missing or nil")
                val part = if (target.isA("BasePart")) target else target.findFirstChild("Head") ?: target.findFirstChildWhichIsA("BasePart", true)
                val msg = a.arg(3).tojstring()
                if (part != null) rt.play?.bubble(part, msg)
                return LuaValue.NONE
            }
            "CanUsersChatAsync", "CanUsersDirectChatAsync" -> {
                val out = LuaTable()
                if (a2.istable()) for (i in 1..a2.length()) out.set(LuaValue.valueOf(a2.get(i).tolong().toDouble()), LuaValue.TRUE)
                return out
            }
            "GetChatGroupsAsync" -> {
                val g = LuaTable()
                if (a2.istable()) for (i in 1..a2.length()) g.insert(0, a2.get(i))
                return tableOf(listOf(g))
            }
        }
        return ScriptExtras.call(this, rt, inst, name, a)
    }
}
