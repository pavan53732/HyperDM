package com.hyperdm.media.ranking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RankParserTest {

    private val snapshot = listOf("c1", "c2")

    private fun mustReject(content: String, candidateIds: List<String> = snapshot) {
        try {
            RankParser.parse(content, candidateIds)
            fail("Expected RankingFormatException for: $content")
        } catch (e: RankingFormatException) {
            assertTrue("Expected a ranking-format error", e.message != null)
        }
    }

    // ---------- Success ----------

    @Test
    fun `accepts valid response and preserves order`() {
        assertEquals(
            listOf("c2", "c1"),
            RankParser.parse("""{"rankedCandidateIds":["c2","c1"]}""", snapshot),
        )
    }

    @Test
    fun `accepts whitespace around the object`() {
        assertEquals(
            listOf("c1", "c2"),
            RankParser.parse("""  { "rankedCandidateIds" : [ "c1" , "c2" ] }  """, snapshot),
        )
    }

    @Test
    fun `accepts all ids in snapshot order`() {
        assertEquals(snapshot, RankParser.parse("""{"rankedCandidateIds":["c1","c2"]}""", snapshot))
    }

    @Test
    fun `IDs are compared case-sensitively`() {
        mustReject("""{"rankedCandidateIds":["C2","c1"]}""") // C2 != c2 -> unknown
        mustReject("""{"rankedCandidateIds":["c1","c2"]}""", listOf("C1", "C2")) // missing/unknown
    }

    // ---------- Malformed payloads ----------

    @Test
    fun `rejects empty and blank responses`() {
        mustReject("")
        mustReject("   \n\t ")
    }

    @Test
    fun `rejects Markdown fences`() {
        mustReject("```json\n{\"rankedCandidateIds\":[\"c2\",\"c1\"]}\n```")
        mustReject("```\n{\"rankedCandidateIds\":[\"c2\",\"c1\"]}\n```")
    }

    @Test
    fun `rejects surrounding prose`() {
        mustReject("Here you go:\n{\"rankedCandidateIds\":[\"c2\",\"c1\"]}")
        mustReject("{\"rankedCandidateIds\":[\"c2\",\"c1\"]}\nThat is all.")
        mustReject("Sure! {\"rankedCandidateIds\":[\"c2\",\"c1\"]}")
    }

    @Test
    fun `rejects malformed JSON`() {
        mustReject("{\"rankedCandidateIds\":[\"c2\",\"c1\"]")
        mustReject("{\"rankedCandidateIds\":[\"c2\",\"c1\"]]}")
        mustReject("{\"rankedCandidateIds\":[\"c2\" \"c1\"]}")
        mustReject("{\"rankedCandidateIds\":[\"c2\",\"c1\"]} trailing")
        mustReject("not json at all")
        mustReject("{\"rankedCandidateIds\":[\"c2\",\"c1\"]}garbage")
    }

    @Test
    fun `rejects a top-level array`() {
        mustReject("""["c2","c1"]""")
    }

    @Test
    fun `rejects a top-level string`() {
        mustReject("\"c2,c1\"")
    }

    // ---------- Object member rules ----------

    @Test
    fun `rejects duplicate object members`() {
        mustReject("""{"rankedCandidateIds":["c1"],"rankedCandidateIds":["c2"]}""")
        mustReject("""{"rankedCandidateIds":["c1","c2"],"a":{"rankedCandidateIds":["c1"]}}""")
    }

    @Test
    fun `rejects additional fields`() {
        mustReject("""{"rankedCandidateIds":["c1","c2"],"labels":["x"]}""")
        mustReject("""{"rankedCandidateIds":["c1","c2"],"urls":["http://x"]}""")
        mustReject("""{"rankedCandidateIds":["c1","c2"],"actions":["download"]}""")
    }

    @Test
    fun `rejects a missing or renamed field`() {
        mustReject("{}")
        mustReject("""{"RankedCandidateIds":["c1","c2"]}""")
        mustReject("""{"ranked_candidate_ids":["c1","c2"]}""")
    }

    @Test
    fun `rejects a non-array value`() {
        mustReject("""{"rankedCandidateIds":"c1"}""")
        mustReject("""{"rankedCandidateIds":1}""")
        mustReject("""{"rankedCandidateIds":{"0":"c1"}}""")
        mustReject("""{"rankedCandidateIds":null}""")
    }

    // ---------- Array element rules ----------

    @Test
    fun `rejects non-string IDs`() {
        mustReject("""{"rankedCandidateIds":[1,2]}""")
        mustReject("""{"rankedCandidateIds":[true,false]}""")
        mustReject("""{"rankedCandidateIds":[null,"c1"]}""")
        mustReject("""{"rankedCandidateIds":[{"id":"c1"},"c2"]}""")
        mustReject("""{"rankedCandidateIds":[["c1"],"c2"]}""")
        mustReject("""{"rankedCandidateIds":["c1",2]}""")
    }

    @Test
    fun `rejects duplicate IDs`() {
        mustReject("""{"rankedCandidateIds":["c1","c1"]}""")
        mustReject("""{"rankedCandidateIds":["c1","c2","c1"]}""", listOf("c1", "c2", "c3"))
    }

    // ---------- Snapshot validation ----------

    @Test
    fun `rejects missing IDs`() {
        mustReject("""{"rankedCandidateIds":["c1"]}""")
        mustReject("""{"rankedCandidateIds":[]}""")
    }

    @Test
    fun `rejects unknown IDs`() {
        mustReject("""{"rankedCandidateIds":["c1","c3"]}""")
        mustReject("""{"rankedCandidateIds":["c3","c1"]}""")
    }

    @Test
    fun `rejects extra and missing IDs together`() {
        mustReject("""{"rankedCandidateIds":["c1","c3","c4"]}""")
    }

    @Test
    fun `rejects unknown id when snapshot has a single candidate`() {
        mustReject("""{"rankedCandidateIds":["c1"]}""", listOf("c2"))
    }

    @Test
    fun `escaped characters in ids are handled`() {
        val ids = listOf("a\"b", "c\\d")
        assertEquals(
            ids.reversed(),
            RankParser.parse("""{"rankedCandidateIds":["c\\d","a\"b"]}""", ids),
        )
    }
}
