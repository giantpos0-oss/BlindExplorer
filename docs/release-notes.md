# BlindExplorer release notes

## Version 1.0.0

BlindExplorer 1.0 is the first public release on Google Play. Thank you to everyone in the beta who tested it on real walks, rides and trips, and sent the logs and honest feedback that shaped it.

What BlindExplorer does:

- Tells you where you are as you move: streets, intersections, places you pass and areas, walking or in a vehicle.
- Describes intersections, including where each street goes, with separate settings for walking and for a vehicle.
- Lets you explore the map before you go, street by street.
- Guides you turn by turn when walking or driving, fully offline, and on public transit with an internet connection.
- Finds places and addresses, and keeps your favorites.
- Works offline with free OpenStreetMap maps, downloaded one region at a time, in many countries.
- Works with TalkBack and SandFly, speaks in its own voice, and has voice control.
- Can offer a call to Aira or Be My Eyes when you arrive.
- Is in English, Spanish, Arabic, Japanese, German and Turkish.
- Is free and open source, with no ads, no account and no tracking.

## Version 0.16.14

- In Map manager, a country with several maps now has a Download all button at the top of its list, such as Download all 6 maps for India. Thanks to Pranav.

## Version 0.16.13

- When you arrive, offer a call to has a new choice, Ask each time. It offers whichever of Aira and Be My Eyes you have installed, and you choose when you arrive.
- The switch to open the app by itself now names the app, such as Open Be My Eyes automatically when you arrive. It only appears when you've chosen one app, not with Ask each time or Off.
- Intersections when walking now also has Cross street only, just like Intersections in a vehicle.
- The user guide now says it's on the Settings and help tab, under the Help heading.

## Version 0.16.12

- Settings with several choices now work like SandFly's: choose one, and BlindExplorer uses it right away and goes back to the page. You no longer need Navigate up or the back gesture. Switches stay where they are.
- Intersections can now say where each street goes. At Detailed, which is the new starting choice, you hear the kind of intersection, the street you're on, then each other street clockwise from in front. For example: "3-way intersection. Main Street with Elm Street in front, and Oak Avenue on the right."
- Walking and riding in a vehicle now have fully separate intersection settings: Intersections when walking, and Intersections in a vehicle. Intersections in a vehicle also has Cross street only, the vehicle style from before 0.16.10, such as "Oak Avenue." The Cross streets in a vehicle setting from 0.16.10 is gone.
- Each also has its own distance switch, Say the distance to intersections when walking and Say the distance to intersections in a vehicle. They add how far away each intersection is and which way, like "100 feet, ahead," as before. Both are off at first.

## Version 0.16.11

- Switching back to pedestrian mode after a bus or car ride now uses the phone's motion sensor, so BlindExplorer no longer asks for the Physical activity permission.

## Version 0.16.10

- In a vehicle, cross streets now say which side they're on, like "Oak Avenue, on the left", or "crossing" when the street goes both ways. A new setting, Cross streets in a vehicle, chooses how much is said. Detailed also says the road you're on first. Thanks to Saqib.
- After you get off a bus or out of a car, BlindExplorer now switches back to pedestrian mode in about 30 seconds once the phone's step counter hears you walking, instead of waiting two minutes. Android asks once for the Physical activity permission for this. Thanks to Saqib.

## Version 0.16.9

- Adding a favorite now asks for its name first: a box opens with the keyboard up and the suggested name filled in and selected, so you can type or dictate over it. Clear text is right next to the field, then Cancel and Save. Renaming a favorite works the same way.
- Fixed the phone sometimes not responding to touches, while your screen reader still spoke, when BlindExplorer map gestures is turned on. Map gestures now only takes touches while BlindExplorer is in front with the screen on.
- Pressing Pause no longer sometimes says Resumed instead. Thanks to Ravi for the report.
- In Report a map problem, Done on the keyboard now closes it, so Send report and Cancel are easy to reach. The explanation now comes first, and the details field comes last, just above the buttons.
- The user guide is rewritten in the style of HumanWare's guides, with numbered chapters and sections, step-by-step instructions, troubleshooting, safety and privacy chapters, and simpler wording.

## Version 0.16.8

- Routes from one map into another, like New Hampshire to Maine, can now be made offline when you have both maps. BlindExplorer joins the two maps where a road crosses between them.
- When you start a route across two maps, BlindExplorer asks whether to make it online, which is the most accurate, or offline, which needs no internet. To choose once for all trips, go to Settings and help, Routes from one map into another. Thanks to Douglas for the idea.

## Version 0.16.7

- Routes from one map into another, like New Hampshire to Maine, now work. Before, they failed with Couldn't find a street or path near the start or the destination. These routes are made online, so they need an internet connection. Thanks to Douglas for the logs.

## Version 0.16.6

- When you open BlindExplorer with no maps, it finds where you are and asks whether to download the map for your current location. Choose Yes and it downloads.
- Offline maps is now called Map manager, and it's the first button on the Settings and help tab.
- You can download several maps at once, and each one's progress is listed under your maps.
- Search finds street names spelled the way they sound, like Ashly Road for Ashley Road.
- When nothing on your maps matches, BlindExplorer looks it up online. If it's on a map you haven't downloaded, it tells you which and offers to download it.
- Search no longer misses when what you type has an extra space in it.
- Automatic travel mode now notices you're in a vehicle within about 20 seconds of driving speed, even on streets with stop signs and lights, and says Motorized mode or Pedestrian mode when it switches.

## Version 0.16.5

- Internal changes and bug fixes.

## Version 0.16.4

- Internal changes and bug fixes.

## Version 0.16.3

- An address is found in the town its mail goes to, even outside that town's own limits, like 1200 Main Street, Springfield, Michigan. A house nobody has mapped is now found even when the same address exists in another town.

