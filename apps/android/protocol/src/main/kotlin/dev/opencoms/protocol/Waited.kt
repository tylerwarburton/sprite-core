package dev.opencoms.protocol

/** "running a command" becomes "Running a command 1:20", so a long wait explains itself. A short one has no time. */
fun withWait(what: String, waitedMs: Long): String {
    val s = waitedMs / 1000
    val label = what.replaceFirstChar { it.uppercase() }
    return if (s < 10) label else "%s %d:%02d".format(java.util.Locale.ROOT, label, s / 60, s % 60)
}
