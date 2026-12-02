package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.core.OutputLog
import com.leaf.lemonade.model.Instance
import com.leaf.lemonade.model.Vector3

object ScriptExtras {
    val own: List<Pair<String, Set<String>>> = listOf(
        "MarketplaceService" to setOf("PromptBundlePurchase", "PromptSubscriptionPurchase", "PromptCancelSubscription", "PromptBulkPurchase",
            "PromptNativePurchase", "PromptRobloxPurchase", "PlayerCanMakePurchases", "IsPurchaseSimulated", "ClearProductInfoCaches",
            "GetRobuxBalance", "GetUserSubscriptionStatusAsync", "GetUserSubscriptionDetailsAsync", "GetUserSubscriptionPaymentHistoryAsync",
            "GetDeveloperProductsAsync", "GetSubscriptionProductInfoAsync", "UserOwnsBundleAsync", "OpenShop"),
        "UserInputService" to setOf("GetPlatform", "GetDeviceType", "GetDeviceAcceleration", "GetDeviceGravity", "GetDeviceRotation", "GetPasteText",
            "RecenterUserHeadCFrame", "GetUserCFrame", "SetNavigationGamepad", "GetDeviceLevel"),
        "RunService" to setOf("IsResimulating", "GetPhysicsStepId", "GetPredictionStatus", "GetRobloxVersion", "GetCoreScriptVersion", "IsTeamTest",
            "IsTeamCreateViewer", "GetRobloxGuiFocused", "BindToSimulationParallel", "BindToAnimationParallel", "GetTotalScriptPlusExecutionTime",
            "GetRobloxClientChannel"),
        "Player" to setOf("GetFriendStatus", "HasBlockedPlayer", "GetBlockListInitialized", "GetUnder13", "IsVerified", "GetGlobalUserId",
            "GetGameSessionID", "AddToBlockList", "HasSpawnEffectPlayed", "ClearCachedAvatarAppearance"),
        "GuiService" to setOf("GetBrickCount", "ClearError", "GetClosestDialogToPosition", "GetClosestVisibleDialogToPosition", "ForceTenFootInterface",
            "GetAutoUIScaleHundredths", "GetEffectiveUIScaleHundredths", "BroadcastNotification", "DismissNotification", "AddCenterDialog"),
        "ContextActionService" to setOf("GetAllBoundActionInfo", "GetBoundActionInfo", "GetAllBoundCoreActionInfo", "GetBoundCoreActionInfo",
            "GetCurrentLocalToolIcon", "BindActivate", "UnbindActivate", "BindCoreAction", "UnbindCoreAction", "BindCoreActionAtPriority", "FireActionButtonFoundSignal"),
        "Animator" to setOf("GetTrackByAnimationId"),
        "LogService" to setOf("Log", "Warn", "Error"),
        "TeleportService" to setOf("TeleportCancel", "TeleportReconnect", "TeleportSwitchServer", "GetThirdPartyTeleportInfo"),
        "Path2D" to PathApi.methods,
        "Path3D" to PathApi.methods,
        "VRService" to setOf("GetUserCFrameEnabled", "GetTouchpadMode", "SetTouchpadMode", "RequestNavigation", "IsVRAppBuild"),
    )

    fun handles(inst: Instance, name: String): Boolean = own.any { name in it.second && inst.isA(it.first) } || EngineLibrary.handles(inst, name)

    private fun enumItem(type: String, name: String): LuaValue = LuaTypes.enumItem(type, name) ?: LuaValue.NIL

    private fun finished(rt: LuaRuntime, inst: Instance, event: String, a: Varargs, idArg: Int): Varargs {
        val player = a.arg(1).udOrNull<Instance>()
        val uid = (player?.get("UserId") as? Number)?.toDouble() ?: 0.0
        rt.fire(inst, event, LuaValue.valueOf(uid), a.arg(idArg), LuaValue.FALSE)
        return LuaValue.NONE
    }