## Version 0.16.2

- Search finds a place or address with the town at the end and no in or comma, like Home Depot Newington, or 12 Elm Street Kittery Maine 03904. A state, zip code or country at the end is ignored, a town spelled a little differently is still found, and a town on its own takes you to its middle. Thanks to Douglas.
- In the US, an address on a street nobody has mapped house by house is now found, placed from the Census house number ranges.

## Version 0.16.1

- Fixed: in any language other than English, the list of maps didn't load and maps couldn't be downloaded or updated, with the message Couldn't load the list of maps. Thanks to Shinji for reporting it.
- New setting: Announce places you pass within, under Places you pass in Announcements and verbosity: 15, 25, 50 or 100 meters. Thanks to Saq.
- New choice for Distances: meters and miles, short distances in meters and longer ones in miles. Thanks to Saq.

## Version 0.16.0

- BlindExplorer now speaks Turkish. It follows your phone's language, or choose Türkçe in Settings and help, Speech, Language. The screens, everything BlindExplorer says, route instructions, and the user guide and release notes are all in Turkish.
- A new map for Turkey, covering the whole country, with streets and places named in Turkish.
- In Turkey, addresses are said street first, like Atatürk Caddesi 12, and you can search for them that way too.
- Places you pass on the street you're on now recognize Turkish abbreviations, like Cad. for Caddesi and Sk. for Sokak.
- Voice control still understands English only.

## Version 0.15.0

- BlindExplorer now speaks German. It follows your phone's language, or choose Deutsch in Settings and help, Speech, Language. The screens, everything BlindExplorer says, route instructions, and the user guide and release notes are all in German.
- New maps for Germany, one for each of its 16 states, with streets and places named in German.
- In Germany, addresses are said the German way, street first, like Leopoldstraße 12, and you can search for them that way too.
- Voice control still understands English only.

## Version 0.14.2

- New setting: Only announce places on the street you're on, in Announcements and verbosity under Places you pass. Places around the corner or on the next street aren't said. Your destination is still announced while you're guided. Thanks to Janina.

## Version 0.14.1

- Highway exits: in a vehicle at highway speed, the exits coming up on your side of the road are announced about half a mile before, like Exit 3, NH 16, Portsmouth, in 0.5 miles, and again just before. There's a Highway exits switch with the other announcements. Exits come with maps built from late December 2026 on. Thanks to Douglas.
- Route instructions at a highway exit give its number and where it goes: Take exit 3 on the right toward NH 16, Portsmouth.
- Voice control: choose which Bluetooth microphone it uses, like your glasses, on the Voice control page, under Bluetooth microphone. Then it never uses your car's microphone, which hears everyone in the car.

## Version 0.14.0

- Opening hours, phone numbers and websites for businesses, from the offline map, with no signal needed and no limit.
- Places in search results, Places nearby and Favorites say whether they're open, like Open now, closes at 9 PM, or Closed, opens tomorrow at 7 AM.
- New place actions: Opening hours lists every day's hours; Call opens your phone app with the number filled in; Open website opens the business's site.
- Every one of these is also a screen reader action: on places in lists, on the destination at the top of the Active route tab, and in Map browsing on the point of interest you're on (Opening hours of this place, Call this place, Open this place's website).
- Voice control: ask Is Walgreens open, When does the nearest pharmacy close, What's the phone number for Joe's Diner, or Call the nearest pizza place. Asking where a place is also says whether it's open.
- Search looks in every map you've downloaded, not just the one you're in, so a store over the state line turns up. Add a town to search there: Home Depot in Newington, or Home Depot, Newington NH. Thanks to Douglas.
- In a vehicle, cross streets are announced a little earlier, about 6 seconds before you reach them, so they're still said in time at highway speed.
- Chain stores missing from the map are added from their own store locators.
- Hours come from chains' own store locators, through All the Places, and from OpenStreetMap. Phone numbers and websites also come from Overture Maps. They appear once your maps update.

## Version 0.13.0

- BlindExplorer now speaks Spanish, Arabic and Japanese, as well as English. It follows your phone's language. To choose another, go to Settings and help, Speech, Language. Everything is translated: the screens, buttons and settings, everything BlindExplorer says, route instructions, and the user guide and release notes on the Help tab. Choosing a language restarts BlindExplorer in that language.
- BlindExplorer's voice switches to one that speaks the language you chose, if your current voice doesn't.
- Voice control still understands English only, whatever language BlindExplorer is set to. Its answers are spoken in your language.
- A new map for Panama, with streets and places named in Spanish.
- Includes everything in 0.12.21: the street you're on is said straight away again after turns.

## Version 0.12.21

- The street you're on is said straight away again. On a route, it comes with the instruction after each turn, like On Mason Road. Continue for 2.6 miles. Exploring in a vehicle, a new street is said a second or two after you turn onto it or the road changes its name, instead of 10 seconds or more later; only beside a frontage road or express lanes does it wait about 5 seconds to be sure.

## Version 0.12.20

- Favorites count down: while your screen reader stays on a favorite on the Favorites tab, BlindExplorer speaks its distance as it changes, like BlindSquare. Within about 30 feet it says At, and the name.
- Near a favorite: coming within about 30 feet of any favorite while exploring plays three rising beeps and says Near, and its name, with no beacon needed. Each favorite alerts once until you've moved away.
- The Favorites list no longer reshuffles as you walk, and nearby favorites show a straight-line distance that keeps up as you move.
- Both can be turned off in Announcements and verbosity. Thanks to Saq for the ideas.

## Version 0.12.19

