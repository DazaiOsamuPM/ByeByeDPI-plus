package io.github.romanvht.byedpi.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StrategySubscriptionTest {
    @Test
    fun parseKeepsStrategiesOnly() {
        val text = """
            # comment
            -s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As -s1 -o1+s -s-1 -An -b+500

            -n {sni} -Qr -f-204 -s1:5+sm -a1 -As -d1 -s3+s -s5+s -q7 -a1 -As -o2 -f-43 -a1 -As -r5 -Mh -s1:5+s -s3:7+sm -a1
            -s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As -s1 -o1+s -s-1 -An -b+500
            ciadpi -s1
            -p 1081 -s1
            --ip 0.0.0.0 -s1
            -D -s1
            // another comment
            -d1 stray
        """.trimIndent().replace("\n", "\r\n")
        assertEquals(listOf(
            "-s1 -q1 -Y -Ar -s5 -o1+s -At -f-1 -r1+s -As -s1 -o1+s -s-1 -An -b+500",
            "-n {sni} -Qr -f-204 -s1:5+sm -a1 -As -d1 -s3+s -s5+s -q7 -a1 -As -o2 -f-43 -a1 -As -r5 -Mh -s1:5+s -s3:7+sm -a1",
        ), StrategySubscription.parse(text))
    }

    @Test
    fun parseLimitsCount() {
        val text = (1..1000).joinToString("\n") { "-s$it" }
        assertEquals(StrategySubscription.MAX_STRATEGIES, StrategySubscription.parse(text).size)
    }

    @Test
    fun onlyHttpsUrls() {
        assertTrue(StrategySubscription.isValidUrl("https://raw.githubusercontent.com/user/repo/main/list.txt"))
        assertFalse(StrategySubscription.isValidUrl("http://example.com/list.txt"))
        assertFalse(StrategySubscription.isValidUrl("file:///sdcard/list.txt"))
        assertFalse(StrategySubscription.isValidUrl("not a url"))
    }
}
