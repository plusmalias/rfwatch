package com.rfwatch.core.cs.spy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class LinkCheckTest {
    private val pegasus = FamilyInfo("Pegasus", ThreatCategory.MERCENARY)
    private val family = FamilyInfo("Family Finder", ThreatCategory.TRACKING)

    /** Stands in for the bundled list: the host itself or anything under it. */
    private val known: (String) -> FamilyInfo? = { h ->
        when {
            h == "evil-news.com" || h.endsWith(".evil-news.com") -> pegasus
            h == "familyfinder.example.com" -> family
            else -> null
        }
    }

    private fun check(text: String) = LinkCheck.check(text, known).links
    private fun one(text: String): LinkResult = check(text).also { assertEquals("$text -> ${it.map { r -> r.ascii }}", 1, it.size) }[0]
    private fun hosts(text: String) = check(text).map { it.ascii }.toSet()
    private fun tricks(text: String) = one(text).warnings.map { it.trick }

    // ---- finding addresses

    @Test fun findsLinksInOrdinaryMessages() {
        assertEquals(setOf("example.org"), hosts("Hi! Look at this: https://example.org/a?b=c#d, it's great."))
        assertEquals(setOf("example.org"), hosts("(see http://example.org)"))
        assertEquals(setOf("example.org"), hosts("EXAMPLE.ORG/Path"))
        assertEquals(setOf("example.org"), hosts("www.example.org.").map { it.removePrefix("www.") }.toSet())
        assertEquals(setOf("a.example.org", "b.example.net"), hosts("a.example.org\nand b.example.net"))
        assertEquals(setOf("example.org", "example.net"), hosts("https://example.org,https://example.net"))
        assertEquals(setOf("example.org"), hosts("Tap here:https://example.org"))
        assertEquals(setOf("example.org"), hosts("clickhttps://example.org/x"))
    }

    @Test fun nothingToFind() {
        for (t in listOf("", "   ", "No links here. None at all.", "Version 1.2.3 costs 12.50", "report.pdf and photo.zip", "e.g. this, i.e. that, a.k.a. him", "...", "https://", "http://localhost/x", "@", "a@b", "://", "[.]", "%%%"))
            assertTrue(t, check(t).isEmpty())
    }

    @Test fun missingSpaceIsNotAnAddress() {
        assertTrue(check("See you at five.It was fun and thanks.So much").isEmpty())
        assertTrue(check("I like it.is that ok").isEmpty())
        assertEquals("pasted alone, it is an address", setOf("something.it"), hosts("something.it"))
        assertEquals("with a path, it is an address", setOf("something.it"), hosts("go to something.it/a now"))
    }

    @Test fun packageNamesAreNotAddresses() {
        assertTrue(check("com.whatsapp.web and com.google.android.gms and com.example.chat.app").isEmpty())
        assertTrue(check("android-app://com.whatsapp/").isEmpty())
    }

    @Test fun undoesDefanging() {
        for (t in listOf("hxxps://evil-news[.]com/x", "hXXp://evil-news(.)com", "hxxps[:]//evil-news[.]com", "hxxps[://]evil-news[.]com/x", "h**p://evil-news{.}com", "evil-news[dot]com", "evil-news (dot) com",
            "evil-news [.] com", "evil-news[.com", "evil-news.]com", "hxxp : //evil-news[.]com", "https:\\\\evil-news.com\\x", "https:/evil-news.com", "evil-news。com", "evil-news．com", "http[:]//evil-news[.]com[/]x"))
            assertEquals(t, "evil-news.com", one(t).ascii)
    }

    @Test fun ignoresCharactersNobodyCanSee() {
        assertEquals("evil-news.com", one("https://evil\u200B-ne\u00ADws.c\u2060om").ascii)
        assertEquals("evil-news.com", one("\u202Ehttps://evil-news.com\u202C").ascii)
    }

    @Test fun portsPathsAndCaseDoNotHideAHost() {
        assertEquals("evil-news.com", one("HTTPS://EVIL-NEWS.COM:8443/a").ascii)
        assertEquals("evil-news.com", one("evil-news.com:8443").ascii)
        assertEquals("evil-news.com", one("https://evil-news.com.").ascii)
        assertEquals("evil-news.com", one("https://%65vil-news%2Ecom/").ascii)
        assertEquals("evil-news.com", one("https://evil-news.com?x=1").ascii)
        assertEquals("evil-news.com", one("https://evil-news.com#x").ascii)
    }

    @Test fun sameHostIsReportedOnce() = assertEquals(1, check("https://example.org/1 https://example.org/2 example.org").size)

    @Test fun readsTheAddressInsideARedirect() {
        assertEquals(setOf("www.google.com", "evil-news.com"), hosts("https://www.google.com/url?q=https%3A%2F%2Fevil-news.com%2Fa&x=1"))
        assertEquals(setOf("web.example.org", "evil-news.com"), hosts("https://web.example.org/https://evil-news.com/a"))
        assertEquals("the worst one comes first", "evil-news.com", check("https://www.google.com/url?q=https%3A%2F%2Fevil-news.com%2Fa")[0].ascii)
    }

    @Test fun readsBothHalvesOfAFormattedLink() = assertEquals(setOf("example.org", "evil-news.com"), hosts("[https://example.org](https://evil-news.com/x)"))

    @Test fun emailAddressesOnlyMatterWhenSomethingIsWrong() {
        assertTrue(check("write to sam@example.org").isEmpty())
        assertEquals(LinkVerdict.KNOWN, one("write to sam@evil-news.com").verdict)
        assertEquals(LinkVerdict.CAREFUL, one("mail from service@paypa1.com").verdict)
        assertTrue("an email address is not the @ trick", one("sam@evil-news.com").warnings.isEmpty())
    }

    // ---- known addresses

    @Test fun knownAddressAndAnythingUnderIt() {
        for (t in listOf("https://evil-news.com", "https://cdn.a.evil-news.com/x")) {
            val r = one(t)
            assertEquals(LinkVerdict.KNOWN, r.verdict); assertSame(pegasus, r.family)
            assertEquals("Don't open this link", r.heading); assertTrue(r.lines[0].contains("Pegasus"))
        }
        assertEquals("an address that only contains the name is not it", LinkVerdict.NOT_LISTED, one("https://notevil-news.com").verdict)
    }

    @Test fun openlySoldAppsAreNotCalledSpyware() {
        val r = one("https://familyfinder.example.com")
        assertEquals("On our list", r.heading); assertFalse(r.lines.joinToString().contains("spyware"))
    }

    @Test fun unknownIsNeverCalledGood() {
        val r = one("https://example.org")
        assertEquals(LinkVerdict.NOT_LISTED, r.verdict); assertNull(r.family)
        assertEquals("Not on our list", r.heading); assertEquals(listOf("That doesn't make it OK."), r.lines)
        assertTrue(one("https://bit.ly/abc").lines.last().startsWith("Not on our list. That doesn't make it OK"))
    }

    @Test fun wordsTheAppNeverUses() {
        val banned = Regex("(?i)\\b(clean|safe|protected|all clear|infected|hacked|threat)\\b|\u2014")
        val texts = listOf("https://evil-news.com", "familyfinder.example.com", "https://bit.ly/a", "https://grabify.link/a", "http://1.2.3.4/a.apk", "http://192.168.0.1", "https://real.com@evil.org", "https://u:p@evil.org",
            "https://pаypal.com", "https://paypal.com.evil.org", "whatsapp-update.com", "whatsap.com", "example.org")
        for (r in texts.map(::one)) assertFalse(r.toString() + r.lines, banned.containsMatchIn((r.lines + r.heading).joinToString(" ")))
        assertFalse(banned.containsMatchIn(LinkCheck.NOTHING_FOUND + LinkCheck.CUT_SHORT))
    }

    @Test fun brokenListIsNotTheSameAsNotListed() {
        try { LinkCheck.check("https://example.org", { error("list not loaded") }); fail("should not answer") } catch (e: IllegalStateException) { assertEquals("list not loaded", e.message) }
    }

    // ---- tricks

    @Test fun nameBeforeAnAtSign() {
        val r = one("https://real-bank.com@evil.org/login")
        assertEquals("evil.org", r.ascii); assertEquals(listOf(LinkTrick.NAME_BEFORE_AT), r.warnings.map { it.trick })
        assertTrue(r.warnings[0].text, r.warnings[0].text.contains("\"real-bank.com\"") && r.warnings[0].text.contains("evil.org"))
        assertEquals("evil.org", one("https://real-bank.com:443@evil.org").ascii)
        assertEquals("evil.org", one("https://a.com,b@evil.org/").ascii)
        assertEquals("evil.org", one("https://a@b@evil.org/").ascii)
        assertEquals("evil.org", one("real-bank.com@evil.org/login").ascii)
        assertEquals("1.2.3.4", one("https://real-bank.com@1.2.3.4/").ascii)
        assertTrue("an @ in the path is ordinary", tricks("https://example.org/@someone").isEmpty())
        assertTrue(tricks("https://example.org/?mail=a@b.com").isEmpty())
    }

    @Test fun lookalikeLetters() {
        val r = one("https://аpple.com/id") // the first letter is Cyrillic
        assertEquals("xn--pple-43d.com", r.ascii); assertEquals("аpple.com", r.host)
        assertTrue(LinkTrick.LOOKALIKE_LETTERS in r.warnings.map { it.trick }); assertTrue(r.warnings.any { "xn--pple-43d.com" in it.text })
        assertTrue("already in its coded form", LinkTrick.LOOKALIKE_LETTERS in tricks("https://xn--pple-43d.com"))
        assertTrue("a whole word in look-alikes", LinkTrick.LOOKALIKE_LETTERS in tricks("https://раураӏ.com"))
        assertTrue(LinkTrick.IMITATES in tricks("https://раураӏ.com"))
        assertTrue("Greek", LinkTrick.IMITATES in tricks("https://gοοgle.com"))
    }

    @Test fun otherLanguagesAreFine() {
        for (t in listOf("https://bücher.de", "https://пример.рф", "https://кремль.рф", "https://例え.jp", "https://smørrebrød.dk", "https://łódź.pl", "https://παράδειγμα.gr", "https://münchen.example.org"))
            assertTrue("$t ${one(t)}", one(t).warnings.isEmpty())
    }

    @Test fun imitations() {
        for (t in listOf("https://whatsapp-update.com", "https://whatsappupdate.net", "https://whatsapp.evil.org", "https://web.whatsapp.com.evil.org", "https://paypal.com-secure.net", "https://paypa1.com", "https://faceb00k.com",
            "https://rnicrosoft.com", "https://googel.com", "https://gooogle.com", "https://instagrarn.com", "https://whatsap.com", "https://telegrarn.org", "https://signal-plus.org", "https://signalplus.org", "https://apple-id.support",
            "https://appleid-login.com", "https://auspost-parcel.top", "https://mygov-refund.com", "https://ato-refund.com", "https://my-gov.net", "https://paypál.com", "https://amazon-delivery.shop", "https://face-book.com", "https://whatsapp4.com",
            "https://login.microsoftonline.com.evil.org", "https://netbank-login.com", "https://google.com.evil.org"))
            assertTrue("$t ${one(t)}", LinkTrick.IMITATES in tricks(t))
    }

    @Test fun imitationSaysWhereItReallyGoes() {
        val text = one("https://www.paypal.com.account.evil.org/x").warnings.first { it.trick == LinkTrick.IMITATES }.text
        assertTrue(text, text.contains("\"paypal.com\"") && text.contains("evil.org"))
    }

    @Test fun realAddressesAreNotCalledImitations() {
        for (t in listOf("https://web.whatsapp.com", "https://wa.me/123", "https://www.google.com.au/maps", "https://google.co.uk", "https://play.google.com/store/apps", "https://amazon.com.au", "https://amazon.de", "https://signal.org/download",
            "https://t.me/channel", "https://login.microsoftonline.com", "https://auspost.com.au/track", "https://my.gov.au", "https://www.ato.gov.au", "https://servicesaustralia.gov.au", "https://apple.com.cn", "https://support.apple.com",
            "https://mygovid.gov.au", "https://ebay.com.au", "https://www.paypal.com/au", "https://dhl.com", "https://paypal.de", "https://google.org", "https://netbank.commbank.com.au"))
            assertFalse("$t ${one(t)}", LinkTrick.IMITATES in tricks(t))
    }

    @Test fun everydayWordsAreNotImitations() {
        for (t in listOf("https://pineapple.com", "https://apple-orchard.org", "https://signalbox.co.uk", "https://traffic-signal.net", "https://amazon-rainforest.org", "https://zoomlens.net", "https://tomato.com", "https://goggle.com",
            "https://samsun.bel.tr", "https://zanzibar.com", "https://nabble.com", "https://potato.org", "https://messengers.org", "https://messages.example.org", "https://finance.example.org", "https://ntt-finance.co.jp", "https://netbank.de", "https://nedbank.co.za", "https://meta.com.au", "https://g.co.uk"))
            assertFalse("$t ${one(t)}", LinkTrick.IMITATES in tricks(t))
    }

    @Test fun numbersInsteadOfNames() {
        assertEquals(listOf(LinkTrick.IP_ADDRESS), tricks("http://203.0.113.9:8080/a"))
        assertEquals("203.0.113.9", one("203.0.113.9").ascii)
        assertEquals("203.0.113.9", one("203[.]0[.]113[.]9").ascii)
        for (t in listOf("http://3405803785/", "http://0xCB007109/", "http://0313.0.0161.011/", "http://203.0.28937/")) assertEquals(t, "203.0.113.9", one(t).ascii)
        assertEquals("[2001:db8::1]", one("http://[2001:db8::1]:8080/x").ascii)
        assertEquals(listOf(LinkTrick.HOME_NETWORK), tricks("http://192.168.1.1/admin"))
        assertEquals(listOf(LinkTrick.HOME_NETWORK), tricks("http://[fe80::1]/"))
        assertEquals(listOf(LinkTrick.IP_ADDRESS), tricks("http://172.32.0.1/"))
        assertTrue(check("999.1.1.1 and 1.2.3 and 1.2.3.4.5").isEmpty())
        assertTrue("the list has no numbers, so it isn't asked", LinkCheck.check("http://1.2.3.4", { error("asked") }).links.size == 1)
    }

    @Test fun shortLinksAndLoggers() {
        assertEquals(listOf(LinkTrick.SHORTENER), tricks("https://bit.ly/3abc")); assertEquals(listOf(LinkTrick.SHORTENER), tricks("tinyurl.com/abc"))
        assertEquals(listOf(LinkTrick.LOGGER), tricks("https://grabify.link/ABC"))
        assertTrue("only the service itself", tricks("https://notbit.ly/3").isEmpty())
    }

    @Test fun appDownloads() {
        assertEquals(listOf(LinkTrick.APP_FILE), tricks("https://example.org/files/update.APK?x=1"))
        assertEquals(listOf(LinkTrick.APP_FILE), tricks("example.org/update.apk."))
        assertTrue(tricks("https://example.org/apk/info").isEmpty())
    }

    @Test fun warningsFromEveryMentionAreKept() =
        assertEquals(setOf(LinkTrick.APP_FILE, LinkTrick.NAME_BEFORE_AT), tricks("https://example.org/a.apk https://b.com@example.org/").toSet())

    // ---- links that hide where they go

    @Test fun addressesHiddenDeeperInALinkAreRead() {
        for (t in listOf(
            "https://www.google.com/amp/s/evil-news.com/x", "https://www.google.com/url?q=evil-news.com/a", "https://news.example.org/go?to=//evil-news.com",
            "https://news.example.org/go?to=https%253A%252F%252Fevil-news.com%252Fa", "https://news.example.org/go?to=https%25253A%25252F%25252Fevil-news.com",
            "https://evil--news-com.translate.goog/x", "https://evil--news-com.cdn.ampproject.org/c/s/evil-news.com/x",
        )) assertEquals(t, "evil-news.com", check(t)[0].ascii)
        // Only the list is asked about these: a file name in a path often looks like an address.
        for (t in listOf("https://github.com/someone/whatsapp.py", "https://example.org/run.sh/read.me", "https://example.org/a?file=paypa1.pl")) assertEquals(t, 1, check(t).size)
    }

    @Test fun hostsBrowsersOpenButTidyRulesRefuse() {
        for (t in listOf("https://login-.evil-news.com/x", "https://-a.evil-news.com", "https://a_b.evil-news.com", "https://evil-news%E3%80%82com/x", "https://evil-news%EF%BC%8Ecom", "https://evil%E2%80%8B-news.com", "https://❤.evil-news.com", "https:evil-news.com/a"))
            assertEquals(t, LinkVerdict.KNOWN, one(t).verdict)
    }

    @Test fun aListedAddressWithAnUnusualEndingIsFoundInASentence() {
        val r = LinkCheck.check("look at evil.mov and report.pdf", { if (it == "evil.mov") pegasus else null }).links
        assertEquals(listOf("evil.mov"), r.map { it.ascii })
    }

    @Test fun smallCapitalsAreLookalikes() {
        for (t in listOf("https://ɢoogle.com", "https://ᴘaypal.com", "https://ɪnstagram.com", "https://faceƅook.com", "https://yoütu.be/x")) assertTrue("$t ${one(t)}", LinkTrick.IMITATES in tricks(t))
    }

    @Test fun borrowedGovernmentNames() {
        for (t in listOf("https://ato-gov.au", "https://ato-gov-au.com", "https://my-gov-au.info", "https://servicesaustralia.gov-au.com", "https://refunds.gov.au.evil.org", "https://nab-au.com", "https://anz-australia.net"))
            assertTrue("$t ${one(t)}", LinkTrick.IMITATES in tricks(t))
    }

    @Test fun appDownloadWithACodedName() = assertEquals(listOf(LinkTrick.APP_FILE), tricks("https://example.org/update%2Eapk"))

    /** Real sites, most of them Australian. A warning on any of these teaches people to ignore the next one. */
    @Test fun ordinarySitesAreNotAccused() {
        for (h in ORDINARY) assertTrue("$h ${one("https://www.$h/a/b?x=1").warnings}", one("https://www.$h/a/b?x=1").warnings.isEmpty())
    }

    /** The bundled list itself must not hold the places everyone goes, or the big hosts that strangers share. */
    @Test fun ordinarySitesAreNotOnTheBundledList() {
        val shared = ("google.com facebook.com instagram.com whatsapp.com youtube.com t.me x.com twitter.com reddit.com wikipedia.org dropbox.com onedrive.live.com drive.google.com docs.google.com sites.google.com github.com github.io " +
            "wordpress.com blogspot.com web.app firebaseapp.com pages.dev workers.dev vercel.app netlify.app herokuapp.com amazonaws.com cloudfront.net azurewebsites.net duckdns.org ddns.net ngrok.io bit.ly tinyurl.com t.co " +
            "apple.com icloud.com microsoft.com live.com outlook.com yahoo.com gmail.com samsung.com paypal.com netflix.com spotify.com discord.com telegram.org signal.org zoom.us canva.com wixsite.com weebly.com").split(' ')
        assertEquals(emptyList<String>(), (ORDINARY + shared).filter { IndicatorDb.domainMatch(it) != null || IndicatorDb.domainMatch("www.$it") != null })
    }

    private companion object {
        val ORDINARY = ("nab.com.au ib.nab.com.au nabtrade.com.au anz.com.au anz.com ing.com.au macquarie.com.au bankwest.com.au stgeorge.com.au bom.gov.au bankofmelbourne.com.au suncorpbank.com.au bendigobank.com.au " +
            "commsec.com.au online.westpac.com.au westpaciq.com.au ubank.com.au upbank.com.au amp.com.au combank.net combank.lk nedbank.co.za " +
            "abc.net.au news.com.au 9news.com.au 7news.com.au sbs.com.au smh.com.au theage.com.au theaustralian.com.au dailytelegraph.com.au heraldsun.com.au theguardian.com crikey.com.au theconversation.com telegraph.co.uk telegraphindia.com telegram.com thetelegram.com " +
            "my.gov.au ato.gov.au servicesaustralia.gov.au centrelink.gov.au medicare.gov.au health.gov.au nsw.gov.au service.nsw.gov.au vic.gov.au vicroads.vic.gov.au qld.gov.au wa.gov.au sa.gov.au esafety.gov.au police.nsw.gov.au afp.gov.au medicare.gov mygov.scot mygov.in " +
            "woolworths.com.au coles.com.au aldi.com.au kmart.com.au target.com.au bigw.com.au myer.com.au davidjones.com bunnings.com.au jbhifi.com.au officeworks.com.au harveynorman.com.au thegoodguys.com.au chemistwarehouse.com.au " +
            "catch.com.au kogan.com appliancesonline.com.au danmurphys.com.au ebay.com.au amazon.com.au amazon.jobs auspost.com.au mypost.auspost.com.au startrack.com.au toll.com.au linkt.com.au telstra.com.au telstrahealth.com telstrasuper.com.au telstrawholesale.com.au " +
            "optus.com.au my.optus.com.au vodafone.com.au tpg.com.au belong.com.au bigpond.com seek.com.au realestate.com.au domain.com.au carsales.com.au gumtree.com.au qantas.com jetstar.com virginaustralia.com transportnsw.info ptv.vic.gov.au " +
            "1800respect.org.au stopstalkerware.org accessnow.org lifeline.org.au beyondblue.org.au wesnet.org.au techsafety.org.au youtubekids.com google.dev outlook.com.au outlook.office365.com discard.email telstar.com westpack.com dhi.com appie.nl nab.org linktr.ee").split(' ')
    }

    // ---- limits

    @Test fun longTextIsCutAndSaysSo() {
        val r = LinkCheck.check("x ".repeat(LinkCheck.MAX_TEXT) + "https://evil-news.com", known)
        assertTrue(r.cutShort); assertTrue(r.links.isEmpty())
        assertFalse(LinkCheck.check("https://example.org", known).cutShort)
        val many = LinkCheck.check((1..300).joinToString(" ") { "https://h$it.example.org" }, known)
        assertEquals(LinkCheck.MAX_LINKS, many.links.size); assertTrue(many.cutShort)
    }

    @Test(timeout = 20_000) fun hostileTextDoesNotHang() {
        val n = LinkCheck.MAX_TEXT
        for (t in listOf("a.".repeat(n / 2), "http://".repeat(n / 7), "@".repeat(n), "https://" + "a@".repeat(n / 2), "[.".repeat(n / 2), "%3a".repeat(n / 3), "https://a.com/" + "%2568".repeat(n / 5), "h".repeat(n), "-".repeat(n),
            " [".repeat(n / 2), "https://" + "а".repeat(n), "x".repeat(n - 1) + ".", "\uD83D".repeat(n), "https://xn--\u0000.com", "https://xn--a.com xn--.com xn--zzzzzz.com/",
            "https://a.com/" + "a.b/".repeat(n / 4), "https://a.com/" + "b.a.b.a.b.a.b.a.b.com/".repeat(n / 22), "a.com/" + "%25".repeat(600) + " https://a.com/" + "%25".repeat(n / 4))) LinkCheck.check(t, { IndicatorDb.matchDomain(it) })
    }
}
