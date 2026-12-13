package net.hlan.sushi

object ShellUtils {
    /**
     * Quote [value] as a single POSIX shell word. Nothing is special inside single quotes, so
     * the only character needing care is the single quote itself: it closes the quoted run, is
     * emitted backslash-escaped, and the run is reopened (`'\''`).
     */
    fun shellQuote(value: String): String = "'${value.replace("'", "'\\''")}'"
}