    fun call(api: InstanceApi, rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        EngineLibrary.call(api, rt, inst, name, a)?.let { return it }
        if (inst.className == "Path2D" || inst.className == "Path3D") PathApi.call(rt, inst, name, a)?.let { return it }
        val a2 = a.arg(2)
        when (name) {
            "PromptBundlePurchase" -> return finished(rt, inst, "PromptBundlePurchaseFinished", a, 2)
            "PromptSubscriptionPurchase" -> { OutputLog.info("Subscription prompts are not available in Studio playtests"); return LuaValue.NONE }
            "PromptCancelSubscription", "PromptBulkPurchase", "PromptNativePurchase", "PromptRobloxPurchase", "OpenShop", "ClearProductInfoCaches" -> return LuaValue.NONE
            "PlayerCanMakePurchases" -> return LuaValue.TRUE
            "IsPurchaseSimulated" -> return LuaValue.TRUE
            "GetRobuxBalance" -> return LuaValue.valueOf(0.0)
            "UserOwnsBundleAsync" -> return LuaValue.FALSE
            "GetUserSubscriptionStatusAsync" -> return LuaTable().also { it.set("IsSubscribed", LuaValue.FALSE); it.set("IsRenewing", LuaValue.FALSE) }
            "GetUserSubscriptionDetailsAsync", "GetUserSubscriptionPaymentHistoryAsync", "GetSubscriptionProductInfoAsync" -> return LuaTable()
            "GetDeveloperProductsAsync" -> {
                val list = LuaTable()
                val page = LuaTable()
                page.set("GetCurrentPage", fnv { list })
                page.set("AdvanceToNextPageAsync", fnv { LuaValue.NONE })
                page.set("IsFinished", LuaValue.TRUE)
                return page
            }

            "GetPlatform" -> return enumItem("Platform", "Android")
            "GetDeviceType" -> return enumItem("DeviceType", "Phone")
            "GetDeviceAcceleration", "GetDeviceGravity" -> return LuaTable().also {
                it.set("Position", LuaTypes.wrap(Vector3(0f, if (name == "GetDeviceGravity") -1f else 0f, 0f)))
                it.set("Rotation", LuaTypes.wrap(Vector3(0f, 0f, 0f)))
            }
            "GetDeviceRotation" -> return LuaValue.varargsOf(LuaTable().also { it.set("Position", LuaTypes.wrap(Vector3(0f, 0f, 0f))) }, LuaTypes.wrap(com.leaf.lemonade.model.CFrame.IDENTITY))
            "GetDeviceLevel" -> return LuaValue.valueOf(0.0)
            "GetPasteText" -> return LuaValue.valueOf("")
            "RecenterUserHeadCFrame", "SetNavigationGamepad", "SetTouchpadMode", "RequestNavigation" -> return LuaValue.NONE
            "GetUserCFrame" -> return LuaTypes.wrap(com.leaf.lemonade.model.CFrame.IDENTITY)
            "GetUserCFrameEnabled", "IsVRAppBuild" -> return LuaValue.FALSE
            "GetTouchpadMode" -> return enumItem("VRTouchpadMode", "Touch")

            "IsResimulating", "IsTeamTest", "IsTeamCreateViewer", "GetRobloxGuiFocused" -> return LuaValue.FALSE
            "GetPhysicsStepId" -> return LuaValue.valueOf((System.nanoTime() / 16_666_667L).toDouble())
            "GetPredictionStatus" -> return enumItem("PredictionStatus", "Disabled")
            "GetRobloxVersion" -> return LuaValue.valueOf("0.700.0.7000000")
            "GetCoreScriptVersion" -> return LuaValue.valueOf("0.700.0")
            "GetRobloxClientChannel" -> return LuaValue.valueOf("LIVE")
            "GetTotalScriptPlusExecutionTime" -> return LuaValue.valueOf(0.0)
            "BindToSimulationParallel", "BindToAnimationParallel" -> return LuaValue.NONE

            "GetFriendStatus" -> return enumItem("FriendStatus", "NotFriend")
            "HasBlockedPlayer", "GetUnder13", "HasSpawnEffectPlayed" -> return LuaValue.FALSE
            "GetBlockListInitialized", "IsVerified" -> return LuaValue.TRUE
            "GetGlobalUserId" -> return LuaValue.valueOf(((inst["UserId"] as? Number) ?: 0).toDouble())
            "GetGameSessionID" -> return LuaValue.valueOf(rt.hashCode().toString())
            "AddToBlockList", "ClearCachedAvatarAppearance" -> return LuaValue.NONE

            "GetBrickCount" -> return LuaValue.valueOf(rt.dm.workspace.descendants().count { it.isA("BasePart") }.toDouble())
            "ClearError", "ForceTenFootInterface", "BroadcastNotification", "DismissNotification", "AddCenterDialog" -> return LuaValue.NONE
            "GetClosestDialogToPosition", "GetClosestVisibleDialogToPosition" -> {
                val p = a2.udOrNull<Vector3>() ?: return LuaValue.NIL
                var best: Instance? = null
                var bd = Float.MAX_VALUE
                for (d in rt.dm.workspace.descendants()) {
                    if (d.className != "Dialog") continue
                    val part = d.parent?.takeIf { it.isA("BasePart") } ?: d.parent?.findFirstChildWhichIsA("BasePart", true) ?: continue
                    val pos = com.leaf.lemonade.model.PartData.cframe(part).position
                    val dist = (pos - p).magnitude
                    if (dist < bd) { bd = dist; best = d }
                }
                return rt.wrap(best)
            }
            "GetAutoUIScaleHundredths", "GetEffectiveUIScaleHundredths" -> return LuaValue.valueOf(100.0)

            "GetAllBoundActionInfo" -> return rt.play?.contextActions?.allInfo() ?: LuaTable()
            "GetBoundActionInfo" -> return rt.play?.contextActions?.get(a2.tojstring())?.let { rt.play!!.contextActions.info(it) } ?: LuaTable()
            "GetAllBoundCoreActionInfo" -> return rt.play?.contextActions?.allCoreInfo() ?: LuaTable()
            "GetBoundCoreActionInfo" -> return rt.play?.contextActions?.getCore(a2.tojstring())?.let { rt.play!!.contextActions.info(it) } ?: LuaTable()
            "GetCurrentLocalToolIcon" -> return LuaValue.NIL
            "BindActivate", "UnbindActivate", "FireActionButtonFoundSignal" -> return LuaValue.NONE
            "BindCoreAction", "BindCoreActionAtPriority" -> { rt.play?.contextActions?.bind(a, name == "BindCoreActionAtPriority", true); return LuaValue.NONE }
            "UnbindCoreAction" -> { rt.play?.contextActions?.unbindCore(a2.tojstring()); return LuaValue.NONE }

            "GetTrackByAnimationId" -> {
                val id = a2.tojstring()
                val tracks = api.animatorCall(inst, "GetPlayingAnimationTracks", LuaValue.NONE)
                if (tracks is LuaTable) for (i in 1..tracks.length()) {
                    val t = tracks.get(i)
                    val an = t.get("Animation").udOrNull<Instance>()
                    if (an != null && an["AnimationId"]?.toString() == id) return t
                }
                return LuaValue.NIL
            }

            "Log", "Warn", "Error" -> {
                val msg = (1..a.narg()).joinToString(" ") { a.arg(it).tojstring() }
                if (name == "Warn") OutputLog.warn(msg) else if (name == "Error") OutputLog.error(msg) else OutputLog.info(msg)
                return LuaValue.NONE
            }

            "TeleportCancel", "TeleportReconnect", "TeleportSwitchServer" -> return LuaValue.NONE
            "GetThirdPartyTeleportInfo" -> return LuaValue.NIL
        }
        return null
    }
}
