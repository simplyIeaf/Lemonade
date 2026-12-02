package com.leaf.lemonade.lua

import com.leaf.lemonade.luau.LuaError
import com.leaf.lemonade.luau.LuaTable
import com.leaf.lemonade.luau.LuaValue
import com.leaf.lemonade.luau.Varargs
import com.leaf.lemonade.model.Instance
import java.util.WeakHashMap

object EngineLibrary {
    val own: List<Pair<String, Set<String>>> = listOf(
        "UserSettings" to setOf("IsUserFeatureEnabled"),
        "Instance" to setOf("GetStyled", "GetStyledPropertyChangedSignal"),
        "Actor" to setOf("BindToMessage", "BindToMessageParallel", "SendMessage"),
        "PlayerScripts" to setOf(
            "RegisterComputerCameraMovementMode", "RegisterComputerMovementMode", "RegisterTouchCameraMovementMode", "RegisterTouchMovementMode",
            "ClearComputerCameraMovementModes", "ClearComputerMovementModes", "ClearTouchCameraMovementModes", "ClearTouchMovementModes",
        ),
    )

    fun handles(inst: Instance, name: String): Boolean = own.any { name in it.second && inst.isA(it.first) }

    private val userFeatures: Map<String, Boolean> = mapOf(
        "UserAllowAbilityControls" to true, "UserAllowAbilityControlsBonus" to true, "UserAnimateRemoveEmoteChatHook" to false,
        "UserAnimationAbilityManagerFixed" to false, "UserClickToMoveSupportAgentCanClimb2" to true, "UserCurrentCameraUpdate2" to true,
        "UserDynamicThumbstickSafeAreaUpdate" to true, "UserExcludeNonCollidableForPathfinding" to true, "UserFixCameraFPError" to true,
        "UserFixOrbitalCameraAzimuth" to true, "UserFixStuckShiftLock" to true, "UserFixVRCameraGamepadReset" to true,
        "UserFixVRImmersionAutoRotate" to false, "UserPlayerConnectionMemoryLeak" to true, "UserPlayerScriptsSupportMicroGamepad" to true,
        "UserPlayerScriptsSupportTVRemoteKeycodes" to true, "UserPSFixCameraControllerReset" to true, "UserPSSinkUnknownTouchEvents" to false,
        "UserPSTextboxResetCameraInput" to true, "UserRaycastUpdateAPI2" to true, "UserVRRecenterOnExternalTeleport" to true,
        "UserAnimateScaleRun" to true, "UserBetterHandlingVehicleInputStates" to true, "UserClickToMoveFollowPathRefactor" to true,
        "UserFixMovementCameraStraightDown" to true, "UserFixZoomClampingIssues" to true, "UserMakeThumbstickDynamic" to false,
        "UserNavigationClickToMoveSkipPassedWaypoints" to true, "UserNewPoppercam4" to true, "UserNoMoreKeyboardPan" to true,
        "UserNoUpdateOnLoop" to true, "UserPointerActionsInPlayerScripts" to false, "UserPoppercamLooseOpacityThreshold" to true,
        "UserTheMovementModeInquisition" to true, "UserThirdGamepadZoomStep" to true, "UserTouchSensitivityAdjust" to true,
        "UserAbilitiesUserInterfaceA" to true, "UserAbilitiesUserInterfaceB" to true, "UserAbilitiesUserInterfaceC" to false,
        "UserCCLNoSwimAnimationsFix" to true, "UserControlModuleDisabledUpdate" to false, "UserDisableForceLocalHumanoidPrediction" to true,
        "UserDoubleJumpButtonFix" to true, "UserNavigationClickToMoveNoDirectPath" to true, "UserPSIASClickToMoveRelaxTeleport" to true,
        "UserPSUseBindToAnimation" to true, "UserPlayerScriptsBindActivateOnIAS" to true, "UserPlayerScriptsCCLIntegrationD" to true,
        "UserPlayerScriptsCCLIntegrationDGA" to false, "UserPlayerScriptsClassicThumbstickRenameUI" to true,
        "UserPlayerScriptsFixSAuthRenderStepMove" to true, "UserPlayerScriptsFixTouchJumpVisibility" to true,
        "UserPlayerScriptsImportWaitForAbilitiesFolder" to false, "UserPlayerScriptsPlayerControlState2" to true,
        "UserPlayerScriptsPlayerControlState2GA" to false, "UserPlayerScriptsRefactor1" to true, "UserPlayerScriptsRefactor2" to true,
        "UserPlayerScriptsResetDTTouchOnCreate" to true, "UserPlayerScriptsTaskDeferSimulation" to true,
        "UserServerAuthorityDontSetAutoRotate" to true, "UserVRFixCameraCloseArticulation" to true, "UserVRSkipOcclusionInFirstPerson" to true,
    )

