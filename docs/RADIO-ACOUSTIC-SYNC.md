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
