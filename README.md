# Chiptune Tracker

A four-channel music tracker for Android with a Game Boy style sound. It works like LSDj: you build songs
from short patterns, using a direction pad and two buttons.

- Two square wave channels, a wave channel for synths, drawn waves and drum samples, and a noise channel
- Song, chain, phrase, instrument, table, groove, synth and wave screens
- 16 built-in drum samples, and waves you can draw with a finger
- Undo and redo, copy and paste, saved songs, and WAV export
- Touch controls, upright or sideways, plus keyboards and game controllers

## Install

1. On an Android phone (Android 7 or newer), download `chiptune-tracker.apk`.
2. Open it, and allow installs from unknown sources when asked.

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
| S | Sweep | X is the time, Y 1-7 goes down and 9-F up. On noise, changes the pitch |
| T | Tempo | Beats per minute |
| V | Vibrato | X speed, Y depth |
| W | Wave | Pulse width 0-3. On waves, X speed and Y length |
| Z | Random | Repeats the last command with random changes up to X and Y |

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
| `Song.kt` | Song data and the `.chip` file format |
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
- The 5x7 letters are the classic font from the
  [Adafruit GFX Library](https://github.com/adafruit/Adafruit-GFX-Library) (BSD license).
- "First Light", the demo song in the app, is original.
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
- The APK contains the Kotlin standard library, Copyright JetBrains s.r.o. and Kotlin contributors, Apache 2.0:
  `licenses/Kotlin-Apache-2.0.txt`