- Fixed Where am I saying only your heading, and no streets, places or addresses, with several neighbouring maps downloaded. Near a county or state border, BlindExplorer could use the neighbouring map, whose streets start just across a river or a field, instead of yours. It now uses the map whose streets are closest to you. Thanks to Saqib for the logs.
- Fixed Off route. Recalculating. repeating every two seconds when the start of a walking route was some way from you, for example indoors or in a car park. A route now starts from exactly where you are, and BlindExplorer recalculates by itself at most every 15 seconds.
- Saving your location where BlindExplorer doesn't know the address now says, for example, Saved this spot to favorites as Saved spot 1.

## Version 0.12.18

- More warning before turns when walking. Get ready to now comes about 100 feet before the turn instead of 65, and the turn instruction about 5 seconds before you reach the intersection, never closer than about 50 feet, instead of about 20 feet from its middle. You hear it before the corner, not in the crosswalk.
- Intersections ahead in live exploration are now announced a little earlier when walking, counted from the corner rather than the middle of the intersection, with extra time for GPS lag.
- Map browsing now works the way it does on HumanWare's Victor Reader Trek and StellarTrek. It starts facing north or east and says the street and heading. Swipe up says the type of intersection and the cross street. Swipe left and right go counter-clockwise and clockwise through the streets at an intersection, with a beep at the last one, and swipe up walks the one you chose. Swipe up with two fingers to hear the points of interest along the way. Tap for Where am I, long press for nearby places, and double tap to save the spot to Favorites. See Map browsing tab in the user guide.

## Version 0.12.17

- Fixed BlindExplorer talking while paused. Shaking the phone says Where am I, and a phone jostled while turning the screen off or putting it in a pocket could count as a shake, even while paused. Now shaking does nothing while BlindExplorer is paused. Press Resume, or use the Where am I button, when you want to hear where you are. Thanks to Dan for the logs.

## Version 0.12.16

- Meta glasses no longer need Developer Mode in the Meta AI app. BlindExplorer is now registered with Meta, and testers on BlindExplorer's Meta tester list can connect their glasses straight away. To join the list, send Will the email address you use for your Meta account, then accept Meta's invite email.
- If Meta AI doesn't connect BlindExplorer, for example because you're not on the tester list yet, BlindExplorer now tells you so and how to join, instead of just saying Not connected.

## Version 0.12.15

- Voice control now listens through your headset's microphone when one is connected: wired, USB or Bluetooth, Meta glasses included. Before, it only ever used the phone's own microphone. It switches by itself as you connect or disconnect a headset. To keep using the phone's microphone, go to the Voice control page and set Microphone to The phone's own.
- Meta glasses, a test feature in the Play Store version. In Settings and help, Meta glasses, choose Connect Meta glasses to connect BlindExplorer in the Meta AI app. Then the capture button on Ray-Ban Meta, Oakley Meta or Meta Ray-Ban Display glasses works in BlindExplorer: press it for Where am I, press and hold it to give a voice command, or press it twice to repeat the last direction. You can also say Hey Meta, start BlindExplorer.
- Hands-free with Meta glasses: choose Allow voice control through your glasses, and voice control listens through your glasses' microphone. Say wake up, then what you want, with no phone in your hand at all.

## Version 0.12.14

- Offline maps are now grouped by country. Each country has one button, like Expand United States, 53 maps, that lists its maps, and then Collapse United States to hide them again. The country with the map for where you are says so on its button.
- New maps for Lebanon and for Japan, in eight regions. Streets and places are named in English where the map has an English name.

## Version 0.12.13

- Fixed Map Explore saying No streets found here, and searches finding nothing, when you have maps for neighbouring states downloaded. Near a state border, BlindExplorer could pick the neighbouring state's map instead of the one you're in, for example Wisconsin's map in Chicago. It now uses the map that actually has streets where you are. Thanks to Michael for sending logs.
- Maps built from now on also cover just their own state, so this can't happen with them.

## Version 0.12.11

- Braille display, checked against SandFly's own source code. SandFly shows BlindExplorer's announcements on your braille display once Show device messages is turned on in SandFly's braille display settings. The Braille display setting and the user guide now say so.
- While the phone's screen is off, screen readers clear the braille display and don't speak announcements. So now, while the screen is off, BlindExplorer always speaks with its own voice, even with Braille display set to On, screen reader only. You never miss a direction.

## Version 0.12.10

- New Braille display setting, with the speech settings on the Settings and help tab. When it's on, everything BlindExplorer says also goes to your screen reader, so it shows on your braille display: live exploration, intersections, Where am I, turn-by-turn directions, recalculating and arrival, even with the screen off. Choose On, with BlindExplorer's voice, or On, screen reader only, to have your screen reader speak instead of BlindExplorer.
- Works with TalkBack, SandFly and other screen readers. SandFly is now recognised as a screen reader even when Android's explore-by-touch setting isn't on.
- Recent announcements on the Explore tab now lists everything BlindExplorer said, including directions, Where am I and answers to commands, not just live exploration.

## Version 0.12.9

- Fixed: in a vehicle, the street you're on no longer flips back and forth between a highway and its frontage road, or to a road you pass over or under. A new street has to hold for several seconds first.
- Fixed: cities no longer keep being announced where city limits zigzag, like Houston, Sugar Land and Katy along the Grand Parkway. A city is announced once you've been in it a while, and not again if you come back to it within 10 minutes.
- Fixed: route guidance in a vehicle no longer says Off route, recalculating just because GPS put you on a road running alongside your route for a moment.

## Version 0.12.8

- U.K. maps now know the town or village you're in, even where the map only has a point for it with no boundary, which is most of them. Download your U.K. map again once it's been rebuilt, or wait for the update.

## Version 0.12.7

