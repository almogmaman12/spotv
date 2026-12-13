# Spotv Radio

An independent Android TV internet radio edition of Spotv. Package:
`com.almog.spotv.radio`. Install it alongside `com.almog.spotv`; each app has
its own data directory, permissions, preferences, installation and upgrade path.
This branch does not replace or merge into the Spotify edition on `main`.

## First preview

- Radio Browser discovery: worldwide popular stations; lookup by station, two-letter country
  code, language, and genre; Israel, music and talk shortcuts; paginated results and mirror
  failover. Local favorites, recent stations, last station and manual stream URLs.
- Android Media3 background playback and system media controls, single decoded stream,
  automatic audio focus, retry/fallback, and no pretend previous/next song controls.
- Listening Room with station art, a steady artwork-tinted backdrop, and late-bound lyrics.
  No Spotify account, process, session, or Spotify API is used.
- ICY and in-band ID3 artist/title parsing are not proof of a song offset. When the recognized
  artist/title matches an unambiguous LRCLIB result, lyrics can be read without highlighting.
  If available, choose a heard line to opt into manual line synchronization and trim by ±0.5 s.
  Manual sync is reset on song/station change or loss of playback. No timestamps are inferred
  from the stream clock, and this LRCLIB path does not invent synchronized letters or words.
  The original Kinetic/Showtime rendering primitives are retained for real timestamps.

## Develop

Build using Android Studio or `./gradlew testDebugUnitTest assembleDebug` with JDK 17+
and Android SDK 35. For a Windows checkout open the `radio-edition` worktree as a separate
project. Verify the APK package ID before TV installation. For CI and separate signing, see
[Radio releases](docs/RADIO-RELEASES.md).

## Not validated as production features

Automatic acoustic alignment, short-sample fingerprint coverage, track-version calibration,
broadcast delay estimates, over-the-air metadata accuracy and long-running TV frame pacing are
open. No microphone is requested and no audio samples are uploaded. Radio-specific EQ,
rewind, worldwide station-quality guarantees, fine-grained word/letter sync in live broadcasts
and recommendation history synchronization are not part of this preview. Directory availability
is the directory's most recent check, not an assurance a broadcaster is reachable today.
