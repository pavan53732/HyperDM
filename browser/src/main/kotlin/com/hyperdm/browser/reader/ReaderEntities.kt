package com.hyperdm.browser.reader

/**
 * HTML character reference decoder for the reader parser.
 *
 * Decoding happens after markup tokenization, so a decoded `<` is never re-interpreted as a tag.
 * Invalid numeric references are preserved verbatim instead of producing control characters.
 */
internal object ReaderEntities {

    private val NAMED: Map<String, String> = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to " ", "ensp" to " ", "emsp" to " ", "thinsp" to " ",
        "ndash" to "\u2013", "mdash" to "\u2014", "hellip" to "\u2026",
        "lsquo" to "\u2018", "rsquo" to "\u2019", "ldquo" to "\u201C", "rdquo" to "\u201D",
        "laquo" to "\u00AB", "raquo" to "\u00BB", "lsaquo" to "\u2039", "rsaquo" to "\u203A",
        "copy" to "\u00A9", "reg" to "\u00AE", "trade" to "\u2122", "middot" to "\u00B7",
        "bull" to "\u2022", "deg" to "\u00B0", "plusmn" to "\u00B1", "times" to "\u00D7",
        "divide" to "\u00F7", "frac12" to "\u00BD", "frac14" to "\u00BC", "frac34" to "\u00BE",
        "sup2" to "\u00B2", "sup3" to "\u00B3", "micro" to "\u00B5", "para" to "\u00B6",
        "sect" to "\u00A7", "dagger" to "\u2020", "Dagger" to "\u2021", "permil" to "\u2030",
        "euro" to "\u20AC", "pound" to "\u00A3", "yen" to "\u00A5", "cent" to "\u00A2",
        "curren" to "\u00A4", "iexcl" to "\u00A1", "iquest" to "\u00BF", "acute" to "\u00B4",
        "cedil" to "\u00B8", "uml" to "\u00A8", "ordf" to "\u00AA", "ordm" to "\u00BA",
        "not" to "\u00AC", "shy" to "\u00AD", "macr" to "\u00AF", "brvbar" to "\u00A6",
        "szlig" to "\u00DF", "agrave" to "\u00E0", "aacute" to "\u00E1", "acirc" to "\u00E2",
        "atilde" to "\u00E3", "auml" to "\u00E4", "aring" to "\u00E5", "aelig" to "\u00E6",
        "ccedil" to "\u00E7", "egrave" to "\u00E8", "eacute" to "\u00E9", "ecirc" to "\u00EA",
        "euml" to "\u00EB", "igrave" to "\u00EC", "iacute" to "\u00ED", "icirc" to "\u00EE",
        "iuml" to "\u00EF", "ntilde" to "\u00F1", "ograve" to "\u00F2", "oacute" to "\u00F3",
        "ocirc" to "\u00F4", "otilde" to "\u00F5", "ouml" to "\u00F6", "oslash" to "\u00F8",
        "ugrave" to "\u00F9", "uacute" to "\u00FA", "ucirc" to "\u00FB", "uuml" to "\u00FC",
        "yacute" to "\u00FD", "yuml" to "\u00FF",
    )

    private val ENTITY = Regex("&(#[xX][0-9a-fA-F]{1,6}|#[0-9]{1,7}|[a-zA-Z][a-zA-Z0-9]{1,15});")

    /** HTML numeric references in 0x80..0x9F mean Windows-1252 characters, not C1 controls. */
    private val WINDOWS_1252: Map<Int, Int> = mapOf(
        0x80 to 0x20AC, 0x82 to 0x201A, 0x83 to 0x0192, 0x84 to 0x201E, 0x85 to 0x2026,
        0x86 to 0x2020, 0x87 to 0x2021, 0x88 to 0x02C6, 0x89 to 0x2030, 0x8A to 0x0160,
        0x8B to 0x2039, 0x8C to 0x0152, 0x8E to 0x017D, 0x91 to 0x2018, 0x92 to 0x2019,
        0x93 to 0x201C, 0x94 to 0x201D, 0x95 to 0x2022, 0x96 to 0x2013, 0x97 to 0x2014,
        0x98 to 0x02DC, 0x99 to 0x2122, 0x9A to 0x0161, 0x9B to 0x203A, 0x9C to 0x0153,
        0x9E to 0x017E, 0x9F to 0x0178,
    )

    fun decode(raw: String): String {
        if (raw.indexOf('&') < 0) return raw
        return ENTITY.replace(raw) { match ->
            val body = match.groupValues[1]
            when {
                body.startsWith("#x", ignoreCase = true) ->
                    codePoint(body.substring(2).toIntOrNull(16), match.value)
                body.startsWith("#") ->
                    codePoint(body.substring(1).toIntOrNull(), match.value)
                else -> NAMED[body] ?: NAMED[body.lowercase()] ?: match.value
            }
        }
    }

    private fun codePoint(value: Int?, fallback: String): String {
        if (value == null) return fallback
        val resolved = WINDOWS_1252[value] ?: value
        if (resolved <= 0 || resolved > Character.MAX_CODE_POINT || resolved in 0xD800..0xDFFF) {
            return fallback
        }
        return String(Character.toChars(resolved))
    }
}
