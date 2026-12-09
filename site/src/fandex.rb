# FanDex compatibility layer for Pokémon Essentials games.
#
# The FanDex player writes this file into the engine's Preload folder each time
# a game starts, so it runs before the game's own scripts. It holds the fixes that mobile players
# such as JoiPlay apply to Essentials games, plus FanDex's screen modes.
# Every fix is written to do nothing when a game doesn't need it.

module FanDex
  # Filled in by the FanDex player at launch: "fit", "stretch" or "wide".
  # (Games added before this change also carry an older copy; this one wins.)
  remove_const(:SCREEN) if const_defined?(:SCREEN, false)
  SCREEN = "%FANDEX_SCREEN%"
  WIDE_RATIO = 16.0 / 9

  def self.log(msg)
    puts("[FanDex] #{msg}")
  rescue StandardError
    nil
  end
end

# ---------------------------------------------------------------------------
# Fix 1: frame timing in Essentials v19 and v20.
#
# Those versions define Graphics.delta_s as Graphics.delta divided by a
# million, because older mkxp-z reported the time between frames in
# microseconds. This engine reports it in seconds already, so the divided
# value is almost zero and timers never finish (the game seems to freeze).
# JoiPlay fixes this by making delta_s the same as delta. We do the same, and
# put it back whenever a game script tries to redefine it.
# ---------------------------------------------------------------------------
module Graphics
  class << self
    def delta_s
      delta
    end

    def singleton_method_added(name)
      super
      return unless name == :delta_s
      return if @fandex_fixing_delta

      @fandex_fixing_delta = true
      define_singleton_method(:delta_s) { delta }
      @fandex_fixing_delta = false
      FanDex.log("Kept Graphics.delta_s in seconds (Essentials v19/v20 timing fix)")
    end
  end
end

# ---------------------------------------------------------------------------
# Fix 2: widescreen that shows more of the map instead of stretching.
#
# Essentials sets its screen size once at startup with Graphics.resize_screen.
# In widescreen mode we keep the game's height and widen it to 16:9, then
# update the size settings Essentials reads, so the overworld draws more tiles
# and the camera stays centred on the player. Menus and battles that a game
# drew at fixed 4:3 positions keep that layout, so this mode is marked
# experimental in the player and can be switched off per game.
# ---------------------------------------------------------------------------
if FanDex::SCREEN == "wide"
  module Graphics
    class << self
      alias_method :fandex_original_resize_screen, :resize_screen

      def resize_screen(width, height)
        wide = ((height * FanDex::WIDE_RATIO) / 4.0).round * 4
        wide = width if wide < width
        fandex_original_resize_screen(wide, height)
        FanDex.widen_settings(width, wide)
      end
    end
  end

  module FanDex
    def self.replace_const(owner, name, value)
      return unless owner.const_defined?(name, false)

      owner.send(:remove_const, name)
      owner.const_set(name, value)
    rescue StandardError => e
      log("Could not update #{owner}::#{name}: #{e.message}")
    end

    def self.widen_settings(old_width, new_width)
      return if old_width == new_width

      # Essentials v19, v20 and v21
      if defined?(::Settings) && ::Settings.is_a?(Module) &&
         ::Settings.const_defined?(:SCREEN_WIDTH, false) &&
         ::Settings::SCREEN_WIDTH == old_width
        replace_const(::Settings, :SCREEN_WIDTH, new_width)
      end
      # Essentials v17 and v18
      [:DEFAULTSCREENWIDTH, :SCREEN_WIDTH].each do |name|
        if Object.const_defined?(name, false) && Object.const_get(name) == old_width
          replace_const(Object, name, new_width)
        end
      end
      # The camera centre is worked out once when the scripts load.
      if defined?(::Game_Player) && ::Game_Player.const_defined?(:SCREEN_CENTER_X, false) &&
         defined?(::Game_Map) && ::Game_Map.const_defined?(:TILE_WIDTH, false) &&
         ::Game_Map.const_defined?(:REAL_RES_X, false)
        center = ((new_width / 2) - (::Game_Map::TILE_WIDTH / 2)) * ::Game_Map::REAL_RES_X
        replace_const(::Game_Player, :SCREEN_CENTER_X, center)
      end
      log("Widescreen: #{old_width} -> #{new_width} pixels wide")
    end
  end
end

FanDex.log("Compatibility layer loaded (screen: #{FanDex::SCREEN})")
