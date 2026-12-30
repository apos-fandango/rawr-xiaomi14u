package com.rawr.camera.integration

import kotlin.test.Test
import kotlin.test.assertEquals

class FiveTapsTest {
    private fun run(vararg times: Long): List<Boolean> = FiveTaps().let { t -> times.map(t::tap) }

    @Test
    fun `the fifth quick tap counts and the count starts again`() {
        assertEquals(listOf(false, false, false, false, true, false), run(1000, 1300, 1600, 1900, 2200, 2500))
    }

    @Test
    fun `a pause starts the count again`() {
        assertEquals(List(5) { false } + listOf(false, false, false, true), run(1000, 1300, 1600, 1900, 9000, 9300, 9600, 9900, 10200))
    }
}
