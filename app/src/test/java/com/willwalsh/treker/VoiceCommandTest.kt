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

    @Test fun hoursAndPhones() {
        assertEquals(Command.Contact("open", "walgreens", true), p("Is Walgreens open?"))
        assertEquals(Command.Contact("open", "walgreens", true), p("is walgreens open right now"))
        assertEquals(Command.Contact("open", "pharmacy", true), p("When does the nearest pharmacy close"))
        assertEquals(Command.Contact("open", "joe's diner", true), p("what are the hours for Joe's Diner"))
        assertEquals(Command.Contact("call", "pizza place", true), p("call the closest pizza place"))
        assertEquals(Command.Contact("phone", "joe's diner", true), p("What's the phone number for Joe's Diner"))
        assertEquals(Command.CallHelp("aira"), p("call Aira"))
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
        org.junit.Assert.assertEquals("turn off street names", CommandParser.pickBest(listOf("turn of street names", "turn off street names")))
    }

    @Test fun fewWordsAndStutters() {
        assertEquals(Command.Place("mcdonald's"), p("McDonald's"))
        assertEquals(Command.Navigate(null, "gas station", true), p("nearest gas station"))
        assertEquals(Command.Navigate("motorized", "home", false), p("drive home"))
        assertEquals(Command.Navigate(null, "walmart", false), p("g- g- go to Walmart"))
        assertEquals(Command.Navigate(null, "mcdonald's", true), p("um uh the the nearest McDonald's"))
        assertEquals(Command.WhereAmI, p("wh where am I"))
        assertEquals(Command.Repeat, p("reapeat"))
        assertEquals(Command.Find("pharmacy", true), p("where's the closest pharmacy"))
        assertEquals(Command.Yes, p("take me there"))
        assertEquals(Command.Beacon("bus stop", true), p("set a beacon on the nearest bus stop"))
        assertEquals(Command.BeaconOff, p("stop beacon"))
        assertEquals(Command.FindDoor(null), p("find the door"))
        assertEquals(Command.FindDoor("pulido's"), p("I am looking for Pulido's, help me find the door"))
        assertEquals(true, CommandParser.unfinished("directions to the"))
    }

    @Test fun travelModeThenPlace() {
        assertEquals(Command.Navigate("pedestrian", "westco donut", false), p("Pedestrian to Westco Donut."))
        assertEquals(Command.TravelMode("pedestrian"), p("switch to pedestrian"))
        assertEquals(Command.Place("car wash"), p("car wash"))
        assertEquals(Command.Place("bus stop"), p("bus stop"))
        assertEquals(Command.Navigate("motorized", "red's grill", false), p("Get me driving directions to Red's Grill."))
    }

    @Test fun choosingFromAList() {
        assertEquals(Command.Choose(2), p("number two"))
        assertEquals(Command.Choose(1), p("the first one"))
        assertEquals(Command.Navigate(null, "la casina mexican restaurant", false), p("take me to La Casina Mexican restaurant"))
    }
}
