# Chiptune Tracker

Three music trackers for Android in one app, each with its own sound engine and screens:

- **Game Boy**, which works like LSDj: two square wave channels, a wave channel for synths, drawn waves and drum
  samples, and a noise channel
- **NES**, which works like FamiTracker: two pulses, triangle, noise and samples, plus the three channels of the
  VRC6 cartridge chip when you turn them on
- **Sega Genesis**, which works like the Game Boy one: six FM channels, the last of which can play drum samples, three
  squares and noise

To change between them, open PROJ, move to SYSTEM and press A. Each one keeps its own song open. All use a direction
pad and two buttons.

To listen with one earphone, open PROJ, move to AUDIO and press A. MONO mixes both sides together, on every system. It
changes nothing in the song, and WAV files stay stereo.

- 16 built-in drum samples, and waves you can draw with a finger
- Undo and redo, copy and paste, saved songs, and WAV export
- Touch controls, upright or sideways, plus keyboards and game controllers

## Install

1. On an Android phone (Android 7 or newer), download `chiptune-tracker.apk`.
2. Open it, and allow installs from unknown sources when asked.

## The NES tracker

It looks and works like the Game Boy tracker. SONG lists the frames of the song, with the pattern that each channel plays.
Go right, or drag sideways, for the channels after the fourth. PATT shows the notes of one channel. A row has a note, an
instrument, a volume and two commands. START loops the frame on the screen, and SELECT + START plays the song from there.

| Channel | Sound |
| --- | --- |
| PU1, PU2 | Square waves in four widths |
| TRI | Triangle wave, for bass. It has no volume, only on and off |
| NOI | Noise in 16 pitches, normal or metallic |
| DMC | 16 drum samples in the NES's 1-bit format. Each note is another one |
| VP1, VP2 | With VRC6: square waves in eight widths |
| SAW | With VRC6: a sawtooth |

**VRC6.** PROJ, VRC6 adds the three extra channels. Only some Japanese cartridges had that chip, so it is off at
first. Turning it off hides and silences the channels but keeps their notes, in the saved file too. "Lantern Run", the
NES demo song, has parts for it. With the chip on, the app sounds like the Famicom that it was made for, which has a
little more bass and treble than the NES.

| Tab | Screen |
| --- | --- |
| SONG | The frames of the song, and which pattern each channel plays in them. Press A twice for a new pattern |
| FRAM | One frame, with buttons to add, repeat, copy and remove frames |
| PATT | The notes. Press A twice for a note cut, three times for a release |
| INST | An instrument: how volume, arpeggio, pitch and pulse width change while a note plays, and SAVE and LOAD for presets |
| DRAW | Draw those changes with a finger, 60 steps a second |
| PROJ | System, tempo, speed, pattern length, VRC6 and colors |
| FILE | Save, load, new song, WAV export, and song files in and out |
| MIXR | Mute channels or hear one alone |
| SNDS | Ready-made instruments, and your own |
| HELP | Controls and commands |

