/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * Adapted from HushGram's KeepReelSpeedPatch and PlayerPath (https://github.com/SysAdminDoc/HushGram).
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.reels

import app.crimera.patches.common.parameterRegisterStart
import app.crimera.patches.instagram.misc.settings.settingsPatch
import app.crimera.patches.instagram.utils.Constants.COMPATIBILITY_INSTAGRAM
import app.crimera.patches.instagram.utils.Constants.PATCHES_DESCRIPTOR
import app.crimera.patches.instagram.utils.enableSettings
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.morphe.patcher.util.addInstructionsAtControlFlowLabel
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.smali.ExternalLabel
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.Instruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference

private const val PATCH_NAME = "Lock Reels at 2x speed"
private const val RESUME_PLAYER_TRACE = "ClipsVideoPlayerController.maybeResumePlayer playVideoInZeroMode: "
private const val PLAYER_PAUSE_TRACE = "ClipsVideoPlayer.pause"
private const val FUNCTION1 = "Lkotlin/jvm/functions/Function1;"
private const val STRING = "Ljava/lang/String;"
private const val OBJECT = "Ljava/lang/Object;"

private const val REELS_SPEED_CLASS = "$PATCHES_DESCRIPTOR/ReelsSpeed;"
private const val OVERRIDE_SPEED = "$REELS_SPEED_CLASS->overrideSpeed(F)F"
private const val ON_ITEM = "$REELS_SPEED_CLASS->onItem($OBJECT)V"
private const val ON_RESUME = "$REELS_SPEED_CLASS->onResume($OBJECT)V"
private const val ON_PREPARED = "$REELS_SPEED_CLASS->onPrepared($OBJECT)V"
private const val ON_PLAYER_PAUSE = "$REELS_SPEED_CLASS->onPlayerPause($OBJECT$STRING)V"
private const val SET_PLAYER_SPEED_STUB = "setPlayerSpeed"

private const val MAX_PLAYER_STEPS = 6
private val OBJECT_MOVES = setOf(Opcode.MOVE_OBJECT, Opcode.MOVE_OBJECT_FROM16, Opcode.MOVE_OBJECT_16)

private object ReelsMaybeResumePlayerFingerprint : Fingerprint(
    returnType = "V",
    filters = listOf(string(RESUME_PLAYER_TRACE)),
)

internal class ReelPlayerStep(val type: String?, val field: FieldReference?) {
    override fun toString() = type?.let { "cast to $it" } ?: "read of $field"
}

internal data class ReelPlayerPath(val player: String, val steps: List<ReelPlayerStep>)

internal class LockReels2xSites(
    val setter: MutableMethod,
    val speedRegister: Int,
    val playerSpeed: MethodReference,
    val speedOnInterface: Boolean,
    val playerType: String,
    val playerPath: List<ReelPlayerStep>,
    val resume: MutableMethod,
    val itemRegister: Int,
    val playIndex: Int,
    val playerRegister: Int,
    val prepare: MutableMethod?,
    val prepareReturns: List<Int>,
    val pause: MutableMethod?,
    val setPlayerSpeedStub: MutableMethod,
)

