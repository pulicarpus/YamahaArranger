package com.yourapp.yamahaarranger.audio

import com.yourapp.yamahaarranger.chord.ChordMode
import java.io.File

/** One-line text file with the chosen chord fingering (enum name). Missing/unreadable/garbage = null: the app keeps its own default. */
class ChordModeStore(private val file: File) {
    fun read(): ChordMode? = try { if (file.isFile) ChordMode.valueOf(file.readText().trim()) else null } catch (_: Exception) { null }
    fun write(mode: ChordMode) {
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(mode.name)
        if (!tmp.renameTo(file)) { file.writeText(mode.name); tmp.delete() }
    }
}
