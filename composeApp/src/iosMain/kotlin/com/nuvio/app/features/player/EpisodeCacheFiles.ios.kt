package com.nuvio.app.features.player

import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*

@OptIn(ExperimentalForeignApi::class)
internal actual object EpisodeCacheFiles {
    private val directory by lazy {
        val root = NSSearchPathForDirectoriesInDomains(NSCachesDirectory, NSUserDomainMask, true).first() as String
        "$root/episode-metadata"
    }

    actual fun read(slot: String): String? =
        NSString.stringWithContentsOfFile("$directory/$slot", NSUTF8StringEncoding, null)

    actual fun write(slot: String, text: String) {
        if (NSFileManager.defaultManager.createDirectoryAtPath(directory, true, null, null)) {
            NSString.create(string = text).writeToFile("$directory/$slot", true, NSUTF8StringEncoding, null)
        }
    }
}