internal fun findLockReels2xSites(): LockReels2xSites {
    val resumeMatch = ReelsMaybeResumePlayerFingerprint.match()
    val resume = resumeMatch.method
    val controllerClass = resumeMatch.classDef
    if (resume.parameterTypes.isEmpty()) {
        refuse("${resume.text()} takes no reel item parameter")
    }
    val itemRegister = parameterRegisterStart(resume) + if (AccessFlags.STATIC.isSet(resume.accessFlags)) 0 else 1

    // ClipsVideoPlayerController.setPlaybackSpeed(Function1, float)V is its single instance method of that shape.
    val setters = controllerClass.methods.filter {
        !AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.returnType == "V" &&
            it.parameterTypes.map(Any::toString) == listOf(FUNCTION1, "F")
    }
    val setter = setters.singleOrNull()
        ?: refuse("expected one instance (Function1, float)V method in ${controllerClass.type}, found ${setters.size}")
    val setterCode = setter.implementation?.instructions?.toList().orEmpty()
    val speedReg = parameterRegisterStart(setter) + 2
    if (speedReg !in 0..255) {
        refuse("${setter.text()}'s speed parameter register v$speedReg exceeds move-result range")
    }

    val speedCalls = setterCode.indices.filter { at ->
        val call = setterCode[at].methodReference()
        call != null &&
            setterCode[at].isInstanceCall() &&
            call.returnType == "V" &&
            call.parameterTypes.map(Any::toString) == listOf("F") &&
            setterCode[at].invokeRegisters().getOrNull(1) == speedReg
    }
    val speedAt = speedCalls.singleOrNull()
        ?: refuse("${setter.text()} makes ${speedCalls.size} calls passing its float speed, expected 1")
    val playerSpeed = setterCode[speedAt].methodReference()!!
    val speedOnInterface = setterCode[speedAt].isInterfaceCall()

    val (playerType, playerPath) = receiverPath(setterCode, speedAt)
        ?: refuse("${setter.text()}'s speed call works on something other than a player interface reached through casts and fields")
    val playerClass = classDefByOrNull(playerType)
        ?: refuse("the player interface $playerType is not in the app")
    if (!AccessFlags.INTERFACE.isSet(playerClass.accessFlags) || !AccessFlags.PUBLIC.isSet(playerClass.accessFlags)) {
        refuse("the player $playerType is not a public interface")
    }
    requireReachable(playerSpeed, speedOnInterface, playerPath)

    // Find the player.resume(String, boolean)Z call inside maybeResumePlayer.
    val resumeCode = resume.implementation?.instructions?.toList().orEmpty()
    val plays = resumeCode.indices.filter { index ->
        val call = resumeCode[index].takeIf { it.isInterfaceCall() }?.methodReference()
        call != null &&
            call.definingClass == playerClass.type &&
            call.returnType == "Z" &&
            call.parameterTypes.map(Any::toString) == listOf(STRING, "Z")
    }
    val playIndex = plays.singleOrNull()
        ?: refuse("${resume.text()} makes ${plays.size} (String, boolean)Z calls on $playerType, expected 1")
    val playerRegister = resumeCode[playIndex].invokeRegisters().first()

    // Also hook ClipsVideoPlayer.prepareVideo (for auto-played reels) and ClipsVideoPlayer.pause(String)
    // (to reset per-reel manual 1x mode on out_of_playback_range scroll-away).
    var prepareMethod: MutableMethod? = null
    var prepareReturns: List<Int> = emptyList()
    var pauseMethod: MutableMethod? = null
    val prepareMatch = ReelPlayerPrepare.matchOrNull()
    if (prepareMatch != null &&
        !AccessFlags.STATIC.isSet(prepareMatch.method.accessFlags) &&
        playerClass.type in prepareMatch.originalClassDef.interfaces
    ) {
        val candidate = prepareMatch.method
        val code = candidate.implementation?.instructions?.toList().orEmpty()
        val thisReg = parameterRegisterStart(candidate)
        if (code.none { it.writesRegister(thisReg) }) {
            val returns = code.indices.filter { code[it].opcode == Opcode.RETURN }
            if (returns.isNotEmpty()) {
                prepareMethod = candidate
                prepareReturns = returns
            }
        }
        val pauseMatch = Fingerprint(
            definingClass = prepareMatch.originalClassDef.type,
            returnType = "I",
            parameters = listOf(STRING),
            filters = listOf(string(PLAYER_PAUSE_TRACE)),
        ).matchOrNull()
        if (pauseMatch != null && !AccessFlags.STATIC.isSet(pauseMatch.method.accessFlags)) {
            pauseMethod = pauseMatch.method
        }
    }

    val extensionClass = mutableClassDefBy(REELS_SPEED_CLASS)
    val stub = extensionClass.methods.singleOrNull {
        it.name == SET_PLAYER_SPEED_STUB &&
            it.returnType == "V" &&
            AccessFlags.STATIC.isSet(it.accessFlags) &&
            it.parameterTypes.map(Any::toString) == listOf(OBJECT, "F")
    } ?: refuse("$REELS_SPEED_CLASS has no static void $SET_PLAYER_SPEED_STUB(Object, float)")

    return LockReels2xSites(
        setter = setter,
        speedRegister = speedReg,
        playerSpeed = playerSpeed,
        speedOnInterface = speedOnInterface,
        playerType = playerType,
        playerPath = playerPath,
        resume = resume,
        itemRegister = itemRegister,
        playIndex = playIndex,
        playerRegister = playerRegister,
        prepare = prepareMethod,
        prepareReturns = prepareReturns,
        pause = pauseMethod,
        setPlayerSpeedStub = stub,
    )
}