Commands that both systems have use the same letters. B, C, D, E, F, H, K, L, P, R, S, T, V, W and Z do what the
[list below](#commands) says, with these differences:

| | On the NES |
| --- | --- |
| E | Works on every channel with a volume. Y 1-7 fades out and 9-F fades in |
| H | Goes to that row of the next frame, up to 3F, after the row it is on. FF stops the song |
| R | On samples, both digits are the ticks between hits |
| S | The sweep of the NES's own two pulses. Y 1-7 goes down and 9-F up |
| T | Tempo. 96 (150) is normal |
| W | Pulse width 0-3, or 0-7 on the VRC6. On noise, 1 is metallic |

These are only on the NES:

| | Command | Value |
| --- | --- | --- |
| 1, 2 | Up, down | Slides Y semitones up or down at speed X |
| 3 | Glide | Glides to every new note at this speed, until 00 |
| 7 | Tremolo | X speed, Y depth, until 00 |
| I | Fade | Volume up by X or down by Y, until 00 |
| J | Jump | Goes on with this frame |
| N | Speed | Ticks in each row |
| Y | Sample speed | 0F is the fastest |

The Game Boy's A, G, M and O have no NES version: there are no tables or grooves, and the NES sound is mono.

## The Genesis tracker

Songs, chains, phrases, tables and grooves work as in the Game Boy tracker, described below. There is room for 1022
phrases, so their numbers go on with 100 after FD. SONG has ten columns: go right,
or drag sideways, for the ones after the fourth.

| Channel | Sound |
| --- | --- |
| FM1 to FM5 | FM: basses, bells, brass, strings, guitars, electric pianos |
| FM6 | FM, or a KIT instrument with 16 drum samples |
| SQ1, SQ2, SQ3 | Square waves. A-2 is the lowest note that the chip can play |
| NOI | Noise, white or metallic |

**Start from a preset.** On INST, LOAD> has 29 sounds: basses, leads, keys, bells, FM drums, squares, hats and more.
Loading one sets the values on the screen, so you can see how it is made and change it.

**How FM works.** A sound has four operators, each a sine wave with its own volume, pitch and envelope. ALGO picks how they
are connected. The lit ones are heard. The others shape them: the louder a shaper is, the brighter the sound.

- On SYNT all four stand side by side. TONE moves every shaper at once, from dark to bright, and is the easiest change to
  make. LEVEL is the volume of an operator, MULT its pitch as a multiple of the note, and TUNE puts it slightly off.
  ATTK, DECAY, HOLD, FADE and REL are the envelope. KEY makes high notes shorter, TREM follows the LFO's tremolo, and LOOP
  repeats the envelope in the chip's eight ways.
- On DRAW, drag the corners of an operator's envelope with a finger. Tap the small ones for another operator.

**Noise.** On INST, PITCH says where noise gets its pitch. With NOTE it plays your notes and borrows the pitch of SQ3, which
rests meanwhile. STEPS uses the chip's own three pitches, and SQ3 follows what SQ3 plays.

**Sound.** On PROJ, SOUND is MODEL for the soft output of the first Genesis, or CHIPS for the bare chips. LFO is the speed of
the wobble that LFO.VB and LFO.TR on INST use. The chip has one for all channels.

A, B, C, D, E, F, G, H, K, L, O, P, R, T, V and Z do what the [list below](#commands) says. O works on the FM channels, as
the squares and the noise are always in the middle. M and S have no Genesis version. W picks the FM algorithm, 0-7, and on
noise 1 is metallic. These are only on the Genesis, except Y, which the NES has too:

| | Command | Value |
| --- | --- | --- |
| I | Level | Operator X, 1-4, gets level Y. F is the loudest |
| Q | Multiple | Operator X, 1-4, gets multiple Y |
| U | Tone | 01-7F brighter, 80-FF darker |
| X | Feedback | 0-7, rougher with each step |
| J | LFO depth | X tremolo 0-3, Y vibrato 0-7 |
| N | LFO speed | 1-8, 0 turns it off |
| Y | Sample speed | 0F is the fastest |

Everything from here on is about the Game Boy tracker. The buttons do the same in all three.

## Your first song

A song is made of **chains**, a chain is made of **phrases**, and a phrase holds 16 rows of notes. The app
opens with a demo song, so press START to hear it first. Then:

1. Tap FILE, move to NEW SONG and press A.
2. On the SONG screen, press A twice quickly on an empty spot to make a new chain. The four columns are the
   four channels, playing at the same time.
3. Tap CHAN, and press A twice quickly to make a new phrase.
4. Tap PHRS, and press A to put in a note. Hold A and press the direction pad to change it.
5. Press START to hear the phrase, and START again to stop.
6. Tap INST to shape the sound.
7. Tap FILE and choose SAVE AS.

The song you are working on is also kept when you leave the app.

## Channels

Each channel makes one kind of sound, as on a Game Boy. The app picks a fitting instrument when you add a note.

| Channel | Instrument type |
| --- | --- |
| PU1, PU2 | PULSE: square waves in four widths |
| WAV | WAVE: synths and drawn waves, or KIT: drum samples |
| NOI | NOISE |

## Synths and waves

A WAVE instrument runs through a set of 16 small waves while a note plays, and that movement shapes the sound.
There are 16 of these sets, called synths. The SYNTH setting on the instrument picks one.

**Let the app make the waves (SYNT).** Pick a SHAPE and a FILTER, then set VOLUME, CUTOFF and WARP for the first
wave and for the 16th. The app fills in the ones between. Hold A while you change a value to hear it. For a
"bwow" bass, use SAW and LOWP with CUTOFF at FF for the first wave and 20 for the last.

**Draw them yourself (WAVE).** Draw with a finger, or fill the wave with SINE, TRI, SAW or SQUARE. COPY TO ALL 16
gives one steady sound. To make it move, tap the small waves at the bottom and draw each one. Changing a setting
in SYNT replaces drawn waves, and UNDO brings them back.

**Choose how they play (INST).** PLAY runs through the waves once (ONCE), again and again (LOOP), forward and back
(PING), or stays on the first (HOLD). SPEED is how long each wave lasts.

## Presets

SAVE and LOAD at the lower right of SYNT and INST keep sounds inside the app, apart from your songs.

- On SYNT, a preset is the synth on the screen: its settings and all 16 waves, drawn ones too.
- On INST, a preset is the instrument, with its synth and table. The list shows the ones that fit its channel.

Loading a preset sets the values on that screen, so you can see how the sound is made and change it. The preset itself
stays as it was. Hold A while loading to hear it. UNDO brings the old sound back. Hold B and press A to delete one of
your own presets.

The app comes with a pulse kick, toms, basses, a lead, noise drums and more. TALK says "ah-ee-oh". Its waves hold the
overtones of a singing voice, so they show up as drawn waves on WAVE. TALK SLIDERS is as near as the SYNT settings get
by themselves. To make a note start on another vowel, give it the F command: F00 is ah, F04 eh, F06 ee, F0C oh and
F0F oo. Set PLAY to HOLD to stay on it. The vowels are clearest between C-5 and C-6.

## Controls

| Press | What it does |
| --- | --- |
| Direction pad, or tap a cell | Move the cursor |
| A | Put in the last value, or press the button under the cursor |
| A twice on an empty spot | Use a new chain, phrase, instrument or table |
| A twice on an instrument number in a phrase | Make a new instrument that fits the channel. Hold A + right past the last one does the same |
| Hold A + left/right | Change the value by 1 |
| Hold A + up/down | Change the value by 16, or a note by an octave |
| Hold B + A | Delete |
| Hold B + direction pad | Go to the next phrase, chain, channel or number |
| START | Play or stop what is on the screen |
| SELECT + START | Play the whole song |
| SELECT + direction pad, or the tabs | Change screen |
| The phone's Back button or gesture | Return to the screen before |
| SELECT + B | Start marking. Press B again with SELECT held to mark the column, then everything |
| B, while marking | Copy |
| SELECT + A | Paste |
| SELECT + B, then A | Make a separate copy of the chain, phrase, instrument or table under the cursor |
| UNDO | Undo. Hold it to redo |
| Tap PU1, PU2, WAV or NOI | Mute the channel. Hold to hear it alone |

While a channel sounds, its note is shown to the left of its name.

On a keyboard: arrow keys, X for A, Z for B, left Shift for SELECT and Enter for START.

## Screens

| Tab | Screen |
| --- | --- |
| SONG | Which chains each channel plays. Drag to scroll |
| CHAN | The phrases in a chain. TSP moves a phrase up or down in semitones |
| PHRS | Notes, instruments and commands |
| INST | The sound of an instrument |
| TABL | A small sequence of volumes, pitches and commands that runs inside each note |
| PROJ | Tempo, transpose, volume, screen colors and help |
| FILE | Save, load, new song, WAV export, and song files (`.chip`) in and out |
| GROV | How many ticks each row lasts, for swing |
| SYNT | Makes 16 moving waves from a shape and a filter |
| WAVE | Draw the waves by hand |

## Commands

Numbers are in hexadecimal. X is the first digit and Y the second.

| | Command | Value |
| --- | --- | --- |
| A | Table | Table to start, 20 stops it |
| B | Maybe | X is the chance that the note plays. In a table, the chance of hopping to row Y |
| C | Chord | Adds X and Y semitones in quick turns |
| D | Delay | Ticks to wait |
| E | Envelope | X is the volume, Y 1-7 fades out and 9-F fades in. On waves and kits, volume 0-3 |
| F | Finetune | On waves, moves to another frame |
| G | Groove | Groove to use |
| H | Hop | 0Y goes to row Y of the next phrase, FF stops. In a table, hops X times, or forever with 0 |
| K | Kill | Ticks until the note stops |
| L | Slide | Slides to this note over that many ticks |
| M | Master volume | X left, Y right, 0-7 |
| O | Output | 1 left, 2 right, 3 both |
| P | Pitch bend | 01-7F up, 80-FF down |
| R | Retrigger | X changes the volume, Y is the ticks between hits |
| S | Sweep | X is the time, Y 1-7 goes down and 9-F up, fastest at 1 and 9. On pulses it only works on PU1. On noise, changes the pitch |
| T | Tempo | Beats per minute |
| V | Vibrato | X speed, Y depth |
| W | Wave | Pulse width 0-3. On waves, X speed and Y length |
| Z | Random | Repeats the last command with random changes up to X and Y |

## How close it is to the real chips

The sound was checked against the chip emulators in Furnace: SameBoy's for the Game Boy, and NSFPlay's for the NES and
VRC6. With the same notes, each channel's volume and overtones come out within about half a decibel up to 16 kHz.

- **Game Boy** sounds like the first model, from its output before the speaker.
- **NES** mixes its channels unevenly, as the console does: loud samples press down the triangle and noise.
- **Left out on purpose:** the clicks and pops that the chips make when volumes change, and in NES vibrato and slides.
- **Estimates:** real consoles differ from each other. The filters at the output of the NES and Famicom follow the NESdev
  Wiki, where older versions list one more bass filter. The app has none of the hum, hiss or speaker sound.

## Building

You need JDK 17 or newer and the [Android SDK](https://developer.android.com/studio), with the `ANDROID_HOME`
environment variable set to its folder. Then run this in the project folder:

    ./gradlew assembleRelease

On Windows, use `gradlew.bat assembleRelease`. The APK is `app/build/outputs/apk/release/app-release.apk`.
It is signed with your own key, so uninstall the app first if you installed the APK from this repository.
Uninstalling deletes your songs, so save them with FILE, EXPORT SONG before that.

`./gradlew test` runs the tests.

| File | What is in it |
| --- | --- |
| `Song.kt`, `NesSong.kt`, `GenSong.kt` | Song data |
| `Chip.kt` | The `.chip` file format, shared by all systems. Older files are updated when the app starts |
| `Deck.kt` | What a tracker needs to be part of the app |
| `NesEngine.kt`, `NesTracker.kt`, `NesDemo.kt` | The NES sound chips, screens, instruments and demo song |
| `Ym2612.kt`, `GenEngine.kt` | The Genesis sound chips and their sequencer |
| `GenTracker.kt`, `GenPreset.kt`, `GenDemo.kt` | The Genesis screens, presets and demo song |
| `Engine.kt`, `Synth.kt` | Sequencer, sound channels, wave synth and drum sounds |
| `Tracker.kt`, `Pixels.kt` | Screens, editing and drawing |
| `TrackerView.kt`, `MainActivity.kt`, `Audio.kt` | Touch controls, files and sound output on Android |
| `Demo.kt` | The song that opens on first launch |

## Sources

- [Little Sound Dj](https://www.littlesounddj.com/) by Johan Kotlinski is the inspiration for the screens,
  controls and commands. This app has no LSDj code, graphics or sounds, and is not connected with it.
- [LSDisJ](https://github.com/rbong/LSDisJ), a disassembly project for LSDj, was the reference for song
  structure, limits and features.
- [Little Sound Dj effects commands](https://battleofthebits.com/lyceum/View/Little%20Sound%20Dj%20Effects%20Commands)
  on Battle of the Bits was the reference for what each command does.
- [FamiTracker](https://github.com/HertzDevil/famitracker-all) by Jonathan Liss is the inspiration for the NES song structure
  and instruments. Its source and the
  [Dn-FamiTracker effect list](https://dn-programming-core-management.github.io/Dn-help/hlp/effect_list.htm) were the
  references for what the NES commands do. The 16 vibrato depths come from it, and the rest is this app's own code. The app
  can't open FamiTracker files.
- The [NESdev Wiki](https://www.nesdev.org/wiki/VRC6_audio) and its
  [APU reference](https://www.nesdev.org/apu_ref.txt) were the references for the NES and VRC6 sound chips.
- [Pan Docs](https://gbdev.io/pandocs/Audio_details.html) was the reference for the Game Boy's sound chip and its output.
- [Furnace](https://github.com/tildearrow/furnace), with the chip emulators of
  [SameBoy](https://github.com/LIJI32/SameBoy) and [NSFPlay](https://github.com/bbbradsmith/nsfplay), was used to measure
  how close the sound is. None of their code is in the app. The level of the NES triangle, noise and samples follows
  NSFPlay's measurements.
- The Genesis's FM chip, a YM2612, follows [ymfm](https://github.com/aaronsgiles/ymfm) by Aaron Giles, rewritten in Kotlin
  from the copy in [Furnace](https://github.com/tildearrow/furnace), which was the reference for how trackers drive the
  console. [Nuked-OPN2](https://github.com/nukeykt/Nuked-OPN2) by Alexey Khokholov, which copies the chip's circuits, was the
  check: its output is in the tests, and two of its timing details are in the code. The page on the
  [SN76489](https://www.smspower.org/Development/SN76489) at SMS Power was the reference for the squares and noise.
- The 5x7 letters are the classic font from the
  [Adafruit GFX Library](https://github.com/adafruit/Adafruit-GFX-Library) (BSD license).
- "First Light", "Lantern Run" and "Neon Causeway", the demo songs in the app, are original.
- The waves of the TALK preset come from jstnwht's own singing. [ONNX Runtime](https://onnxruntime.ai/) with the
  KUIELab MDX-Net models and [librosa](https://librosa.org/) helped measure it.
- Made with [Kotlin](https://kotlinlang.org/) and the Android SDK, and tested with
  [JUnit](https://junit.org/junit4/) and [Robolectric](https://robolectric.org/).

## License

Copyright (C) 2026 jstnwht

This program is free software: you can redistribute it and/or modify it under the terms of the GNU General
Public License, version 3, as published by the Free Software Foundation. It comes with no warranty. See
`LICENSE` for the full text.

These parts come from others and keep their own licenses:

- The letters in `Pixels.kt` are from the Adafruit GFX Library, Copyright (c) 2012 Adafruit Industries, BSD
  2-Clause: `licenses/Adafruit-GFX-BSD-2-Clause.txt`
- The vibrato depths in `NesEngine.kt` are from FamiTracker, Copyright (C) 2005-2014 Jonathan Liss, GNU General Public
  License, version 2 or later
- `Ym2612.kt` is based on ymfm, Copyright (c) 2021 Aaron Giles, BSD 3-Clause: `licenses/ymfm-BSD-3-Clause.txt`
- The APK contains the Kotlin standard library, Copyright JetBrains s.r.o. and Kotlin contributors, Apache 2.0:
  `licenses/Kotlin-Apache-2.0.txt`
