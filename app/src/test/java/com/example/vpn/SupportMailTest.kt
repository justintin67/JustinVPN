package com.example.vpn

import java.net.URLDecoder
import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class SupportMailTest {
    private fun parse(uri: String): Pair<String, Map<String, String>> {
        val opaque = URI(uri)
        assertEquals("mailto", opaque.scheme)
        assertNull(opaque.rawFragment)
        val fields = opaque.rawSchemeSpecificPart.split("?", limit = 2)
        return fields[0] to fields[1].split("&").associate { field ->
            val part = field.split("=", limit = 2)
            part[0] to URLDecoder.decode(part[1], "UTF-8")
        }
    }

    @Test fun noLaunchForBlankOrOverLimit() {
        for (text in listOf("", " \t\r\n ", "a".repeat(2001))) {
            assertEquals(SupportMail.Result.INVALID_QUESTION, SupportMail.open(text) { fail("Unexpected launch") })
        }
    }

    @Test fun emailHasOnlyFixedAddressSubjectAndTypedQuestion() {
        val input = "Как работает VPN? 😀\nСтрока 2"
        val (to, fields) = parse(checkNotNull(SupportMail.draftUri(input)))
        assertEquals("justinecosys@gmail.com", to)
        assertEquals(mapOf("subject" to "JustinVPN Support", "body" to input.replace("\n", "\r\n")), fields)
    }

    @Test fun specialCharactersAndNewLinesCannotInjectHeaders() {
        val body = " A+B & x?foo=1#tag %\r\nhttps://example.invalid/a?x=1&y=2\n&bcc=wrong@example.invalid\rsubject=evil* "
        val uri = checkNotNull(SupportMail.draftUri(body))
        assertTrue(uri.contains("%20A%2BB%20%26"))
        assertTrue(uri.contains("%0D%0A"))
        assertFalse(uri.contains("&bcc="))
        val (address, fields) = parse(uri)
        assertEquals(SupportMail.ADDRESS, address)
        assertEquals(setOf("subject", "body"), fields.keys)
        assertEquals(SupportMail.SUBJECT, fields["subject"])
        assertEquals(body.replace("\r\n","\n").replace("\r","\n").replace("\n","\r\n"), fields["body"])
    }

    @Test fun successfulTapDelegatesExactlyOneDraftWithoutSending() {
        val launched = mutableListOf<String>()
        val question = "Synthetic support request"
        assertEquals(SupportMail.Result.OPENED, SupportMail.open(question) { launched.add(it) })
        assertEquals(listOf(SupportMail.draftUri(question)), launched)
    }

    @Test fun absentOrRestrictedMailAppDoesNotClaimSentAndQuestionCanBeRetried() {
        val question = "Synthetic question"
        for (error in listOf(UnsupportedOperationException(), SecurityException())) {
            assertEquals(SupportMail.Result.UNAVAILABLE, SupportMail.open(question) { throw error })
        }
        var uri: String? = null
        assertEquals(SupportMail.Result.OPENED, SupportMail.open(question) { uri = it })
        assertEquals(question, parse(checkNotNull(uri)).second["body"])
    }
}
