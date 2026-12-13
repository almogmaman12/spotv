# Spotv Radio build and release

`radio-edition` has its own Android workflow and artifact names. The app ID is
`com.almog.spotv.radio`; neither the Spotify app ID nor Spotify credentials are
used by this workflow. Branch pushes and pull requests targeting this branch
run the debug unit tests and produce a debug APK. Nothing is published by a
normal push.

A release requires a deliberate push of a tag named `spotv-radio-v<version>`
on a commit in `radio-edition` (not present on `main`). The tag must match the APK's
`versionName`. The radio release job never uses Spotify signing secrets. Before
tagging, configure these GitHub Actions secrets with a dedicated radio signing
key: `RADIO_KEYSTORE_BASE64`, `RADIO_STORE_PASSWORD`, `RADIO_KEY_ALIAS` and
`RADIO_KEY_PASSWORD`. Store the keystore securely; future radio releases must
retain its signer for upgrades. A debug install is typically signed by a
different key and will not update in place with the release APK.

The release job requires successful tests, verifies the app ID and signer, and
creates only a draft prerelease marked not latest with a radio-named APK and
its SHA-256 checksum. A human must review and publish the draft; it must not
replace any existing Spotify release. No signing material or APK belongs in
the repository.
