package com.willwalsh.treker

import com.willwalsh.treker.voice.Command
import com.willwalsh.treker.voice.CommandParser
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceCommandTest {
    private fun p(s: String) = CommandParser.parse(s)

    @Test fun directionsAreFlexible() {
        assertEquals(Command.Navigate("motorized", "gas station", true), p("Get me driving directions to the nearest gas station"))
        assertEquals(Command.Navigate("pedestrian", "2416 brazos street", false), p("Get walking directions to 2416 Brazos Street"))
        assertEquals(Command.Navigate("motorized", "pharmacy", true), p("take me to a pharmacy by car"))
        assertEquals(Command.Navigate("warmer", "bus stop", true), p("getting warmer to the nearest bus stop"))
        assertEquals(Command.Navigate(null, "back to basics cafe", false), p("go to Back to Basics Cafe"))
        assertEquals(Command.Navigate(null, "home", false), p("take me home"))
    }

    @Test fun everydayCommands() {
        assertEquals(Command.Sleep, p("go to sleep"))
        assertEquals(Command.OpenTab("settings"), p("go to settings"))
        assertEquals(Command.WhereAmI, p("Where am I?"))
        assertEquals(Command.Repeat, p("repeat the last instruction"))
        assertEquals(Command.TravelMode("motorized"), p("switch to motorized"))
        assertEquals(Command.TravelMode("pedestrian"), p("switch to pedestrian"))
        assertEquals(Command.Pause, p("mute announcements"))
        assertEquals(Command.Resume, p("unmute"))
        assertEquals(Command.Wand(false), p("turn off what's around wand"))
        assertEquals(Command.SaveSpot("home"), p("save this spot as home"))
    }

    @org.junit.Test
    fun callingAiraOrBeMyEyes() {
        org.junit.Assert.assertEquals(Command.CallHelp("aira"), CommandParser.parse("call Ira"))
        org.junit.Assert.assertEquals(Command.CallHelp("be my eyes"), CommandParser.parse("call Be My Eyes"))
        org.junit.Assert.assertEquals(Command.OpenTab("favorites"), CommandParser.parse("go to the favorites tab please"))
        org.junit.Assert.assertEquals("where am I", CommandParser.pickBest(listOf("where am high", "where am I")))
    }
}