- New Open source licenses button on the Settings and help tab, under Help. It credits every open source project and data source in BlindExplorer, says what each is used for, and has each one's full license text.
- The user guide's Where the information comes from now also credits the speech recognition: Vosk, and NVIDIA's Parakeet model.
- New versions are now only published as BlindExplorer.apk. The old copy under the name Treker.apk is no longer added.

## Version 0.12.6

- Offline maps for the United Kingdom: each county of England, plus Scotland and Wales, in Offline maps under United Kingdom. Northern Ireland isn't available yet.
- U.K. postcodes are said as postcodes, not zip codes. While you're moving, only the first half is announced, like S G 1, since the full postcode changes every few houses.
- Outside the United States, entering England, Scotland or Wales is announced without the words the state of.
- The live exploration switch Zip code is now called Zip code or postcode.

## Version 0.12.5

- Fixed: Where am I and other speech getting cut off when voice control is on and BlindExplorer talks through the phone's speaker. The microphone was hearing BlindExplorer's own voice and taking it as a command. Now, through the phone's speaker, voice control ignores everything while BlindExplorer talks, and for a moment after, except stop, quiet, hush or cancel said on their own. With headphones or a Bluetooth speaker, you can still talk over it with any command.

## Version 0.12.4

- New Send logs and Copy logs buttons, under Help on the Settings and help tab. They gather one log for the whole app: speech, voice control, Where am I, shakes, GPS, guidance, map updates, errors and crashes, plus your phone and speech engine details. Send logs opens the share menu with the log attached as a text file.
- These replace the Copy speech log button from version 0.12.3, which only covered speech.

## Version 0.12.3

- Where am I, and anything else you ask for, is now said one sentence at a time. If the speech engine stops it part way, for any reason, BlindExplorer picks up again from the sentence that was cut off, so you hear all of it. This was happening with Vocalizer, right after the heading.
- New Copy speech log button in the speech settings, under Test speech. If speech still gets cut off, press it and paste the log into a message, so the cause can be found.

## Version 0.12.2

- Where am I, and anything else you ask for, is no longer cut off by live exploration announcements. They now wait until it's finished.
- Voice control no longer stops BlindExplorer mid-sentence because it heard BlindExplorer's own voice. Only a command, or stop, quiet or okay, cuts it off.
- If another app takes the microphone, such as a phone call or a screen recording, voice control now tells you it can't hear you, instead of going quietly deaf.

## Version 0.12.1

- Offline maps: "covers where you are" now marks the one map you most likely want. Before, near a border it could mark a neighbouring state's map, for example Virginia instead of Washington, D.C.

## Version 0.12.0

- BlindExplorer is getting ready for the Google Play Store. Nothing changes in this download from GitHub.
- The Play Store version is updated by the Play Store, so it has no Updates page, and voice control's speech engines are built into it.
- BlindExplorer now has a privacy policy, describing what leaves your phone and when.

## Version 0.11.2

- Map updates: BlindExplorer now checks for newer maps every six hours, even when closed, and notifies you. On Wi-Fi it updates them by itself, then tells you which ones were updated; tap the notification for Offline maps. A new switch, Update maps automatically on Wi-Fi, is on at first.
- Offline maps now checks for newer maps each time you open it, so the Update button appears as soon as a map is rebuilt, with no need to delete the map first. A Check for map updates button says whether any are ready.

## Version 0.11.1

- The Go to tab is now called Where to.
- Street names are the same in live exploration and guidance: instructions now name each street the way the offline map does, so they match what's announced.
- New streets are announced much sooner, within a few steps or car lengths, the same way whether you're on a route or exploring.
- A road that changes name, like a highway with two names, is no longer announced as a new street each time; this needs the map update rebuilding now.

## Version 0.10.0

- Distances in search results, Favorites and Places nearby are now the real distance along the route, by road when driving or along paths when walking, instead of a straight line that could be far shorter. Voice control says these too.
- Find the door by voice: say I'm looking for Pulido's, help me find the door, or find the entrance, and the camera looks for the business's sign or the house number. It now also works after a route has ended.
- Public transit trips walk you to the stop and from the last stop to the door, each guided turn by turn. A new setting under Routes sets how far you'll walk to and from stops, from 5 to 45 minutes.

## Version 0.9.1

- Backups are now one small .json file, like SandFly's. Only a backup that includes offline maps is a .zip file, since maps are far too big for .json. Restore reads either kind.

## Version 0.9.0

- Back up and restore, in Settings and help: save your favorites, settings, and map reports and fixes, and if you like your offline maps, in one file kept wherever you choose. Restore it on this phone or a new one; favorites are added to yours, and settings and maps are replaced.

## Version 0.8.3

- Places: when the same business is listed twice at the same street address, even far apart, only one is kept, the one at the address's real position. This arrives with the map update rebuilding now.

- At start, BlindExplorer says only: Welcome to Blind Explorer. On, your street. Your city. GPS ready. Voice control and map updates no longer speak at start.
- The notification now reads: Blind Explorer is running. Tap to go into the app or use the notification actions for more options.
- The Go to tab no longer has the reminder that guidance is running or the button back to it; the Active route tab is at the bottom left.
- A city, or other area, is no longer announced again while you're still in it, such as after briefly passing outside its limits.
- With street names switched off for guidance, the street you're on is no longer announced as if it were a cross street when driving.
- Standing still at a house, the street you're on is that house's street, not a nearer street behind it.

## Version 0.8.2

- Voice control finds street addresses by voice. Spoken house numbers, like fifteen oh five Lakeview Court, become 1505 Lakeview Court, and a house number and street is looked up only as an address, never as a business.
- Travel mode on the Explore tab is now one button that says the current mode; each tap moves to the next one and says it.
- Voice control now listens through the phone's own microphone without the phone's speech processing, and never through a Bluetooth headset's microphone, to keep TalkBack and SandFly from lagging.

