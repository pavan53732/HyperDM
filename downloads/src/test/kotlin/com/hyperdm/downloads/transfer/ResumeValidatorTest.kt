package com.hyperdm.downloads.transfer

import com.google.common.truth.Truth.assertThat
import com.hyperdm.downloads.transfer.ResumeValidator.EntityValidator
import org.junit.Test

class ResumeValidatorTest {

    @Test
    fun `strong etag detection`() {
        assertThat(ResumeValidator.isStrongEtag("\"abc\"")).isTrue()
        assertThat(ResumeValidator.isStrongEtag("W/\"abc\"")).isFalse()
        assertThat(ResumeValidator.isStrongEtag("abc")).isFalse()
        assertThat(ResumeValidator.isStrongEtag("\"a\"b\"")).isFalse()
        assertThat(ResumeValidator.isStrongEtag("\"\"")).isTrue()
        assertThat(ResumeValidator.isStrongEtag(null)).isFalse()
        assertThat(ResumeValidator.isWeakEtag("W/\"abc\"")).isTrue()
    }

    @Test
    fun `http date detection`() {
        assertThat(ResumeValidator.isHttpDate("Sun, 06 Nov 1994 08:49:37 GMT")).isTrue()
        assertThat(ResumeValidator.isHttpDate("Mon, 02 Jan 2023 10:00:00 GMT")).isTrue()
        assertThat(ResumeValidator.isHttpDate("not a date")).isFalse()
        assertThat(ResumeValidator.isHttpDate("Saturday, 06-Nov-94 08:49:37 GMT")).isFalse()
        assertThat(ResumeValidator.isHttpDate(null)).isFalse()
    }

    @Test
    fun `if-range prefers strong etag over last-modified`() {
        val both = EntityValidator(etag = "\"v1\"", lastModified = "Sun, 06 Nov 1994 08:49:37 GMT")
        assertThat(both.ifRangeValue).isEqualTo("\"v1\"")
        val onlyLm = EntityValidator(lastModified = "Sun, 06 Nov 1994 08:49:37 GMT")
        assertThat(onlyLm.ifRangeValue).isEqualTo("Sun, 06 Nov 1994 08:49:37 GMT")
        val weakOnly = EntityValidator(etag = "W/\"v1\"")
        assertThat(weakOnly.exists).isFalse()
        assertThat(weakOnly.ifRangeValue).isNull()
        val empty = EntityValidator()
        assertThat(empty.exists).isFalse()
    }

    @Test
    fun `content-range parse`() {
        val range = ResumeValidator.parseContentRange("bytes 10-19/1000")
        assertThat(range).isNotNull()
        assertThat(range!!.start).isEqualTo(10L)
        assertThat(range.end).isEqualTo(19L)
        assertThat(range.total).isEqualTo(1000L)

        val star = ResumeValidator.parseContentRange("bytes 10-19/*")
        assertThat(star!!.total).isNull()

        assertThat(ResumeValidator.parseContentRange("bytes 10-19")).isNull()
        assertThat(ResumeValidator.parseContentRange("items 10-19/1000")).isNull()
        assertThat(ResumeValidator.parseContentRange("bytes x-y/1000")).isNull()
        assertThat(ResumeValidator.parseContentRange(null)).isNull()
    }

    @Test
    fun `validatePartial accepts a matching well-formed range`() {
        assertThat(ResumeValidator.validatePartial("bytes 10-19/1000", 10L, 10L)).isEqualTo(1000L)
        assertThat(ResumeValidator.validatePartial("bytes 10-19/*", 10L, 10L)).isEqualTo(20L)
        assertThat(ResumeValidator.validatePartial("bytes 0-9/1000", 0L, 10L)).isEqualTo(1000L)
    }

    @Test
    fun `validatePartial rejects malformed or mismatched ranges`() {
        // Malformed content-range -> null (caller falls back to a full request).
        assertThat(ResumeValidator.validatePartial("bytes 10-19/garbage", 10L, 10L)).isNull()
        assertThat(ResumeValidator.validatePartial("garbage", 10L, 10L)).isNull()
        assertThat(ResumeValidator.validatePartial(null, 10L, 10L)).isNull()
        // Start must match the requested offset.
        assertThat(ResumeValidator.validatePartial("bytes 11-19/1000", 10L, 9L)).isNull()
        // Reversed range.
        assertThat(ResumeValidator.validatePartial("bytes 19-10/1000", 10L, 10L)).isNull()
        // End beyond the resource total (a total that does not cover the advertised end).
        assertThat(ResumeValidator.validatePartial("bytes 10-19/15", 10L, 10L)).isNull()
        // Body length mismatch.
        assertThat(ResumeValidator.validatePartial("bytes 10-19/1000", 10L, 9L)).isNull()
    }
}
