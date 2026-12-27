package com.hyperdm.downloads.torrent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IpFilterParserTest {

    private fun rule(start: String, end: String = start, action: IpFilterAction = IpFilterAction.BLOCK) =
        IpFilterRule(start, end, action)

    @Test
    fun emptyAndCommentOnlyInputYieldsNoRules() {
        val empty = IpFilterParser.parse("")
        assertTrue(empty.rules.isEmpty())
        assertTrue(empty.rejected.isEmpty())
        assertEquals(0, empty.skippedLines)
        assertEquals(0, empty.mergedRuleCount)

        val comments = IpFilterParser.parse("# header\n\n   \n# footer\n")
        assertTrue(comments.rules.isEmpty())
        assertTrue(comments.rejected.isEmpty())
        assertEquals(4, comments.skippedLines)
    }

    @Test
    fun parsesSingleAddressesRangesAndCidr() {
        val text = """
            # sample list
            203.0.113.7
            198.51.100.0-198.51.100.255
            192.168.1.5/24
            172.16.5.130/25
            10.0.0.7/32
            0.0.0.0/32
        """.trimIndent() + "\n"
        val result = IpFilterParser.parse(text)
        assertTrue(result.rejected.isEmpty())
        assertEquals(1, result.skippedLines)
        assertEquals(0, result.mergedRuleCount)
        assertEquals(
            listOf(
                rule("0.0.0.0"),
                rule("10.0.0.7"),
                rule("172.16.5.128", "172.16.5.255"),
                rule("192.168.1.0", "192.168.1.255"),
                rule("198.51.100.0", "198.51.100.255"),
                rule("203.0.113.7"),
            ),
            result.rules,
        )
    }

    @Test
    fun zeroPrefixCidrCoversTheWholeIpv4Space() {
        val result = IpFilterParser.parse("0.0.0.0/0\n")
        assertTrue(result.rejected.isEmpty())
        assertEquals(listOf(rule("0.0.0.0", "255.255.255.255")), result.rules)
    }

    @Test
    fun parsesPeerGuardianDescriptionPrefixesIncludingColons() {
        val text = """
            Microsoft:207.46.0.0-207.46.255.255
            Acme:Sub:10.0.0.1-10.0.0.5
            Single Host:198.51.100.9
            Network:192.168.10.0/24
        """.trimIndent() + "\n"
        val result = IpFilterParser.parse(text)
        assertTrue(result.rejected.isEmpty())
        assertEquals(
            listOf(
                rule("10.0.0.1", "10.0.0.5"),
                rule("192.168.10.0", "192.168.10.255"),
                rule("198.51.100.9"),
                rule("207.46.0.0", "207.46.255.255"),
            ),
            result.rules,
        )
    }

    @Test
    fun rejectsMalformedLinesWithTypedReasonsAndLineNumbers() {
        val text = """
            # header
            256.1.1.1
            1.2.3.04
            1.2.3
            1.2.3.4/33
            1.2.3.4/abc
            10.0.0.9-10.0.0.1

            foo:
            1.2.3.4-
            1.2.3.4-10.0.0.1-10.0.0.2
            not:an:ip
        """.trimIndent() + "\n"
        val result = IpFilterParser.parse(text)
        assertTrue(result.rules.isEmpty())
        assertEquals(2, result.skippedLines)
        assertEquals(
            listOf(
                IpFilterLineRejection(2, IpFilterLineError.INVALID_ADDRESS),
                IpFilterLineRejection(3, IpFilterLineError.INVALID_ADDRESS),
                IpFilterLineRejection(4, IpFilterLineError.INVALID_ADDRESS),
                IpFilterLineRejection(5, IpFilterLineError.INVALID_CIDR_PREFIX),
                IpFilterLineRejection(6, IpFilterLineError.INVALID_CIDR_PREFIX),
                IpFilterLineRejection(7, IpFilterLineError.REVERSED_RANGE),
                IpFilterLineRejection(9, IpFilterLineError.EMPTY_ADDRESS),
                IpFilterLineRejection(10, IpFilterLineError.EMPTY_ADDRESS),
                IpFilterLineRejection(11, IpFilterLineError.INVALID_ADDRESS),
                IpFilterLineRejection(12, IpFilterLineError.INVALID_ADDRESS),
            ),
            result.rejected,
        )
    }

    @Test
    fun rejectsIpv6LinesExplicitly() {
        val text = """
            2001:db8::1
            2001:db8::/32
            fe80::1-fe80::2
            2001:db8:0:0:0:0:0:1
            Org:2001:db8::1
        """.trimIndent() + "\n"
        val result = IpFilterParser.parse(text)
        assertTrue(result.rules.isEmpty())
        assertEquals(
            listOf(1, 2, 3, 4, 5).map { IpFilterLineRejection(it, IpFilterLineError.IPV6_UNSUPPORTED) },
            result.rejected,
        )
    }

    @Test
    fun appliesDefaultActionToAllRules() {
        val result = IpFilterParser.parse(
            "10.0.0.1\n10.0.0.2-10.0.0.4\n10.0.1.0/24\n",
            defaultAction = IpFilterAction.ALLOW,
            merge = false,
        )
        assertTrue(result.rejected.isEmpty())
        assertEquals(
            listOf(
                rule("10.0.0.1", action = IpFilterAction.ALLOW),
                rule("10.0.0.2", "10.0.0.4", IpFilterAction.ALLOW),
                rule("10.0.1.0", "10.0.1.255", IpFilterAction.ALLOW),
            ),
            result.rules,
        )
    }

    @Test
    fun mergesDuplicatesOverlapsAndAdjacentRanges() {
        val text = """
            10.0.0.1-10.0.0.5
            10.0.0.4-10.0.0.8
            10.0.0.9-10.0.0.10
            10.0.0.1-10.0.0.5
            192.168.0.0/24
            192.168.0.0-192.168.0.255
            192.168.1.0/24
        """.trimIndent() + "\n"

        val merged = IpFilterParser.parse(text, merge = true)
        assertTrue(merged.rejected.isEmpty())
        assertEquals(
            listOf(
                rule("10.0.0.1", "10.0.0.10"),
                rule("192.168.0.0", "192.168.1.255"),
            ),
            merged.rules,
        )
        assertEquals(5, merged.mergedRuleCount)

        val unmerged = IpFilterParser.parse(text, merge = false)
        assertEquals(7, unmerged.rules.size)
        assertEquals(0, unmerged.mergedRuleCount)
        assertEquals(rule("10.0.0.1", "10.0.0.5"), unmerged.rules.first())
        assertEquals(rule("192.168.1.0", "192.168.1.255"), unmerged.rules.last())
    }

    @Test
    fun handlesBomCrlfAndTrailingNewline() {
        val result = IpFilterParser.parse("\uFEFF1.2.3.4\r\n10.0.0.0/24\r\n")
        assertTrue(result.rejected.isEmpty())
        assertEquals(0, result.skippedLines)
        assertEquals(listOf(rule("1.2.3.4"), rule("10.0.0.0", "10.0.0.255")), result.rules)
    }

    @Test
    fun enforcesLineLengthAndRuleLimits() {
        val longLine = "1.2.3.4" + " ".repeat(IpFilterParser.MAX_LINE_LENGTH)
        val tooLong = IpFilterParser.parse(longLine + "\n# ok\n")
        assertTrue(tooLong.rules.isEmpty())
        assertEquals(listOf(IpFilterLineRejection(1, IpFilterLineError.LINE_TOO_LONG)), tooLong.rejected)
        assertEquals(1, tooLong.skippedLines)

        val capped = IpFilterParser.parse("10.0.0.1\n10.0.0.2\n10.0.0.3\n", merge = false, maxRules = 2)
        assertEquals(listOf(rule("10.0.0.1"), rule("10.0.0.2")), capped.rules)
        assertEquals(listOf(IpFilterLineRejection(3, IpFilterLineError.RULE_LIMIT_REACHED)), capped.rejected)

        val zeroRules = IpFilterParser.parse("10.0.0.1\n", maxRules = 0)
        assertTrue(zeroRules.rules.isEmpty())
        assertEquals(listOf(IpFilterLineRejection(1, IpFilterLineError.RULE_LIMIT_REACHED)), zeroRules.rejected)
    }

    @Test
    fun mergeOverlappingPreservesDistinctActionsAndInvalidInput() {
        val rules = listOf(
            rule("10.0.0.1", "10.0.0.5", IpFilterAction.BLOCK),
            rule("10.0.0.10", "10.0.0.12", IpFilterAction.ALLOW),
            rule("10.0.0.4", "10.0.0.8", IpFilterAction.BLOCK),
        )
        assertEquals(
            listOf(
                rule("10.0.0.1", "10.0.0.8", IpFilterAction.BLOCK),
                rule("10.0.0.10", "10.0.0.12", IpFilterAction.ALLOW),
            ),
            IpFilterParser.mergeOverlapping(rules),
        )

        val nonIpv4 = listOf(
            rule("2001:db8::1"),
            rule("10.0.0.1", "10.0.0.5"),
        )
        assertEquals(nonIpv4, IpFilterParser.mergeOverlapping(nonIpv4))

        val reversed = listOf(rule("10.0.0.5", "10.0.0.1"), rule("10.0.0.6"))
        assertEquals(reversed, IpFilterParser.mergeOverlapping(reversed))

        assertTrue(IpFilterParser.mergeOverlapping(emptyList()).isEmpty())
    }
}
