package com.obdreader.app.obd

/**
 * The adapter log as shown on the Diagnostics tab: the newest lines, up to a limit. Live polling
 * adds dozens of lines a second, so each new line copies the list once (not twice, as adding
 * and then trimming would).
 */
object LogWindow {
    /** [lines] with [line] added at the end, dropping the oldest so at most [max] are kept. */
    fun append(lines: List<String>, line: String, max: Int): List<String> {
        if (max <= 0) return emptyList()
        val keep = minOf(lines.size, max - 1)
        val out = ArrayList<String>(keep + 1)
        out.addAll(lines.subList(lines.size - keep, lines.size))
        out.add(line)
        return out
    }

    /** The decoded codes, a blank line, then the adapter log; just the log when there are no codes. */
    fun join(codes: List<String>, lines: List<String>): List<String> {
        if (codes.isEmpty()) return lines
        val out = ArrayList<String>(codes.size + 1 + lines.size)
        out.addAll(codes); out.add(""); out.addAll(lines)
        return out
    }
}