internal fun applyLockReels2xSites(sites: LockReels2xSites) {
    // 1. Fill ReelsSpeed.setPlayerSpeed(Object, float) stub to invoke the Reels player's speed setter.
    val invokeOp = if (sites.speedOnInterface) "invoke-interface" else "invoke-virtual"
    val pathSmali = sites.playerPath.walk("p0", ":none")
    val castSmali = if (sites.playerPath.firstOrNull()?.type != null) "" else "check-cast p0, ${sites.playerType}\n"
    sites.setPlayerSpeedStub.addInstructions(
        0,
        """
            $castSmali$pathSmali$invokeOp { p0, p1 }, ${sites.playerSpeed.definingClass}->${sites.playerSpeed.name}(F)V
            :none
            return-void
        """.trimIndent(),
    )

    // 2. Intercept ClipsVideoPlayerController.setPlaybackSpeed(Function1, float):
    //    holding the edge toggles the current reel between 2x and 1x; reset calls keep that mode.
    sites.setter.addInstructions(
        0,
        """
            invoke-static/range { v${sites.speedRegister} .. v${sites.speedRegister} }, $OVERRIDE_SPEED
            move-result v${sites.speedRegister}
        """.trimIndent(),
    )

    // 3. In maybeResumePlayer, apply the active speed right before play (later index first),
    //    and hand over the reel item first thing before its register can be reused.
    sites.resume.addInstructionsAtControlFlowLabel(
        sites.playIndex,
        "invoke-static/range { v${sites.playerRegister} .. v${sites.playerRegister} }, $ON_RESUME",
    )
    sites.resume.addInstructions(
        0,
        "invoke-static/range { v${sites.itemRegister} .. v${sites.itemRegister} }, $ON_ITEM",
    )

    // 4. Apply 2x speed right before ClipsVideoPlayer.prepareVideo returns true, so freshly prepared
    //    or auto-played reels start at 2x without disturbing an active reel switched to 1x.
    val prepare = sites.prepare
    if (prepare != null) {
        for (retIdx in sites.prepareReturns.sortedDescending()) {
            val retReg = (prepare.getInstruction(retIdx) as OneRegisterInstruction).registerA
            prepare.addInstructionsAtControlFlowLabel(
                retIdx,
                """
                    if-eqz v$retReg, :piko_reels_speed_skip
                    invoke-static/range { p0 .. p0 }, $ON_PREPARED
                """.trimIndent(),
                ExternalLabel("piko_reels_speed_skip", prepare.getInstruction(retIdx)),
            )
        }
    }

    // 5. Reset per-reel manual 1x mode when scrolling away from the active reel (out_of_playback_range).
    sites.pause?.addInstructions(
        0,
        "invoke-static/range { p0 .. p1 }, $ON_PLAYER_PAUSE",
    )
}

@Suppress("unused")
val lockReels2xSpeedPatch = patch(
    name = PATCH_NAME,
    description = "Always plays Reels at 2x speed. Long-press the edge of a Reel to toggle the current Reel between 1x and 2x; scrolling to the next Reel automatically returns to 2x",
    default = true,
) {
    compatibleWith(COMPATIBILITY_INSTAGRAM)
    dependsOn(settingsPatch)

    execute {
        val sites = findLockReels2xSites()
        applyLockReels2xSites(sites)
        enableSettings("lockReels2xSpeed")
    }
}