## Version 0.8.1

- TalkBack and SandFly stay quick with voice control on. Between things you say, voice control now rests instead of listening hard all the time; it no longer uses the phone's echo canceller, which put the phone's sound through extra processing; and Parakeet uses half as much of the processor when writing down a command.
- Voice control asks how you want to get there when you don't say, like take me to Walmart: walking, driving, public transit, or getting warmer.
- When a place isn't found exactly, voice control offers the closest matches to choose from, even with extra words said after the name: La Casina Mexican restaurant offers La Cocina. Answer yes or no, or the number from the list.

## Version 0.8.0

- A much smaller app download. Voice control's speech engines are no longer part of the app; they download only if you switch voice control on.
- The first time you switch voice control on, you choose its speech recognition: your phone's own, about 50 megabytes, or Parakeet, the most accurate, about 720 megabytes. Change it any time on the Voice control page, or by saying use Parakeet or use phone recognition. If you already downloaded Parakeet, voice control keeps using it.
- With your phone's speech recognition chosen, a button deletes Parakeet to free about 700 megabytes.
- Places: when two businesses of the same sort, like two restaurants, are listed at the same address and spot with no suite, only the one confirmed most recently is kept, so old businesses that have been replaced drop off. This arrives with the next map update. Hwy 90 Alt and Hwy 90A are now treated as the same road when matching addresses.

## Version 0.7.3

- Fixes TalkBack and SandFly being slow to respond while voice control was on. Voice control was asking the speech engine, which screen readers share, many times a second whether BlindExplorer was talking, and it used the phone's voice-call microphone, which puts the phone's audio into call processing. Neither happens now, and voice control's listening runs at a lower priority than everything else.

## Version 0.7.2

- Voice control: you can now talk over BlindExplorer, like in Voice Companion. Your first word stops its speech and it listens to the rest. Saying stop, quiet or okay over it just stops the speech. Its own voice heard back through the microphone is ignored.

## Version 0.7.1

- Fixes the camera, which wouldn't have started in 0.7.0 because voice control's speech engine and the camera needed different versions of the same library.

## Version 0.7.0

- Voice control rebuilt the way Voice Companion does it, with Parakeet. The microphone now stays open the whole time, so the start or end of what you say is no longer cut off. The quick recognizer acts on wake up and go to sleep the moment it hears them, and Parakeet, a far more accurate speech model, writes down what you said, names and addresses included.
- Parakeet is about 670 megabytes. It downloads once, on Wi-Fi, and picks up where it left off if interrupted. Voice control works meanwhile, less accurately.
- You can say wake up and a command in one breath, like wake up, where am I.
- A travel mode and a place works: pedestrian to Wesco Donut, motorized to the airport.
- Kinds of place on their own, like car wash or bus stop, go to the nearest one instead of being taken as commands.
- Places whose names are heard slightly wrong are still found.

## Version 0.6.0

- The beacon: beeps that get higher and faster as you get closer to a place, doubled when you're facing it, and from its direction in headphones. Start it with Beacon on this place in a place's actions, Beacon on destination during guidance, or by voice. It says the distance now and then, and turns off with three rising beeps when you get there.
- Voice control understands everyday speech and fewer words. Say just McDonald's, gas station or home to go there. Say where's the closest pharmacy, then go. Single words like where, repeat, far, stop, mute, drive or walk work. Ums, repeated words and stutters are ignored, and misheard words are often still understood.
- For slow speech or stuttering: a new Pause before I stop listening setting on the Voice control page, and if you stop mid-sentence, BlindExplorer waits for the rest.
- Saying drive or walk during guidance switches the route over.
- Wake up and go to sleep react sooner.

## Version 0.5.3

- Help for the last few feet: when a walking or driving route ends, BlindExplorer can offer Aira or Be My Eyes. Choose which in Settings and help, in the page now called GPS accuracy and arrival. Say call Aira or call Be My Eyes, or tap the Call button on the Explore tab, and the app opens; start the call there. You can also have it open by itself when you arrive.
- Voice control understands you better. It uses the best of the speech recognizer's guesses, tells the recognizer which words to expect, and no longer changes a setting unless you ask it to with words like turn on, turn off, set, use or avoid.
- Wake up and go to sleep are recognized a little faster.

## Version 0.5.2

- Voice control: wake up no longer goes off by mistake as easily. Say wake up on its own, clearly, then pause. It doesn't count in the middle of a sentence, for words that only sound like it, or while BlindExplorer is talking.
- Voice control and search: places are found by name whatever the punctuation, so mcdonalds finds McDonald's, and the nearest one comes first. Asking for the nearest McDonald's takes you to the closest McDonald's, not to a business with a longer name far away.
- The active route screen, and the GPS status on the Explore tab, no longer change every second. Distances update every 15 seconds, and new instructions show at once. TalkBack and SandFly respond faster as you swipe or drag on these screens.

## Version 0.5.1

- Voice control now answers with beeps instead of words. Wake up plays two rising beeps, and go to sleep plays two falling beeps, also when it goes to sleep by itself after two quiet minutes.

## Version 0.5.0

- Voice control. Switch it on under What's Around wand on the Explore tab. Say wake up, then commands in your own words, like get me driving directions to the nearest gas station, walking directions to 2400 Elm Street, where am I, repeat, switch to motorized, mute, turn off street names, speak faster or use clock face directions; then go to sleep. Every setting can be changed by voice. Say what can I say for the list. The first time, BlindExplorer asks for the microphone and downloads its voice model, about 40 megabytes. Listening for wake up stays on your phone.

