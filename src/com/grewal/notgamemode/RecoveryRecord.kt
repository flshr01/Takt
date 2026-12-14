// SPDX-License-Identifier: Apache-2.0
package com.grewal.notgamemode

import java.io.File
import java.io.RandomAccessFile

/** A boot-local alarm identity, also used as an inter-process lock. If a process
 * dies, its file lock is released. A busy receiver schedules another check instead
 * of assuming an in-flight thermal write has failed. */
class RecoveryRecord(private val file: File) {
    private fun locked(block: (RandomAccessFile, String?) -> Boolean): Boolean = runCatching {
        RandomAccessFile(file, "rw").use { data ->
            val lock = data.channel.tryLock() ?: return false
            try {
                val id = if (data.length() > 0L) runCatching { data.readUTF() }.getOrNull() else null
                block(data, id)
            } finally {
                lock.release()
            }
        }
    }.getOrDefault(false)

    fun replace(previous: String?, next: String, arm: () -> Boolean) = locked { data, id ->
        if ((previous != null && previous != id) || !arm()) false
        else {
            data.setLength(0)
            data.writeUTF(next)
            true
        }
    }

    fun owned(ticket: String, write: () -> Boolean) = locked { _, id ->
        ticket == id && write()
    }

    fun finish(ticket: String?, restore: () -> Boolean) = locked { data, id ->
        if (id != null && ticket != id) true
        else if (!restore()) false
        else {
            data.setLength(0)
            true
        }
    }
}
