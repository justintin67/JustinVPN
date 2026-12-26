package com.example.vpn

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomDomainRulesTest {
    @Test fun acceptsAndNormalizesHostnames() {
        assertEquals("example.com", CustomDomainRules.normalize(" EXAMPLE.COM. "))
        assertEquals("xn--e1afmkfd.xn--p1ai", CustomDomainRules.normalize("xn--e1afmkfd.xn--p1ai"))
        assertEquals(setOf("example.com"), CustomDomainRules.normalizeAll(listOf("Example.Com", "example.com")))
    }
    @Test fun rejectsUrlsWildcardsIpAndInvalidHosts() {
        listOf("https://example.com", "*.example.com", "example.com/path", "127.0.0.1", "a..com", "-a.com", "example.com:443", "localhost", "", "example_.com").forEach {
            assertNull(it, CustomDomainRules.normalize(it))
        }
    }
    @Test fun allowsExactlyOneOptionalRootDot() {
        assertEquals("node.example", CustomDomainRules.normalize(" Node.Example. "))
        for (invalid in listOf("node.example..", "node.example...", "a..example.", "пример.рф", "K.example"))
            assertNull(invalid, CustomDomainRules.normalize(invalid))
    }

    @Test fun sortedAndDeduplicated() {
        assertEquals(listOf("a.example.com", "z.example.com"),
            CustomDomainRules.normalizeAll(listOf("z.example.com", "a.example.com", "z.example.com")).toList())
        assertTrue(CustomDomainRules.normalizeAll(listOf("bad host")).isEmpty())
    }
}
