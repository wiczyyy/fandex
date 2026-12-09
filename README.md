# FanDex

A catalog of Pokémon fan games with a browser player for Pokémon Essentials games.

- **Browse** fan games, see where each one runs and its current version, and go to its official page.
- **Play in the browser**: add the copy you downloaded from the developer. It is repacked and stored in your browser only, and nothing is uploaded.

## How the player works

The player runs [mkxp-z](https://github.com/mkxp-z/mkxp-z), the open-source RPG Maker XP engine used to run Essentials games outside Windows, compiled for the web. The build steps come from [mkxp-z-libretro-emscripten](https://github.com/white-axe/mkxp-z-libretro-emscripten).

FanDex adds a small compatibility script (`site/src/fandex.rb`) to each game when it's loaded:

- **Essentials v19/v20 timing fix** (the same fix JoiPlay applies): keeps `Graphics.delta_s` in seconds so timers don't stall.
- **Widescreen (beta)**: widens the game's own screen to 16:9 so more of the map shows, and re-centres the camera.

Other player features: three screen modes (original shape, stretch, widescreen), performance mode (frame skipping), on-screen buttons for touch screens, controller support, fast-forward, save states and save backups.

## Building

GitHub Actions builds the engine and publishes the site to GitHub Pages on every push to `main` (`.github/workflows/build.yml`).

FanDex is not affiliated with Nintendo, Game Freak, The Pokémon Company or any listed developer. It does not host games.
