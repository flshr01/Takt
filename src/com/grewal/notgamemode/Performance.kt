/*
 * SPDX-License-Identifier: Apache-2.0
 * Takt, 2026.
 */

package com.grewal.notgamemode

import java.io.File

/** Software presets for peridot, using only the facilities present on the running kernel. */
object ZenProfiles {
    val choices = listOf("eco", "balanced", "performance", "plus", "custom")
    fun resolve(profile: AppProfile, levels: List<Int>, hasKProfile: Boolean): AppProfile {
        fun kp(mode: Int) = if (hasKProfile) mode else 0
        // Leave the user's touch opt-in untouched. Only select the fast reporting
        // flag inside an already enabled game touch session.
        val gentle = profile.touch.copy(fast = false)
        val quick = profile.touch.copy(fast = true)
        return when (profile.zen) {
            "eco" -> profile.copy(thermal = "eco", touch = gentle, kernelMode = kp(1),
                gpu = GpuRange(maxHz = levels.getOrNull(levels.size * 2 / 3) ?: 0))
            "balanced" -> profile.copy(thermal = "normal", touch = gentle, kernelMode = kp(2), gpu = GpuRange())
            "performance" -> profile.copy(thermal = "game", touch = quick, kernelMode = kp(3), gpu = GpuRange())
            "plus" -> profile.copy(thermal = "game", touch = quick, kernelMode = kp(3),
                gpu = GpuRange(minHz = levels.getOrNull(levels.size / 2) ?: 0))
            else -> profile
        }
    }
}

interface KernelNode {
    fun read(): Int?
    fun write(mode: Int): Boolean
}

/** Mode 0 is a real system baseline. A missing or inaccessible node is null. */
object KProfile : KernelNode by KProfileNode(File("/sys/kernel/kprofiles/kp_mode"))

internal class KProfileNode(private val file: File) : KernelNode {
    override fun read() = runCatching {
        if (!file.canRead() || !file.canWrite()) null
        else file.readText().trim().toIntOrNull()?.takeIf { it in 0..3 }
    }.getOrNull()

    override fun write(mode: Int): Boolean {
        if (mode !in 0..3 || read() == null) return false
        return runCatching { file.writeText(mode.toString()); read() == mode }.getOrDefault(false)
    }
}

data class KernelChange(val before: Int, val requested: Int)

/** Just the two values needed for rollback. Never reapply a request after a restart. */
class KernelJournal(private val file: File, private val boot: () -> Int) {
    fun load(): KernelChange? {
        if (!file.isFile) return null
        val parts = file.readText().split(' ').map { it.toIntOrNull() ?: return null }
        if (parts.size != 3 || parts[0] < 0 || parts[0] != boot() ||
            parts[1] !in 0..3 || parts[2] !in 1..3 || parts[1] == parts[2]) return null
        return KernelChange(parts[1], parts[2])
    }

    fun save(change: KernelChange?): Boolean = runCatching {
        if (change == null) return !file.exists() || file.delete()
        val id = boot()
        if (id < 0) return false
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.outputStream().use {
            it.write("$id ${change.before} ${change.requested}".toByteArray())
            it.fd.sync()
        }
        tmp.renameTo(file)
    }.getOrDefault(false)
}

class KernelSession(
    private val node: KernelNode = KProfile,
    private val journal: KernelJournal? = null,
) {
    private var change: KernelChange? = null
    private var loaded = journal == null
    private var owner: String? = null
    private var selected = 0
    private var yielded = false
    private var preexisting: Int? = null

    fun update(pkg: String?, mode: Int) {
        if (pkg == null || mode !in 1..3) {
            clear()
            return
        }
        if (pkg != owner || mode != selected) {
            if (!clear()) return
            owner = pkg
            selected = mode
        }
        request(mode)
    }

    /** Switch ownership only once per sleep interval, even when other cleanup retries.
     * Keep an owned Eco request and its original rollback record across process death. */
    fun screenOff(): Boolean {
        if (owner != SCREEN_OFF) {
            if (!load()) return false
            if (change?.requested != 1 && !restore()) return false
            owner = SCREEN_OFF
            selected = 1
        }
        return request(1)
    }

    // False means a rollback is still pending. An unavailable or rejected optional
    // request with no outstanding write must not start a polling loop in sleep.
    private fun request(mode: Int): Boolean {
        if (yielded) return restore()
        val current = node.read() ?: return true
        // A matching baseline is not ours. A later change belongs to another writer,
        // including a change first observed when switching to screen-off Eco.
        if (preexisting != null && current != preexisting) {
            yielded = true
            return true
        }
        if (current == mode) {
            if (change == null) preexisting = current
            return true
        }
        if (change != null) {
            // A different settings manager took control. Do not fight it.
            yielded = true
            return forget()
        }
        preexisting = null
        val next = KernelChange(current, mode)
        if (journal?.save(next) == false) {
            yielded = true
            return true
        }
        // A failed return can mean the write succeeded but readback failed.
        change = next
        if (!node.write(mode)) {
            yielded = true
            return restore()
        }
        return true
    }

    private fun forget(): Boolean {
        if (journal?.save(null) == false) return false
        change = null
        return true
    }

    private fun restore(): Boolean {
        val pending = change ?: return true
        val current = node.read() ?: return false
        if (current != pending.requested) {
            yielded = true
        } else if (!node.write(pending.before) && node.read() != pending.before) return false
        return forget()
    }

    private fun load(): Boolean {
        if (!loaded) {
            change = runCatching { journal?.load() }.getOrElse { return false }
            loaded = true
        }
        return true
    }

    fun clear(): Boolean {
        if (!load() || !restore()) return false
        owner = null
        selected = 0
        preexisting = null
        yielded = false
        return true
    }

    private companion object {
        const val SCREEN_OFF = "@screen_off"
    }
}
