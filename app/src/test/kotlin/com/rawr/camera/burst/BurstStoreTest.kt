package com.rawr.camera.burst

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BurstStoreTest {
    @Test
    fun neighboursFollowTheList() {
        val list = listOf("newest", "middle", "oldest")
        assertEquals("newest", BurstStore.neighbour(list, "middle", -1))
        assertEquals("oldest", BurstStore.neighbour(list, "middle", 1))
        assertNull(BurstStore.neighbour(list, "newest", -1))
        assertNull(BurstStore.neighbour(list, "oldest", 1))
        assertNull(BurstStore.neighbour(list, "deleted", 1))
    }

    @Test
    fun sizesReadShort() {
        assertEquals("1.2 GB", BurstStore.sizeText(1_230_000_000L))
        assertEquals("340 MB", BurstStore.sizeText(340_000_000L))
        assertEquals("1 MB", BurstStore.sizeText(1L))
    }
}
