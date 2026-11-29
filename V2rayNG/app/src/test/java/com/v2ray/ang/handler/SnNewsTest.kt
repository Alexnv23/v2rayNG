package com.v2ray.ang.handler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SnNewsTest {
    private val entry = """{"id":"hello-1","title":"Новость","text":"Текст"}"""
    private fun feed(items: String) = """{"schema":1,"items":[$items]}"""

    @Test fun readingOneMessageKeepsItsHistoryAndTheOtherUnread() {
        val first = SnBulletin("a", "A", "Alpha")
        val second = SnBulletin("b", "B", "Beta")
        val initial = SnInbox(listOf(first, second))
        assertEquals(false, SnInbox().hasUnread)
        assertEquals(true, initial.hasUnread)
        assertEquals(initial, initial.read("absent"))
        val oneRead = initial.read("a")
        assertEquals(true, oneRead.hasUnread)
        assertEquals(initial.items, oneRead.items)
        assertEquals(setOf("a"), oneRead.readIds)
        assertEquals(oneRead, oneRead.read("a"))
        assertEquals(false, oneRead.read("b").hasUnread)
    }

    @Test fun releaseIsAvailableOfflineAndNeverDuplicatedByTheFeed() {
        val release = SnBulletin(SnNews.RELEASE_ID, "Release", "Changes")
        val other = SnBulletin("hello", "Hello", "World")
        assertEquals(listOf(release), SnNews.withRelease(emptyList(), release))
        assertEquals(listOf(other, release), SnNews.withRelease(listOf(release, other), release))
    }

    @Test fun validAndWithdrawnFeeds() {
        assertEquals(listOf(SnBulletin("hello-1", "Новость", "Текст")), SnNews.parse(feed(entry)))
        assertEquals(emptyList<SnBulletin>(), SnNews.parse(feed("")))
    }

    @Test fun invalidOrAmbiguousFeedsPreserveTheLastGoodCopy() {
        assertNull(SnNews.parse("bad"))
        assertNull(SnNews.parse(feed(entry).replace("hello-1", "../x")))
        assertNull(SnNews.parse(feed("$entry,$entry")))
        assertNull(SnNews.parse(feed(entry).replace("Новость", "")))
    }
}
