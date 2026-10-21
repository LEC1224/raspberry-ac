# Making a release

Official releases contain a signed Android APK, an installable Pi source bundle,
the optional V2 print bundle, checksums and a small asset manifest. They contain
no configured SD image, captured private IR sessions, phone pairing data or
Android signing keys.

## Build and check

Use a full Git checkout. Python 3.11+ is recommended for development. The Pi runs
the Python supplied by Raspberry Pi OS; there are no pip runtime dependencies.
Android builds require JDK 17, Android SDK platform 36 and build-tools 36.0.0.
Set `JAVA_HOME` and `ANDROID_HOME` before building.

1. Update `VERSION`, the default Android version code in
   `scripts/build_android.py`, the changelog and version-specific documentation.
   The Android version code must increase on every released update.
2. Run `python -m unittest discover -s tests -v` and
   `python scripts/check_android_discovery.py`.
3. Run `python scripts/build_android.py`. Official updates must use the retained
   `.local/android-signing/` key and password. Back them up privately. A first
   build creates a new key automatically; another person's key cannot update an
   official APK in place.
4. Verify the APK version with the SDK's `aapt2 dump badging` and its certificate
   with `apksigner verify --print-certs`. Test installation over the previous APK
   and run the read-only emulator checks described in [Android](../android/README.md).
5. Review all staged files for private material. Commit the final sources, then
   run `python scripts/package_release.py`. Assets go to ignored `dist/vVERSION/`;
   `release.json` records the source commit. The archive uses an explicit file
   list and normalizes script line endings and executable permissions.
6. Extract the Pi archive to a separate directory. Run its regression suite on
   Linux and review `sudo bash scripts/install_pi.sh --user "$USER" --dry-run`
   on a Pi. A real installation must also be checked on a clean supported OS
   before claiming that hardware/OS combination is verified.
7. Create tag `vVERSION` at the tested source commit and attach all generated
   assets to a GitHub release. Verify downloaded asset hashes against `SHA256SUMS`.

The CI workflow runs the Python suite on Windows and Linux, native Java network
checks, and an Android build. CI uses a temporary signing key and does not publish
an official APK. Its checks do not establish IR reception by an appliance.

## Install and update checks

The installer has tests for account selection, overlay configuration, state
preservation, service generation and update failure paths. Actual package
installation, GPIO drivers, power stability, discovery on a physical phone and
AC responses need physical validation. Document which ones have been checked;
do not infer them from successful commands.

On an existing installation use the public installer described in
[getting started](getting-started.md). Keep state and signing keys outside Git.
An enabled existing schedule remains enabled through an update, so coordinate
deployment with the user's heating/cooling needs. New installations default to
automation disabled. The installer does not send IR itself or reboot the Pi.
