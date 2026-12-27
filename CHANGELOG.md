# Changelog

What changed in each version of MusicDeck. The newest version is always on the
[releases page](https://github.com/athathin/MusicDeck-Android/releases/latest), and MusicDeck installs it by itself (Settings › System).

## 0.3.4 (27 Dec 2026)

Fixed:
- When a song's details can't be saved, the song always stays as it was: on some storage it could be lost.

## 0.3.3 (22 Dec 2026)

Changed:
- Looking for a new version no longer runs into GitHub's limit of 60 checks an hour, which all your apps and devices on one connection
  share. If GitHub still says no, the app tells you when to try again instead of showing "403".

Fixed:
- Release notes that couldn't be loaded right after an update are shown the next time the app opens.

## 0.3.2 (22 Dec 2026)

Fixed:
- Changing a playlist at the moment a download finished could lose one of the two changes: both now stay.
- The play counts can no longer be lost when the app is stopped while saving them.
- A song saved on your other device could be missed until MusicDeck was restarted, when its list arrived through SyncDeck with an older
  time.

## 0.3.1 (19 Dec 2026)

Changed:
- Now playing: the ⋮ menu moved to the top right (where the sleep timer button was) and has the sleep timer in it.
  Add to playlist and Download are buttons at the bottom right, next to the devices button. Play next and Add to queue
  are gone from it (the song is already playing).
- The devices button and the "Playing on <PC>" name next to it are one button now (tap either).

Fixed:
- Pausing on the phone sometimes still showed the music playing on the PC, and jumping to another point of a song
  playing on the PC took several tries: the phone now keeps showing what was asked for until the PC has done it,
  sends its own changes again if they didn't get there, and sends "play" or "pause" instead of "play/pause".

## 0.3.0 (19 Dec 2026)

Changed:
- **Play on another device**: the devices button next to the song playing (in the bar and on Now playing,
  also ⋮ › Devices) moves the music between the phone and the PC mid-song (same queue, same song, same second).
  While it plays on the PC, the phone's play, pause, skip, seek, shuffle, repeat, queue and song taps run the PC, and
  "Playing on <PC>" shows under the song. The PC's MusicDeck has the same button, so it can take the music back or play
  it on the phone. Pairing with a PC is in the same place: Devices › Connect to a PC.
- This replaces the old PC remote screen, Move the music and Listen together. The PC needs MusicDeck 0.5.0 or newer.

## 0.2.1 (19 Dec 2026)

- Downloads "Best" (the new default): YouTube's Opus audio saved as .opus, tagged with title, artist and cover; Edit details works on .opus files too.
- Volume levelling aims at -14 LUFS (was -16), the usual level of music apps, same as the PC.

## 0.2.0 (19 Dec 2026)

New:
- **Light theme**: Settings › Appearance has Dark, Light and Follow the phone. The status bar follows too.
- **Settings like every Deck app**: a list of sections, each opening its own page: Library (the music folder),
  Playback, Equalizer, Lyrics and Streaming, then Appearance, System (updates, uninstall) and Support.
- **Uninstall** in Settings › System, with Android's own confirm box.

## 0.1.1 (13 Dec 2026)

New:
- **Recently played** has streamed songs too (YouTube, SoundCloud, Bandcamp), and what you played on the PC: the last
  50 different songs, newest first, from the play history both apps keep.

## 0.1.0 (13 Dec 2026)

The first release on GitHub. Version numbers start again from 0.1.0 here.

New:
- **Updates**: MusicDeck installs new versions from GitHub by itself, once a day when it opens (Android may ask you
  to confirm; Settings › Updates, on by default). Check now, any time, from the same place.
- **Release notes** after each update: what changed, as updates and bug fixes, with a link to report a bug, request a
  feature, or share a thought. Settings › Updates shows them again, or turns them off.
