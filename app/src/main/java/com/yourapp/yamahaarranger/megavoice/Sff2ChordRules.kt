package com.yourapp.yamahaarranger.megavoice

import com.yourapp.yamahaarranger.arranger.CasmNoteTransformer
import com.yourapp.yamahaarranger.style.CasmPolicyModel
import com.yourapp.yamahaarranger.style.ParsedStyle

/**
 * SFF2 Styles (tables called "Ctb2") number their chord rules differently from SFF1 ("Ctab"). This marks the chord parts (destinations 10..15) of an SFF2
 * Style once at load, so CasmNoteTransformer uses the SFF2 rules for them. An SFF1 Style is returned unchanged, as the same object.
 */
object Sff2ChordRules {
    fun prepare(style: ParsedStyle, file: ByteArray): ParsedStyle {
        if (!contains(file, "Ctb2") || contains(file, "Ctab")) return style
        return style.copy(sections = style.sections.mapValues { (_, section) ->
            section.copy(parts = section.parts.map { it.copy(casm = it.casm?.let(::mark), casmPolicies = it.casmPolicies.map(::mark)) })
        })
    }

    private fun mark(p: CasmPolicyModel) = if (p.destinationChannel in 10..15) p.copy(ntt = p.ntt or CasmNoteTransformer.SFF2) else p

    private fun contains(file: ByteArray, tag: String): Boolean {
        val t = tag.toByteArray(Charsets.US_ASCII)
        return (0..file.size - t.size).any { i -> t.indices.all { file[i + it] == t[it] } }
    }
}
