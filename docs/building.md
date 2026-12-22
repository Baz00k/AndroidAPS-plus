# Building AAPS+

There is no APK to download. As with AAPS, you build the app yourself, for your own use. Do not give the APK to anyone
else.

You need a computer. AAPS+ builds the same way as AAPS, so follow one of the AAPS guides with the changes below:

- [Android Studio](https://wiki.aaps.app/en/latest/SettingUpAaps/ComputerBuild.html)
- [Command line](https://wiki.aaps.app/en/latest/SettingUpAaps/CLIBuild.html)

Browser builds have not been tested with AAPS+. The **AAPS CI** workflow builds stock AAPS, even in a fork of AAPS+.

## If you already use AAPS

- **Sign with the keystore you used for AAPS.** Android installs AAPS+ over AAPS only if both have the same key. With
  another key you would have to uninstall AAPS, which erases its settings and history.
- **Do not go back to an older version.** AAPS+ 4.0.1 can replace AAPS 4.0.1 or older, but not a newer AAPS.
- Export your settings first, and keep a copy of the export outside the phone.

## What to do differently

1. **Get the AAPS+ code.** Where the guide clones AAPS, use this address and a new folder:

   ```
   https://github.com/Baz00k/AndroidAPS-plus.git
   ```

2. **Switch to a release.** Find the newest version on the
   [releases page](https://github.com/Baz00k/AndroidAPS-plus/releases), for example `4.0.1-plus.1`. Do not build `main`:
   it holds unreleased work.
   - Android Studio: **Git > Branches > Checkout Tag or Revision**, then type the version.
   - Command line: `git checkout 4.0.1-plus.1`
3. **Build `fullRelease`** and sign it, as the guide says. For a watch, build the wear app from the same version with
   the same keystore.
4. **Back up the keystore and its passwords** outside the computer. Every update needs them.

Then [install the APK](https://wiki.aaps.app/en/latest/SettingUpAaps/TransferringAndInstallingAaps.html). If Android
refuses to install it over AAPS, do not uninstall AAPS: check that you used the right keystore.

## Closed loop

AAPS+ counts as a development version of AAPS, so AAPS keeps closed loop off and says "Running dev version. Closed loop
is disabled."

## Update

Export your settings, get the new release and build it with the same keystore. Fetch, do not pull: `main` is rewritten
for each AAPS release.

- Android Studio: **Git > Fetch**, then step 2 above.
- Command line: `git fetch --tags`, then `git checkout` with the new version.
