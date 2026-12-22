# Releasing AAPS+

A release is a tag with notes, source only. Each user signs their own build: Android updates an app in place only under
the key it was installed with, and upstream can stop the loop of every build signed with a leaked key. Keep signed APKs
on the maintainer's own devices; release assets and Actions artifacts of this repository are public.

1. **Choose the commit.** The maintainer names it or approves the head of `origin/main`. Done when `AAPS+ CI` is green
   on that commit, and `AAPS+ pump scenarios` too if a pump driver changed since the last release.
2. **Check what users read.** Done when the README's list of extras, its therapy warnings and the guides it links to
   match that commit.
3. **Build it.** Done when `:app:assembleFullRelease` and `:wear:assembleFullRelease` succeed on a clean checkout of the
   commit, and the app installs with `adb install -r` over the previous release on an emulator and keeps its settings.
   For the first release, use the stock AAPS release it is based on. Sign both with the same throwaway key.
4. **Tag it.** The name is `<upstream-tag>-plus.<n>`, with `n` starting at 1 for each upstream release. Create it with
   `git tag -a`: the app shows only annotated tags as its build. Done when the tag is on `origin`.
5. **Publish the notes.** Run `gh release create <tag> -R Baz00k/AndroidAPS-plus --verify-tag` with notes that say what
   changed for users, what is not ready for therapy, and whether `DATABASE_VERSION` rose, since users then cannot go
   back. Done when the release page shows the notes and no APK.