    private class Conn(val fn: LuaValue) { var connected = true }

    private val topics = WeakHashMap<Instance, HashMap<String, ArrayList<Conn>>>()
    private val modes = WeakHashMap<Instance, HashMap<String, ArrayList<LuaValue>>>()

    private fun bindMessage(inst: Instance, a: Varargs): Varargs {
        val topicV = a.arg(2)
        if (!topicV.isstring()) throw LuaError("Unable to cast value to std::string")
        val fn = a.arg(3)
        if (!fn.isfunction()) throw LuaError("Attempt to bind a non-function to message '${topicV.tojstring()}'")
        val conn = Conn(fn)
        val list = synchronized(topics) { topics.getOrPut(inst) { HashMap() }.getOrPut(topicV.tojstring()) { ArrayList() } }
        synchronized(list) { list.add(conn) }
        val t = LuaTable()
        t.set("Connected", LuaValue.TRUE)
        val disconnect = fnv {
            conn.connected = false
            t.set("Connected", LuaValue.FALSE)
            synchronized(list) { list.remove(conn) }
            LuaValue.NONE
        }
        t.set("Disconnect", disconnect)
        t.set("disconnect", disconnect)
        return t
    }

    private fun sendMessage(rt: LuaRuntime, inst: Instance, a: Varargs): Varargs {
        val topicV = a.arg(2)
        if (!topicV.isstring()) throw LuaError("Unable to cast value to std::string")
        val topic = topicV.tojstring()
        val args = a.subargs(3)
        rt.mainQueue.add {
            val list = synchronized(topics) { topics[inst]?.get(topic) }
            if (list != null) for (c in synchronized(list) { ArrayList(list) }) if (c.connected) rt.spawn(c.fn, args)
        }
        return LuaValue.NONE
    }

    private val modeEvents = mapOf(
        "RegisterComputerCameraMovementMode" to ("ComputerCamera" to "ComputerCameraMovementModeRegistered"),
        "RegisterComputerMovementMode" to ("ComputerMovement" to "ComputerMovementModeRegistered"),
        "RegisterTouchCameraMovementMode" to ("TouchCamera" to "TouchCameraMovementModeRegistered"),
        "RegisterTouchMovementMode" to ("TouchMovement" to "TouchMovementModeRegistered"),
    )
    private val modeClears = mapOf(
        "ClearComputerCameraMovementModes" to "ComputerCamera", "ClearComputerMovementModes" to "ComputerMovement",
        "ClearTouchCameraMovementModes" to "TouchCamera", "ClearTouchMovementModes" to "TouchMovement",
    )

    fun call(api: InstanceApi, rt: LuaRuntime, inst: Instance, name: String, a: Varargs): Varargs? {
        when (name) {
            "GetStyled", "GetStyledPropertyChangedSignal" -> {
                val p = a.arg(2)
                if (!p.isstring()) throw LuaError("Argument 1 missing or nil")
                val prop = p.tojstring()
                val known = inst.props.containsKey(prop) || DumpApi.property(rt, inst.className, prop) != null
                if (!known) throw LuaError(if (name == "GetStyled") "GetStyled(): No such property named `$prop`" else "$prop is not a valid property name.")
                return if (name == "GetStyled") api.index(inst, prop) else api.signal(inst, "Changed:$prop")
            }
            "IsUserFeatureEnabled" -> {
                val flag = a.arg(2).tojstring()
                val v = userFeatures[flag] ?: throw LuaError("Flag $flag does not exist")
                return LuaValue.valueOf(v)
            }
            "BindToMessage", "BindToMessageParallel" -> return bindMessage(inst, a)
            "SendMessage" -> return sendMessage(rt, inst, a)
        }
        modeEvents[name]?.let { (bucket, event) ->
            val mode = a.arg(2)
            if (mode.isnil()) return LuaValue.NONE
            val list = synchronized(modes) { modes.getOrPut(inst) { HashMap() }.getOrPut(bucket) { ArrayList() } }
            if (list.any { it.raweq(mode) || it == mode }) return LuaValue.NONE
            list.add(mode)
            rt.fire(inst, event, mode)
            return LuaValue.NONE
        }
        modeClears[name]?.let { bucket ->
            synchronized(modes) { modes[inst]?.get(bucket)?.clear() }
            return LuaValue.NONE
        }
        return null
    }
}
