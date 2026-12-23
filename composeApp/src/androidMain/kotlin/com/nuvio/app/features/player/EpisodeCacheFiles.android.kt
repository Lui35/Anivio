package com.nuvio.app.features.player

import android.util.AtomicFile
import java.io.File

internal actual object EpisodeCacheFiles {
    var directory: File? = null

    @Synchronized
    actual fun read(slot: String): String? {
        val file = File(directory ?: return null, slot)
        return if (file.exists()) AtomicFile(file).readFully().decodeToString() else null
    }

    @Synchronized
    actual fun write(slot: String, text: String) {
        val file = AtomicFile(File(directory ?: return, slot))
        val output = file.startWrite()
        try {
            output.write(text.encodeToByteArray())
            file.finishWrite(output)
        } catch (e: Exception) {
            file.failWrite(output)
            throw e
        }
    }
}
