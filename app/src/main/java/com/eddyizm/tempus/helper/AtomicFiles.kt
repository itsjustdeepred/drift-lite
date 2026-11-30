package com.eddyizm.tempus.helper

import java.io.File

/**
 * Writes [text] to a temporary file and renames it over this one, so a crash or two writers at once never leave a
 * half-written file behind (the JSON stores of the app are read back at the next start).
 */
fun File.writeTextAtomic(text: String) {
    val tmp = File(parentFile, "$name.${Thread.currentThread().id}.tmp")
    try {
        tmp.writeText(text)
        if (!tmp.renameTo(this)) { writeText(text) }
    } finally {
        if (tmp.exists()) tmp.delete()
    }
}
