# Android download publication

The production deploy runs `publish_android_release` after collectstatic and public
HTTPS readiness. It hashes both the checked-in APK and the publicly served bytes
before activating the canonical `CallAppRelease` record used by Call Intelligence's
Download for Android button. Failed verification leaves the existing release active.
Publication is idempotent, preserves release history, refuses conflicting checksums
for the same version code, and does not downgrade a newer active release.

The active v1.7 release (version code 11) uses package
`com.shvya.callintelligence.mobile` and API origin `https://shvya-ai.in/`.
Its new release certificate SHA-256 is
`c6479341db0cba150515b1b08dbd3ae492edc6247d4c41c8ad95233f5616ceb0`.
The signed APK SHA-256 is
`8dbf0906e5e80240bbce4325af320fae16678ec2eaa85f8a452eb3ae012f37c1`.
It installs alongside both earlier packages. Users must sign in and grant
permissions again, then disable tracking in the older app to avoid duplicate
tracking. This release does not transfer the old app's private pending queue.
Sync pending calls from the old app before removing it when its old endpoint is
available. Two-sided audio remains dependent on device support and acceptance
testing; building and signing do not demonstrate that both parties are audible.

Build signed releases using all four environment variables:
`SHVYA_ANDROID_KEYSTORE`, `SHVYA_ANDROID_STORE_PASSWORD`,
`SHVYA_ANDROID_KEY_ALIAS`, and `SHVYA_ANDROID_KEY_PASSWORD`.
Keep the keystore and passwords outside the repository. Future updates to this
new package must preserve this signing identity. Partial signing configuration
fails the build. Without signing variables, CI creates an explicitly named
unsigned verification APK; release builds never fall back to a debug key.
CI verifies the signature and package/version of the checked-in dashboard APK.

The signed universal APK is stored losslessly as `.apk.xz` to fit the repository
upload channel. `python scripts/assemble_android_release.py` restores the exact
signed bytes, verifies the pinned SHA-256, and refuses mismatched existing files.
The application image assembles it before static collection; Android CI also
assembles it before signature verification. The dashboard still serves a normal
`.apk` file. No architectures or executable code are removed for storage.

The retained v1.6 Preview (version code 10) is the previously verified APK from the
Android authentication/UI update. SHA-256:
`a9e271d9637214db2a91048f56691ebb8cb3ffc3b9c58653c1823e06007c2437`.
It uses package `com.shvya.callintelligence.preview` and installs alongside v1.5
because the original signing key was unavailable. It is not a mandatory in-place
update. Its installation note appears next to the dashboard download button.

To publish a subsequent release, commit the signed binary under a new immutable
`static/downloads/` filename, update `apps/telephony/releases.py`, and promote through
the normal CI-gated production deploy. Never overwrite an existing APK filename.