## Version 0.4.2

- Travel mode is now on the Explore tab, right under Where am I, instead of in settings: Automatic, from your speed; Always pedestrian; or Always motorized.

## Version 0.4.1

- Fixed: crossroads on divided roads, like many on FM 359, were called 5-way or 6-way intersections. The two halves of a divided road, and turn lanes beside it, now count as one way out, so a crossroads is a 4-way intersection and a T is 3-way.

## Version 0.4.0

- New Getting warmer mode, the first of the guidance modes for any place: no route, just how far it is and which way, like 20 feet at 6 o'clock, or 20 feet behind you, following your Directions setting. Good for the last stretch, parking lots and open spaces.
- What's Around is now called What's Around wand. It now always prefers places over intersections, and says what kind of place it is, like Westo Donuts, pastry shop, 380 feet.
- New high contrast look, so controls are easy to tell apart: bright amber buttons with borders, bordered switch panels that turn cyan when on, and red for anything that deletes or stops. Light mode uses deep blue and white.
- The Nearest intersection button is gone from the Explore tab.

## Version 0.3.6

- Offline maps is tidier. Your maps come first, in alphabetical order, each with Delete and the map's name, and an Update button only when a newer map is ready. Every other map follows, in alphabetical order.
- Many more places, and fewer out-of-date ones, as each state's map is rebuilt over the next day or so. Businesses now also come from Overture Maps (Foursquare, Microsoft, Meta and others), merged with OpenStreetMap so each place is listed once. Places that have closed are left out. Texas goes from about 245,000 places to about 1.4 million. Maps update by themselves on Wi-Fi.

## Version 0.3.5

- Closing BlindExplorer from recent apps, or Stop BlindExplorer in the notification, now closes it completely. It opens fresh every time: on the Explore tab, with no settings screen left open, and with the startup announcement of where you are.

## Version 0.3.4

- Fixed: with Audio ducking on, BlindExplorer kept changing the phone's volume, so screen readers kept announcing volume changes. Audio ducking now uses Android's standard way of asking other apps to lower their sound, and never touches your volume settings. Medium and Strong also lift BlindExplorer's voice above the music.
- Fixed: BlindExplorer's voice could be far too quiet. New Voice boost setting in Settings and help, Speech: Off, Light, Medium or Strong, Medium to start with, makes BlindExplorer's own voice louder without changing any volume setting. If version 0.3.3 left your media volume turned down, this version puts it back when it starts.

## Version 0.3.3

- Audio ducking, in Settings and help, Speech: Off, Light, Medium or Strong, off to start with. It turns music and other audio down while BlindExplorer's own voice speaks, in the app or in the background, and brings it back up afterwards. It doesn't affect your screen reader.
- Help and settings is now called Settings and help.

## Version 0.3.2

- Street names are announced the moment you turn onto a street again, as before 0.3.1, with no few-second wait. The steadiness beside parallel roads stays, in live exploration and while guided alike.

## Version 0.3.1

- Arriving: on the left or on the right is now worked out from the way you've really been moving, walking or in a car, and where the destination itself is, instead of trusting the route. It can also say straight ahead. The heads-up before arriving uses the real side too.
- Much steadier street names. BlindExplorer stays with the street you're on unless another is clearly closer, a new street must hold for a few seconds before it's announced, and while you're being guided the street your route has you on wins. This stops flipping between roads that run side by side, like Southwest Freeway and its HOV lane.

## Version 0.3.0

- New Camera screen, on the Explore tab and the Active route tab, with three choices. Everything is worked out on your phone, with no internet.
- Crosswalk: hold the phone upright at the curb, tipped down toward the crosswalk, and BlindExplorer tells you which way and how many degrees to turn to face straight along it, like Turn left 8 degrees, or Straight, and keeps telling you as you cross.
- Find the door: point the camera at doors and signs. BlindExplorer reads house numbers and signs and which way they are, and beeps when it sees your destination's number or name, like 1200 found, ahead.
- Traffic lights: BlindExplorer says when it sees a traffic light, and which way. It never says the light's color; always cross by the walk signal and traffic.
- New switch, Traffic lights at intersections, off to start with: adds Traffic light. to intersection announcements and to Where am I when the map shows one there. This needs maps built from December 2026 on; Texas is being rebuilt now, and other states get it in the next monthly update.

## Version 0.2.6

- Map browsing works with TalkBack and SandFly on. New: BlindExplorer map gestures, an accessibility service you turn on once, which makes the map browsing area a direct touch area, the way TapType does for its keyboard. Swipes and taps that start in the area go straight to BlindExplorer, and your screen reader works as usual everywhere else. The Map browsing tab has a Turn on map gestures button that opens the right settings screen; the user guide explains the steps, including Allow restricted settings.
- Turning in map browsing is fixed. Swipe left or right now finds the street on that side even at angled corners and where a street meets the far half of a divided road, and the direction of each street is judged a little way along it instead of right at the corner. When there's no street on that side, you hear which streets are there.

## Version 0.2.5

- Update notices now come as soon as a new version is out, not once a day: BlindExplorer checks when it starts and about every 15 minutes in the background, even when it isn't open.
- Help and settings, Updates now has a View release notes button, which opens the notes for the new version on their own screen, with Download and install update at the end. Tapping the update notification opens that screen.

## Version 0.2.4

- Where am I now has three levels, in Help and settings, Announcements and verbosity, Where am I. Brief: Heading north. Near 1200 Main Street. Normal, as before: adds the city and the next intersection. Detailed: also adds the neighborhood, zip code, county and state, and how accurate GPS is. While you're being guided, Brief keeps to the destination, distance remaining and next instruction, and Detailed adds where you are and GPS accuracy.

