# Acoustic lyrics alignment lab

This is a Glglz-first development path, not an enabled recognition provider.
The TV keeps the documented manual/unavailable fallback until it has both a
verified recording and a trustworthy song-relative clock.

## What is tested

- Glglz's saved public stream advertised ICY blocks but sent no song title in
  the observed sample. The desktop lab extracted 156 Chromaprint frames from
  a 22-second public Glglz window without keeping or uploading the audio.
- Generated reference tracks and a 32 kbps MP3 query exercised the local
  matcher. It recovered offsets at 8.37 s and 19.37 s within 56 ms in that
  fixture; unknown recordings, repeats, competing releases and time
  disagreement were rejected. This is not a Glglz accuracy claim.
- The TV debug build observes only numeric format and proof of the actual
  Media3 audio presentation clock. It does not retain decoded samples, log
  song text, request the microphone, or add a second decoder.
- The clock's acceptance gate needs two non-overlapping observations for the
  same recording and the same playback epoch. It uses player presentation
  time, rejects stale evidence and does not advance while playback stalls.

## Reproduce the local tests

From tools/radio run `python -m unittest -v` with an FFmpeg build that includes
Chromaprint. The fixture generates its own music and removes temporary files.
Run `python acoustic_alignment_lab.py --probe-glglz` for capture only, or
`python acoustic_alignment_lab.py --query excerpt.mp3 --reference recording.wav`
for authorized local reference recordings. The lab does not contact an online
recognition service.

## Remaining integration

A supported reference catalog covering real Glglz songs is still missing.
AcoustID's documented lookup can suggest a recording, but does not supply a
playback offset. Apple's Android ShazamKit can supply an offset, but the
country/catalog coverage and developer-token requirements must be resolved
before adopting it. Do not reuse the old unofficial service, request a mic,
or silently turn a title match into a playback clock. No test on another
station is needed before the Glglz path is verified.

## Open reference catalog

The AcoustID public dataset actually includes signed subfingerprint arrays
linked to MusicBrainz recording IDs, not just title metadata. The new
`tools/radio/acoustid_catalog.py` imports a bounded dated subset, joins exact
recording IDs and keeps the source and CC BY-SA 3.0 attribution in every
export. It does not silently substitute a nearby release or download
fingerprint shards when nothing matches the small joins.

Example verified from the real December 12, 2026 archives:

```text
python acoustid_catalog.py --recording-mbid 4408f364-12d2-4c1e-904b-9b5bfd86476d --day 2026-12-12 --output reference.json
python acoustic_alignment_lab.py --probe-glglz --catalog reference.json
```

The join imported one genuine recording and the live check correctly made no
match against that one-item reference set. This is a data-path test, not a
measurement of Glglz's recording coverage. The desktop probe cannot set the
TV clock. Do not commit downloaded reference data or use a small reference
set to imply coverage of the entire station.

For finding Glglz candidates, Tuneping's no-key lookup did not have the saved
station ID. AirplayChart lists this specific station and has a documented
free key API, but current-play responses require authentication. Logged play
times are only candidate hints, never an anchor for what the TV outputs.

## Local Android fingerprint probe

Build from Windows with JDK 17+, Android NDK 29.0.13846066, CMake and Ninja:
`tools/radio/build-native-probe.ps1 -Abi armeabi-v7a -Cmake <cmake.exe> -Ninja <ninja.exe>`,
then `gradlew.bat assembleDebug`. The script pins official Chromaprint 1.5.1
and KissFFT 131.1.0 source commits, uses the Android NDK, and writes the
library under ignored Gradle build output. Normal CI and release builds do
not build or ship this native debug probe. Keep it local until redistribution
requirements are addressed. Chromaprint as built is LGPL-2.1; KissFFT is
BSD-3-Clause. See the upstream LICENSE.md and COPYING.

The debug process reads one 11-second PCM window from its existing sink. A
worker calculates the fingerprint, clears the PCM and fingerprint arrays,
and logs only a frame count after the sink clock reaches the end of that
window. It does not access the microphone, save broadcast audio, call Shazam
or send audio/signatures to a third party. It does not unlock lyrics or
claim a track match.