private fun receiverPath(code: List<Instruction>, at: Int): ReelPlayerPath? {
    val register = code[at].invokeRegisters().firstOrNull() ?: return null
    var currentReg = register
    val steps = mutableListOf<ReelPlayerStep>()
    var before = at
    while (steps.size <= MAX_PLAYER_STEPS) {
        val writer = (before - 1 downTo 0).firstOrNull { code[it].writesObject(currentReg) } ?: return null
        val written = code[writer]
        before = writer
        if (written.opcode in OBJECT_MOVES) {
            currentReg = (written as TwoRegisterInstruction).registerB
            continue
        }
        val reference = (written as? ReferenceInstruction)?.reference
        val type = when (written.opcode) {
            Opcode.CHECK_CAST -> (reference as TypeReference).type
            Opcode.IGET_OBJECT -> (reference as FieldReference).type
            Opcode.MOVE_RESULT_OBJECT ->
                ((code.getOrNull(writer - 1) as? ReferenceInstruction)?.reference as? MethodReference)?.returnType
            else -> null
        } ?: return null
        if (classDefByOrNull(type)?.let { AccessFlags.INTERFACE.isSet(it.accessFlags) } == true) {
            return ReelPlayerPath(type, steps.reversed())
        }
        when (written.opcode) {
            Opcode.CHECK_CAST -> steps += ReelPlayerStep(type, null)
            Opcode.IGET_OBJECT -> {
                steps += ReelPlayerStep(null, reference as FieldReference)
                currentReg = (written as TwoRegisterInstruction).registerB
            }
            else -> return null
        }
    }
    return null
}

private fun requireReachable(
    call: MethodReference,
    onInterface: Boolean,
    path: List<ReelPlayerStep>,
) {
    for (step in path) {
        val owner = step.type ?: step.field!!.definingClass
        val ownerClass = classDefByOrNull(owner)
            ?: refuse("cannot reach $owner on the way to the player's speed setter")
        if (!AccessFlags.PUBLIC.isSet(ownerClass.accessFlags)) {
            refuse("$owner is not public")
        }
        val field = step.field ?: continue
        val declared = ownerClass.fields.singleOrNull { it.name == field.name && it.type == field.type }
        if (declared == null || !AccessFlags.PUBLIC.isSet(declared.accessFlags) || AccessFlags.STATIC.isSet(declared.accessFlags)) {
            refuse("$field is not a public instance field")
        }
    }
    val callClass = classDefByOrNull(call.definingClass)
        ?: refuse("player speed owner ${call.definingClass} is not in the app")
    if (!AccessFlags.PUBLIC.isSet(callClass.accessFlags)) {
        refuse("player speed owner ${callClass.type} is not public")
    }
    val method = callClass.methods.singleOrNull {
        it.name == call.name && it.parameterTypes.map(Any::toString) == listOf("F") && it.returnType == "V"
    } ?: refuse("${callClass.type} does not declare ${call.name}(F)V")
    if (onInterface != AccessFlags.INTERFACE.isSet(callClass.accessFlags) || !AccessFlags.PUBLIC.isSet(method.accessFlags)) {
        refuse("${call.definingClass}->${call.name}(F)V is not a public method reachable from the extension")
    }
}

private fun List<ReelPlayerStep>.walk(register: String, none: String): String = joinToString("") { step ->
    step.type?.let { "check-cast $register, $it\n" }
        ?: "iget-object $register, $register, ${step.field}\nif-eqz $register, $none\n"
}

private fun refuse(detail: String): Nothing = throw PatchException("$PATCH_NAME: $detail")

private fun Instruction.methodReference(): MethodReference? =
    (this as? ReferenceInstruction)?.reference as? MethodReference

private fun Instruction.isInterfaceCall(): Boolean =
    opcode == Opcode.INVOKE_INTERFACE || opcode == Opcode.INVOKE_INTERFACE_RANGE

private fun Instruction.isInstanceCall(): Boolean =
    isInterfaceCall() || opcode == Opcode.INVOKE_VIRTUAL || opcode == Opcode.INVOKE_VIRTUAL_RANGE

private fun Instruction.invokeRegisters(): List<Int> = when (this) {
    is RegisterRangeInstruction -> (startRegister until startRegister + registerCount).toList()
    is FiveRegisterInstruction -> listOf(registerC, registerD, registerE, registerF, registerG).take(registerCount)
    else -> emptyList()
}

private fun Instruction.writesObject(register: Int): Boolean =
    opcode.setsRegister() && (this as? OneRegisterInstruction)?.registerA == register

private fun Instruction.writesRegister(register: Int): Boolean {
    if (!opcode.setsRegister()) return false
    val destination = (this as? OneRegisterInstruction)?.registerA ?: return false
    return destination == register || (opcode.setsWideRegister() && destination + 1 == register)
}

private fun Method.text(): String = "$definingClass->$name(${parameterTypes.joinToString("")})$returnType"
