package com.maalsi.blackout.app.mesh

import com.maalsi.blackout.p2p.PersistedTransmission
import com.maalsi.blackout.p2p.QueuePersistence
import com.maalsi.blackout.p2p.TransmissionKind
import java.io.File

/**
 * F7b — file-backed [QueuePersistence] for the transmission queue: jobs that
 * are still QUEUED/BROADCASTING/RELAYING when the process dies (crash, LMK,
 * reboot) are re-broadcast at the next start. Paired with
 * [BootCompletedReceiver] so the mesh itself comes back after a reboot.
 *
 * Format — one line per pending job, plain text in `transmissions.pending`
 * (filesDir, never backed up thanks to allowBackup=false):
 *
 * ```
 * <kindOrdinal>|<labelLen>|<labelUtf8>|<envelopeHex>|<durationMs>
 * ```
 *
 * The label is length-prefixed because alert/message labels can contain any
 * character; the envelope is hex (no Base64 dependency in this module, and
 * envelopes are small — ≤ ~250 B after fragmentation slicing is irrelevant
 * here, the full envelope is stored whole).
 *
 * Best-effort by contract: any I/O error is swallowed (the queue never
 * stalls on disk) — durability is a bonus, not a correctness requirement.
 */
class FileQueuePersistence(private val file: File) : QueuePersistence {

    override suspend fun load(): List<PersistedTransmission> {
        val lines = try {
            if (!file.exists()) return emptyList() else file.readLines()
        } catch (_: Exception) {
            return emptyList()
        }
        val jobs = mutableListOf<PersistedTransmission>()
        for (line in lines) {
            val parsed = decodeLine(line) ?: continue
            jobs += parsed
        }
        return jobs
    }

    override suspend fun save(jobs: List<PersistedTransmission>) {
        try {
            val content = jobs.joinToString("\n") { encodeLine(it) }
            // Write-then-rename so a crash mid-write cannot corrupt the file.
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(content)
            if (file.exists()) file.delete()
            tmp.renameTo(file)
        } catch (_: Exception) {
            // Best-effort durability — never propagate to the queue worker.
        }
    }

    private fun encodeLine(job: PersistedTransmission): String {
        val labelBytes = job.label.toByteArray(Charsets.UTF_8)
        val hex = job.envelope.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "${job.kind.ordinal}|${labelBytes.size}|${job.label}|$hex|${job.durationMs}"
    }

    private fun decodeLine(line: String): PersistedTransmission? = try {
        // kind|labelLen|label|hex|durationMs — label may contain '|' but not
        // newlines; parse positionally from both ends (labelLen resolves it).
        val first = line.indexOf('|')
        val last = line.lastIndexOf('|')
        if (first <= 0 || last <= first) return null
        val kind = TransmissionKind.entries.getOrNull(line.substring(0, first).toIntOrNull() ?: return null)
            ?: return null
        val durationMs = line.substring(last + 1).toLongOrNull() ?: return null
        val middle = line.substring(first + 1, last) // labelLen|label|hex
        val second = middle.indexOf('|')
        val labelLen = middle.substring(0, second).toIntOrNull() ?: return null
        val afterLabelLen = middle.substring(second + 1)
        if (afterLabelLen.length < labelLen + 1) return null
        val label = afterLabelLen.substring(0, labelLen)
        val hex = afterLabelLen.substring(labelLen + 1) // skip the '|'
        if (hex.length % 2 != 0 || hex.isEmpty()) return null
        val envelope = ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[2 * i], 16) shl 4) or
                Character.digit(hex[2 * i + 1], 16)).toByte()
        }
        PersistedTransmission(kind, label, envelope, durationMs)
    } catch (_: Exception) {
        null // corrupt line → skip it, keep the rest
    }

    companion object {
        fun create(directory: File): FileQueuePersistence =
            FileQueuePersistence(File(directory, "transmissions.pending"))
    }
}