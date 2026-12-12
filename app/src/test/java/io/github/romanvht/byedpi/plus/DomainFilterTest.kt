package io.github.romanvht.byedpi.plus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DomainFilterTest {
    private fun rd(site: String) = StrategyComposer.registrableDomain(site)
    private fun filter(site: String) = StrategyComposer.filterDomain(site)

    @Test
    fun registrableDomainOfPlainHosts() {
        assertEquals("youtube.com", rd("www.youtube.com"))
        assertEquals("googlevideo.com", rd("rr1---sn-4axm-n8vs.googlevideo.com"))
        assertEquals("bbc.co.uk", rd("news.bbc.co.uk"))
        assertEquals("youtu.be", rd("youtu.be"))
        assertEquals("example.com.br", rd("a.b.example.com.br"))
        assertEquals("example.gob.ar", rd("www.example.gob.ar"))
    }

    @Test
    fun registrableDomainOfUrlsAndAddresses() {
        assertEquals("discord.com", rd("https://Discord.com/app?x=1"))
        assertEquals("discord.com", rd("https://user@discord.com:8443/#top"))
        assertEquals("1.2.3.4", rd("1.2.3.4"))
        assertNull(rd("[::1]:443"))
        assertEquals("example.org", rd("example.org:8443"))
        assertNull(rd(""))
        assertNull(rd("bad host.com"))
    }

    @Test
    fun internationalizedDomainsUsePunycodeLikeSni() {
        assertEquals("xn--eki-tza.com.tr", rd("www.ekşi.com.tr"))
        assertEquals("xn--e1ajeds9e.xn--p1ai", rd("Кремль.РФ"))
        assertEquals("xn--e1afmkfd.xn--80akhbyknj4f", filter("https://www.пример.испытание/путь"))
    }

    @Test
    fun sharedPlatformsKeepTheFullHost() {
        assertEquals("youtubei.googleapis.com", filter("youtubei.googleapis.com"))
        assertEquals("yt3.googleusercontent.com", filter("yt3.googleusercontent.com"))
        assertEquals("user.github.io", filter("www.user.github.io"))
        assertNull("a bare shared platform would match every site on it", filter("googleapis.com"))
        assertNull(filter("www.github.io"))
        assertEquals("youtube.com", filter("signaler-pa.youtube.com"))
        assertEquals("googlevideo.com", filter("manifest.googlevideo.com"))
    }
}
