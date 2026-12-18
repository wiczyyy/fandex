# 04 - Keep notes and Android-only patches from restarting the web engine build

Files: .github/workflows/build.yml (3 places), .github/workflows/android.yml (trigger paths and cache key)

Problem found: both engine caches were keyed on hashFiles('engine-patches/**'), and android.yml also runs on any change there. Adding any file under engine-patches/ (even a text note) would change both keys and start a full rebuild of the web engine and the Android engine, and publish a new app release.

Change:
- build.yml: key uses 'engine-patches/*' (files directly in the folder only). Today that is the same set of files as before, so the key should come out the same and the saved web engine stays valid. (If GitHub hashed it differently the effect would be one web engine rebuild, no worse than what any new file would have caused.)
- android.yml: trigger paths and cache key use engine-patches/* plus engine-patches/android/*. Changing files in engine-patches/proposed/ no longer starts anything.
- New Android-only patches live in engine-patches/android/ so they never touch the web engine key.
Note: the Android engine key still changes once on purpose, because the two new patches are applied.
