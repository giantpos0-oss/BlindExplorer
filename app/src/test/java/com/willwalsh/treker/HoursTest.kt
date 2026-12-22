package com.willwalsh.treker

import com.willwalsh.treker.data.Hours
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

class HoursTest {
    // 2026-12-21 is a Monday.
    private fun at(day: Int, h: Int, m: Int = 0) = LocalDateTime.of(2026, 12, 21 + day, h, m)

    @Test fun reads() {
        assertNotNull(Hours.parse("24/7"))
        assertNotNull(Hours.parse("Mo-Fr 08:00-17:00; Sa 09:00-12:00"))
        assertNotNull(Hours.parse("Mo-Fr 08:00-17:00, Sa 09:00-12:00"))
        assertNotNull(Hours.parse("Mo-Th 11:00-22:00; Fr,Sa 11:00-23:00; Su off"))
        assertNotNull(Hours.parse("Mo-Fr 09:00-17:00; PH off"))
        assertNull(Hours.parse("Jan-Mar Mo-Fr 09:00-17:00"))
        assertNull(Hours.parse("Mo-Fr 09:00+"))
        assertNull(Hours.parse("sunrise-sunset"))
        assertNull(Hours.parse("Mo[1] 10:00-12:00"))
        assertNotNull(Hours.parse("Mo-Su 09:00-21:00; Jan 1 off"))
        assertNotNull(Hours.parse("Mo-Su 10:00-19:00; We[2,3] off"))
    }

    @Test fun openAndClosed() {
        val h = "Mo-Fr 08:00-21:00; Sa,Su 09:00-18:00"
        assertEquals("Open now, closes at 9 PM", Hours.status(h, at(0, 12)))
        assertEquals("Closed, opens at 8 AM", Hours.status(h, at(0, 6)))
        assertEquals("Closed, opens tomorrow at 8 AM", Hours.status(h, at(0, 22)))
        assertEquals("Closed, opens tomorrow at 9 AM", Hours.status(h, at(4, 22)))
        assertEquals("Open 24 hours", Hours.status("24/7", at(2, 3)))
    }

    @Test fun pastMidnight() {
        val h = "Mo-Th 17:00-23:00; Fr,Sa 17:00-02:00"
        assertEquals("Open now, closes tomorrow at 2 AM", Hours.status(h, at(4, 22)))
        assertEquals("Open now, closes at 2 AM", Hours.status(h, at(5, 1)))
        assertEquals("Closed, opens tomorrow at 5 PM", Hours.status(h, at(6, 3)))
        assertEquals("Closed, opens Tuesday at 5 PM", Hours.status("Tu-Sa 17:00-23:00", at(6, 3)))
    }

    @Test fun splitDays() {
        assertEquals("Closed, opens at 1 PM", Hours.status("Mo-Fr 07:00-12:00,13:00-17:30", at(1, 12, 30)))
        assertEquals("Open now, closes at 5:30 PM", Hours.status("Mo-Fr 07:00-12:00,13:00-17:30", at(1, 14)))
    }

    @Test fun weekList() {
        val w = Hours.week("Mo-Fr 08:00-17:00; Sa 09:00-12:00")!!
        assertEquals("Monday: 8 AM to 5 PM", w[0])
        assertEquals("Sunday: closed", w[6])
    }
}
