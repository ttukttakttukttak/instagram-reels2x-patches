/*
 * Copyright (C) 2026 piko <https://github.com/crimera/piko>
 *
 * See the included NOTICE file for GPLv3 §7(b) terms that apply to this code.
 */

package app.crimera.patches.instagram.misc.reels

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.util.getReference
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.registersUsed
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.builder.BuilderOffsetInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableFieldReference
import com.android.tools.smali.dexlib2.immutable.reference.ImmutableMethodReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LockReels2xSpeedPatchTest {
    private val controller = "Lfixture/ClipsVideoPlayerController;"
    private val player = "Lfixture/VideoPlayer;"
    private val impl = "Lfixture/VideoPlayerImpl;"
    private val holder = "Lfixture/VideoHolder;"
    private val engine = "Lfixture/VideoEngine;"

    private fun mutableMethod(
        owner: String,
        name: String,
        params: List<String>,
        returnType: String,
        registers: Int,
        flags: Int,
        body: String,
    ): MutableMethod = MutableMethod(
        ImmutableMethod(
            owner,
            name,
            params.map { ImmutableMethodParameter(it, null, null) },
            returnType,
            flags,
            emptySet(),
            emptySet(),
            ImmutableMethodImplementation(registers, emptyList(), emptyList(), emptyList()),
        ),
    ).apply {
        addInstructions(0, body)
    }

    @Test
    fun `hooks direct 456 player interface, setter, resume item and label, prepare returns, and pause`() {
        val setter = mutableMethod(
            controller,
            "setPlaybackSpeed",
            listOf("Lkotlin/jvm/functions/Function1;", "F"),
            "V",
            registers = 5,
            flags = AccessFlags.PUBLIC.value,
            body = """
                iget-object v0, p0, $controller->player:$player
                if-eqz v0, :done
                invoke-interface { v0, p2 }, $player->setSpeed(F)V
                :done
                return-void
            """.trimIndent(),
        )
        val resume = mutableMethod(
            controller,
            "maybeResumePlayer",
            listOf("Lfixture/Item;", "Ljava/lang/String;", "Z"),
            "V",
            registers = 6,
            flags = AccessFlags.PRIVATE.value,
            body = """
                const-string v0, "ClipsVideoPlayerController.maybeResumePlayer playVideoInZeroMode: "
                iget-object v1, p0, $controller->player:$player
                if-eqz p3, :play
                invoke-interface { v1 }, $player->prepare()V
                :play
                invoke-interface { v1, p2, p3 }, $player->resume(Ljava/lang/String;Z)Z
                move-result v0
                return-void
            """.trimIndent(),
        )
        val prepare = mutableMethod(
            impl,
            "prepareVideo",
            listOf("Lfixture/Item;"),
            "Z",
            registers = 4,
            flags = AccessFlags.PUBLIC.value,
            body = """
                const-string v0, "ClipsVideoPlayer.prepareVideo autoPlayEnabled="
                if-eqz p1, :fail
                const/4 v1, 0x1
                return v1
                :fail
                const/4 v0, 0x0
                return v0
            """.trimIndent(),
        )
        val pause = mutableMethod(
            impl,
            "pause",
            listOf("Ljava/lang/String;"),
            "I",
            registers = 4,
            flags = AccessFlags.PUBLIC.value,
            body = """
                const-string v0, "ClipsVideoPlayer.pause"
                const/4 v1, 0x0
                return v1
            """.trimIndent(),
        )
        val stub = MutableMethod(
            ImmutableMethod(
                "Lapp/morphe/extension/instagram/patches/ReelsSpeed;",
                "setPlayerSpeed",
                listOf(ImmutableMethodParameter("Ljava/lang/Object;", null, null), ImmutableMethodParameter("F", null, null)),
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                emptySet(),
                emptySet(),
                ImmutableMethodImplementation(2, emptyList(), emptyList(), emptyList()),
            ),
        ).apply { addInstructions(0, "return-void") }

        val playIdx = resume.instructions.indexOfFirst { it.getReference<MethodReference>()?.name == "resume" }
        val prepareReturns = prepare.instructions.indices.filter { prepare.instructions[it].opcode == Opcode.RETURN }

        applyLockReels2xSites(
            LockReels2xSites(
                setter = setter,
                speedRegister = 4,
                playerSpeed = ImmutableMethodReference(player, "setSpeed", listOf("F"), "V"),
                speedOnInterface = true,
                playerType = player,
                playerPath = emptyList(),
                resume = resume,
                itemRegister = 3,
                playIndex = playIdx,
                playerRegister = 1,
                prepare = prepare,
                prepareReturns = prepareReturns,
                pause = pause,
                setPlayerSpeedStub = stub,
            ),
        )

        // 1. Stub casts p0 to player interface and calls setSpeed(F)V.
        assertEquals(
            listOf(Opcode.CHECK_CAST, Opcode.INVOKE_INTERFACE, Opcode.RETURN_VOID),
            stub.instructions.take(3).map { it.opcode },
        )
        assertEquals("$player->setSpeed(F)V", stub.instructions[1].getReference<MethodReference>().toString())

        // 2. Setter overrides p2 (v4) at index 0.
        assertEquals(Opcode.INVOKE_STATIC_RANGE, setter.instructions[0].opcode)
        assertEquals(listOf(4), setter.instructions[0].registersUsed)
        assertEquals(Opcode.MOVE_RESULT, setter.instructions[1].opcode)
        assertEquals(4, (setter.instructions[1] as OneRegisterInstruction).registerA)

        // 3. Resume passes item (v3) at index 0, calls onResume(v1) right before resume(), and branch lands on onResume.
        assertEquals("onItem", resume.instructions[0].getReference<MethodReference>()?.name)
        assertEquals(listOf(3), resume.instructions[0].registersUsed)
        val resumeHookIdx = resume.instructions.indexOfFirst { it.getReference<MethodReference>()?.name == "onResume" }
        assertTrue(resumeHookIdx > 0)
        assertEquals(listOf(1), resume.instructions[resumeHookIdx].registersUsed)
        assertEquals("resume", resume.instructions[resumeHookIdx + 1].getReference<MethodReference>()?.name)
        val branch = resume.instructions.first { it.opcode == Opcode.IF_EQZ } as BuilderOffsetInstruction
        assertEquals(resumeHookIdx, branch.target.location.index)

        // 4. Prepare checks return register before calling onPrepared(p0) on both return sites.
        val prepareHookIndices = prepare.instructions.indices.filter {
            prepare.instructions[it].getReference<MethodReference>()?.name == "onPrepared"
        }
        assertEquals(2, prepareHookIndices.size)
        for (idx in prepareHookIndices) {
            assertEquals(Opcode.IF_EQZ, prepare.instructions[idx - 1].opcode)
            val skipBranch = prepare.instructions[idx - 1] as BuilderOffsetInstruction
            assertEquals(idx + 1, skipBranch.target.location.index)
            assertEquals(Opcode.RETURN, prepare.instructions[idx + 1].opcode)
        }

        // 5. Pause calls onPlayerPause(p0, p1) at index 0.
        assertEquals(Opcode.INVOKE_STATIC_RANGE, pause.instructions[0].opcode)
        assertEquals("onPlayerPause", pause.instructions[0].getReference<MethodReference>()?.name)
        assertEquals(listOf(2, 3), pause.instructions[0].registersUsed)
    }

    @Test
    fun `stub walks cast and fields for 457-style player path`() {
        val stub = MutableMethod(
            ImmutableMethod(
                "Lapp/morphe/extension/instagram/patches/ReelsSpeed;",
                "setPlayerSpeed",
                listOf(ImmutableMethodParameter("Ljava/lang/Object;", null, null), ImmutableMethodParameter("F", null, null)),
                "V",
                AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
                emptySet(),
                emptySet(),
                ImmutableMethodImplementation(2, emptyList(), emptyList(), emptyList()),
            ),
        ).apply { addInstructions(0, "return-void") }

        val setter = mutableMethod(
            controller,
            "setPlaybackSpeed",
            listOf("Lkotlin/jvm/functions/Function1;", "F"),
            "V",
            registers = 5,
            flags = AccessFlags.PUBLIC.value,
            body = "return-void",
        )
        val resume = mutableMethod(
            controller,
            "maybeResumePlayer",
            listOf("Lfixture/Item;", "Ljava/lang/String;", "Z"),
            "V",
            registers = 6,
            flags = AccessFlags.PUBLIC.value or AccessFlags.STATIC.value,
            body = """
                invoke-interface { v1, p1, p2 }, $player->resume(Ljava/lang/String;Z)Z
                return-void
            """.trimIndent(),
        )

        applyLockReels2xSites(
            LockReels2xSites(
                setter = setter,
                speedRegister = 4,
                playerSpeed = ImmutableMethodReference(engine, "setSpeed", listOf("F"), "V"),
                speedOnInterface = false,
                playerType = player,
                playerPath = listOf(
                    ReelPlayerStep(impl, null),
                    ReelPlayerStep(null, ImmutableFieldReference(impl, "video", holder)),
                    ReelPlayerStep(null, ImmutableFieldReference(holder, "engine", engine)),
                ),
                resume = resume,
                itemRegister = 3,
                playIndex = 0,
                playerRegister = 1,
                prepare = null,
                prepareReturns = emptyList(),
                pause = null,
                setPlayerSpeedStub = stub,
            ),
        )

        assertEquals(
            listOf(
                Opcode.CHECK_CAST,
                Opcode.IGET_OBJECT,
                Opcode.IF_EQZ,
                Opcode.IGET_OBJECT,
                Opcode.IF_EQZ,
                Opcode.INVOKE_VIRTUAL,
                Opcode.RETURN_VOID,
            ),
            stub.instructions.take(7).map { it.opcode },
        )
        assertEquals("$engine->setSpeed(F)V", stub.instructions[5].getReference<MethodReference>().toString())
        assertEquals(6, (stub.instructions[2] as BuilderOffsetInstruction).target.location.index)
        assertEquals(6, (stub.instructions[4] as BuilderOffsetInstruction).target.location.index)
        assertEquals("onItem", resume.instructions[0].getReference<MethodReference>()?.name)
        assertEquals("onResume", resume.instructions[1].getReference<MethodReference>()?.name)
    }
}