## Version 0.2.3

- In-app updates, like SandFly. Help and settings now has an Updates section. Check for new updates checks right away, What's new shows the release notes for a new version, and Download and install update installs it, with Android asking you to confirm. Once a day BlindExplorer also checks by itself and sends a notification when there's a new version; tap it to read what's new and install. You can turn this off with Check for updates automatically.

## Version 0.2.2

- Turn-by-turn instructions are now always in the same shape. After every turn you hear Continue for, the distance, then the next instruction, like Continue for 0.4 miles. Then, turn left onto Oak Avenue. Turns are always worded Turn left onto, Turn right onto, Go straight onto, Keep left onto and so on, with the street name. Name changes with no turn no longer count as a turn. The start of a route and a new route also say Continue for and the first turn.
- Arriving now says: You have arrived at your destination, on the left, or on the right. Then: Route deactivated.
- The next instruction on the Active route tab now counts down as you go, like Next: In 1.4 miles, turn left onto Main Street. Guidance also finds you again on the route after a GPS jump, instead of getting stuck.
- Fewer U-turns when rerouting: if a new route would still start with a U-turn, BlindExplorer tries again from further ahead along the way you're going. If you've just stopped, it uses the way you were going in the last minute.
- No more flipping between Springfield and Oak Hills. Places like Oak Hills, which the Census Bureau names but which aren't cities, are now said as the neighborhood, and the city is the one your mail goes to. A city, neighborhood, zip code or address change is only announced once two lookups in a row agree. The Texas map is being rebuilt for this; it updates by itself on Wi-Fi.
- The Routes tab is now called Go to, and has a Clear text button right next to the search field.
- New Save this spot as a favorite button on the Explore tab. Favorites now have a Rename action, so you can call a spot Home.

## Version 0.2.1

- The project's home on GitHub is now github.com/giantpos0-oss/BlindExplorer. The app's help links, map downloads and updates use the new address. Old links still work.

## Version 0.2.0

- Treker is now called BlindExplorer. The new name is on your home screen, in the notification, and in everything the app says. It installs over Treker, and your maps, favorites and settings stay as they were.

## Version 0.1.11

- Fixed: closing Treker from the recent apps list now stops it completely, the same as Stop Treker in the notification. It still keeps running when the screen is off or you switch to another app.
- Your exact house number indoors: Treker now uses a real address point out to about 160 feet away, preferring houses on the street you're on, so GPS drifting indoors no longer turns 1200 into 1301.
- Maps update themselves: when Treker starts, it checks for newer builds of your maps. On Wi-Fi it downloads them by itself and tells you; on mobile data it tells you one is ready. Offline maps now says whether each map is up to date.

## Version 0.1.10

- Fixed: exact house numbers from the new address points were sometimes in capitals, like MAIN Street, which a screen reader could spell out. They're now said normally: 1200 Main Street. The Texas map now has these address points; update it in Offline maps to get your exact house number.

## Version 0.1.9

- New Active route tab. While you're being guided, it replaces the Explore tab at the bottom left. It shows where you're going, the next instruction, the distance remaining and traveled, and updates by itself as you move. Its buttons are Repeat instruction, Where am I, Recalculate route, Step-by-step directions, Announcements while guiding, Report a route problem and Stop guidance. Announcements while guiding moved here from settings.
- Where am I now reads: Heading north. Near 1200 Main Street, Springfield. Next intersection in 250 feet. 3 ways, Main Street crossing Oak Avenue.
- While guided, Where am I says: On route. To. your destination. Traveled, Remaining, the next intersection, then the next instruction.
- Routes start with, for example: Motorized guidance. To. Corner Cafe. Route length, 4.2 miles. Then the first instruction.
- In a vehicle, instructions are said at 2 miles, at 1 mile, Get ready to at 0.2 miles, and at the turn. Continue for and the next instruction now come only after you've made the turn, not before.
- Rerouting no longer tells you to make U-turns. The new route starts in the direction you're already going.
- Intersections depend on how you're travelling. Walking: a beep, then for example 3-way intersection. Main Street crossing Oak Avenue. In a vehicle: just the cross street. Treker tells walking from driving by your speed over two minutes, like StellarTrek, or you can set Travel mode in Announcements and verbosity.

## Version 0.1.8

- The Where am I button is back on the Explore tab, below the GPS line. It, shaking the phone, and the summary when Treker starts all say the same thing, in HumanWare's style, for example: Heading north. 1200 Main Street. Next intersection in 250 feet, 3-way, Main Street crossing Oak Avenue. Springfield, Greene County, Texas, zip code 1 2 3 4 5.
- Exact house numbers: maps now include real address points, where counties publish them, so Treker can say your exact house number instead of an estimate. Where there are none, it still works the number out from the street's ranges and says about. This needs the rebuilt maps; update your map once it shows a newer build date.

## Version 0.1.7

- New: when Treker starts, it says where you are once, as soon as it knows: street, address, city, zip code and so on, whatever your announcement switches are set to.
- Fixed: Pause no longer stays on after Treker is closed and opened again. Treker always starts unpaused.
- New: city names outside city limits. Many neighborhoods, like Oak Hills, aren't inside any city's limits, but their mail goes to a city, like Springfield. Treker now uses that mailing city when you're outside city limits.
- New: house numbers almost everywhere. Where the map has no house mapped near you, Treker works out your house number from the Census Bureau's house number ranges for your street and which side of it you're on, and says it with about, for example about 1200 Main Street. This needs the updated maps, which are being rebuilt; download your map again once it shows a new build date.

## Version 0.1.6

- Fixed: street names stopped being announced indoors and in other places where GPS is a little rough. Now Treker names your street whenever it's clearly the nearest one, even with GPS up to about 100 feet off, and still says nothing when two streets are too close to call.
- Better battery life: when you've been still for 2 minutes, and aren't being guided or using What's Around, Treker checks your position every 15 seconds at low power instead of using precise GPS every second. As soon as the phone senses you moving, precise GPS comes straight back. The Explore tab says Saving battery while you're still while this is happening.
- Treker also looks up streets less often when you're not moving.
- Speech rate now goes up to 8 times normal speed, in steps of a half.
- Settings: every setting with several choices now has its own button, saying its current choice, for example Speech engine: Phone's default engine. Pressing it opens the choices on their own screen; Navigate up comes back. Switches and sliders stay on the page. Announce while guiding is also its own button now.

## Version 0.1.5

- Fixed: Treker could name the wrong street, such as a trail behind your house, right after starting or indoors. It was trusting rough first positions. Now nothing is named until GPS has given 5 precise readings in a row, every street name needs a precise reading, and a new street is only announced after 3 precise readings agree.
- Fixed: when you're standing still, a trail or footpath beside you no longer beats the street you're on. Trails and paths are named when you're on them.

## Version 0.1.4

- Removed: the Announce while guiding switches from the Routes tab during guidance. They're in Help and settings, under Announcements and verbosity, only.

## Version 0.1.3

- New: a bar across the top of every screen. It names the screen you're on and has Pause, or Resume when paused, at the top right. On a settings page, Navigate up is at the top left and takes you back to Help and settings.
- Changed: Pause has moved from the Explore and Routes tabs to that top bar, so it's on every screen.
- Removed: the Where am I button. Shake the phone instead, or move through the switches on the Explore tab, which show the latest city, state, street and so on.
- Removed: Announce while moving from the Announcements and verbosity settings, because it's on the Explore tab. Announce while guiding stays there, so you can set it before starting a route.
- Changed: verbosity options now read like Brief, for example: Main Street.
- Removed: the Back to Help and settings button, replaced by Navigate up.

## Version 0.1.2

- New: one Pause button pauses live exploration and route guidance together, and Resume brings both back. It's near the top of the Explore tab, on the Routes tab while guidance is running, and in the Treker notification as Pause or resume. While paused, guidance keeps following you silently; when you resume, Treker says the current instruction.
- New: a separate set of announcement switches for while you're being guided, under Announce while guiding on the Routes tab: country, state, county, city, neighborhood, zip code, street name, nearest address, approaching intersections and places you pass. They're used instead of the Explore tab's switches whenever guidance is running, in every travel mode.
- Removed: Mute guidance, replaced by Pause, and the Live exploration switch on the Explore tab, also replaced by Pause.

## Version 0.1.1

- Fixed: Treker kept saying GPS signal weak and GPS signal good again over and over, and could talk so much that the screen reader couldn't be heard. Now the GPS signal is only announced when a change lasts, weak for 20 seconds or good again for 15, and at most once every 3 minutes. You can switch these announcements off in Help and settings, under Announcements and verbosity.
- Fixed: announcements could pile up. Treker no longer repeats the same words within 10 seconds, and never lets more than two announcements wait; newer ones replace older ones.
- New: Mute guidance and Unmute guidance, on the Routes tab while guidance is running, for walking, driving and public transit. Guidance keeps going and the screen keeps updating; Repeat instruction still speaks when you press it.
- New: the Treker notification has Pause or resume announcements and Mute or unmute guidance, as well as Stop Treker.

## Version 0.1.0

The first build of Treker. Everything runs on OpenStreetMap and works offline, except public transit trips.

- Five tabs: Explore, Map browsing, Routes, Favorites, and Help and settings.
- Live exploration runs all the time, with a switch for each thing it announces: country, state, county, city, neighborhood, zip code, street name, nearest address, approaching intersections, direction of travel and places you pass.
- The switches under Announce while moving show the latest information for each one that's on, so you can read it with your screen reader any time.
- What's Around: point your phone to hear places and intersections in that direction.
- Map browsing: swipe up, down, left and right to walk the streets virtually, one intersection at a time.
- Routes: search for an address or place in one field, then start pedestrian, motorized or public transit guidance, explore it virtually, or add it to favorites.
- Favorites, including saving where you are.
- Offline maps: download your area's map in Help and settings. Walking and driving routes are made on your phone by Valhalla and recalculated when you go off route.
- Offline maps for every U.S. state, Washington D.C., Puerto Rico and the U.S. Virgin Islands, refreshed monthly.
- Accuracy: announcements pause when GPS is weak, the street you're walking along wins at corners, divided roads count as one intersection, zip codes come from Census Bureau zip code areas, and automatic tests check the math on every build.
- Report a map problem from the Explore tab, any place, map browsing or guidance. Reports go to OpenStreetMap so volunteers can fix the map, and some fixes take effect on your phone straight away.
- GPS accuracy down to about 30 feet: Treker uses the phone's most precise location mode and the GPS chip directly, smooths out wild fixes, and only names things or says you've arrived when GPS is that precise. The last 150 feet of a walk are guided straight to the destination, with distance and direction.
- Shake the phone for Where am I, even with the screen off.
- Speech settings: speech engine, voice, rate, pitch and volume.
- Verbosity settings: brief, normal or detailed announcements for streets, intersections, places and areas, and how early intersections are announced.
- Route settings: fastest or shortest; avoid stairs, prefer sidewalks, avoid alleys and prefer lit streets when walking; avoid highways, toll roads and ferries when driving.
- Directions as ahead, behind, left and right (the default) or clock face. No compass directions, except a route's first instruction.
- Distances in feet and miles, yards and miles, or meters and kilometers.
- Public transit trips from Transitous, with each stop named as you pass it.
