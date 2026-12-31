# FanDex compatibility layer for Pokémon Essentials games.
#
# The FanDex player writes this file into the engine's Preload folder each time
# a game starts, so it runs before the game's own scripts. It holds the fixes that mobile players
# such as JoiPlay apply to Essentials games, plus FanDex's screen modes.
# Every fix is written to do nothing when a game doesn't need it.

module FanDex
  # Filled in by the FanDex player at launch: "fit", "stretch" or "wide".
  # (Games added before this change also carry an older copy; this one wins.)
  # Games added before this change also carry an older copy of this script that
  # may run after this one and reset SCREEN, so the mode lives in MODE too.
  remove_const(:SCREEN) if const_defined?(:SCREEN, false)
  SCREEN = "%FANDEX_SCREEN%"
  STILL_TILES = "%FANDEX_STILL_TILES%" == "yes"
  MODE = SCREEN.dup.freeze unless const_defined?(:MODE, false)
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

# Runs code around one of the game's own methods without the rename trick.
# Renaming (alias_method, then defining the name again) goes wrong when the game or one of
# its plugins has put its own layer in front of that method (Module#prepend, whose method
# calls super): the rename copies the plugin's layer, the plugin's super then lands on our
# wrapper, and the two call each other until the stack runs out (World Frontier's fight
# menu, Indigo's messages and command menu: "stack level too deep" on the native engine).
# All of our layers are put in place of the method and call the kept original directly
# (see "In-place wrapping" below). Until 0.1.397 they were prepended instead. That broke
# games that load more scripts after our layer went on: when two of them did
# `alias old_x x; def x`, both aliases copied our prepended layer, and the first script's
# version was silently dropped (Pokemon Z's "Sombras" and GS Vitro's "ZIK FIX" never ran
# their Spriteset_Map set-up: "undefined method `each' for nil" on the first map, #245, #247).
module FanDex
  # wrap_around(owner, :name, tag: :x) { |nxt, a, b| ... }
  #   The block runs on the object (self and @ivars work as in the method itself).
  #   a = the arguments, b = the block the caller gave. Call nxt.call(*a, &b) to run the
  #   original (or nxt.call(other, *args)); skip it to replace the original. Use `next`,
  #   not `return`, inside the block. tag: makes the wrap idempotent per owner and name
  #   (a second call with the same tag does nothing and returns false). reentry: a proc
  #   (object, args, block) whose value answers a second entry on the same object from
  #   inside the first, instead of running the method again.
  def self.wrap_around(owner, name, tag: nil, reentry: nil, &blk)
    return wrap_inplace(owner, name, tag: tag, &blk) unless reentry
    busy = {}.compare_by_identity
    wrap_inplace(owner, name, tag: tag) do |nxt, a, b|
      next reentry.call(self, a, b) if busy[self]
      busy[self] = true
      begin
        instance_exec(nxt, a, b, &blk)
      ensure
        busy.delete(self)
      end
    end
  end

  GATE_GO = ::Object.new.freeze

  # Lean variant for methods called hundreds of times a frame (the per-call cost of
  # wrap_around is several times higher). gate.call(object, args) returns GATE_GO to run
  # the original, or any other value, which is then answered without running it.
  def self.wrap_gate(owner, name, tag: nil, &gate)
    wrap_inplace_gate(owner, name, tag: tag, &gate)
  end

  # ---- In-place wrapping ----
  #
  # wrap_inplace puts our method where the engine's method lives (like the old rename
  # trick) but never calls through a NAME: the method that was there is kept as an object
  # (origin_method) and called directly. So nothing a game does afterwards can loop:
  #   - the game aliases or re-aliases it: its copy of our method calls the kept method;
  #   - the game prepends a module that calls super: that goes into our method, which goes
  #     to the kept method;
  #   - a game layer was already prepended BEFORE we got here: we keep the method under
  #     it, so its super reaches us and we go on below it (no loop; the old rename copied
  #     the game's layer and looped);
  #   - this file is loaded twice: the second copy keeps the first copy's method.
  # What it does not do: if a game later REPLACES the method outright (def, no alias), our
  # layer is gone, as with the old rename. Hooks where that matters re-install themselves.
  # Same block as wrap_around: |nxt, args, blk|; nxt.call(*args, &blk) runs the kept method.

  # The method that is really in place under the owner's own name, skipping modules that
  # were prepended in front of it.
  def self.origin_method(owner, name)
    m = owner.instance_method(name)
    front = owner.ancestors.take_while { |x| !x.equal?(owner) }
    m = m.super_method while m && front.include?(m.owner)
    m || owner.instance_method(name)
  end

  # A second name for the method that is really in place (not for a layer a plugin put in
  # front of it): alias_method would copy that layer, and calling the copy loops with it.
  def self.keep_as(owner, new_name, name)
    return false if owner.method_defined?(new_name) || owner.private_method_defined?(new_name)
    owner.send(:define_method, new_name, origin_method(owner, name))
    true
  end

  def self.wrap_inplace(owner, name, tag: nil, &blk)
    return false if !tag.nil? && layered?(owner, name, tag)
    orig = origin_method(owner, name)
    priv = owner.private_method_defined?(name)
    owner.send(:define_method, name) do |*a, &b|
      nxt = proc { |*x, &y| orig.bind_call(self, *x, &y) }
      nxt.ruby2_keywords if nxt.respond_to?(:ruby2_keywords)
      instance_exec(nxt, a, b, &blk)
    end
    owner.send(:ruby2_keywords, name) if owner.respond_to?(:ruby2_keywords, true)
    owner.send(:private, name) if priv
    layer_mark(owner, name, tag) unless tag.nil?
    true
  end

  # Lean in-place variant for calls made hundreds of times a frame: gate.call(object, args)
  # returns GATE_GO to run the kept method, or the answer to give instead.
  def self.wrap_inplace_gate(owner, name, tag: nil, &gate)
    return false if !tag.nil? && layered?(owner, name, tag)
    orig = origin_method(owner, name)
    priv = owner.private_method_defined?(name)
    owner.send(:define_method, name) do |*a, &b|
      v = gate.call(self, a)
      next v unless GATE_GO.equal?(v)
      orig.bind_call(self, *a, &b)
    end
    owner.send(:ruby2_keywords, name) if owner.respond_to?(:ruby2_keywords, true)
    owner.send(:private, name) if priv
    layer_mark(owner, name, tag) unless tag.nil?
    true
  end

  # Has our layer tagged `tag` already been put on owner#name? (keeps wraps idempotent)
  def self.layered?(owner, name, tag)
    @wrapped_layers ||= {}
    @wrapped_layers[[owner, name.to_sym, tag]] ? true : false
  end

  def self.layer_mark(owner, name, tag)
    @wrapped_layers ||= {}
    @wrapped_layers[[owner, name.to_sym, tag]] = true
  end

  # Code before (and after, even when the method raises) with the result untouched.
  # before.call(object, args), after.call(object).
  def self.wrap_method(owner, name, before: nil, after: nil, tag: nil)
    wrap_around(owner, name, tag: tag) do |nxt, a, b|
      before.call(self, a) if before
      begin
        nxt.call(*a, &b)
      ensure
        after.call(self) if after
      end
    end
  end

  # This file's name as Ruby reports it in a backtrace, to skip our own frames when a
  # hook looks at who called the game's method.
  def self.own_path
    @own_path ||= caller_locations(0, 1)[0].path
  end

  def self.outside_callers(count = 1, depth = 12)
    me = own_path
    # Slice, not first(count): some games (GS Vitro, "Ruby Utilities") replace
    # Array#first with a version that takes no number, and this helper runs
    # inside hooks, where an error stops the game. It must never raise.
    (caller_locations(1, depth) || []).reject { |l| l.path == me }[0, count] || []
  rescue StandardError
    []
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
    @original_width = old_width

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
    # (Essentials counts positions in quarter pixels: Game_Map::X_SUBPIXELS.)
    if defined?(::Game_Player) && ::Game_Player.const_defined?(:SCREEN_CENTER_X, false) &&
       defined?(::Game_Map) && ::Game_Map.const_defined?(:TILE_WIDTH, false)
      center = ((new_width / 2) - (::Game_Map::TILE_WIDTH / 2)) * subpixels
      replace_const(::Game_Player, :SCREEN_CENTER_X, center)
    end
    widen_class_viewports(old_width, new_width)
    log("Widescreen: #{old_width} -> #{new_width} pixels wide")
  end

  # Essentials v19+ makes the map's viewports once, when its scripts load
  # (class variables such as Spriteset_Map's @@viewport1), at the normal width.
  # Widen those too, or only the old 4:3 part of the map draws.
  def self.widen_class_viewports(old_width, new_width)
    %w[Spriteset_Map Spriteset_Global Scene_Map].each do |name|
      next unless Object.const_defined?(name)
      k = Object.const_get(name)
      next unless k.respond_to?(:class_variables)
      k.class_variables.each do |cv|
        v = k.class_variable_get(cv)
        next unless v.is_a?(::Viewport) && !(v.disposed? rescue false)
        r = v.rect
        next unless r.width == old_width
        v.rect = ::Rect.new(r.x, r.y, new_width, r.height)
      end
    end
  rescue StandardError => e
    log("Widescreen viewports skipped: #{e.class}")
  end

  def self.wide_width(width, height)
    wide = ((height * WIDE_RATIO) / 4.0).round * 4
    wide < width ? width : wide
  end

  # In widescreen the game still steers its camera with sums worked out for the
  # normal width, so the camera lagged and the player could walk off screen.
  # Instead, keep the camera centred on the player horizontally every frame,
  # as Essentials does at normal width: stop at the map edges, leave maps
  # narrower than the screen to the game, and stay out of scripted camera pans.
  def self.subpixels
    (::Game_Map::X_SUBPIXELS rescue nil) || ((::Game_Map::REAL_RES_X / ::Game_Map::TILE_WIDTH) rescue 4)
  end

  def self.follow_camera
    return unless defined?($game_map) && $game_map && defined?($game_player) && $game_player
    return if $game_map.respond_to?(:scrolling?) && $game_map.scrolling?
    return unless $game_player.respond_to?(:real_x) && $game_map.respond_to?(:display_x=)

    tile = (::Game_Map::TILE_WIDTH rescue 32)
    sub = subpixels
    screen_w = Graphics.width * sub
    map_w = $game_map.width * tile * sub
    return if map_w <= screen_w

    want = $game_player.real_x - (((Graphics.width / 2) - (tile / 2)) * sub)
    want = 0 if want < 0
    want = map_w - screen_w if want > map_w - screen_w
    $game_map.display_x = want if $game_map.display_x != want
  rescue StandardError => e
    unless @camera_warned
      @camera_warned = true
      log("Camera follow off: #{e.message}")
    end
  end

  # The player page reads this line to give the screen the game's real shape,
  # so the picture is never stretched.
  def self.report_size(w = nil, h = nil)
    log("size #{w || Graphics.width}x#{h || Graphics.height}")
  rescue StandardError
    nil
  end
end

# The engine's own versions, kept under these names for the few places that must skip
# our layers (matching the real screen size, ending a stuck freeze). They are copies of the
# engine's methods taken at start-up; nothing calls through them from a wrapper.
module Graphics
  class << self
    FanDex.keep_as(self, :fandex_original_resize_screen, :resize_screen)
    FanDex.keep_as(self, :fandex_real_width, :width)
    FanDex.keep_as(self, :fandex_real_height, :height)
    FanDex.keep_as(self, :fandex_fz_transition, :transition) if method_defined?(:transition)
  end
end

# The wrappers call the engine's method as a kept object (FanDex.wrap_inplace), so a game
# plugin that puts its own layer or alias chain on Graphics cannot make them loop.
FanDex.wrap_inplace(::Graphics.singleton_class, :resize_screen, tag: :wide) do |nxt, a, _b|
  next nxt.call(*a) unless a.size == 2
  width, height = a
  if FanDex::MODE == "wide"
    FanDex.base_size = [width, height]
    if FanDex.wide_on
      wide = FanDex.wide_width(width, height)
      nxt.call(wide, height)
      FanDex.widen_settings(width, wide)
      FanDex.report_size(wide, height)
      next nil
    else
      # Title and load screens stay at the game's own shape (centred).
      nxt.call(width, height)
    end
  else
    nxt.call(width, height)
  end
  FanDex.report_size(width, height)
end

# Some games set their size without calling resize_screen (in mkxp.json, for
# example). On the first frame, report the size, and widen it if needed.
FanDex.wrap_inplace(::Graphics.singleton_class, :update, tag: :frame) do |nxt, args, blk|
  unless @fandex_first_frame
    @fandex_first_frame = true
    FanDex::Breadcrumb.mark("first Graphics.update") if defined?(FanDex::Breadcrumb)
    FanDex.log_game_version
    FanDex.base_size ||= [width, height]
    FanDex.report_size
  end
  FanDex::Breadcrumb.scene_check if defined?(FanDex::Breadcrumb)
  fd_t0 = Time.now.to_f
  FanDex.frame_hooks
  if FanDex::MODE == "wide"
    FanDex.hook_map_scene
    FanDex.start_wide_mid_scene if !FanDex.wide_on && defined?(::Scene_Map) && $scene.is_a?(::Scene_Map) && FanDex.playing?
    FanDex.check_wide_map
    FanDex.follow_camera
    FanDex.hook_battles
    FanDex.hook_menus
  end
  FanDex::MapTrace.stop
  fd_t1 = Time.now.to_f
  r = nxt.call(*args, &blk)
  # The engine's own drawing (a new map's tiles are put together here).
  fd_t2 = Time.now.to_f
  fd_dt = fd_t2 - fd_t1
  FanDex::Prof.add("screen drawing", fd_dt) if fd_dt > 0.05 && defined?(FanDex::Prof)
  FanDex.time_frame(fd_t0, fd_t1, fd_t2)
  r
end

# Fades between maps wait inside the engine; name them in slow-frame notes.
if ::Graphics.singleton_class.method_defined?(:transition)
  FanDex.wrap_inplace(::Graphics.singleton_class, :transition, tag: :fade) do |nxt, a, b|
    t = Time.now.to_f
    begin
      nxt.call(*a, &b)
    ensure
      FanDex::Prof.add("screen fade", Time.now.to_f - t) if defined?(FanDex::Prof)
    end
  end
end

# Where the time goes, for the report: every 20 seconds, how long the game's
# own work took per frame, how much of that was FanDex, and the slowest frame.
module FanDex
  # For reports: the game's own version number, where the game states one
  # (Essentials keeps it in Settings::GAME_VERSION; older games use other names).
  def self.log_game_version
    v = nil
    [[:Settings, :GAME_VERSION], [:Settings, :VERSION], [nil, :GAME_VERSION], [nil, :VERSION_NUMBER], [nil, :GAMEVERSION]].each do |mod, c|
      m = mod ? (::Object.const_defined?(mod) ? ::Object.const_get(mod) : nil) : ::Object
      next unless m.is_a?(::Module) && m.const_defined?(c, false)
      x = m.const_get(c, false)
      next unless x.is_a?(::String) || x.is_a?(::Numeric)
      v = x.to_s.strip
      break unless v.empty?
    end
    v ||= ($game_version.to_s.strip rescue nil)
    log(v && !v.empty? ? "Game version: #{v[0, 40]}" : "Game version: not stated by the game")
  rescue StandardError
    nil
  end

  def self.note_sound_where
    # Only the top of the stack is built (a whole stack of strings for every
    # sound was the cost); FanDex's own lines are a handful at most.
    w = (caller(2, 14) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") }[0, 4]
    @sound_where = w.join(" < ")[0, 400]
  rescue StandardError
    nil
  end

  # Freeze watcher: if no frame is drawn for 6 seconds, write down where the
  # game's scripts are stuck (for reports of games that freeze).
  def self.watch_freezes
    return if @watcher
    @watcher = :off
    return unless PLATFORM == "android"
    @heartbeat = Time.now.to_f
    main = Thread.current
    @watcher = Thread.new do
      logged_for = nil
      loop do
        sleep 1
        hb = @heartbeat
        gap = Time.now.to_f - hb
        if gap > 6 && logged_for != hb
          logged_for = hb
          bt = (main.backtrace || [])[0, 12]
          log(format("Frozen: no frame for %.0f s. Game is in: %s", gap, bt.join(" < ")[0, 1200]))
          (File.open("fandex-companion/froze", "wb") { |f| f.write("1") } rescue nil)
        end
      end
    end
  rescue StandardError, ThreadError, NotImplementedError
    nil
  end

  def self.heartbeat
    @heartbeat || Time.now.to_f
  end

  # Everything FanDex does on each Graphics.update before the engine draws, in
  # one place. The one-time hooks used to be tried on every frame by a call each,
  # most of them counting calls and acting on every 30th; now they are tried on
  # frames 1, 31, 61... only (the same frames), and the cheap checks that must
  # stay frequent are done here without a call each.
  def self.hook_n
    @hook_n
  end

  def self.frame_hooks
    n = @hook_n = (@hook_n || 0) + 1
    MapOpt.tick
    match_screen_size if n % 60 == 1
    if n % 30 == 1
      hook_events
      hook_blur
      hook_tiles
      hook_text_entry
      hook_transfer
      hook_still_tiles
      hook_map_log
      hook_shadows
      hook_messages
      Talk.hook
      MapOpt.install if MAP_OPT
    end
    # These look for a class the game defines later, so they try every frame.
    hook_map_tileset unless @map_tileset_hooked
    hook_prof_late unless @prof_late_done
    hook_play_time unless @pt_hooked
    hook_file_char unless @fc_hooked
    hook_font_installer unless @fi_hooked
    hook_set_controls unless @sc_hooked
    hook_exp_diag unless @exp_hooked
    hook_pic_trace unless @pic_hooked
    hook_win_getstate unless @gs_hooked
    hook_menu_close unless @mc_hooked
    hook_picwin unless @pw_hooked
    hook_animplayer unless @ap_hooked
    rehook_input
    default_25d_off if n % 60 == 0 && !@d25_off
    check_cheats
    Gameplay.tick
    # Put back if a game removes them (cheap checks, so rarely: every frame
    # while the game's scripts load, then every 30th).
    if n < 300 || n % 30 == 0
      ensure_exists(true)
      fix_caller(true)
    end
    if @has_companion || (@has_companion = respond_to?(:companion_tick))
      companion_tick
    end
  end

  class RandomizerStuck < ::StandardError; end

  # Move data read once: older Essentials read a move's numbers straight from
  # Data/moves.dat, byte by byte, every time PBMove.new or PBMoveData.new runs.
  # Randomizers (Pokemon Z's RandomMain) make thousands of them when a battle
  # starts, which took minutes here and looked like a freeze (#82). The first
  # read of each move is kept, and later ones copy its values.
  MOVE_MEMO = {}
  def self.memo_move_classes
    return if @move_memo_done
    @move_memo_done = true
    [:PBMoveData, :PBMove].each do |cname|
      next unless ::Object.const_defined?(cname)
      k = ::Object.const_get(cname)
      next unless k.is_a?(::Class) && k.private_method_defined?(:initialize)
      next if layered?(k, :initialize, :memo)
      memo = (MOVE_MEMO[cname] ||= {})
      wrap_around(k, :initialize, tag: :memo) do |nxt, a, b|
        id = a[0]
        if a.size == 1 && b.nil? && (id.is_a?(::Integer) || id.is_a?(::Symbol)) && (saved = memo[id])
          saved.each { |iv, v| instance_variable_set(iv, (v.is_a?(::String) || v.is_a?(::Array) || v.is_a?(::Hash)) ? v.dup : v) }
        else
          nxt.call(*a, &b)
          if a.size == 1 && b.nil? && (id.is_a?(::Integer) || id.is_a?(::Symbol)) && memo.size < 5000
            vals = {}
            instance_variables.each { |iv| vals[iv] = instance_variable_get(iv) }
            ok = vals.values.all? { |v| v.nil? || v.is_a?(::Numeric) || v.is_a?(::String) || v.is_a?(::Symbol) || v == true || v == false }
            memo[id] = vals if ok
          end
        end
      end
      log("Move data: #{cname} read once and remembered")
    end
  rescue StandardError
    nil
  end

  # Loop finder for freezes (only in the session after one froze): the
  # engine's Ruby can't run a second thread, so for the first 20 seconds of
  # the first battle (where games have frozen,
  # #77) every few thousand script lines check whether a frame was drawn in
  # the last 5 seconds. If not, the lines the game is stuck in are logged.
  def self.watch_loop
    return if @loop_watched || PLATFORM != "android" || !defined?(::TracePoint)
    @loop_watched = true
    # It slows battles down a lot, so it runs only after a session froze.
    return unless (File.exist?("fandex-companion/froze") rescue false)
    (File.delete("fandex-companion/froze") rescue nil)
    log("Loop finder on for 20 s (#{(caller(1) || [])[1].to_s[0, 80]})")
    started = Time.now.to_f
    n = 0
    tp = nil
    tp = ::TracePoint.new(:line) do |e|
      n += 1
      next unless n % 4000 == 0
      now = Time.now.to_f
      if now - heartbeat > 5
        where = (caller(0) || []).reject { |l| l.include?("fandex") || l.include?("FanDex") }[0, 12]
        log("Frozen: endless loop with no frame for #{(now - heartbeat).round} s, at #{e.path}:#{e.lineno} < #{where.join(' < ')[0, 1200]}")
        tp.disable
        stuck_code(["#{e.path}:#{e.lineno}"] + where)
      elsif now - started > 20
        tp.disable
      end
    end
    tp.enable
  rescue StandardError, NotImplementedError
    nil
  end

  # The game's own lines around where it is stuck, put first in the scripts
  # note that reports carry, so the cause can be read without the game.
  def self.stuck_code(frames)
    return unless $RGSS_SCRIPTS.is_a?(Array)
    out = ["== Where the game was stuck (its own code) =="]
    seen = {}
    frames.each do |f|
      m = /\A(\d+):([^:]+):(\d+)/.match(f.to_s) or next
      i, line = m[1].to_i, m[3].to_i
      next if seen[[i, line]]
      seen[[i, line]] = true
      sc = $RGSS_SCRIPTS[i]
      next unless sc.is_a?(Array) && sc[3].is_a?(String)
      lines = sc[3].dup.force_encoding("UTF-8").scrub("?").split(/\r\n|\n|\r/)
      out << "#{m[1]} #{m[2]} around line #{line}:"
      ([line - 25, 1].max..[line + 12, lines.size].min).each { |n| out << "#{n == line ? '>' : ' '} #{n}: #{lines[n - 1].to_s.rstrip[0, 160]}" }
      break if seen.size >= 6
    end
    old = (File.read("fandex-companion/scripts-note.txt") rescue "")
    File.open("fandex-companion/scripts-note.txt", "wb") { |fh| fh.write((out.join("\n") + "\n" + old)[0, 30000]) }
    log("Stuck code saved for the report (#{seen.size} places)")
  rescue StandardError => e
    log("Stuck code not saved: #{e.class}")
  end

  # Map lookups remembered (Pokemon Z on slow chips, #130-132): every frame the
  # game asks Game_Map "is this tile grass / a bridge / a counter?" for every
  # character and shadow, and works it out again from the tile data each time
  # (about a quarter of its script time). The answers only depend on the tile
  # data and the bridge state, so they are kept until a map's tile data is
  # written to, the map changes, or the bridge state changes. The same goes for
  # pbEventCommentInput, which re-reads an event's whole command list every frame.
  @tver = 0
  def self.tver
    @tver
  end

  def self.bump_tver
    @tver += 1
  end

  @frame = 0
  def self.frame
    @frame
  end

  def self.memo_map_lookups
    return if @map_memo_done
    return unless defined?(::Game_Map) && defined?(::Table)
    @map_memo_done = true
    if ::Table.method_defined?(:[]=)
      wrap_inplace_gate(::Table, :[]=, tag: :tver) do |_o, _a|
        FanDex.bump_tver
        GATE_GO
      end
    end
    names = [:bush?, :deepBush?, :counter?, :terrain_tag]
    names.each_with_index do |m, mi|
      next unless ::Game_Map.method_defined?(m) && !layered?(::Game_Map, m, :memo)
      layer_mark(::Game_Map, m, :memo)
      # Hot path (called many times a frame): looks for a kept answer first and only
      # then runs the kept method (in place, like wrap_inplace).
      orig = origin_method(::Game_Map, m)
      # Some games (Reborn) take only x and y; others also take a bridge flag.
      # Hand the game exactly the arguments the caller gave (never add a third one:
      # Reborn's terrain_tag(x, y) stopped with "given 3, expected 2", #224).
      ::Game_Map.send(:define_method, m) do |x, y = nil, *rest|
        unless rest.length <= 1 && x.is_a?(::Integer) && y.is_a?(::Integer) && x >= 0 && y >= 0 && x < 4096 && y < 4096
          next orig.bind_call(self, x, y, *rest)
        end
        extra = rest[0]
        # Checked once a frame (not on every call): table writes, map change, bridge.
        c = @fandex_mc
        fr = FanDex.frame
        if c.nil? || c[:fr] != fr || c[:ver] != FanDex.tver
          g = $PokemonGlobal
          b = g ? (g.bridge rescue nil) : nil
          if c.nil? || c[:ver] != FanDex.tver || !c[:map].equal?(@map) || c[:id] != @map_id || c[:bridge] != b
            c = @fandex_mc = { :ver => FanDex.tver, :map => @map, :id => @map_id, :bridge => b, :h => {} }
          end
          c[:fr] = fr
        end
        h = c[:h]
        key = (((x << 12) | y) << 4) | (mi << 2) | (rest.empty? ? 0 : (extra ? 1 : 2))
        next h[key] if h.key?(key)
        h[key] = orig.bind_call(self, x, y, *rest)
      end
    end
    o = ::Object
    if o.private_method_defined?(:pbEventCommentInput) && !layered?(o, :pbEventCommentInput, :memo)
      cache = {}.compare_by_identity
      wrap_around(o, :pbEventCommentInput, tag: :memo) do |nxt, args, _b|
        a0 = args[0]
        list = (a0.respond_to?(:list) ? a0.list : nil)
        next nxt.call(*args) unless list.is_a?(::Array)
        cache.clear if cache.size > 3000
        per = (cache[list] ||= {})
        k = [args[1], args[2]]
        if per.key?(k)
          r = per[k]
        else
          r = nxt.call(*args)
          per[k] = r
        end
        r.is_a?(::Array) ? r.dup : r
      end
    end
    log("Map lookups remembered (grass, terrain, event comments)")
  rescue StandardError, NoMethodError => e
    log("Map lookups not remembered: #{e.class}")
  end

  # Pokemon World Frontier's "Modo 2.5D" is very heavy in script code: about 22
  # frames a second on the AYN Thor, about 40 with it off. Start each save with it
  # off, once. The choice lives in the save ($PokemonSystem), so a player who turns
  # it back on in the game's options keeps it on.
  def self.default_25d_off
    # Called by frame_hooks every 60th frame, and not again once it has failed.
    return unless defined?(::Visual25D) && $PokemonSystem && ::Visual25D.respond_to?(:enabled=)
    return unless ($scene.is_a?(::Scene_Map) rescue false)
    ps = $PokemonSystem
    return if ps.instance_variable_get(:@fandex_25d_default)
    @d25_title = (::System.game_title.to_s rescue "") unless defined?(@d25_title)
    return unless @d25_title =~ /frontier/i
    ps.instance_variable_set(:@fandex_25d_default, true)
    log("2.5D check: mode #{::Visual25D.enabled.inspect}, in the save #{(ps.visual25d_enabled.inspect rescue 'unknown')}")
    if ::Visual25D.enabled
      ::Visual25D.enabled = false
      log("2.5D mode switched off for this save (it is slow on phones and handhelds; turn it back on in Options if you like)")
    end
  rescue StandardError => e
    @d25_off = true
    log("2.5D default skipped: #{e.class}")
  end

  # A small, fixed piece of Ruby work (loops, method calls, arrays, hashes,
  # strings: the kind of thing game scripts do). Run once when a game starts, and
  # shown on every "Speed:" line as "ruby test N ms" (lower is faster), so reports
  # from different devices and app versions can be compared.
  def self.ruby_bench
    return @bench_ms if defined?(@bench_ms)
    @bench_ms = nil
    best = nil
    3.times do
      t0 = Time.now.to_f
      sum = 0
      i = 0
      while i < 150_000
        sum += (i * 3) % 7
        i += 1
      end
      arr = Array.new(20_000) { |k| (k * 7919) % 10_007 }
      arr.sort!
      arr.map! { |v| v + 1 }
      h = {}
      arr.each_with_index { |v, k| h[v] = k }
      str = +""
      3000.times { |k| str << "x#{k}," }
      str.split(",").size
      dt = (Time.now.to_f - t0) * 1000.0
      best = dt if best.nil? || dt < best
    end
    @bench_ms = best.round
  rescue StandardError
    @bench_ms = nil
  end

  # What was on screen when one frame took seconds inside the engine's drawing.
  # Read-only and capped (3 per session); every part is guarded so it can never
  # stop the game. Looks at the biggest pictures alive, how many sprites and
  # viewports exist, and any class whose name looks like a versus/intro/transition
  # (with where its update method lives), then names the likely suspect.
  def self.slow_screen_probe(took)
    @probe_n = (@probe_n || 0) + 1
    return if @probe_n > 3
    parts = []
    begin
      gw = (Graphics.width rescue nil)
      gh = (Graphics.height rescue nil)
      parts << "screen #{gw}x#{gh}"
    rescue StandardError
      nil
    end
    if defined?(::ObjectSpace) && ::ObjectSpace.respond_to?(:each_object)
      begin
        big = []
        count = 0
        ::ObjectSpace.each_object(::Bitmap) do |b|
          next if (b.disposed? rescue true)
          count += 1
          big << [b.width * b.height, b.width, b.height]
        end
        big = big.sort_by { |a| -a[0] }[0, 5]
        parts << "pictures alive #{count}, biggest " + big.map { |a| "#{a[1]}x#{a[2]}" }.join(", ")
        over = big.count { |a| a[1] > 4096 || a[2] > 4096 }
        parts << "#{over} bigger than 4096 px" if over > 0
      rescue StandardError, NoMemoryError
        nil
      end
      begin
        sp = 0
        vis = 0
        ::ObjectSpace.each_object(::Sprite) do |s|
          next if (s.disposed? rescue true)
          sp += 1
          vis += 1 if (s.visible rescue false)
        end
        vp = 0
        ::ObjectSpace.each_object(::Viewport) { |v| vp += 1 unless (v.disposed? rescue true) } if defined?(::Viewport)
        parts << "sprites #{sp} (visible #{vis}), viewports #{vp}"
      rescue StandardError
        nil
      end
      begin
        names = []
        ::ObjectSpace.each_object(::Class) do |c|
          n = (c.name rescue nil).to_s
          next unless n =~ /versus|intro|transition|vs[A-Z_]/i
          next if n.start_with?("FanDex")
          loc = (c.instance_method(:update).source_location rescue nil)
          names << "#{n}#{loc ? " update at #{File.basename(loc[0].to_s)}:#{loc[1]}" : ''}"
        end
        parts << "classes: " + names.first(8).join("; ") unless names.empty?
      rescue StandardError
        nil
      end
    end
    log(format("Slow screen probe: frame took %.1f s in the engine's drawing. %s", took, parts.join(" | "))[0, 900])
  rescue StandardError, NoMemoryError
    nil
  end

  def self.time_frame(t0, t1, now = nil)
    # Real time: the engine's own clock only counts frames, so it can't see
    # a frame that took long. (The caller passes the time it already took.)
    now ||= Time.now.to_f
    @heartbeat = now
    watch_freezes unless @watcher
    memo_map_lookups unless @map_memo_done
    @frame += 1
    if @frame == 120 && !defined?(@bench_ms)
      ruby_bench
      log("Ruby speed test: #{@bench_ms} ms (lower is faster)") if @bench_ms
    end
    @tf ||= { :n => 0, :ours => 0.0, :worst => 0.0, :slow => 0, :last => now, :start => now, :scripts => 0.0, :engine => 0.0, :gc0 => (GC.stat(:time) rescue 0), :gcmaj0 => (GC.stat(:major_gc_count) rescue 0), :gcmin0 => (GC.stat(:minor_gc_count) rescue 0) }
    f = @tf
    gap = now - f[:last]
    # Split a long frame: game scripts (from the last frame's end to this
    # update) against the engine's own frame (the update itself).
    scripts_t = t0 - f[:last]
    engine_t = now - t1
    f[:last] = now
    f[:n] += 1
    f[:scripts] += scripts_t if scripts_t > 0 && scripts_t < 5
    f[:engine] += engine_t if engine_t > 0 && engine_t < 5
    f[:ours] += (t1 - t0)
    f[:worst] = gap if gap > f[:worst]
    f[:slow] += 1 if gap > 0.05
    gc_now = (GC.stat(:time) rescue 0)
    gc_ms = gc_now - (@gc_last || gc_now)
    @gc_last = gc_now
    if gap > 0.4
      @slow_logs = (@slow_logs || 0) + 1
      if @slow_logs <= 40
        all = FanDex::Prof.take
        parts = all.select { |_, v| v[1] >= 0.05 }.sort_by { |_, v| -v[1] }[0, 4]
        what = parts.map { |k, (n, t)| format("%s %dx %.1f s", k, n, t) }
        px = all["pixel by pixel"]
        what << format("pixel by pixel %dx", px[0]) if px && px[0] >= 5000
        what << format("memory clean-up %.1f s", gc_ms / 1000.0) if gc_ms >= 50
        what << @last_work if @last_work
        log(format("Slow frame: game stopped for %.1f s (%s) [game scripts %.2f s, engine frame %.2f s]", gap,
                   what.empty? ? "nothing noted" : what.join(", "), scripts_t, engine_t))
        quiet = what.empty? && (@quiet_where = (@quiet_where || 0) + 1) <= 8
        if gap > 2 || quiet
          # Where the game picked up again (the loop that was waiting), and
          # what played the last sound before it: points at the slow script.
          where = (caller(2) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") }[0, 5]
          log("  game went on in: #{where.join(' < ')[0, 500]}") unless where.empty?
          log("  last sound from: #{@sound_where}") if @sound_where
        end
        # A frame that was slow inside the engine's own drawing (nothing in the game's
        # scripts): write down what was on screen, once or twice a session, so the
        # next report says which pictures made it slow (#242).
        slow_screen_probe(engine_t) if engine_t > 3.0 && scripts_t < 0.5
      end
    else
      FanDex::Prof.clear
    end
    @last_work = nil
    (@sampler[:last] = now) if @sampler
    if now - f[:start] >= 10
      @tf_logs = (@tf_logs || 0) + 1
      if @tf_logs <= 30 || @tf_logs % 6 == 0
        fps = f[:n] / (now - f[:start])
        nn = [f[:n], 1].max
        gc_ms = ((GC.stat(:time) rescue 0) - (f[:gc0] || 0))
        scene = ($scene.class.to_s rescue "?")[0, 24]
        log(format("Speed: %.0f fps, FanDex %.1f ms a frame, %d slow frames (over 50 ms), slowest %.0f ms | per frame: game scripts %.1f ms, engine drawing %.1f ms, clean-up %d ms in all (%d full, %d quick) | ruby test %s ms | screen %s",
                   fps, f[:ours] * 1000 / nn, f[:slow], f[:worst] * 1000,
                   f[:scripts] * 1000 / nn, f[:engine] * 1000 / nn, gc_ms,
                   ((GC.stat(:major_gc_count) rescue 0) - (f[:gcmaj0] || 0)), ((GC.stat(:minor_gc_count) rescue 0) - (f[:gcmin0] || 0)), (@bench_ms || "n/a"), scene))
      end
      @tf = { :n => 0, :ours => 0.0, :worst => 0.0, :slow => 0, :last => now, :start => now, :scripts => 0.0, :engine => 0.0, :gc0 => (GC.stat(:time) rescue 0), :gcmaj0 => (GC.stat(:major_gc_count) rescue 0), :gcmin0 => (GC.stat(:minor_gc_count) rescue 0) }
      start_script_sampling(fps, scene, now)
    end
    sample_scripts_tick(now) if @sampler
  rescue StandardError
    nil
  end

  # Where the game's scripts spend their time, for reports of slow maps: when
  # a 10 s stretch ran under 38 fps (and it isn't the first load), the next
  # 3 s are sampled: every 200 script lines, the time since the last sample is
  # credited to the script and method running. Shares, not exact times (the
  # sampling itself slows the game down while it runs).
  def self.start_script_sampling(fps, scene, now)
    return if @sampler || PLATFORM != "android" || !defined?(::TracePoint)
    return if fps >= 38 || @tf_logs.to_i < 2 || (@sampled_runs || 0) >= 10
    @sampled_runs = (@sampled_runs || 0) + 1
    s = { :start => now, :last => now, :n => 0, :acc => Hash.new(0.0), :at => {}, :scene => scene }
    s[:tp] = ::TracePoint.new(:line) do |e|
      s[:n] += 1
      next unless s[:n] % 200 == 0
      t = Time.now.to_f
      d = t - s[:last]
      s[:last] = t
      next if d > 1
      k = "#{e.path.to_s[0, 36]} #{e.method_id}"
      s[:acc][k] += d
      s[:at][k] = "#{e.path}:#{e.lineno}"
    end
    @sampler = s
    s[:tp].enable
  rescue StandardError, NotImplementedError
    @sampler = nil
  end

  def self.sample_scripts_tick(now)
    s = @sampler or return
    s[:last] = now if s[:n] == 0 || s[:reset]
    return if now - s[:start] < 3
    s[:tp].disable
    @sampler = nil
    total = s[:acc].values.inject(0.0) { |a, b| a + b }
    return if total <= 0
    top = s[:acc].sort_by { |_, v| -v }[0, 8].map { |k, v| format("%s %d%%", k, (v * 100 / total).round) }
    log("Where scripts spend time (sampled 3 s, #{s[:scene]}, #{s[:n]} lines): #{top.join(', ')}")
    # The first two times, put the hottest spots' own code in the report's
    # scripts note, so the fix can be written without the game.
    if @sampled_runs.to_i <= 2
      hot = s[:acc].sort_by { |_, v| -v }[0, 6].map { |k, _| s[:at][k] }.compact.reject { |f| f.include?("fandex") || f.include?("FanDex") }
      stuck_code(hot) unless hot.empty?
    end
  rescue StandardError
    @sampler = nil
  end
end

# Fix 3: in widescreen, battle backgrounds are pictures made for the game's
# original width, so they stop short and leave a black strip. Extend them to the
# full width by continuing the picture as a mirror image past its right edge
# (seamless where they meet). Pokemon, HP boxes and menus are left where the
# game puts them.
module FanDex
  BATTLE_BG_KEYS = ["battle_bg", "battlebg", "cmdBar_bg"].freeze

  # Essentials' IconSprite puts its own (narrow) picture back on every update,
  # which undid the wider one. This stands in for its picture holder.
  class WideIcon
    def initialize(bmp); @bmp = bmp; end
    def bitmap; @bmp; end
    def update; end
    def dispose; end
    def width; @bmp.width; end
    def height; @bmp.height; end
    def disposed?; false; end
  end

  def self.widen_battle_bitmap(bmp, width)
    return nil if bmp.nil? || bmp.disposed? || bmp.width >= width || bmp.width < 64
    w = bmp.width
    out = Bitmap.new(width, bmp.height)
    out.blt(0, 0, bmp, bmp.rect)
    x = w
    while x < width
      src = (2 * w) - 1 - x
      src = 0 if src < 0
      out.blt(x, 0, bmp, Rect.new(src, 0, 1, bmp.height))
      x += 1
    end
    out
  end

  def self.widen_battle_backdrop(sprites)
    return unless sprites.is_a?(Hash)
    BATTLE_BG_KEYS.each do |key|
      spr = sprites[key]
      next unless spr && !spr.disposed? && spr.respond_to?(:bitmap) && spr.bitmap
      next unless spr.x <= 0 && (spr.zoom_x - 1.0).abs < 0.01
      wide = widen_battle_bitmap(spr.bitmap, Graphics.width - spr.x.to_i)
      next unless wide
      (@battle_bitmaps ||= []) << wide
      @battle_bitmaps.shift.dispose while @battle_bitmaps.length > 4
      spr.bitmap = wide
      if spr.instance_variable_defined?(:@_iconbitmap) && spr.instance_variable_get(:@_iconbitmap)
        spr.instance_variable_set(:@_iconbitmap, WideIcon.new(wide))
      end
      log("Widescreen: battle background extended to #{wide.width} pixels")
    end
  rescue StandardError => e
    log("Widescreen battle background skipped: #{e.class}")
  end

  # Game scripts load after this file, so wait until the battle scene exists.
  def self.hook_battles
    return if @battles_hooked
    @battle_hook_tries = (@battle_hook_tries || 0) + 1
    return unless @battle_hook_tries % 30 == 1
    scenes = []
    scenes << ::Battle::Scene if defined?(::Battle::Scene) && ::Battle::Scene.is_a?(Class)
    scenes << ::PokeBattle_Scene if defined?(::PokeBattle_Scene)
    return if scenes.empty?
    scenes.each do |klass|
      [:pbCreateBackdropSprites, :pbBackdrop].each do |name|
        next unless klass.method_defined?(name) || klass.private_method_defined?(name)
        next if layered?(klass, name, :backdrop)
        wrap_around(klass, name, tag: :backdrop) do |nxt, a, b|
          r = nxt.call(*a, &b)
          FanDex.widen_battle_backdrop(@sprites)
          r
        end
      end
    end
    @battles_hooked = true
    log("Widescreen: battle hook ready")
  rescue StandardError => e
    @battles_hooked = true
    log("Widescreen battle hook skipped: #{e.class}")
  end
end

# Fix 4: in widescreen, most menus (party, bag, summary, Pokedex, save/load...)
# are drawn for the original width and sit on the left. Just before a menu fades
# in, check its parts: if all of them fit inside the original width, slide the
# menu to the middle. Menus that already use the full width are left alone.
module FanDex
  class << self
    attr_reader :original_width
  end

  def self.part_right_edge(part)
    return nil if part.nil? || (part.respond_to?(:disposed?) && part.disposed?)
    return nil if part.respond_to?(:visible) && !part.visible
    return nil unless part.respond_to?(:x) # a loose Bitmap or other helper kept with the sprites
    if part.is_a?(Window) || (part.respond_to?(:width) && !part.respond_to?(:bitmap))
      return part.x + part.width
    end
    return nil unless part.respond_to?(:bitmap) && part.bitmap && !part.bitmap.disposed?
    w = part.respond_to?(:src_rect) && part.src_rect.width > 0 ? part.src_rect.width : part.bitmap.width
    ox = part.respond_to?(:ox) ? part.ox : 0
    part.x - (ox * part.zoom_x) + (w * part.zoom_x)
  end

  def self.center_menu(sprites)
    ow = @original_width
    return unless ow && Graphics.width > ow + 8 && sprites.is_a?(Hash) && !sprites.empty?
    viewports = []
    widest = 0
    sprites.each_value do |part|
      right = part_right_edge(part)
      next unless right
      vp = part.respond_to?(:viewport) ? part.viewport : nil
      return if vp.nil? # drawn straight on the screen; can't move it safely
      return if vp.ox != 0 || vp.rect.x != 0 || vp.rect.width < Graphics.width - 2
      viewports << vp unless viewports.include?(vp)
      widest = right if right > widest
    end
    return if viewports.empty? || widest <= 0 || widest > ow + 2
    shift = (Graphics.width - ow) / 2
    viewports.each { |vp| vp.ox = -shift }
  rescue StandardError => e
    log("Widescreen menu centering skipped: #{e.class} #{e.message.to_s[0, 90]}")
  end

  # Essentials menus call pbFadeInAndShow(@sprites) when they open.
  def self.hook_menus
    return if @menus_hooked
    @menu_hook_tries = (@menu_hook_tries || 0) + 1
    return unless @menu_hook_tries % 30 == 1
    return unless Object.private_method_defined?(:pbFadeInAndShow) || Object.method_defined?(:pbFadeInAndShow)
    wrap_method(Object, :pbFadeInAndShow, tag: :center, before: ->(_o, a) { FanDex.center_menu(a[0]) })
    @menus_hooked = true
    log("Widescreen: menu centering ready")
  rescue StandardError => e
    @menus_hooked = true
    log("Widescreen menu hook skipped: #{e.class}")
  end
end

# Fix 5: some games ask Windows for a folder (for example "Saved Games") and
# then change into it. Off Windows the answer is empty, and Dir.chdir(nil)
# would stop the game. Stay in the current folder instead; saves still go to
# FanDex's own save folder.
FanDex.wrap_inplace(Dir.singleton_class, :chdir, tag: :unknown_folder) do |nxt, args, block|
  if !args.empty? && (args.first.nil? || args.first.to_s.empty?)
    FanDex.log("Ignored a change to an unknown folder")
    next block ? block.call(Dir.pwd) : 0
  end
  nxt.call(*args, &block)
end

# Fix 6: stand-ins for Ruby 1.8 commands that old games use and newer Ruby
# removed. Only added when missing, so nothing a game defines is replaced.
class Thread
  class << self
    unless method_defined?(:critical)
      def critical
        @fandex_critical || false
      end
    end
    unless method_defined?(:critical=)
      def critical=(value)
        @fandex_critical = value
      end
    end
  end
end

class Hash
  alias_method :index, :key unless method_defined?(:index)
end

class String
  unless method_defined?(:each)
    def each(*args, &block)
      each_line(*args, &block)
    end
  end
end

class Array
  # Ruby 1.8's nitems: how many items are not nil. Always ours: a version that
  # counted empty slots too made every PC box look full (Gadir Deluxe).
  def nitems
    count { |x| !x.nil? }
  end
  unless method_defined?(:indexes)
    def indexes(*idx)
      idx.map { |i| self[i] }
    end
    alias_method :indices, :indexes unless method_defined?(:indices)
  end
end

# Fix 7: optional extras that can't work here (Discord "Playing ..." status)
# sometimes crash old games on newer Ruby. Essentials runs them as event
# handlers (map change, etc.). Wrap each handler so an error that comes from a
# Discord script is logged and skipped instead of closing the game.
module FanDex
  OPTIONAL_SCRIPT = /discord|rich ?presence/i

  # Written with plain loops: games often redefine Array and String helpers.
  def self.optional_error?(e)
    bt = e.backtrace
    return false unless bt.is_a?(::Array)
    i = 0
    while i < 3 && i < bt.length
      line = bt[i].to_s.downcase
      return true if line.index("discord") || line.index("rich presence") || line.index("richpresence")
      i += 1
    end
    false
  rescue StandardError
    false
  end

  def self.guard_callback(cb)
    return cb if cb.respond_to?(:fandex_guarded)
    g = proc do |*a, &b|
      begin
        cb.call(*a, &b)
      rescue StandardError => e
        raise unless FanDex.optional_error?(e)
        FanDex.log("Skipped an error in an optional Discord script: #{e.class}")
        nil
      end
    end
    def g.fandex_guarded; true; end
    g
  end

  def self.hook_events
    return if @events_hooked
    return unless defined?(::Event) && ::Event.is_a?(Class)
    ::Event.class_eval do
      [:trigger, :trigger2].each do |name|
        next unless method_defined?(name)
        FanDex.wrap_method(self, name, tag: :guard, before: lambda { |o, _a|
          cbs = o.instance_variable_get(:@callbacks)
          cbs.map! { |cb| FanDex.guard_callback(cb) } if cbs.is_a?(Array)
        })
      end
    end
    @events_hooked = true
    log("Optional-script guard ready")
  rescue StandardError => e
    @events_hooked = true
    log("Optional-script guard skipped: #{e.class}")
  end
end

# Widescreen starts when the game world opens (Scene_Map), so the title and
# load screens keep the game's own shape and sit in the middle of the screen.
module FanDex
  class << self
    attr_accessor :base_size, :wide_on
  end

  def self.start_wide
    return if @wide_on || @wide_failed || MODE != "wide"
    w, h = @base_size || [Graphics.width, Graphics.height]
    return if w * 9 >= h * 16 - 8 # already wide
    @wide_on = true
    Graphics.resize_screen(w, h)
  rescue StandardError => e
    log("Widescreen start skipped: #{e.class}")
  end

  # A player exists only after New Game or loading a save. Intro scenes some
  # games play on a map before their title screen have none yet.
  def self.playing?
    (defined?($Trainer) && $Trainer) || (defined?($player) && $player) ? true : false
  rescue StandardError
    false
  end

  # New Game starts on a map that is already showing: widen, then rebuild its
  # sprites so they fill the new width.
  def self.start_wide_mid_scene
    start_wide
    return unless @wide_on
    sc = $scene
    if sc.respond_to?(:disposeSpritesets) && sc.respond_to?(:createSpritesets)
      sc.disposeSpritesets
      sc.createSpritesets
    end
  rescue StandardError => e
    log("Widescreen refresh skipped: #{e.class}")
  end

  # Some games draw their map at a fixed width of their own. If the map still
  # doesn't fill the wider screen, go back to the game's shape (centred).
  def self.check_wide_map
    return unless @wide_on && !@wide_checked
    sc = $scene
    return unless defined?(::Scene_Map) && sc.is_a?(::Scene_Map)
    ss = sc.instance_variable_get(:@spriteset)
    return unless ss
    vp = ss.instance_variable_get(:@viewport1)
    if vp.nil? && ss.class.class_variable_defined?(:@@viewport1)
      vp = ss.class.class_variable_get(:@@viewport1)
    end
    return unless vp && vp.respond_to?(:rect)
    @wide_checked = true
    return if vp.rect.width >= Graphics.width - 8
    log("Widescreen: this game's map stays #{vp.rect.width} wide; using its own shape")
    @wide_on = false
    @wide_failed = true
    w, h = @base_size || [@original_width, Graphics.height]
    Graphics.fandex_original_resize_screen(w, h)
    widen_settings(Graphics.width, w) rescue nil
    report_size(w, h)
    if sc.respond_to?(:disposeSpritesets) && sc.respond_to?(:createSpritesets)
      sc.disposeSpritesets
      sc.createSpritesets
    end
  rescue StandardError => e
    log("Widescreen check skipped: #{e.class}")
  end

  def self.hook_map_scene
    return if @map_scene_hooked
    @map_scene_tries = (@map_scene_tries || 0) + 1
    return unless @map_scene_tries % 30 == 1
    return unless defined?(::Scene_Map) && ::Scene_Map.method_defined?(:main)
    wrap_method(::Scene_Map, :main, tag: :wide, before: ->(_o, _a) { FanDex.start_wide if FanDex.playing? })
    @map_scene_hooked = true
  rescue StandardError => e
    @map_scene_hooked = true
    log("Widescreen map hook skipped: #{e.class}")
  end
end

# Fix 8: Ruby 1.8 had no text encodings. Old games mix text read from their
# data files (raw bytes) with text typed in their scripts (UTF-8); newer Ruby
# refuses with Encoding::CompatibilityError. When that happens, treat both as
# UTF-8 and try again. Nothing changes when there is no error.
module FanDex
  def self.utf8(s)
    return s unless s.is_a?(::String)
    return s if s.encoding == ::Encoding::UTF_8
    s.frozen? ? s.dup.force_encoding(::Encoding::UTF_8) : s.force_encoding(::Encoding::UTF_8)
  end
end

class String
  # Only commands that never set the last-match variables ($~, $1...): wrapping
  # those would hide matches from the game.
  [:include?, :end_with?, :+, :<<, :concat, :count, :delete, :tr, :squeeze, :casecmp, :casecmp?].each do |name|
    next unless method_defined?(name)
    original = instance_method(name)
    define_method(name) do |*args, &block|
      begin
        original.bind(self).call(*args, &block)
      rescue ::Encoding::CompatibilityError
        me = (name == :<< || name == :concat || name.to_s.end_with?("!")) && !frozen? ? force_encoding(::Encoding::UTF_8) : FanDex.utf8(self)
        original.bind(me).call(*args.map { |a| FanDex.utf8(a) }, &block)
      end
    end
  end
end

# Title and load screens drawn after widescreen has switched on (some games
# play their intro on a map first): centre their full-width viewports.
FanDex.wrap_inplace(::Viewport, :initialize, tag: :centre) do |nxt, args, b|
  nxt.call(*args, &b)
  FanDex.centre_title_viewport(self)
end

module FanDex
  TITLE_SCRIPT = /title|intro|splash|load ?screen|pokemonload|load_scene/i

  def self.centre_title_viewport(vp)
    return unless @wide_on && @original_width
    return unless vp.rect.x == 0 && vp.rect.width >= Graphics.width - 2 && vp.ox == 0
    locs = caller_locations(2, 6) || []
    i = 0
    hit = false
    while i < locs.length
      if locs[i].path.to_s =~ TITLE_SCRIPT
        hit = true
        break
      end
      i += 1
    end
    return unless hit
    vp.ox = -((Graphics.width - @original_width) / 2)
  rescue StandardError
    nil
  end
end

# Fix 9: Elite Battle DX's blur_sprite (used behind menus in many games) crashes
# when its sprite has no picture yet. Give it a snapshot of the screen, or skip
# the blur, instead of closing the game.
module FanDex
  def self.blur_fix_sprite(spr)
    return false if spr.nil? || (spr.respond_to?(:disposed?) && spr.disposed?)
    if spr.respond_to?(:bitmap) && spr.bitmap.nil?
      snap = (Graphics.snap_to_bitmap rescue nil)
      return false unless snap
      spr.bitmap = snap
    end
    true
  end

  # blur_sprite lives in different places depending on the game: a plain
  # method, a Sprite method, or a module function (EliteBattle).
  def self.hook_blur
    return if @blur_hooked
    done = []
    owners = []
    owners << Object
    owners << ::Sprite if defined?(::Sprite)
    owners << ::EliteBattle.singleton_class if defined?(::EliteBattle)
    owners << ::EliteBattle if defined?(::EliteBattle) && ::EliteBattle.is_a?(Module)
    owners.each do |owner|
      next unless owner.method_defined?(:blur_sprite, false) || owner.private_method_defined?(:blur_sprite, false)
      next if layered?(owner, :blur_sprite, :blur)
      sprite_method = defined?(::Sprite) && owner == ::Sprite
      wrap_around(owner, :blur_sprite, tag: :blur) do |nxt, args, blk|
        target = sprite_method ? self : args[0]
        next nil unless FanDex.blur_fix_sprite(target)
        nxt.call(*args, &blk)
      end
      done << owner.to_s
    end
    return if done.empty?
    @blur_hooked = true
    log("Menu blur guard ready (#{done.join(', ')})")
  rescue StandardError => e
    @blur_hooked = true
    log("Menu blur guard skipped: #{e.class}")
  end
end

# Fix 10: some games' scripts have a byte escape inside a regular expression
# (for example [\x7f-\x9f]) that old Ruby accepted and modern Ruby refuses with
# "invalid multibyte escape", so the whole script - and the game - stops
# (Pokemon Realidea System). The engine runs every script through eval; when one
# is refused for that reason, rewrite just the line Ruby names (same characters,
# written the modern way) and run it again. Scripts that load fine are untouched.
module FanDex
  # A script line with an old-style byte escape inside a regex (for example
  # [\x7f-\x9f]) is refused by modern Ruby as "invalid multibyte escape".
  # Rewrite only the line Ruby names, using the same characters, and run it again.
  def self.fix_multibyte_line(src, err)
    m = err.message.to_s.match(/:(\d+): invalid multibyte escape/)
    return nil unless m && src.is_a?(::String)
    lines = src.lines
    i = m[1].to_i - 1
    return nil if i < 0 || i >= lines.length
    fixed = lines[i].gsub(/\\x([89a-fA-F][0-9a-fA-F])/) { "\\u00#{$1}" }
    return nil if fixed == lines[i]
    lines[i] = fixed
    lines.join
  end

  # Very old Ruby (1.8) allowed "when 0:" in a case statement; modern Ruby
  # refuses it with "unexpected ':'" (Pokemon GS Vitro's sound scripts).
  # Rewrite only the lines Ruby names to "when 0 then", which means the same.
  def self.fix_when_colon_lines(src, err)
    return nil unless src.is_a?(::String)
    nums = err.message.to_s.scan(/:(\d+): syntax error, unexpected ':'/).flatten.map(&:to_i).uniq
    return nil if nums.empty?
    lines = src.lines
    changed = false
    nums.each do |n|
      i = n - 1
      next if i < 0 || i >= lines.length
      fixed = lines[i].sub(/\A(\s*when\s+[^:#\r\n]*[^:\s])\s*:(?!:)/) { "#{$1} then" }
      next if fixed == lines[i]
      lines[i] = fixed
      changed = true
    end
    changed ? lines.join : nil
  end
end

module FanDex
  # Very old Ruby let a script write "retry" inside an "ensure" part; modern
  # Ruby refuses the whole script ("Invalid retry after ensure", Pokemon Z).
  # On the lines Ruby names, "retry" becomes "nil", so the rest runs as before.
  def self.fix_ensure_retry(src, err)
    return nil unless src.is_a?(::String)
    nums = err.message.to_s.scan(/:(\d+): Invalid retry (?:after ensure|without rescue|after else)/).flatten.map(&:to_i).uniq
    return nil if nums.empty?
    lines = src.lines
    changed = false
    nums.each do |n|
      i = n - 1
      next if i < 0 || i >= lines.length
      fixed = lines[i].sub(/\bretry\b/, "nil")
      next if fixed == lines[i]
      lines[i] = fixed
      changed = true
    end
    changed ? lines.join : nil
  end
end

module FanDex
  # Ruby 1.8 gave back a number for string[0] (the byte); Ruby 1.9 and newer give
  # back a one-letter string. The old Essentials sound-file reader (AudioUtilities,
  # getOggPage) counts its loop with file.read(1)[0], so on modern Ruby it stops with
  # "undefined method `times' for an instance of String" (Pokemon Z, title music).
  # Only that reader is touched, and only where it has not already been written the
  # modern way (".ord" after it). Same bytes, read with unpack instead.
  def self.fix_byte_index(src)
    return src unless src.is_a?(::String) && src.include?("getOggPage")
    src.gsub(/\.read\(\s*1\s*\)\[0\](?!\s*\.ord)/, '.read(1).unpack("C")[0]')
  rescue StandardError
    src
  end
end

# Keeps the source of the game script that is running right now in last-script.rb
# (next to ruby-stderr.txt). If the engine's Ruby crashes (see capture_ruby_report
# below) its report names a script and a line, for example "425:Walker QR:49", but
# the player's phone cannot show that line. The app reads this file after the
# crash and adds the lines around it to the report. Only top-level scripts
# ("<number>:<name>") are kept, one file, overwritten each time.
module FanDex
  def self.note_script(file, src)
    return unless file.is_a?(::String) && src.is_a?(::String) && file =~ /\A\d+:/
    return unless const_defined?(:RUBY_REPORT, false)
    dir = const_get(:RUBY_REPORT, false)
    return if !dir.is_a?(::String) || dir.empty? || dir.start_with?("%") || src.bytesize > 600_000
    ::File.binwrite(::File.join(dir, "last-script.rb"), "# #{file.gsub(/[\r\n]/, ' ')}\n#{src}")
  rescue ::StandardError, ::NotImplementedError
    nil
  end
end

# "Last Ruby position" breadcrumb: a tiny file (ruby-position.txt next to ruby-stderr.txt)
# that always holds the last few steps the game's Ruby took (script being evaluated, first
# frame, scene changes), so a crash that leaves no Ruby backtrace (GS Vitro, "Fatal signal
# 16384", #226-#228, #243) still shows how far it got. Every step is written straight to
# the file (one fixed-size write, no buffering), so it survives the process dying. Nothing
# in here can raise or change what the game does: any file problem just turns it off.
module FanDex
  module Breadcrumb
    FILES = "%FANDEX_FILES%"
    KEEP = 5
    SIZE = 1024
    @ring = []
    @io = nil
    @off = false
    @dir = nil
    @scene_stamps = 0
    @last_scene = nil
    class << self
      attr_writer :dir
      attr_reader :ring

      def dir
        d = @dir || FILES
        d.nil? || d.empty? || d.start_with?("%") ? nil : d
      end

      def reset!   # tests
        (@io.close rescue nil)
        @io = nil; @off = false; @ring = []; @scene_stamps = 0; @last_scene = nil
      end

      # Starts a step, returns its entry (pass it to done).
      def enter(name)
        return nil if @off
        e = [name.to_s[0, 70], "running", Process.clock_gettime(Process::CLOCK_REALTIME)]
        @ring << e
        @ring.shift if @ring.size > KEEP
        flush
        e
      rescue StandardError, NotImplementedError
        @off = true
        nil
      end

      def done(e, state = "done")
        return unless e
        e[1] = state
        flush
      rescue StandardError, NotImplementedError
        @off = true
      end

      # A one-off marker such as "first Graphics.update".
      def mark(text)
        done(enter(text), "reached")
      end

      # Called every frame: stamps the first few times the scene object's class changes.
      def scene_check
        return if @off || @scene_stamps >= 12
        sc = $scene
        return if sc.nil?
        k = sc.class
        return if k.equal?(@last_scene)
        @last_scene = k
        @scene_stamps += 1
        mark("scene #{k}")
      rescue StandardError, NotImplementedError
        @off = true
      end

      private

      def flush
        return if @off
        unless @io
          d = dir
          if d.nil?
            @off = true
            return
          end
          @io = ::File.open(::File.join(d, "ruby-position.txt"), ::File::RDWR | ::File::CREAT | ::File::TRUNC)
        end
        t0 = @ring.first ? @ring.first[2] : 0.0
        text = @ring.map { |n, st, t| format("%+.2fs %s: %s\n", t - t0, st, n) }.join[0, SIZE - 1]
        @io.pos = 0
        @io.syswrite(text.ljust(SIZE - 1) + "\n")
      rescue StandardError, NotImplementedError
        @off = true
        (@io.close rescue nil) if @io
        @io = nil
      end
    end
  end
end

module FanDex
  # Pokemon GS Vitro's script "Walker QR" makes the engine's Ruby crash with a
  # segmentation fault (a VM crash, not a game error) on every start, line 49,
  # inside a number loop at the top of the script (reports #226-#228, #243).
  # TEST: for that game only, that one script is replaced by an empty module so the
  # rest of the game can start. If the game then names something missing from it,
  # the log says so, and the real fix can be made from the script's lines.
  def self.skip_crashing_script(file, src)
    return src unless file.is_a?(::String) && file =~ /\A\d+:Walker QR\z/
    @skip_title = (::System.game_title.to_s rescue "") unless defined?(@skip_title)
    return src unless @skip_title =~ /vitro/i
    log("Script #{file} skipped (it crashes the engine's Ruby): test")
    "module WalkerQR; end"
  rescue StandardError
    src
  end
end

module FanDex
  # When a script inside a map event fails, Essentials v19+ stops with an
  # EventScriptError whose own message is empty (Riviera, #246): the event, its
  # script and the real error are kept beside it. Put them in the report.
  def self.explain_event_error(e)
    return if @event_error.equal?(e) || !e.respond_to?(:event_message)
    @event_error = e
    text = e.event_message.to_s
    log("Event script error: " + text.gsub(/\r?\n+/, " | ")[0, 1800]) unless text.empty?
    c = e.cause
    log("Real error: #{c.class}: #{c.message.to_s[0, 300]} at #{(c.backtrace || [])[0, 8].join(' < ')[0, 900]}") if c
  rescue StandardError
    nil
  end
end

module FanDex
  # The engine runs all the game's scripts again when a Reset ends them (F12, or
  # the game raising it). Two ways that never stops (Pokemon Riviera, #244: all
  # scripts run about once a second for 90 s, nothing drawn):
  # - The engine looks at the last error to see whether a Reset ended the scripts,
  #   and that is not cleared. After one restart, a normal end of the scripts (the
  #   player quits) still looks like a Reset. Same error object twice: quit.
  # - The game raises a new Reset every time before its first picture. Five quick
  #   restarts in a row: stop with an error that says where the Reset came from.
  RESTARTS = { :first => nil, :last_error => nil, :last_time => 0.0, :quick => 0 }

  def self.scripts_restarted(file, err)
    return unless file.is_a?(::String) && file =~ /\A\d+:/
    r = RESTARTS
    if r[:first].nil?
      r[:first] = file
      r[:last_time] = Time.now.to_f
      return
    end
    return unless file == r[:first]
    now = Time.now.to_f
    gap = now - r[:last_time]
    r[:last_time] = now
    r[:quick] = gap < 6 ? r[:quick] + 1 : 0
    from = err ? "#{err.class}: #{err.message.to_s[0, 120]} at #{(err.backtrace || [])[0, 6].join(' < ')[0, 700]}" : "no error"
    log("Game scripts restarted after #{gap.round(1)} s (#{from})")
    same = err && err.equal?(r[:last_error])
    r[:last_error] = err
    if same
      log("The scripts had ended normally: closing instead of restarting")
      raise ::SystemExit.new(0, "scripts ended")
    end
    return if r[:quick] < 5
    r[:quick] = 0
    raise ::RuntimeError, "The game kept restarting itself (#{from})"
  end
end

module FanDex
  # Two add-ons that both write "alias NAME initialize" in the same class end up
  # calling each other forever ("stack level too deep" at the start: Soulstones 2,
  # _wildmsg_initialize in PokemonSystem). The second add-on's NAME gets its own
  # spelling, all through that file. Running the same file again is not a clash.
  ALIAS_OWNER = {}

  def self.fix_alias_clash(src, file)
    return src unless src.is_a?(::String) && file.is_a?(::String) && src.include?("alias")
    klass = nil
    out = src
    src.each_line do |l|
      if l =~ /^\s*class\s+([A-Z][\w:]*)/
        klass = $1
      elsif l =~ /^\s*(?:class\s*<<|module\s)/
        klass = nil
      elsif klass && l =~ /^\s*alias\s+:?(\w+)\s+:?initialize\b/
        name = $1
        owner = (ALIAS_OWNER[[klass, name]] ||= file)
        next if owner == file
        mine = "#{name}__fandex#{ALIAS_OWNER.size}"
        out = out.gsub(/(?<![\w@$])#{name}(?!\w)/, mine)
        log("Add-on #{file}: #{name} in #{klass} was already taken by #{owner}, renamed")
      end
    end
    out
  rescue ::StandardError => e
    log("Add-on name check skipped: #{e.class}")
    src
  end

  # Add-ons are run by PluginManager's own eval, which the wrapper below never sees.
  def self.hook_plugin_eval
    return if @pe_hooked || !::Object.const_defined?(:PluginManager)
    pm = ::PluginManager
    return unless pm.respond_to?(:runPlugins)
    @pe_hooked = true
    return if pm.singleton_class.method_defined?(:eval, false)
    pm.define_singleton_method(:eval) do |src, bnd = ::TOPLEVEL_BINDING, file = "(eval)", line = 1|
      ::Kernel.eval(::FanDex.fix_alias_clash(src, file), bnd, file, line)
    end
  rescue ::StandardError => e
    log("Add-on hook skipped: #{e.class}")
  end
end

FanDex.wrap_inplace(TOPLEVEL_BINDING.receiver.singleton_class, :eval, tag: :scripts) do |nxt, a, _blk|
  src, bnd, file, line = a
  FanDex.scripts_restarted(file, $!)
  bc = FanDex::Breadcrumb.enter(file || "(eval)")
  bnd ||= TOPLEVEL_BINDING
  FanDex.note_script(file, src)
  src = FanDex.fix_byte_index(src)
  src = FanDex.skip_crashing_script(file, src)
  FanDex.hook_plugin_eval
  tries = 0
  begin
    r = file ? (line ? nxt.call(src, bnd, file, line) : nxt.call(src, bnd, file)) : nxt.call(src, bnd)
    FanDex::Breadcrumb.done(bc)
    r
  rescue ::SyntaxError => e
    tries += 1
    fixed = tries <= 12 ? FanDex.fix_multibyte_line(src, e) : nil
    if fixed
      FanDex.log("Script #{file}: fixed an old-style byte escape on line #{e.message[/:(\d+): invalid/, 1]}") if tries == 1
    else
      fixed = tries <= 12 ? FanDex.fix_when_colon_lines(src, e) : nil
      if fixed
        FanDex.log("Script #{file}: fixed old-style 'when x:' lines")
      else
        fixed = tries <= 12 ? FanDex.fix_ensure_retry(src, e) : nil
        unless fixed
          FanDex::Breadcrumb.done(bc, "syntax error")
          raise
        end
        FanDex.log("Script #{file}: fixed 'retry' inside 'ensure'")
      end
    end
    src = fixed
    retry
  rescue ::Exception => e
    FanDex::Breadcrumb.done(bc, "raised #{e.class}")
    FanDex.explain_event_error(e)
    raise
  end
end
TOPLEVEL_BINDING.receiver.singleton_class.send(:public, :eval)   # as the old def was

# RPG Maker XP games (RGSS1) have the engine run their scripts with eval called
# on nil, not on the main object, so the wrapper above never sees them in the
# native build. Send those through the same wrapper, with the top-level binding
# the engine's own call ends up using.
class NilClass
  def eval(src, bnd = nil, file = nil, line = nil)
    args = [src, bnd || TOPLEVEL_BINDING]
    args << file if file
    args << line if file && line
    TOPLEVEL_BINDING.receiver.__send__(:eval, *args)
  end
end

# Essentials 21.1 (Pokemon Anil's options screen) writes "rescue
# HTTPLite::JSON::ParserError" around reading its settings file, but the engine
# never made that name: when anything fails there, the rescue itself stops the
# game with "uninitialized constant". The engine reports a bad JSON file as an
# MKXPError, so let the missing name stand for it.
begin
  if defined?(::HTTPLite::JSON) && defined?(::MKXPError) && !::HTTPLite::JSON.const_defined?(:ParserError, false)
    ::HTTPLite::JSON.const_set(:ParserError, ::MKXPError)
  end
rescue StandardError
  nil
end

# Tile pictures from tilesets (Essentials RPG::Cache.tileEx): the game loads
# the whole tileset file again for every single tile picture it cuts out,
# then throws it away. With a giant tileset (thousands of pixels tall) that is
# a huge load each time and can crash the engine. Keep one loaded copy of the
# last tileset and cut tiles from it instead.
module FanDex
  class << self
    attr_reader :tile_src, :tile_freeing
  end

  def self.tile_source(filename)
    # Games whose picture cache counts users (Essentials BitmapWrapper,
    # e.g. Infinite Fusion) dispose the tileset after every tile: hand out
    # one more count each time, and keep one count of our own, so the count
    # stays right and the map's own tileset is never thrown away under it.
    if @tile_src && @tile_src_name == filename && !(@tile_src.disposed? rescue true)
      @tile_src.addRef if @tile_src.respond_to?(:addRef)
      return @tile_src
    end
    free_tile_source
    bm = yield
    return bm unless bm.is_a?(::Bitmap)
    bm.addRef if bm.respond_to?(:addRef)
    @tile_src = bm
    @tile_src_name = filename
    bm
  end

  def self.free_tile_source
    if @tile_src && !(@tile_src.disposed? rescue true)
      @tile_freeing = true
      @tile_src.dispose
    end
  rescue StandardError
    nil
  ensure
    @tile_freeing = false
    @tile_src = nil
    @tile_src_name = nil
  end

  # Typing names needs a keyboard, and this engine gets no typed letters.
  # Essentials games also have an on-screen letter grid (PokemonEntryScene2,
  # picked with the D-pad and A). Use it whenever the game picks the
  # keyboard version (PokemonEntryScene).
  def self.hook_text_entry
    return if @text_entry_hooked
    return unless defined?(::PokemonEntryScene) && defined?(::PokemonEntryScene2)
    @text_entry_hooked = true
    # In the web player there's a real keyboard: leave the game's own choice
    # (its Cursor or Keyboard option) alone. Typing into the letter grid as
    # well mixed the game's control keys (Z, X, C, Enter) into the name.
    return unless PLATFORM == "android"
    keyboard_scene = ::PokemonEntryScene
    grid_scene = ::PokemonEntryScene2
    wrap_around(keyboard_scene.singleton_class, :new, tag: :entry) do |nxt, a, b|
      next grid_scene.new(*a, &b) if equal?(keyboard_scene)
      nxt.call(*a, &b)
    end
    # The letter grid also takes typed keys (on-screen or real keyboard).
    if grid_scene.method_defined?(:pbUpdate)
      wrap_around(grid_scene, :pbUpdate, tag: :grid) do |nxt, a, _b|
        r = nxt.call(*a)
        FanDex.type_into_grid(self)
        r
      end
    end
    log("Name entry uses the on-screen letter grid")
  rescue StandardError => e
    @text_entry_hooked = true
    log("Letter grid switch skipped: #{e.class}")
  end

  def self.type_into_grid(scene)
    return unless defined?(::Input) && ::Input.respond_to?(:fandex_triggerex?)
    helper = scene.instance_variable_get(:@helper)
    return unless helper
    max = scene.instance_variable_get(:@maxlength) || 99
    changed = false
    # Only while typing on a keyboard: a controller's A or B can arrive as
    # Enter or Backspace too, which jumped to OK (or deleted a letter).
    typing = typing_on?
    if typing && ::Input.fandex_triggerex?(42) && helper.length > 0
      helper.delete
      changed = true
    end
    typed_text.each_char do |c|
      break if helper.length >= max
      helper.insert(c)
      changed = true
      scene.instance_variable_set(:@fandex_typed, true)
    end
    # Enter jumps to OK only after letters were typed on a keyboard: on a PC,
    # Enter is also the game's confirm key, which picked OK (the default name).
    if typing && scene.instance_variable_get(:@fandex_typed) && ::Input.fandex_triggerex?(40) && defined?(::PokemonEntryScene2::OK)
      scene.instance_variable_set(:@cursorpos, ::PokemonEntryScene2::OK)
      sprites = scene.instance_variable_get(:@sprites)
      sprites["cursor"].setCursorPos(::PokemonEntryScene2::OK) if sprites && sprites["cursor"]
    end
    if changed
      if scene.respond_to?(:pbUpdateOverlay, true)
        scene.send(:pbUpdateOverlay)
      else
        scene.instance_variable_set(:@refreshOverlay, true)
      end
      scene.send(:pbDoUpdateOverlay) if scene.respond_to?(:pbDoUpdateOverlay, true)
    end
  rescue StandardError
    nil
  end

  def self.hook_transfer
    return if @transfer_hooked
    return unless defined?(::Scene_Map) && ::Scene_Map.method_defined?(:transfer_player)
    @transfer_hooked = true
    wrap_around(::Scene_Map, :transfer_player, tag: :tidy) do |nxt, a, b|
      r = nxt.call(*a, &b)
      FanDex.tidy_memory
      r
    end
  rescue StandardError
    @transfer_hooked = true
  end

  # Gameplay switches from the app's Settings (off by default): no random wild
  # encounters, field moves without the HM, running indoors, and the PC from
  # anywhere. The app writes fandex-companion/gameplay.json; each hook is put
  # in once the game's scripts define what it wraps.
  module Gameplay
    KEYS = [:wildOff, :noHms, :runIndoors].freeze
    @opts = {}
    @done = {}

    class << self
      def on?(k)
        @opts[k] ? true : false
      end

      def read_settings
        t = (FanDex.shared_read("fandex-companion/gameplay.json") rescue nil)
        return if t.nil?
        t = t.to_s
        read_numbers(t)
        KEYS.each do |k|
          v = (t =~ /"#{k}"\s*:\s*true/) ? true : false
          if v != (@opts[k] ? true : false)
            @opts[k] = v
            FanDex.log("Gameplay: #{k} #{v ? 'on' : 'off'}")
          end
        end
      rescue StandardError
        nil
      end

      # Shiny odds (0 = the game's own) and the shiny alert, from gameplay.json.
      def shiny_odds
        @shiny_odds || 0
      end

      def read_numbers(t)
        n = (t =~ /"shinyOdds"\s*:\s*(\d+)/) ? $1.to_i : 0
        if n != shiny_odds
          @shiny_odds = n
          FanDex.log("Gameplay: shiny odds #{n > 0 ? "1 in #{n}" : "the game's own"}")
        end
        @shiny_alert = (t =~ /"shinyAlert"\s*:\s*true/) ? true : false
        m = (t =~ /"autoSave"\s*:\s*(\d+)/) ? $1.to_i : 0
        if m != (@autosave_min || 0)
          @autosave_min = m
          @autosave_at = Time.now
          FanDex.log("Gameplay: autosave #{m > 0 ? "every #{m} min" : 'off'}")
        end
      end

      def shiny?(pk)
        (pk.respond_to?(:shiny?) ? pk.shiny? : (pk.respond_to?(:isShiny?) && pk.isShiny?)) ? true : false
      rescue StandardError
        false
      end

      def make_shiny(pk)
        if pk.respond_to?(:shiny=) then pk.shiny = true
        elsif pk.respond_to?(:makeShiny) then pk.makeShiny
        end
      rescue StandardError
        nil
      end

      # A wild Pokemon was made: maybe make it shiny, and tell the app.
      def wild_made(pk)
        return pk unless pk && (pk.respond_to?(:shiny?) || pk.respond_to?(:isShiny?))
        n = shiny_odds
        make_shiny(pk) if n > 0 && !shiny?(pk) && rand(n) == 0
        (@wild_recent ||= []) << pk.object_id
        @wild_recent.shift while @wild_recent.size > 20
        if @shiny_alert && shiny?(pk)
          name = (FanDex::Companion.name_of("Species", pk.species) rescue nil) || (pk.name rescue "Pokemon")
          (Dir.mkdir(FanDex::Companion::DIR) rescue nil)
          File.open("#{FanDex::Companion::DIR}/alert.json", "wb") do |f|
            f.write(MiniJSON.write({ "kind" => "shiny", "name" => name.to_s, "at" => (Time.now.to_f * 1000).to_i }))
          end
          FanDex.log("Gameplay: shiny #{name} appeared")
        end
        pk
      rescue StandardError
        pk
      end

      def write_alert(kind, name, text = nil)
        (Dir.mkdir(FanDex::Companion::DIR) rescue nil)
        h = { "kind" => kind, "name" => name.to_s, "at" => (Time.now.to_f * 1000).to_i }
        h["text"] = text if text
        File.open("#{FanDex::Companion::DIR}/alert.json", "wb") { |f| f.write(MiniJSON.write(h)) }
      rescue StandardError
        nil
      end

      # Game keys (the app's Game keys sheet): the extra keys a game names in
      # its own text, such as "[F5] Med Kit" in Gadir's pause menu, saved in
      # keys.json so phones without those keys can press them.
      def write_keys
        found = []
        seen = {}
        (Array($RGSS_SCRIPTS) rescue []).each do |sc|
          src = sc.is_a?(Array) ? sc[3] : nil
          next unless src.is_a?(String) && src.include?("[")
          src = src.dup.force_encoding("BINARY")
          pairs = src.scan(/"\[(F\d{1,2}|[A-Z])\]"\s*,\s*"([A-Za-z][^"\n]{0,22})"/n) +
                  src.scan(/\[(F\d{1,2})\]\s*[:-]?\s*([A-Z][A-Za-z' ]{1,20}[A-Za-z])/n)
          pairs.each do |k, label|
            next if seen[k] || %w[F1 F12].include?(k)
            seen[k] = true
            found << { "key" => k, "label" => label.force_encoding("UTF-8").scrub("?").strip }
          end
          break if found.size >= 12
        end
        (Dir.mkdir(FanDex::Companion::DIR) rescue nil)
        File.open("#{FanDex::Companion::DIR}/keys.json", "wb") { |f| f.write(MiniJSON.write(found)) }
        FanDex.log("Game keys: #{found.map { |h| "#{h['key']} #{h['label']}" }.join(', ')}") unless found.empty?
      rescue StandardError
        nil
      end

      # Gifts and eggs: a shiny that joins the party (not from a wild battle)
      # or an egg in the party that hatches shiny.
      def watch_party_shinies
        return unless @shiny_alert
        now = {}
        party.each do |pk|
          egg = (pk.respond_to?(:egg?) ? pk.egg? : (pk.respond_to?(:isEgg?) && pk.isEgg?)) ? true : false
          now[pk.object_id] = [egg, pk]
        end
        if @party_seen
          now.each do |oid, (egg, pk)|
            before = @party_seen[oid]
            next if egg || !shiny?(pk)
            name = (FanDex::Companion.name_of("Species", pk.species) rescue nil) || (pk.name rescue "Pokemon")
            if before.nil? && !@wild_recent.to_a.include?(oid) && !FanDex::Companion.battle
              write_alert("gift", name, "Your new #{name} is shiny!")
              FanDex.log("Gameplay: shiny #{name} joined the party")
            elsif before && before[0] && !egg
              write_alert("hatch", name, "#{name} hatched shiny!")
              FanDex.log("Gameplay: #{name} hatched shiny")
            end
          end
        end
        @party_seen = now.transform_values { |egg, _pk| [egg] }
      rescue StandardError
        nil
      end

      # "The PC is full" when it isn't (Gadir Deluxe: no Poke Ball could be
      # thrown with a full party and 28 empty boxes). When the game says full,
      # look for an empty slot ourselves; if there is one, it isn't full.
      def hook_storage
        return if @done[:storage] || !defined?(::PokemonStorage)
        @done[:storage] = true
        k = ::PokemonStorage
        return unless k.method_defined?(:full?)
        FanDex.wrap_around(k, :full?, tag: :gp_full) do |nxt, a, b|
          r = nxt.call(*a, &b)
          next r unless r
          begin
            boxes = instance_variable_get(:@boxes)
            room = nil
            if boxes.is_a?(::Array)
              boxes.each_with_index do |bx, i|
                slots = bx.respond_to?(:pokemon) ? bx.pokemon : bx.instance_variable_get(:@pokemon)
                next unless slots.is_a?(::Array)
                size = bx.respond_to?(:length) ? bx.length : slots.size
                if slots.size < size || slots[0, size].any?(&:nil?)
                  room = i
                  break
                end
              end
            end
            if room
              FanDex::Gameplay.note_storage(room, r)
              false
            else
              r
            end
          rescue StandardError
            r
          end
        end
        FanDex.log("Gameplay: PC full check ready")
      rescue StandardError
        nil
      end

      def note_storage(box, was)
        return if @storage_noted
        @storage_noted = true
        FanDex.log("Gameplay: the game said the PC was full, but box #{box + 1} has room; letting it store there")
      end

      def hook_wild_made
        return if @done[:gen]
        os = owners(:pbGenerateWildPokemon)
        os.each { |o| wrap(o, :pbGenerateWildPokemon, "shiny odds") { |_s, orig, _a| FanDex::Gameplay.wild_made(orig) } }
        @done[:gen] = true unless os.empty?
      end

      # Pokemon editor: the app leaves fandex-companion/edit.json with the
      # party slot and the new values; applied once per request id.
      # Saving without the game's own Save menu: "Save now" from the app
      # (save.json) and, if chosen, every few minutes. Only at a safe moment:
      # walking on the map, with no event, message, menu or battle going.
      def check_save
        t = (FanDex.shared_read("fandex-companion/save.json") rescue nil)
        if t
          id = t.to_s[/"id"\s*:\s*(\d+)/, 1]
          if id && id != @save_id
            first = @save_id.nil?
            @save_id = id
            unless first && (Time.now.to_f * 1000 - id.to_i) > 15_000
              @save_wanted = :now
              @save_asked_at = Time.now
            end
          end
        end
        if (@autosave_min || 0) > 0 && @save_wanted.nil? && Time.now - (@autosave_at || Time.now) >= @autosave_min * 60
          @save_wanted = :auto
        end
        return unless @save_wanted
        if save_safe?
          ok = do_save
          write_alert("save", "", ok ? (@save_wanted == :auto ? "Autosaved" : "Game saved") : "Couldn't save here")
          FanDex.log("Gameplay: #{@save_wanted == :auto ? 'autosave' : 'save now'} #{ok ? 'done' : 'failed'}")
          @save_wanted = nil
          @autosave_at = Time.now
        elsif @save_wanted == :now && @save_asked_at && Time.now - @save_asked_at > 1.5 && !@save_told
          @save_told = true
          write_alert("save", "", "Saves when you're back on the map")
        end
        @save_told = false if @save_wanted.nil?
      rescue StandardError => e
        FanDex.log("Gameplay: save failed #{e.class}: #{e.message}")
        @save_wanted = nil
      end

      def save_safe?
        return false unless defined?(::Scene_Map) && $scene.is_a?(::Scene_Map)
        gt = $game_temp
        if gt
          %w[in_menu in_battle message_window_showing player_transferring transition_processing menu_calling in_mini_update].each do |f|
            return false if gt.respond_to?(f) && gt.send(f)
          end
        end
        return false if $game_player && $game_player.respond_to?(:moving?) && $game_player.moving?
        return false if respond_to?(:pbMapInterpreterRunning?, true) && pbMapInterpreterRunning?
        if $game_system && $game_system.respond_to?(:map_interpreter)
          return false if ($game_system.map_interpreter.running? rescue false)
        end
        if respond_to?(:pbMapInterpreter, true)
          it = (pbMapInterpreter rescue nil)
          return false if it && (it.running? rescue false)
        end
        return false if $game_map && $game_map.respond_to?(:interpreter) && ($game_map.interpreter.running? rescue false)
        true
      rescue StandardError
        false
      end

      def do_save
        if defined?(::Game) && ::Game.respond_to?(:save)
          r = ::Game.save
          return r != false
        end
        if respond_to?(:pbSave, true) || Object.private_method_defined?(:pbSave)
          r = send(:pbSave)
          return r != false
        end
        false
      end

      def check_edit
        t = (FanDex.shared_read("fandex-companion/edit.json") rescue nil)
        return if t.nil?
        t = t.to_s
        id = t[/"id"\s*:\s*(\d+)/, 1]
        return if id.nil? || id == @edit_id
        first = @edit_id.nil?
        @edit_id = id
        return if first && (Time.now.to_f * 1000 - id.to_i) > 15_000 # an old request from last time
        apply_edit(t)
      rescue StandardError => e
        FanDex.log("Editor: failed #{e.class}: #{e.message}")
      end

      def num(t, key)
        v = t[/"#{key}"\s*:\s*(-?\d+)/, 1]
        v && v.to_i
      end

      def str_val(t, key)
        v = t[/"#{key}"\s*:\s*"((?:[^"\\]|\\.)*)"/, 1]
        v && v.gsub(/\\u([0-9a-fA-F]{4})/) { [$1.hex].pack("U") }.gsub(/\\(.)/, '\\1')
      end

      def six_list(t, key)
        v = t[/"#{key}"\s*:\s*\[([^\]]*)\]/, 1]
        v && v.split(",").map(&:to_i)
      end

      STAT_KEYS = [:HP, :ATTACK, :DEFENSE, :SPECIAL_ATTACK, :SPECIAL_DEFENSE, :SPEED].freeze

      def set_stats(store, vals, max)
        return unless store && vals && vals.size == 6
        vals.each_with_index do |v, i|
          v = [[v, 0].max, max].min
          if store.is_a?(::Hash) then store[STAT_KEYS[i]] = v
          else
            # Older Essentials keep HP/Atk/Def/Spe/SpA/SpD in that order.
            store[[0, 1, 2, 4, 5, 3][i]] = v
          end
        end
      end

      def apply_edit(t)
        slot = num(t, "slot") || 0
        pk = party[slot]
        return FanDex.log("Editor: no Pokemon in slot #{slot}") unless pk
        done = []
        if (nm = str_val(t, "nickname")) && !nm.empty?
          pk.name = nm[0, 12]
          done << "name"
        end
        if (lv = num(t, "level")) && lv.between?(1, 100) && lv != pk.level
          pk.level = lv
          done << "level"
        end
        if (nat = num(t, "nature"))
          if pk.respond_to?(:nature=) && defined?(::GameData::Nature)
            ids = []
            ::GameData::Nature.each { |n| ids << n.id }
            pk.nature = ids[nat] if ids[nat]
          elsif pk.respond_to?(:setNature) then pk.setNature(nat)
          elsif pk.respond_to?(:natureflag=) then pk.natureflag = nat
          end
          done << "nature"
        end
        if (ab = str_val(t, "ability")) || (ab = num(t, "abilityIndex"))
          if pk.respond_to?(:setAbility) && ab.to_s =~ /\A\d+\z/ then pk.setAbility(ab.to_i)
          elsif pk.respond_to?(:ability=) then pk.ability = ab.to_s.to_sym
          end
          done << "ability"
        end
        unless (sh = t[/"shiny"\s*:\s*(true|false)/, 1]).nil?
          want = sh == "true"
          if want != shiny?(pk)
            if pk.respond_to?(:shiny=) then pk.shiny = want
            elsif want then pk.makeShiny
            elsif pk.respond_to?(:makeNotShiny) then pk.makeNotShiny
            end
            done << "shiny"
          end
        end
        set_stats(pk.iv, six_list(t, "iv"), 31) && done << "IVs" if six_list(t, "iv")
        set_stats(pk.ev, six_list(t, "ev"), 252) && done << "EVs" if six_list(t, "ev")
        pk.respond_to?(:calc_stats) ? pk.calc_stats : (pk.calcStats if pk.respond_to?(:calcStats))
        FanDex.log("Editor: slot #{slot} changed (#{done.join(', ')})")
      end

      def want_pc
        @pc_wanted = true
        FanDex.log("Gameplay: PC asked for")
        # Only now put FanDex's step into Scene_Map#update: some games add their
        # own step to it too (Unbreakable Ties' link script), and two of them
        # calling each other ran the game out of stack.
        hook_pc
      end

      def pc_wanted?
        @pc_wanted ? true : false
      end

      # What tick does on each frame of a 60-frame round (the same frames as
      # before: every 60th from 1, every 20th from 5 and from 11, 30 of 60,
      # and every 30th from 2 for the hooks).
      TICK_PLAN = Array.new(60) do |m|
        if m == 1 then :settings
        elsif m % 20 == 5 then :edit
        elsif m % 20 == 11 then :save
        elsif m == 30 then :shinies
        elsif m % 30 == 2 then :hooks
        elsif m == 0 then :maybe_keys
        end
      end.freeze

      def tick
        n = @n = (@n || 0) + 1
        plan = TICK_PLAN[n % 60]
        return unless plan
        case plan
        when :settings then read_settings
        when :edit then check_edit
        when :save then check_save
        when :shinies then watch_party_shinies
        when :maybe_keys then write_keys if n == 240
        else
          return if n > 40_000
          hook_wild_made
          hook_storage
          hook_encounters
          hook_check_move
          hook_run
          FanDex.hook_same_text
        end
      rescue StandardError
        nil
      end

      def party
        t = (defined?($player) && $player) || (defined?($Trainer) && $Trainer)
        t && t.respond_to?(:party) ? t.party.compact : []
      rescue StandardError
        []
      end

      def first_mon
        party.find { |pk| !(pk.respond_to?(:egg?) ? pk.egg? : (pk.respond_to?(:isEgg?) && pk.isEgg?)) }
      rescue StandardError
        nil
      end

      def owners(nm)
        [::Object, ::Kernel.singleton_class].select { |o| o.private_method_defined?(nm) || o.method_defined?(nm) }
      end

      # Wrap method nm of each owner so that the block decides the result.
      def wrap(owner, nm, tag, &decide)
        return false if FanDex.layered?(owner, nm, :gp)
        FanDex.wrap_around(owner, nm, tag: :gp) do |nxt, a, b|
          orig = nxt.call(*a, &b)
          begin
            decide.call(self, orig, a)
          rescue StandardError
            orig
          end
        end
        FanDex.log("Gameplay: #{tag} ready (#{owner.inspect[0, 40]})")
        true
      end

      # Like wrap, but when the switch is on the game's own method isn't run at
      # all (pbEncounter and pbBattleOnStepTaken start the battle themselves,
      # so answering "no" afterwards was too late, Gadir Deluxe).
      def skip_when(owner, nm, key, off_value, tag)
        return false if FanDex.layered?(owner, nm, :gp)
        FanDex.wrap_around(owner, nm, tag: :gp) do |nxt, a, b|
          off = (FanDex::Gameplay.on?(key) rescue false)
          off ? off_value : nxt.call(*a, &b)
        end
        FanDex.log("Gameplay: #{tag} ready (#{owner.inspect[0, 40]})")
        true
      end

      def hook_encounters
        # Random wild battles while walking: pbBattleOnStepTaken (v16-v20),
        # pbEncounter, and the checks behind them in PokemonEncounters.
        [[:pbBattleOnStepTaken, nil], [:pbEncounter, false]].each do |nm, val|
          next if @done[nm]
          os = owners(nm)
          os.each { |o| skip_when(o, nm, :wildOff, val, "wild Pokemon switch (#{nm})") }
          @done[nm] = true unless os.empty?
        end
        if defined?(::PokemonEncounters)
          [:encounter_triggered?, :pbCanEncounter?].each do |nm|
            next if @done[nm] || !::PokemonEncounters.method_defined?(nm)
            skip_when(::PokemonEncounters, nm, :wildOff, false, "wild Pokemon switch (#{nm})")
            @done[nm] = true
          end
        end
      end

      def hook_check_move
        unless @done[:hm]
          os = owners(:pbCheckMove)
          os.each { |o| wrap(o, :pbCheckMove, "no HMs needed") { |_s, orig, _a| (orig.nil? && on?(:noHms)) ? first_mon : orig } }
          @done[:hm] = true unless os.empty?
        end
        unless @done[:hm2]
          ks = [:Player, :PokeBattle_Trainer, :Trainer].map { |c| ::Object.const_defined?(c) ? ::Object.const_get(c) : nil }
                 .compact.select { |k| k.is_a?(::Class) && k.method_defined?(:get_pokemon_with_move) }
          ks.each { |k| wrap(k, :get_pokemon_with_move, "no HMs needed (v20+)") { |_s, orig, _a| (orig.nil? && on?(:noHms)) ? first_mon : orig } }
          @done[:hm2] = true unless ks.empty?
        end
      end

      def can_run_now?
        g = defined?($PokemonGlobal) ? $PokemonGlobal : nil
        shoes = (g && g.respond_to?(:runningShoes) && g.runningShoes) ||
                (defined?($player) && $player.respond_to?(:has_running_shoes) && $player.has_running_shoes)
        return false unless shoes
        held = (::Input.press?(::Input::A) rescue false)
        held ||= (::Input.press?(::Input::BACK) rescue false) if defined?(::Input::BACK)
        return false unless held
        if g
          return false if (g.respond_to?(:surfing) && g.surfing) || (g.respond_to?(:diving) && g.diving) ||
                          (g.respond_to?(:bicycle) && g.bicycle)
        end
        return false if defined?($game_player) && $game_player.respond_to?(:move_route_forcing) && $game_player.move_route_forcing
        if ::Object.private_method_defined?(:pbMapInterpreterRunning?) || ::Object.method_defined?(:pbMapInterpreterRunning?)
          return false if ::Object.new.send(:pbMapInterpreterRunning?)
        end
        true
      rescue StandardError
        false
      end

      def hook_run
        return if @done[:run] || !defined?(::Game_Player)
        hit = false
        [:pbCanRun?, :can_run?].each do |nm|
          next unless ::Game_Player.method_defined?(nm) || ::Game_Player.private_method_defined?(nm)
          wrap(::Game_Player, nm, "run indoors") { |_s, orig, _a| (!orig && on?(:runIndoors) && can_run_now?) ? true : orig }
          hit = true
        end
        @done[:run] = true if hit
      end

      def safe_for_pc?
        return false if defined?($game_temp) && $game_temp && (($game_temp.respond_to?(:message_window_showing) && $game_temp.message_window_showing) ||
                                                            ($game_temp.respond_to?(:in_battle) && $game_temp.in_battle))
        return false if defined?($game_player) && $game_player && $game_player.respond_to?(:moving?) && $game_player.moving?
        if ::Object.private_method_defined?(:pbMapInterpreterRunning?) || ::Object.method_defined?(:pbMapInterpreterRunning?)
          return false if ::Object.new.send(:pbMapInterpreterRunning?)
        end
        true
      rescue StandardError
        false
      end

      def open_pc
        return unless @pc_wanted && safe_for_pc?
        @pc_wanted = false
        if ::Object.private_method_defined?(:pbPokeCenterPC) || ::Object.method_defined?(:pbPokeCenterPC)
          begin
            ::Object.new.send(:pbPokeCenterPC)
            FanDex.log("Gameplay: PC opened")
          rescue StandardError => e
            FanDex.log("Gameplay: PC failed: #{e.class}")
          end
        else
          FanDex.log("Gameplay: this game has no pbPokeCenterPC")
        end
      end

      def hook_pc
        return if @done[:pc] || !defined?(::Scene_Map) || !::Scene_Map.method_defined?(:update)
        FanDex.wrap_around(::Scene_Map, :update, tag: :gp_pc, reentry: ->(_o, _a, _b) { nil }) do |nxt, a, b|
          # Called again from inside itself: another script wrapped update too.
          next nil if @fandex_gp_busy
          FanDex::Gameplay.open_pc if FanDex::Gameplay.pc_wanted?
          @fandex_gp_busy = true
          begin
            nxt.call(*a, &b)
          ensure
            @fandex_gp_busy = false
          end
        end
        @done[:pc] = true
        FanDex.log("Gameplay: open the PC ready")
      rescue StandardError
        @done[:pc] = true
      end
    end
  end

  # Cheats (from the app's menu). The app holds F13 and presses a number:
  # 1 heal party, 2 items, 3 level up, 4 walk through walls, 5 money.
  def self.check_cheats
    return unless defined?(::Input) && ::Input.respond_to?(:fandex_pressex?)
    held = ::Input.fandex_pressex?(104)
    # Nothing held, and no number was down last frame: nothing to do.
    return if !held && !@cheat_any
    @cheat_keys ||= {}
    any = false
    (1..6).each do |n|
      down = held && ::Input.fandex_pressex?(29 + n)
      if down && !@cheat_keys[n]
        n == 6 ? FanDex::Gameplay.want_pc : run_cheat(n)
      end
      @cheat_keys[n] = down
      any ||= down ? true : false
    end
    @cheat_any = any
  rescue StandardError => e
    log("Cheat failed: #{e.class}: #{e.message}")
  end

  def self.cheat_party
    t = (defined?($player) && $player) || (defined?($Trainer) && $Trainer)
    t && t.respond_to?(:party) ? t.party.compact : []
  end

  def self.give_item(sym, qty)
    if defined?($bag) && $bag && $bag.respond_to?(:add)
      $bag.add(sym, qty)
    elsif defined?($PokemonBag) && $PokemonBag
      id = (defined?(::PBItems) && ::PBItems.const_defined?(sym)) ? ::PBItems.const_get(sym) : sym
      $PokemonBag.pbStoreItem(id, qty)
    end
  rescue StandardError
    nil
  end

  def self.run_cheat(n)
    case n
    when 1
      cheat_party.each { |pk| pk.respond_to?(:heal) ? pk.heal : nil }
      pbHealAll if cheat_party.empty? && defined?(pbHealAll)
      log("Cheat: party healed")
    when 2
      { :POKEBALL => 20, :ULTRABALL => 10, :RARECANDY => 10, :FULLRESTORE => 10, :MAXREVIVE => 5 }.each { |k, q| give_item(k, q) }
      log("Cheat: items added")
    when 3
      cheat_party.each do |pk|
        next unless pk.respond_to?(:level=) && pk.level < 100
        pk.level += 1
        pk.respond_to?(:calc_stats) ? pk.calc_stats : (pk.calcStats if pk.respond_to?(:calcStats))
      end
      log("Cheat: party levelled up")
    when 4
      if defined?($game_player) && $game_player.respond_to?(:through=)
        $game_player.through = !$game_player.through
        log("Cheat: walk through walls #{$game_player.through ? 'on' : 'off'}")
      end
    when 5
      t = (defined?($player) && $player) || (defined?($Trainer) && $Trainer)
      if t && t.respond_to?(:money=)
        t.money += 10_000
        log("Cheat: money added")
      end
    end
  end

  # "Animated map tiles" off (app setting): water and flowers keep their first
  # frame, so Essentials v20+ doesn't redraw them every few frames.
  def self.hook_still_tiles
    return if @still_hooked || !STILL_TILES
    return unless defined?(::TilemapRenderer::AutotileBitmaps)
    k = ::TilemapRenderer::AutotileBitmaps
    return unless k.method_defined?(:set_current_frame)
    @still_hooked = true
    k.class_eval do
      define_method(:set_current_frame) do |filename|
        @current_frames[filename] = 0
      end
    end
    log("Map tiles kept still")
  rescue StandardError
    @still_hooked = true
  end

  # For the report: which map loads, how long it takes and how much memory
  # the game is using, so a crash on entering a map can be traced.
  def self.memory_mb
    (GC.stat(:heap_allocated_pages) * 65536 / 1048576.0).round
  rescue StandardError
    -1
  end

  def self.hook_map_log
    return if @maplog_hooked
    return unless defined?(::Game_Map) && ::Game_Map.method_defined?(:setup)
    @maplog_hooked = true
    FanDex.wrap_around(::Game_Map, :setup, tag: :maplog) do |nxt, args, b|
      map_id = args[0]
      n = FanDex.instance_variable_set(:@maplog_n, (FanDex.instance_variable_get(:@maplog_n) || 0) + 1)
      t = Time.now.to_f
      FanDex.log("Map #{map_id} loading (Ruby memory about #{FanDex.memory_mb} MB)") if n <= 40
      FanDex.tidy_files("map #{map_id}")
      FanDex::MapTrace.start
      FanDex.map_steps(true)
      r = begin
        nxt.call(*args, &b)
      ensure
        FanDex.map_steps(false)
      end
      if n <= 40
        d = Time.now.to_f - t
        FanDex.log(format("Map %s ready in %.1f s (Ruby memory about %d MB)", map_id, d, FanDex.memory_mb))
      end
      r
    end
  rescue StandardError
    @maplog_hooked = true
  end

  # Files a game opened and never closed stay open until Ruby's clean-up runs.
  # The engine's Ruby can only number about a thousand open files; past
  # that, opening one more crashed it (Unchained, opening map 168 after New
  # Game). Count them, and run the clean-up when they pile up.
  def self.tidy_files(where)
    return unless defined?(::ObjectSpace) && ::ObjectSpace.respond_to?(:each_object)
    open_n = 0
    top = 0
    ::ObjectSpace.each_object(::IO) do |io|
      next if (io.closed? rescue true)
      open_n += 1
      fd = (io.fileno rescue 0).to_i
      top = fd if fd > top
    end
    @files_logged = (@files_logged || 0) + 1
    FanDex.log("Open files at #{where}: #{open_n} (highest number #{top})") if @files_logged <= 20 || open_n > 64
    if open_n > 64 || top > 256
      GC.start
      after = 0
      ::ObjectSpace.each_object(::IO) { |io| after += 1 unless (io.closed? rescue true) }
      FanDex.log("Open files after clean-up: #{after}")
    end
  rescue StandardError => e
    FanDex.log("Open files: could not count (#{e.class})") if (@files_logged || 0) < 3
  end

  # Which script draws so much text (a screen redrawing hundreds of letters
  # every frame is slow on handhelds): every 200th letter, note who drew it;
  # after 20,000, log the busiest place (a few times per session).
  def self.note_text_caller
    @tc_n = (@tc_n || 0) + 1
    return unless @tc_n % 200 == 0
    where = (caller(3, 8) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") || l.include?("SpriteWindow") || l.include?("DrawText") }[0, 2].join(" < ")
    (@tc_hits ||= Hash.new(0))[where[0, 200]] += 1
    return unless @tc_n % 20_000 == 0
    @tc_logs = (@tc_logs || 0) + 1
    return if @tc_logs > 5
    top = @tc_hits.max_by { |_, v| v }
    log("Text drawn most by: #{top[0]} (#{top[1] * 200} letters)") if top
    @tc_hits.clear
  rescue StandardError
    nil
  end

  # Some games' Options screens set the same help text on their message box
  # every frame (Pokemon Z: about 500 letters redrawn each frame, 1 frame a
  # second on slower handhelds). Setting text that is already shown is
  # skipped there; real messages that repeat a line still work as before.
  def self.hook_same_text
    return if @same_text_hooked
    @same_text_tries = (@same_text_tries || 0) + 1
    return unless @same_text_tries % 30 == 1
    return unless defined?(::Window_AdvancedTextPokemon)
    @same_text_hooked = true
    wrap_around(::Window_AdvancedTextPokemon, :text=, tag: :same_text) do |nxt, a, _b|
      value = a[0]
      if value.is_a?(String) && value == @fandex_last_text && (FanDex.outside_callers(1)[0]&.path.to_s =~ /option/i)
        next value
      end
      @fandex_last_text = value
      nxt.call(value)
    end
    log("Options help text: drawn once")
  rescue StandardError
    @same_text_hooked = true
  end

  # Each step of setting up a map, logged while it happens, so a crash in the
  # middle of one (Unchained's map 168) shows which step it was. Steps are
  # written straight away (a crash loses anything still waiting).
  def self.map_steps(on)
    @map_steps = on
    @map_step_n = 0 if on
    return unless on
    hook_map_steps
  end

  def self.map_step(what)
    return unless @map_steps
    @map_step_n = (@map_step_n || 0) + 1
    return if @map_step_n > 80
    FanDex.log("  map step: #{what}")
    ($stdout.flush rescue nil)
  end

  def self.hook_map_steps
    return if @map_steps_hooked
    @map_steps_hooked = true
    if defined?(::Game_Event)
      wrap_method(::Game_Event, :initialize, tag: :step, before: lambda { |_o, a|
        ev = a[1]
        FanDex.map_step("event #{(ev.id rescue '?')} #{(ev.name rescue '').to_s[0, 30]} (#{(ev.x rescue '?')},#{(ev.y rescue '?')})")
      })
    end
    if defined?(::Game_Map)
      %w[updateTileset].each do |m|
        next unless ::Game_Map.method_defined?(m)
        wrap_method(::Game_Map, m, tag: :step, before: ->(_o, _a) { FanDex.map_step(m) })
      end
    end
    if defined?(::EventHandlers) && ::EventHandlers.respond_to?(:trigger)
      wrap_method(::EventHandlers.singleton_class, :trigger, tag: :step, before: lambda { |_o, a|
        FanDex.map_step("handlers #{a[0]}") if a[0].to_s.include?("map")
      })
    end
    if defined?(::Game_CommonEvent)
      wrap_method(::Game_CommonEvent, :initialize, tag: :step, before: lambda { |_o, a|
        FanDex.map_step("common event #{a[0]}") if a[0].to_i == 1
      })
    end
  rescue StandardError => e
    FanDex.log("map steps: #{e.class}")
  end

  # Overworld shadows (Marin's script, used by Pokemon Infinity and others):
  # on Android the shadow picture showed as a thin black or white line beside
  # every character. Draw the shadow here instead: a soft dark oval.
  def self.shadow_bitmap(w, h)
    return @shadow_bmp if @shadow_bmp && !@shadow_bmp.disposed?
    w = [[w.to_i, 8].max, 64].min
    h = [[h.to_i, 4].max, 32].min
    b = ::Bitmap.new(w, h)
    cx = (w - 1) / 2.0
    cy = (h - 1) / 2.0
    h.times do |y|
      dy = (y - cy) / (h / 2.0)
      half = (w / 2.0) * Math.sqrt([1 - dy * dy, 0].max)
      next if half < 0.5
      x0 = (cx - half + 0.5).round
      x1 = (cx + half - 0.5).round
      b.fill_rect(x0, y, x1 - x0 + 1, 1, ::Color.new(0, 0, 0, 90))
    end
    @shadow_bmp = b
  end

  def self.hook_shadows
    return if @shadows_hooked
    return unless defined?(::Sprite_Character) && ::Sprite_Character.method_defined?(:make_shadow)
    @shadows_hooked = true
    wrap_around(::Sprite_Character, :make_shadow, tag: :shadow) do |nxt, a, b|
      r = nxt.call(*a, &b)
      sh = instance_variable_get(:@shadow)
      if sh && !sh.disposed?
        old = sh.bitmap
        w = old ? old.width : 28
        h = old ? old.height : 14
        sh.bitmap = FanDex.shadow_bitmap(w, h)
        sh.src_rect.set(0, 0, sh.bitmap.width, sh.bitmap.height)
        sh.ox = sh.bitmap.width / 2
        sh.oy = sh.bitmap.height / 2
      end
      r
    end
    log("Character shadows drawn by FanDex")
  rescue StandardError => e
    @shadows_hooked = true
    log("Shadow fix skipped: #{e.class}")
  end

  # Essentials keeps a second "fallback" copy of the game's text
  # (MessageTypes @@messagesFallback) that reads Data/messages.dat again the
  # first time it is used, usually right after Continue. For a game with one
  # language that is the very file already loaded, and in big games
  # (Infinite Fusion: 30 MB) reading it again stops the game for 10+ s.
  # Hand the fallback the copy already in memory instead.
  def self.hook_messages
    return if @msgs_hooked
    return unless defined?(::Messages) && defined?(::MessageTypes)
    return unless ::Messages.method_defined?(:loadMessageFile) && ::Messages.method_defined?(:delayedLoad)
    @msgs_hooked = true
    wrap_around(::Messages, :loadMessageFile, tag: :text) do |nxt, args, blk|
      filename = args[0]
      key = filename.to_s.downcase
      where = FanDex.outside_callers(5).map(&:to_s).join(" < ")[0, 400]
      if (m = FanDex.text_cache[key])
        @messages = m
        @fandex_loaded_from = key
        FanDex.log("Text: reused #{filename} already in memory (asked by #{where})")
        next m
      end
      t = Time.now
      r = nxt.call(*args, &blk)
      @fandex_loaded_from = key if @messages
      FanDex.text_cache[key] = @messages if @messages.is_a?(Array)
      FanDex.log(format("Text: read %s in %.1f s (asked by %s)", filename, Time.now - t, where))
      r
    end
    wrap_around(::Messages, :delayedLoad, tag: :text) do |nxt, args, blk|
      if @filename && !@messages && (m = FanDex.loaded_messages(self, @filename))
        @messages = m
        FanDex.log("Text: reused the game's text already in memory instead of reading #{@filename} again")
        @filename = nil
        next
      end
      nxt.call(*args, &blk)
    end
    log("Hooked text loading (shared fallback text)")
  rescue StandardError => e
    log("Text hook skipped: #{e.class}")
  end

  def self.text_cache
    @text_cache ||= {}
  end

  def self.loaded_messages(asker, filename)
    m = text_cache[filename.to_s.downcase]
    return m if m
    main = (::MessageTypes.class_variable_get(:@@messages) rescue nil)
    return nil if main.nil? || main.equal?(asker)
    msgs = main.instance_variable_get(:@messages)
    return nil unless msgs.is_a?(Array) && !msgs.empty?
    want = filename.to_s.downcase
    from = main.instance_variable_get(:@fandex_loaded_from)
    same = if from
             from == want
           else
             # Loaded before this hook was in place: with one language the
             # main text can only have come from Data/messages.dat.
             # Older games keep LANGUAGES at the top level, not in Settings:
             # missing that reused Pokemon Z's English file as its base text,
             # which has no move names (its randomizer then refused every move).
             langs = (::Settings::LANGUAGES rescue nil)
             langs ||= (::Object.const_defined?(:LANGUAGES) ? ::Object.const_get(:LANGUAGES) : nil) rescue nil
             want == "data/messages.dat" && (langs.nil? || !langs.respond_to?(:length) || langs.length < 2)
           end
    same ? msgs : nil
  rescue StandardError
    nil
  end

  def self.hook_tiles
    return if @tiles_hooked
    return unless defined?(::RPG::Cache) && ::RPG::Cache.respond_to?(:tileEx)
    @tiles_hooked = true
    wrap_around(::RPG::Cache.singleton_class, :tileEx, tag: :tiles) do |nxt, args, blk|
      next nxt.call(*args, &blk) unless blk
      filename, *rest = args
      nxt.call(filename, *rest) { |f| FanDex.tile_source(f) { blk.call(f) } }
    end
    if ::RPG::Cache.respond_to?(:clear)
      wrap_method(::RPG::Cache.singleton_class, :clear, tag: :tiles, before: ->(_o, _a) { FanDex.free_tile_source })
    end
    log("Tileset reuse ready")
  rescue StandardError => e
    @tiles_hooked = true
    log("Tileset reuse skipped: #{e.class}")
  end
end

# (The temporary crash tracer that lived here has been removed.)
module FanDex
  def self.trace(*_a); end
end

# The kept tileset (see FanDex.tile_source) stays loaded when the game asks to
# throw it away; it is freed when another tileset replaces it.
FanDex.wrap_inplace(::Bitmap, :dispose, tag: :keep) do |nxt, a, b|
  next nil if !FanDex.tile_freeing && FanDex.tile_src && equal?(FanDex.tile_src)
  nxt.call(*a, &b)
end


# Old scripts call obj.id (the RGSS name for object_id). The engine answers
# with a warning every time, which can flood the log many times a frame
# (Pokemon Gadir Deluxe's shadow script). Same answer, no warning.
class Object
  def id
    object_id
  end
end

# Ruby 3.2 removed File.exists? / Dir.exists? (old spellings of exist?).
# Many games still use them. Added now, and again each frame if something
# takes them away.
module FanDex
  def self.ensure_exists(log_it = false)
    added = []
    [[::File, "File"], [::Dir, "Dir"], [::FileTest, "FileTest"]].each do |mod, name|
      next if mod.respond_to?(:exists?)
      mod.define_singleton_method(:exists?) { |*a| exist?(*a) }
      added << name
    end
    log("Re-added #{added.join(', ')}.exists?") if log_it && !added.empty?
  rescue StandardError => e
    log("exists? stand-in failed: #{e.class}") if log_it
  end
end
FanDex.ensure_exists

# Ruby 3.2 also removed the Fixnum and Bignum constants (both are plain Integer since 2.4). Solar Eclipse's copy of
# Luka's Scripting Utilities asks `is_a?(Fixnum)` in its Color.new override; same answer old Ruby gave.
begin
  ::Object.const_set(:Fixnum, ::Integer) unless ::Object.const_defined?(:Fixnum, false)
  ::Object.const_set(:Bignum, ::Integer) unless ::Object.const_defined?(:Bignum, false)
rescue StandardError, ScriptError => e
  FanDex.log("Fixnum stand-in failed: #{e.class}") rescue nil
end

# File names made on Windows: games written there can use backslashes
# ("Graphics\\Battlers\\x.png") and any letter case, which Windows doesn't
# mind but Android does. The engine's file index normally sorts this out, but
# FanDex turns the index off for games with huge sprite folders (Infinite
# Fusion) so they start quickly. Then a file that isn't found as written is
# looked up again with forward slashes and without minding case, one folder at
# a time; each folder is listed once and remembered.
module FanDex
  module Paths
    @dirs = {}
    @memo = {}
    # Folders never scanned to match letter case: reading a huge folder takes
    # seconds in this engine. Infinite Fusion's sprite folders are known; any
    # other folder that turns out slow to read is added while playing.
    @skip = ["graphics/custombattlers", "graphics/battlers/custombattlers", "graphics/battlers/spritesheets",
             "graphics/battlers/special", "graphics/battlers/spritesheets_base", "graphics/battlers/spritesheets_custom"]

    def self.skipped?(p)
      d = p.downcase
      @skip.any? { |k| d == k || d.start_with?(k + "/") }
    end

    def self.raw_exist?(p)
      ::File.respond_to?(:fandex_raw_exist?) ? ::File.fandex_raw_exist?(p) : ::File.exist?(p)
    rescue StandardError
      false
    end

    # A folder's names, to match them whatever their letter case. Huge folders
    # (Infinite Fusion's tens of thousands of sprites) take seconds to read,
    # so those are not matched: their files have to be named exactly.
    # In the app, folder contents come from a list the app writes at start
    # (fandex-companion/.names): reading folders from inside the engine is slow.
    def self.index
      return @index if @index
      return nil if @loading
      now = Time.now
      return nil if @index_try && now - @index_try < 2
      @index_try = now
      @loading = true
      text = FanDex.shared_read("fandex-companion/.names", true)
      return nil unless text
      h = {}
      text.force_encoding("UTF-8").each_line do |l|
        l = l.chomp
        d, rest = l.split("\t", 2)
        h[d.downcase] = rest || "" if d
      end
      FanDex.log("File name list from the app: #{h.size} folders")
      @index = h
    rescue StandardError
      nil
    ensure
      @loading = false
    end

    def self.listing(dir)
      if PLATFORM == "android"
        return @dirs[dir] if @dirs.key?(dir)
        t0 = Time.now
        idx = index
        return nil unless idx
        rel = dir.sub(%r{\A/Game(/|\z)}, "")
        return @dirs[dir] = nil if rel.start_with?("/")
        rest = idx[rel.empty? ? "." : rel.downcase]
        h = nil
        if rest
          h = {}
          rest.split("\t").each { |e| h[e.downcase] ||= e }
        end
        took = Time.now - t0
        FanDex::Prof.add("file name lists", took) if defined?(FanDex::Prof)
        FanDex.log(format("File names of %s: %d, took %.1f s", dir[0, 80], h ? h.size : 0, took)) if took > 0.5
        return @dirs[dir] = h
      end
      @dirs.fetch(dir) do
        t0 = Time.now
        h = {}
        begin
          n = 0
          ::Dir.each_child(dir.empty? ? "." : dir) do |e|
            n += 1
            if n > 4000
              h = nil
              break
            end
            h[e.downcase] ||= e
          end
        rescue StandardError
          h = nil
        end
        took = Time.now - t0
        FanDex::Prof.add("folder scans", took) if defined?(FanDex::Prof)
        if took > 0.25
          # Too slow to read: leave this folder (and the folder it's in, if it
          # is one of many such folders) alone from now on.
          parts = dir.downcase.split("/").reject(&:empty?)
          @skip << parts.join("/")
          @skip << parts[0..-2].join("/") if parts.size >= 3
          FanDex.log(format("Folder %s took %.1f s to read; its file names are now used as given", dir[0, 80], took))
        end
        @dirs[dir] = h
      end
    end

    def self.fix(path)
      return path unless path.is_a?(String) && !path.empty?
      p = path.include?("\\") ? path.tr("\\", "/").squeeze("/") : path
      return p if raw_exist?(p)
      hit = @memo[p]
      return hit || p unless hit.nil? && !@memo.key?(p)
      found = resolve(p)
      # Before the app's file name list is ready, don't remember a miss.
      return p if found.nil? && PLATFORM == "android" && @index.nil?
      @memo.clear if @memo.size > 20000
      @memo[p] = found
      found || p
    rescue StandardError
      path
    end

    def self.resolve(p)
      return nil if skipped?(p)
      abs = p.start_with?("/")
      parts = p.split("/").reject(&:empty?)
      return nil if parts.empty?
      dir = abs ? "/" : ""
      parts.each do |part|
        return nil if !dir.empty? && skipped?(dir.chomp("/"))
        list = listing(dir.empty? ? "" : dir.chomp("/"))
        return nil unless list
        real = list[part.downcase]
        return nil unless real
        dir = dir.empty? ? real : (dir.end_with?("/") ? dir + real : "#{dir}/#{real}")
      end
      dir
    end

    # A few pictures a game asked for but that aren't there, for the report.
    def self.note_missing(p)
      @missing ||= 0
      return if @missing >= 12
      @missing += 1
      FanDex.log("Picture not found: #{p.to_s[0, 120]}")
      # Where the game asked for it (old games can build odd names when run
      # on modern Ruby), for the report.
      where = (caller(2) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") }[0, 4]
      FanDex.log("  asked by: #{where.join(' < ')[0, 400]}") unless where.empty?
      if p.to_s =~ /tilesets/i && !@tiles_noted
        @tiles_noted = true
        begin
          gm = $game_map
          raw = (gm.instance_variable_get(:@map) rescue nil)
          tid = (raw.tileset_id rescue nil)
          ts = (tid && $data_tilesets ? $data_tilesets[tid] : nil) rescue nil
          FanDex.log("  map #{(gm.map_id rescue '?')}: saved tileset #{(gm.tileset_name rescue nil).inspect}, game data tileset #{tid.inspect} #{(ts ? ts.tileset_name : nil).inspect}")
          names = (::Dir.children("Graphics/Tilesets") rescue [])
          odd = names.reject(&:ascii_only?)
          FanDex.log("  Tilesets folder: #{names.size} files, #{odd.size} with accents: #{odd[0, 6].map(&:inspect).join(', ')}")
          FanDex.log("  Tilesets sample: #{names.sort[0, 12].join(', ')[0, 300]}")
          root = (::Dir.children(".") rescue []).sort
          FanDex.log("  game folder: #{root.join(', ')[0, 400]}")
          deep = (caller(2) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") }[0, 12]
          FanDex.log("  full chain: #{deep.join(' < ')[0, 900]}")
        rescue StandardError => e
          FanDex.log("  tileset note failed: #{e.class}")
        end
      end
    end

    def self.install
      return if @installed
      @installed = true
      # From here on every layer below keeps the method it replaces as an object
      # (FanDex.origin_method) and calls it directly, never through a made-up name, so the
      # layers cannot loop with each other or with a plugin's layers (the fandex_raw_* names
      # are only the plain engine checks for code that must skip the lookup).
      class << ::File
        FanDex.keep_as(self, :fandex_raw_exist?, :exist?)
        FanDex.keep_as(self, :fandex_raw_file?, :file?)
        kept_exist = FanDex.origin_method(self, :exist?)
        kept_file = FanDex.origin_method(self, :file?)
        define_method(:exist?) { |p| kept_exist.bind_call(self, FanDex::Paths.fix(p)) }
        define_method(:file?) { |p| kept_file.bind_call(self, FanDex::Paths.fix(p)) }
      end
      # Opening and reading files use the same lookup, so a file the game was
      # told exists can also be opened.
      class << ::File
        %w[read binread readlines size size? foreach].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) { |p, *a, **k, &b| kept.bind_call(self, p.is_a?(String) ? FanDex::Paths.fix(p) : p, *a, **k, &b) }
        end
      end
      ::File.class_eval do
        kept = FanDex.origin_method(self, :initialize)
        define_method(:initialize) do |p, *a, **k, &b|
          kept.bind_call(self, p.is_a?(String) ? FanDex::Paths.fix(p) : p, *a, **k, &b)
        end
      end
      class << ::FileTest
        FanDex.keep_as(self, :fandex_raw_exist?, :exist?)
        FanDex.keep_as(self, :fandex_raw_file?, :file?)
        kept_exist = FanDex.origin_method(self, :exist?)
        kept_file = FanDex.origin_method(self, :file?)
        define_method(:exist?) { |p| kept_exist.bind_call(self, FanDex::Paths.fix(p)) }
        define_method(:file?) { |p| kept_file.bind_call(self, FanDex::Paths.fix(p)) }
      end
      ::Bitmap.class_eval do
        kept_init = FanDex.origin_method(self, :initialize)
        define_method(:initialize) do |*a|
          if a.size == 1 && a[0].is_a?(String)
            q = FanDex::Paths.fix(a[0])
            unless FanDex::Paths.raw_exist?(q)
              %w[.png .bmp .jpg .jpeg .gif].each do |ext|
                r = FanDex::Paths.fix(q + ext)
                if FanDex::Paths.raw_exist?(r)
                  q = r
                  break
                end
              end
            end
            found = FanDex::Paths.raw_exist?(q)
            FanDex::Paths.note_missing(a[0]) unless found
            # A game made for typing names on a keyboard may not ship the letter
            # grid's panels (Xenoverse): the letters are drawn on this picture, so
            # an empty stand-in hid them all. Give a plain light panel.
            if !found && a[0] =~ /overlay_tab_\d+(\.png)?\z/i
              kept_init.bind_call(self, 468, 210)
              fill_rect(0, 0, 468, 210, ::Color.new(72, 80, 96))
              fill_rect(2, 2, 464, 206, ::Color.new(240, 244, 248))
              next self
            end
            a = [q]
            if found
              st = FanDex::PicMemo.stamp(q)
              next self if st && FanDex::PicMemo.copy_into(self, q, st)
              kept_init.bind_call(self, q)
              FanDex::PicMemo.keep(self, q, st) if st
              FanDex::PicMemo.note_load(self, q)
              next self
            end
          end
          kept_init.bind_call(self, *a)
        end
        private :initialize
      end
      FanDex.log("Windows-style file names are looked up on Android")
    rescue StandardError => e
      FanDex.log("File name lookup skipped: #{e.class}")
    end
  end
end
# Pictures kept in memory (Gadir Deluxe, #159): many games throw away a map's
# tileset, autotiles and character pictures when the player walks to another
# map, then read and unpack the same files again, a 0.1-0.2 s pause at every
# door. A copy of each picture file loaded is kept (up to a set amount of
# memory, oldest dropped first), and a picture asked for again is copied from
# it, which is much quicker than reading the file. The game always gets its
# own copy, and a file changed on disk is read again.
module FanDex
  module PicMemo
    LIMIT = 32 * 1024 * 1024 # all kept pictures together, in bytes
    BIG = 12 * 1024 * 1024   # a single picture bigger than this isn't kept
    @list = {} # key => [kept copy, file stamp, bytes]; oldest first
    @bytes = 0
    @off = false
    @hits = 0
    # The native-Ruby test engine has not been checked with kept copies
    # (Unbreakable Ties portraits showed as empty frames there): load every
    # picture from its file instead.
    if defined?(::System) && ::System.respond_to?(:__vfs_read)
      @off = true
      FanDex.log("Pictures: kept copies not used in this engine") rescue nil
    end

    # A few lines in the log about pictures that are not plain .png files, so a
    # report shows what a game's portraits are made of.
    def self.note_load(bm, path)
      @noted ||= 0
      return if @noted >= 12 || path.to_s =~ /\.png\z/i
      @noted += 1
      an = bm.respond_to?(:animated?) ? bm.animated? : "n/a"
      FanDex.log("Picture file: #{path.to_s[-48, 48] || path} #{bm.width}x#{bm.height} animated=#{an}")
    rescue StandardError
      nil
    end

    def self.stamp(path)
      return nil if @off
      s = ::File.stat(path)
      [s.mtime.to_i, s.size]
    rescue StandardError
      nil
    end

    def self.copy_into(bm, path, st)
      key = [bm.class, path]
      x = @list.delete(key)
      return false unless x
      if x[1] != st || (x[0].disposed? rescue true)
        drop(x)
        return false
      end
      bm.send(:initialize_copy, x[0])
      (bm.font = ::Font.new) rescue nil # today's default font, as a fresh load gets
      @list[key] = x
      @hits += 1
      FanDex.log("Pictures: reusing kept copies (quicker map changes)") if @hits == 1
      true
    rescue StandardError => e
      drop(x) if x
      off(e)
      false
    end

    def self.keep(bm, path, st)
      return if @off
      return if (bm.disposed? rescue true)
      return if (bm.respond_to?(:animated?) && bm.animated?) || (bm.respond_to?(:hires) && bm.hires)
      bytes = bm.width * bm.height * 4
      return if bytes > BIG
      kept = bm.class.allocate
      kept.send(:initialize_copy, bm)
      key = [bm.class, path]
      old = @list.delete(key)
      drop(old) if old
      @list[key] = [kept, st, bytes]
      @bytes += bytes
      while @bytes > LIMIT && !@list.empty?
        k = @list.keys.first
        drop(@list.delete(k))
      end
    rescue StandardError => e
      off(e)
    end

    def self.drop(e)
      @bytes -= e[2]
      (e[0].dispose unless e[0].disposed?) rescue nil
    end

    def self.off(e)
      return if @off
      @off = true
      @list.each_value { |x| drop(x) }
      @list = {}
      FanDex.log("Pictures: keeping copies switched off (#{e.class})")
    end
  end
end

# Only in the app: the web player's engine already finds files in any case.
FanDex::Paths.install if "%FANDEX_PLATFORM%" == "android"

# Saving over a file that came with the game, in a folder (for example
# Data/Scripts/DownloadedSettings.rb, which Infinite Fusion rewrites after
# checking for news): the engine keeps the game's own files untouched and saves
# the new copy in the game's save folder, but it forgets to make the folder
# there first, so the save fails with "Permission denied". Make it first.
module FanDex
  module WriteDirs
    def self.writing?(a, k)
      m = k[:mode] || a[0]
      return m.match?(/[wa+]/) if m.is_a?(String)
      return (m & (::File::WRONLY | ::File::RDWR | ::File::CREAT)) != 0 if m.is_a?(Integer)
      false
    rescue StandardError
      false
    end

    def self.prepare(p)
      return unless p.is_a?(String)
      d = ::File.dirname(p.tr("\\", "/"))
      return if d == "." || d == "/" || d.empty?
      @done ||= {}
      return if @done[d]
      @done[d] = true
      parts = d.split("/")
      path = d.start_with?("/") ? "" : nil
      parts.each do |part|
        next if part.empty?
        path = path.nil? ? part : "#{path}/#{part}"
        next if %w[/Game /Save /System /Dist].include?(path)
        begin
          ::Dir.mkdir(path)
        rescue StandardError
          nil
        end
      end
    rescue StandardError
      nil
    end

    def self.install
      return if @installed
      @installed = true
      ::File.class_eval do
        kept = FanDex.origin_method(self, :initialize)
        define_method(:initialize) do |p, *a, **k, &b|
          FanDex::WriteDirs.prepare(p) if FanDex::WriteDirs.writing?(a, k)
          kept.bind_call(self, p, *a, **k, &b)
        end
      end
      class << ::File
        %w[write binwrite].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) do |p, *a, **k, &b|
            FanDex::WriteDirs.prepare(p)
            kept.bind_call(self, p, *a, **k, &b)
          end
        end
      end
    rescue StandardError
      nil
    end
  end
end
FanDex::WriteDirs.install

# --- new engine only: relative-path writes land in the save folder, like the old engine ---
module FanDex
  module Overlay
    SKIP = /\Afandex-companion(\/|\z)/i
    def self.base
      @base ||= ::System.data_directory.to_s.sub(%r{/+\z}, "")
    end

    # "Data/x.dat", ".\\Save.rxdata" => "Data/x.dat", "Save.rxdata"; nil = leave the path alone
    def self.rel(p)
      s = p.respond_to?(:to_path) ? p.to_path : p
      return nil unless s.is_a?(String)
      s = s.tr("\\", "/")
      return nil if s.empty? || s.start_with?("/") || s.start_with?("~")
      parts = []
      s.split("/").each do |x|
        next if x.empty? || x == "."
        if x == ".."
          return nil if parts.empty?
          parts.pop
        else
          parts << x
        end
      end
      return nil if parts.empty?
      r = parts.join("/")
      r =~ SKIP ? nil : r
    rescue StandardError
      nil
    end

    def self.mkdirs(dir)
      return if ::File.directory?(dir)
      mkdirs(::File.dirname(dir))
      (::Dir.mkdir(dir) rescue nil)
    end

    # Where a file is read from: the save-folder copy if there is one, else as given.
    def self.read(p)
      r = rel(p) or return p
      full = "#{base}/#{r}"
      ::File.exist?(full) ? full : p
    end

    # Where a file is written: always the save folder. Appending or updating a file that only
    # exists in the game folder starts from a copy of it.
    def self.write(p, keep = false)
      r = rel(p) or return p
      full = "#{base}/#{r}"
      mkdirs(::File.dirname(full))
      if keep && !::File.exist?(full) && ::File.file?(r)
        (::IO.copy_stream(r, full) rescue nil)
      end
      full
    end

    def self.keeps?(a, k)
      m = k[:mode] || a[0]
      return !m.start_with?("w") if m.is_a?(String)
      return (m & ::File::TRUNC) == 0 if m.is_a?(Integer)
      true
    end

    # Each method here keeps the one it replaces as an object and calls it directly. (The
    # old version renamed the original instead, because a prepended module made the timers
    # below and the games' own aliasing call each other forever; calling a kept method has
    # no names to copy, so there is nothing for them to loop on.)
    def self.install
      return if @installed
      @installed = true
      ::File.class_eval do
        kept = FanDex.origin_method(self, :initialize)
        define_method(:initialize) do |p, *a, **k, &b|
          p = FanDex::WriteDirs.writing?(a, k) ? FanDex::Overlay.write(p, FanDex::Overlay.keeps?(a, k)) : FanDex::Overlay.read(p)
          kept.bind_call(self, p, *a, **k, &b)
        end
      end
      class << ::File
        %w[exist? file? read binread readlines foreach size size? mtime atime ctime zero? readable? writable?].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) { |p, *a, **k, &b| kept.bind_call(self, FanDex::Overlay.read(p), *a, **k, &b) }
        end
        %w[write binwrite].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) { |p, *a, **k, &b| kept.bind_call(self, FanDex::Overlay.write(p), *a, **k, &b) }
        end
        %w[delete unlink].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) do |*ps|
            ps.each do |p|
              r = FanDex::Overlay.rel(p)
              full = r && "#{FanDex::Overlay.base}/#{r}"
              if full && ::File.exist?(full) then kept.bind_call(self, full)   # the game's own copy shows again afterwards, as in the old engine
              else kept.bind_call(self, p) end
            end
            ps.size
          end
        end
        if method_defined?(:rename)
          kept = FanDex.origin_method(self, :rename)
          define_method(:rename) { |a, b| kept.bind_call(self, FanDex::Overlay.read(a), FanDex::Overlay.write(b)) }
        end
      end
    rescue StandardError => e
      FanDex.log("Save-folder redirect failed: #{e.class}") rescue nil
    end
  end
end
FanDex::Overlay.install if defined?(::System) && ::System.respond_to?(:__vfs_read) && ::System.respond_to?(:data_directory)

# CFG (mkxp-z's window onto the game's mkxp.json settings): this engine
# defines the module but not CFG[...], so older Essentials games that read
# it (Pokémon Infinity, for one) stopped with "undefined method `[]' for
# module CFG". Answer from mkxp.json, or nothing.
if defined?(::CFG) && !::CFG.respond_to?(:[])
  module ::CFG
    def self.fandex_settings
      @settings ||= begin
        text = ((::File.file?("mkxp.json") ? ::File.binread("mkxp.json") : nil)&.force_encoding("UTF-8")&.scrub("?") rescue nil)
        h = nil
        if text
          text = text.gsub(%r{/\*.*?\*/}m, "").lines.map { |l| l.sub(%r{(^|[^:"])//.*$}, "\\1") }.join
          text = text.gsub(/,\s*([}\]])/, "\\1")
          h = (FanDex::MiniJSON.parse(text) rescue nil) if defined?(FanDex::MiniJSON)
        end
        h.is_a?(Hash) ? h : {}
      rescue StandardError
        {}
      end
    end

    def self.[](key)
      fandex_settings[key.to_s]
    end

    def self.[]=(key, value)
      fandex_settings[key.to_s] = value
    end

    def self.to_hash
      fandex_settings.dup
    end
  end
end

# Where a long pause goes, for the report: time spent loading pictures and
# data files is added up between frames and named when a frame is slow.
module FanDex
  module Prof
    @acc = {}

    def self.add(name, t)
      a = (@acc[name] ||= [0, 0.0])
      a[0] += 1
      a[1] += t
    end

    def self.take
      r = @acc
      @acc = {}
      r
    end

    # take, when the answer isn't wanted: starts a new empty list only if the
    # old one has anything in it (most frames note nothing).
    def self.clear
      @acc = {} unless @acc.empty?
      nil
    end

    def self.install
      return if @installed
      @installed = true
      # Slow frames with "nothing noted": time the other heavy picture work
      # too, and count pixel-by-pixel work (each call is cheap; millions aren't).
      ::Bitmap.class_eval do
        %w[blt stretch_blt hue_change draw_text blur radial_blur].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          label = { "blt" => "picture copying", "stretch_blt" => "picture copying", "draw_text" => "text drawing" }[m] || "picture effects"
          is_text = (m == "draw_text")
          define_method(m) do |*a, &b|
            t = Time.now
            begin
              kept.bind_call(self, *a, &b)
            ensure
              FanDex::Prof.add(label, Time.now - t)
              FanDex.note_text_caller if is_text
            end
          end
        end
        %w[get_pixel set_pixel].each do |m|
          next unless method_defined?(m)
          kept = FanDex.origin_method(self, m)
          define_method(m) do |*a, &b|
            FanDex::Prof.add("pixel by pixel".freeze, 0.0)
            kept.bind_call(self, *a, &b)
          end
        end
      end
      # Checks whether a file is there (games with huge sprite folders do
      # many of these).
      [::File, ::FileTest, ::Dir].each do |mod|
        mod.singleton_class.class_eval do
          %w[exist? file? directory?].each do |m|
            next unless method_defined?(m)
            next if mod == ::Dir && m != "exist?"
            kept = FanDex.origin_method(self, m)
            define_method(m) do |*a, &b|
              t = Time.now
              begin
                kept.bind_call(self, *a, &b)
              ensure
                FanDex::Prof.add("file checks".freeze, Time.now - t)
              end
            end
          end
          %w[entries glob children each_child].each do |m|
            next unless mod == ::Dir && method_defined?(m)
            kept = FanDex.origin_method(self, m)
            define_method(m) do |*a, **k, &b|
              t = Time.now
              begin
                kept.bind_call(self, *a, **k, &b)
              rescue ::Errno::ENOENT
                # The very top folder ("/" or "//") can't be listed in the
                # app. Games that look around their save folder for other
                # games' saves (Rejuvenation's New Game+) then crash; there's
                # nothing there to find, so answer with an empty folder.
                raise unless m != "glob" && a[0].to_s.squeeze("/").sub(%r{/\z}, "").empty?
                m == "each_child" && b ? nil : []
              ensure
                FanDex::Prof.add("folder listing", Time.now - t)
              end
            end
          end
        end
      end
      if defined?(::Audio)
        class << ::Audio
          %w[se_play me_play bgm_play bgs_play].each do |m|
            next unless method_defined?(m)
            kept = FanDex.origin_method(self, m)
            define_method(m) do |*a, &b|
              t = Time.now
              FanDex.note_sound_where
              begin
                kept.bind_call(self, *a, &b)
              ensure
                FanDex::Prof.add("sounds".freeze, Time.now - t)
              end
            end
          end
        end
      end
      ::Bitmap.class_eval do
        kept = FanDex.origin_method(self, :initialize)
        define_method(:initialize) do |*a, &b|
          next kept.bind_call(self, *a, &b) unless a.size == 1 && a[0].is_a?(String)
          t = Time.now
          begin
            kept.bind_call(self, *a, &b)
          ensure
            FanDex::Prof.add("pictures", Time.now - t)
          end
        end
      end
      if respond_to?(:load_data, true) || Kernel.private_method_defined?(:load_data) || Object.private_method_defined?(:load_data)
        ::Kernel.module_eval do
          if private_method_defined?(:load_data) || method_defined?(:load_data)
            kept_load = FanDex.origin_method(self, :load_data)
            define_method(:load_data) do |*a, &b|
              # Battle animations: a big file (3 to 7 s to read) that some
              # games load twice while starting (Unchained). It is only read,
              # so the second load gets the copy already in memory.
              key = a[0].to_s
              if a.size == 1 && key =~ /PkmnAnimations\.(rxdata|rvdata2?|dat)\z/i && FanDex::DATA_MEMO.key?(key)
                FanDex.log("Data: reused #{key} already in memory") if (FanDex::DATA_MEMO[:said] ||= {})[key].nil? && (FanDex::DATA_MEMO[:said][key] = true)
                next FanDex::DATA_MEMO[key]
              end
              FanDex.map_step("reading #{key}") if key.include?("Map")
              t = Time.now
              begin
                r = kept_load.bind_call(self, *a, &b)
                FanDex.map_step("read #{key}") if key.include?("Map")
                # Not a raw read (load_data(name, true) answers with the file's bytes):
                # Unchained does that first, and its battles then got text for animations.
                FanDex::DATA_MEMO[key] = r if a.size == 1 && !r.is_a?(::String) && key =~ /PkmnAnimations\.(rxdata|rvdata2?|dat)\z/i
                r
              ensure
                took = Time.now - t
                FanDex::Prof.add("data files", took)
                if took > 1.0
                  @fandex_slow_data = (@fandex_slow_data || 0) + 1
                  if @fandex_slow_data <= 10
                    who = (caller(1) || []).reject { |l| l.include?("FanDex") || l.include?("fandex") }[0, 3]
                    FanDex.log(format("Slow data file: %s took %.1f s (asked by %s)", a[0].to_s[0, 80], took, who.join(" < ")[0, 300]))
                  end
                end
              end
            end
            private :load_data
          end
        end
      end
      class << ::Marshal
        kept = FanDex.origin_method(self, :load)
        define_method(:load) do |*a, &b|
          # Some games pass a piece of text as the second value (Insurgence
          # 2.0's data loader). Ruby only accepts something it can call there
          # and fails on every file, so leave it out.
          if a.size >= 2 && !a[1].nil? && !a[1].is_a?(Hash) && !a[1].respond_to?(:call)
            unless @fandex_marshal_said
              @fandex_marshal_said = true
              FanDex.log("Data reader: ignored a #{a[1].class} passed where a function is expected")
            end
            a = [a[0]] + a[2..-1]
          end
          t = Time.now
          begin
            begin
              kept.bind_call(self, *a, &b)
            rescue ::NoMethodError => e
              # Still "undefined method call" with a piece of text where a
              # function belongs (Insurgence 2.0 on the Thor): try again with
              # only the data, and note what the game really passed.
              raise unless a.size >= 2 && e.message.to_s.include?("`call'")
              unless @fandex_marshal_retry_said
                @fandex_marshal_retry_said = true
                FanDex.log("Data reader: retried without its extra values (#{a[1..-1].map { |x| x.class }.join(', ')}) after #{e.message[0, 80]}")
              end
              kept.bind_call(self, a[0], &b)
            end
          ensure
            FanDex::Prof.add("saved data", Time.now - t)
          end
        end
      end
    rescue StandardError
      nil
    end
  end
end
FanDex::Prof.install

module FanDex
  # For the first few map changes, time every game method that runs from the
  # map loading until the next frame, and log the slowest (including what they
  # call). Shows which of the game's own scripts make walking between areas pause.
  module MapTrace
    def self.start
      return if @tp || (@runs || 0) >= 0 || !defined?(::TracePoint) # off: done its job (Reborn, Dec 2026)
      @runs = (@runs || 0) + 1
      @stack = []
      @tot = Hash.new(0.0)
      @t0 = Time.now.to_f
      @tp = ::TracePoint.new(:call, :return, :c_call, :c_return) do |tp|
        if tp.event == :call || tp.event == :c_call
          @stack << Time.now.to_f
        else
          s = @stack.pop
          @tot["#{tp.defined_class}##{tp.method_id}"] += Time.now.to_f - s if s
        end
      end
      @tp.enable
    rescue StandardError
      @tp = nil
    end

    def self.stop
      return unless @tp
      @tp.disable
      @tp = nil
      took = Time.now.to_f - @t0
      top = @tot.reject { |k, _| k.include?("FanDex") || k.include?("TracePoint") }.sort_by { |_, v| -v }[0, 30]
      FanDex.log(format("Map change trace (%.2f s, slowed by the trace): ", took) +
                 top.map { |k, v| format("%s %.2f", k.sub(/\A#<Class:(.*)>/, '\\1.'), v) }.join(", ")[0, 2500])
      @tot = nil
    rescue StandardError
      @tp = nil
    end
  end
end

module FanDex
  # Pokemon Insurgence draws some maps with its H-Mode7 effect, which needs a
  # native library that only exists for Windows. Where it can't load, the
  # game stopped at the first map ("H-Mode7 library is not available"). Draw
  # those maps as ordinary flat maps instead.
  def self.hook_hm7
    return unless defined?(::HM7) && defined?(::Game_System) && ::HM7.respond_to?(:available?)
    return if ::HM7.available?
    ::Game_System.class_eval do
      def hm7=(v)
        @hm7 = v && (::HM7.available? rescue false) ? v : false
      end
    end
    log("H-Mode7 effect not available here: those maps are drawn flat")
  rescue StandardError => e
    log("H-Mode7 fallback skipped: #{e.class}")
  end

  # The "Set the Controls Screen" add-on (FL, many games) replaces the buttons with
  # its own key list in Windows numbers: its Down (0x28) is this engine's Enter, so
  # the A button moved the cursor down (Decades). The standard buttons go back to
  # the engine's own (FanDex has its own remapping); actions a game added to the
  # list keep it, read as Windows numbers. The older version that asks Windows for
  # the keys (Input.getstate) is handled by hook_win_getstate.
  def self.hook_set_controls
    return unless defined?(::Input) && ::Input.respond_to?(:buttonToKey) && defined?(::Keys::KEYBOARD_LIST)
    @sc_hooked = true
    return if ::Input.respond_to?(:getstate) || ::Keys::KEYBOARD_LIST["Enter"] != 0x0D
    @vk_game = true
    std = {}
    %i[DOWN LEFT RIGHT UP ACTION BACK USE JUMPUP JUMPDOWN SPECIAL A B C X Y Z L R].each do |n|
      v = (::Input.const_get(n) rescue nil)
      std[v] = true unless v.nil?
    end
    wrap_inplace(::Input.singleton_class, :buttonToKey, tag: :setctl) { |nxt, a, b| std[a[0]] ? nil : nxt.call(*a, &b) }
    log("Controls add-on: standard buttons use the engine's own")
  rescue StandardError => e
    @sc_hooked = true
    log("Controls add-on fix skipped: #{e.class}")
  end

  # Older Essentials games copy their fonts into Windows at the title screen, say
  # "The fonts were successfully installed" and offer to restart. The engine reads
  # the fonts from the game's folder itself, and Yes closes the game (Infinity).
  def self.hook_font_installer
    return unless ::Object.const_defined?(:FontInstaller) && ::FontInstaller.respond_to?(:install)
    @fi_hooked = true
    wrap_inplace(::FontInstaller.singleton_class, :install, tag: :fonts) { |_nxt, _a, _b| nil }
    log("Font installer skipped (the engine loads the game's own fonts)")
  rescue StandardError => e
    @fi_hooked = true
    log("Font installer skip failed: #{e.class}")
  end

  # pbGetFileChar reads the first byte of a file to tell picture types apart.
  # Asked for a folder (an autotile slot with no name, Pokemon Z's first map),
  # modern Ruby opens it and then fails to read ("Is a directory"); the old
  # engine said "no file". Answer nil, as for a missing file.
  def self.hook_file_char
    return unless ::Object.private_method_defined?(:pbGetFileChar) || ::Object.method_defined?(:pbGetFileChar)
    @fc_hooked = true
    wrap_around(::Object, :pbGetFileChar, tag: :filechar) do |nxt, a, b|
      begin
        nxt.call(*a, &b)
      rescue ::SystemCallError, ::IOError
        nil
      end
    end
    log("File type check guarded (folders count as no file)")
  rescue StandardError => e
    @fc_hooked = true
    log("File type guard skipped: #{e.class}")
  end

  # Essentials' title screen asks how long the title song is
  # (getPlayTime, reading the .ogg file's pages). Games written for very old
  # Ruby do this with code modern Ruby can't run (Pokemon Z stopped at its title
  # screen with "undefined method `times' for String"). The length is only used
  # to loop the song, so a failure there answers 0 instead of stopping the game.
  def self.hook_play_time
    return unless ::Object.private_method_defined?(:getPlayTime) || ::Object.method_defined?(:getPlayTime)
    @pt_hooked = true
    wrap_around(::Object, :getPlayTime, tag: :playtime) do |nxt, a, b|
      begin
        nxt.call(*a, &b)
      rescue ::NoMethodError, ::TypeError, ::ArgumentError => e
        FanDex.log("Song length not read (#{e.class}); using 0") unless @fandex_pt_logged
        @fandex_pt_logged = true
        0
      end
    end
    log("Song length reading guarded")
  rescue StandardError => e
    @pt_hooked = true
    log("Song length guard skipped: #{e.class}")
  end

  # Pokemon Z (18 Dec test build): giving the player a first Pokemon stopped on
  # "comparison of String with 6 failed" inside PBExperience.pbGetStartExperience,
  # so one of its two values came in as text where the old engine had a number
  # (Ruby 1.8 string[0] / byte reads give a number, modern Ruby a one-letter text).
  # This writes down once what it was given. If a value is exactly one byte of text,
  # it is turned into the number it stood for and the call is tried once more; any
  # other failure goes on exactly as before.
  EXP_SAID = {}

  def self.hook_exp_diag
    return unless defined?(::PBExperience) && ::PBExperience.respond_to?(:pbGetStartExperience)
    @exp_hooked = true
    wrap_around(::PBExperience.singleton_class, :pbGetStartExperience, tag: :expdiag) do |nxt, a, b|
      begin
        nxt.call(*a, &b)
      rescue ::ArgumentError => e
        raise unless e.message.to_s.start_with?("comparison of String with")
        if !FanDex::EXP_SAID[:diag]
          FanDex::EXP_SAID[:diag] = true
          FanDex.log("Start experience failed (#{e.message}): given " + a.map { |x| "#{x.class}=#{x.inspect[0, 24]}" }.join(", "))
        end
        fixed = a.map { |x| x.is_a?(::String) && x.bytesize == 1 ? x.getbyte(0) : x }
        raise if fixed == a
        FanDex.log("Start experience: one-byte text read as its number") unless FanDex::EXP_SAID[:fix]
        FanDex::EXP_SAID[:fix] = true
        nxt.call(*fixed, &b)
      end
    end
    log("Start experience check ready")
  rescue StandardError => e
    @exp_hooked = true
    log("Start experience check skipped: #{e.class}")
  end

  # Pokemon Insurgence replaces the engine's buttons with its own: it asks
  # Windows (GetAsyncKeyState) which of its keys are down, naming keys the
  # Windows way (Down is 0x28, C is 0x43). Here the answer came back using the
  # engine's own key numbers instead, so each button read the wrong key (A on
  # the controller moved down, Down registered a key item...). Ask the engine
  # for the matching key directly.
  # Logs when the main buttons change between pressed and released (first 120
  # changes), so a report shows what a stuck or doubled button really did.
  def self.note_key_change(k, v)
    return unless [0x0D, 0x1B, 0x20, 0x58, 0x5A, 0x41, 0x53, 0x10].include?(k)
    @kc ||= {}
    @kc_n ||= 0
    return if @kc[k] == v || @kc_n >= 120
    @kc[k] = v
    @kc_n += 1
    log("Key change: 0x#{k.to_s(16)} #{v ? 'down' : 'up'} (frame #{(Graphics.frame_count rescue 0)})")
  rescue StandardError
    nil
  end

  # Insurgence's pause menu: closing it with B must not let the map see the
  # same press and open it again. Clears the stored 'just pressed' state of the
  # B keys when the menu is left with B, and logs open/close for reports.
  def self.hook_menu_close
    return unless defined?(::PokemonMenu_Scene) && ::PokemonMenu_Scene.method_defined?(:pbShowCommands)
    return unless ::Input.instance_variable_defined?(:@triggerstate)
    @mc_hooked = true
    wrap_around(::PokemonMenu_Scene, :pbShowCommands, tag: :menuclose) do |nxt, a, b|
      r = nxt.call(*a, &b)
      if r == -1
        ts = ::Input.instance_variable_get(:@triggerstate)
        [0x58, 0x1B].each { |k| ts[k] = false } if ts
      end
      FanDex.log("Pause menu left with #{r}") if (@fx_n = (@fx_n || 0) + 1) <= 12
      r
    end
    log("Pause menu: B press cleared when the menu closes")
  rescue StandardError => e
    @mc_hooked = true
    log("Pause menu hook skipped: #{e.class}")
  end

  # Message-box faces (Unbreakable Ties' \\f[charizard_000]): the game puts the
  # picture inside a window of its own. The first few times, write how that
  # window's picture area is set up; if its visible area came out empty,
  # give it the whole picture.
  # A battle animation that is not an animation (Unchained on the native
  # engine: the animation list came back as plain text). Say what it is, try
  # reading the list once more from the file, and if that fails play nothing
  # instead of stopping the game.
  def self.hook_animplayer
    return unless defined?(::PBAnimationPlayerX) && defined?(::PBAnimation)
    return if layered?(::PBAnimationPlayerX, :initialize, :anim)
    @ap_hooked = true
    wrap_around(::PBAnimationPlayerX, :initialize, tag: :anim) do |nxt, args, _blk|
      animation, *rest = args
      unless animation.respond_to?(:graphic)
        begin
          data = ($game_temp ? $game_temp.battle_animations_data : nil)
          FanDex.log("Battle animation was a #{animation.class} (#{animation.to_s[0, 20].inspect}); animation list is a #{data.class}#{data.respond_to?(:length) ? ' of ' + data.length.to_s : ''}")
          FanDex::DATA_MEMO.delete("Data/PkmnAnimations.rxdata")
          $game_temp.battle_animations_data = nil if $game_temp
          fresh = (pbLoadBattleAnimations rescue nil)
          FanDex.log("Animation list read again: #{fresh.class}#{fresh.respond_to?(:length) ? ' of ' + fresh.length.to_s : ''}")
        rescue StandardError => e
          FanDex.log("Animation list check failed: #{e.class}")
        end
        animation = ::PBAnimation.new
      end
      nxt.call(animation, *rest)
    end
    log("Battle animation guard ready")
  rescue StandardError => e
    @ap_hooked = true
    log("Battle animation guard skipped: #{e.class}")
  end

  def self.hook_picwin
    return unless defined?(::PictureWindow) && ::PictureWindow.method_defined?(:update)
    return if layered?(::PictureWindow, :update, :pic)
    @pw_hooked = true
    @pw_n = 0
    wrap_around(::PictureWindow, :setBitmap, tag: :pic) do |nxt, args, _blk|
      pathOrBitmap, *a = args
      # Setting the picture it already shows must not throw it away first.
      next nil if pathOrBitmap.is_a?(Bitmap) && pathOrBitmap.equal?(@_iconbitmap) && !pathOrBitmap.disposed?
      if pathOrBitmap.is_a?(String)
        @fx_path = pathOrBitmap
        # In this engine the game's shared picture copy of a face came out
        # empty, while loading the file directly works. Load it directly.
        if defined?(::System) && ::System.respond_to?(:__vfs_read) && (a[0].nil? || a[0] == 0)
          begin
            res = pbResolveBitmap(pathOrBitmap)
            pathOrBitmap = Bitmap.new(res) if res
          rescue StandardError
            nil
          end
        end
      end
      r0 = nxt.call(pathOrBitmap, *a)
      begin
        if (FanDex.instance_variable_get(:@pw_sb) || 0) < 6
          FanDex.instance_variable_set(:@pw_sb, (FanDex.instance_variable_get(:@pw_sb) || 0) + 1)
          ib = @_iconbitmap
          c = (ib.is_a?(Bitmap) && !ib.disposed? ? ib.get_pixel(80, 80) : nil)
          FanDex.log("Face set: passed #{pathOrBitmap.class}, icon #{ib.class}, pixel #{c ? "#{c.red.to_i},#{c.green.to_i},#{c.blue.to_i},#{c.alpha.to_i}" : 'n/a'} from #{FanDex.outside_callers(3).map { |l| l.to_s[-60..-1] || l.to_s }.join(' < ')}")
        end
      rescue StandardError => e
        FanDex.log("Face set check error: #{e.class}")
      end
      r0
    end
    wrap_around(::PictureWindow, :update, tag: :pic) do |nxt, a, b|
      r = nxt.call(*a, &b)
      begin
        sp = (@sprites && @sprites["contents"])
        bm = sp && sp.bitmap
        if bm && !bm.disposed?
          sr = sp.src_rect
          if sr && (sr.width <= 0 || sr.height <= 0) && bm.width > 0
            sr.set(0, 0, bm.width, bm.height)
            FanDex.log("Face picture: empty visible area restored") if (@fx_fix = (@fx_fix || 0) + 1) == 1
          end
          @fx_age = (@fx_age || 0) + 1
          # A face that came out blank is loaded again from its file a moment
          # later (the same file loads fine then).
          if !@fx_healed && @fx_age >= 2 && @fx_age <= 12 && @fx_path && @_iconbitmap.is_a?(Bitmap) && !@_iconbitmap.disposed?
            begin
              if @_iconbitmap.get_pixel(@_iconbitmap.width / 2, @_iconbitmap.height / 2).alpha.to_i == 0
                res = pbResolveBitmap(@fx_path.to_s)
                nb = (res ? Bitmap.new(res) : nil)
                if nb && nb.get_pixel(nb.width / 2, nb.height / 2).alpha.to_i > 0
                  @_iconbitmap = nb
                  self.contents = nb
                  @fx_healed = true
                  FanDex.log("Face picture was blank at age #{@fx_age}: loaded again from its file") if (FanDex.instance_variable_get(:@pw_heal) || 0) < 6
                  FanDex.instance_variable_set(:@pw_heal, (FanDex.instance_variable_get(:@pw_heal) || 0) + 1)
                end
              else
                @fx_healed = true
              end
            rescue StandardError => e
              @fx_healed = true
              FanDex.log("Face picture reload error: #{e.class}")
            end
          end
          if @fx_age == 4 && (FanDex.instance_variable_get(:@pw_dp) || 0) < 3
            FanDex.instance_variable_set(:@pw_dp, (FanDex.instance_variable_get(:@pw_dp) || 0) + 1)
            begin
              px = lambda { |b, x, yy| c = b.get_pixel(x, yy); "#{c.red.to_i},#{c.green.to_i},#{c.blue.to_i},#{c.alpha.to_i}" }
              res = (pbResolveBitmap(@fx_path.to_s) rescue nil)
              size = (res && File.exist?(res) ? File.size(res) : (res ? "missing" : "none"))
              b2 = (res ? Bitmap.new(res) : nil)
              FanDex.log("Face picture file: asked #{@fx_path.inspect} -> #{res.inspect} (#{size} bytes); " \
                         "window bitmap direct pixel #{px.call(bm, 80, 80)} / #{px.call(bm, 20, 20)}; " \
                         "fresh load #{b2 ? "#{b2.width}x#{b2.height} pixel #{px.call(b2, 80, 80)} / #{px.call(b2, 20, 20)}" : 'none'}")
              ib = @_iconbitmap
              ic = (ib.is_a?(Bitmap) && !ib.disposed? ? px.call(ib, 80, 80) : 'n/a')
              FanDex.log("Face picture link: icon #{ib.class} pixel #{ic}; same object as window picture: #{ib.equal?(bm)}; contents same: #{@contents.equal?(bm)}")
              b2.dispose if b2
            rescue StandardError => e
              FanDex.log("Face picture file check error: #{e.class} #{e.message[0, 60]}")
            end
          end
          if @fx_age == 3 && (FanDex.instance_variable_get(:@pw_px) || 0) < 4
            FanDex.instance_variable_set(:@pw_px, (FanDex.instance_variable_get(:@pw_px) || 0) + 1)
            begin
              t = Bitmap.new(3, 1)
              t.blt(0, 0, bm, Rect.new(80, 80, 1, 1))
              t.blt(1, 0, bm, Rect.new(20, 20, 1, 1))
              t.blt(2, 0, bm, Rect.new(140, 100, 1, 1))
              cs = (0..2).map { |i| c = t.get_pixel(i, 0); "#{c.red.to_i},#{c.green.to_i},#{c.blue.to_i},#{c.alpha.to_i}" }
              t.dispose
              FanDex.log("Face picture pixels (centre, top-left, right): #{cs.join(' | ')} bitmap=#{bm.class} disposed=#{bm.disposed?}")
            rescue StandardError => e
              FanDex.log("Face picture pixel check error: #{e.class}")
            end
          end
          if @fx_age == 2 && (FanDex.instance_variable_get(:@pw_re) || 0) < 8
            FanDex.instance_variable_set(:@pw_re, (FanDex.instance_variable_get(:@pw_re) || 0) + 1)
            before = [sp.x, sp.y]
            privRefresh(true)
            sp2 = @sprites["contents"]
            FanDex.log("Face picture redraw: contents at #{before.inspect} -> #{[sp2.x, sp2.y].inspect} (window #{x},#{y})")
            begin
              m = sp2.method(:y=)
              m2 = sp2.method(:y)
              old_y = sp2.y
              sp2.y = 112
              a = sp2.y
              sp2.y = 33
              b = sp2.y
              sp2.y = old_y
              FanDex.log("Sprite y test: wrote 112 read #{a}; wrote 33 read #{b}; y= from #{m.owner} #{m.source_location.inspect}; y from #{m2.owner} #{m2.source_location.inspect}; class #{sp2.class}")
            rescue StandardError => e
              FanDex.log("Sprite y test error: #{e.class} #{e.message[0, 60]}")
            end
          end
          if [1, 6, 40].include?(@fx_age) && (FanDex.instance_variable_get(:@pw_n) || 0) < 14
            FanDex.instance_variable_set(:@pw_n, (FanDex.instance_variable_get(:@pw_n) || 0) + 1)
            parts = @sprites.map do |k, v|
              next nil unless v && !(v.disposed? rescue true)
              "#{k}:#{v.x},#{v.y} z#{v.z} v#{v.visible ? 1 : 0} o#{v.opacity}"
            end.compact.join(" | ")
            FanDex.log("Face picture age #{@fx_age}: window #{width}x#{height} at #{x},#{y} z#{z} open=#{openness} " \
                       "bitmap #{bm.width}x#{bm.height} src=#{sr ? [sr.x, sr.y, sr.width, sr.height].inspect : 'none'} " \
                       "tone=#{(sp.tone.red.to_i rescue '?')},#{(sp.tone.green.to_i rescue '?')},#{(sp.tone.blue.to_i rescue '?')} " \
                       "color_a=#{(sp.color.alpha.to_i rescue '?')} zoom=#{sp.zoom_x},#{sp.zoom_y} blend=#{sp.blend_type} :: #{parts}")
          end
        elsif !@fx_logged_nb
          @fx_logged_nb = true
          FanDex.log("Face picture: window has no picture (contents #{contents.inspect[0, 40]})") if (FanDex.instance_variable_get(:@pw_n) || 0) < 6
        end
      rescue StandardError => e
        FanDex.log("Face picture trace error: #{e.class}") if (@fx_err = (@fx_err || 0) + 1) <= 1
      end
      r
    end
    log("Face picture window watched")
  rescue StandardError => e
    @pw_hooked = true
    log("Face picture hook skipped: #{e.class}")
  end

  # Windows answers "is this key down" at any time. This engine only looks at the
  # buttons in its own Input.update, and some games' key code replaces that without
  # ever calling it, so no button was ever down (Zirconium, stuck on its title).
  # When the engine's update isn't being called, call it once for each frame.
  if defined?(::Input) && ::Input.respond_to?(:update) && !const_defined?(:ENGINE_INPUT_UPDATE, false)
    m = ::Input.method(:update)
    m = m.super_method while m.super_method   # the engine's own, under anything put on top
    ENGINE_INPUT_UPDATE = m.unbind
    wrap_inplace(::Input.singleton_class, :update, tag: :polled) do |nxt, a, blk|
      ::FanDex.instance_variable_set(:@engine_polled, true)
      nxt.call(*a, &blk)
    end
  end

  def self.poll_buttons
    return if @engine_polled || !const_defined?(:ENGINE_INPUT_UPDATE, false)
    f = ::Graphics.frame_count
    return if f == @polled_frame
    @polled_frame = f
    ENGINE_INPUT_UPDATE.bind_call(::Input)
    unless @poll_logged
      @poll_logged = true
      log("Buttons: this game never refreshes them itself, so FanDex does")
    end
  end

  def self.hook_win_getstate
    return unless defined?(::Input) && ::Input.respond_to?(:getstate) && ::Input.respond_to?(:fandex_pressex?)
    loc = (::Input.method(:getstate).source_location rescue nil)
    return unless loc   # still the engine's own, not the game's
    @gs_hooked = true
    class << ::Input
      def getstate(key)
        k = key.to_i
        return false if k <= 2 # mouse buttons
        FanDex.poll_buttons
        v = fandex_pressex?(FanDex.vk_to_scancode(k)) || (k == 0x10 && fandex_pressex?(229)) ? true : false
        # One handheld button presses several keys at once (B = X and Esc, A =
        # Z and Shift, C = C, Enter and Space). The game checks them one after
        # another and stops at the first, so the others looked like a fresh
        # press a moment later (a menu closed the instant it opened). Only the
        # main key of each group counts while it is held.
        main = case k
               when 0x1B then 0x58
               when 0x0D, 0x20 then 0x43
               when 0x10 then 0x5A
               end
        v = false if v && main && (fandex_pressex?(FanDex.vk_to_scancode(main)) ? true : false)
        FanDex.note_key_change(k, v)
        v
      rescue StandardError
        false
      end
    end
    log("Keys: Windows key numbers translated for this game's own key code")
    # It also asks Windows whether the game's window is in front before it
    # believes a key. Here there is only the game (Zirconium got "no" every time).
    ::Object.send(:define_method, :pbSameThread) { |*_a| true } if ::Object.private_method_defined?(:pbSameThread) || ::Object.method_defined?(:pbSameThread)
  rescue StandardError => e
    @gs_hooked = true
    log("Key translation skipped: #{e.class}")
  end

  # Pictures a game's events show on screen (Unbreakable Ties' character
  # portraits): the first few are written to the log with how they are set up,
  # so a report shows why one does not appear.
  def self.hook_pic_trace
    return unless defined?(::Sprite_Picture)
    @pic_hooked = true
    @pic_seen = {}
    wrap_around(::Sprite_Picture, :update, tag: :pictrace) do |nxt, a, b|
      r = nxt.call(*a, &b)
      FanDex.note_pic(self)
      r
    end
  rescue StandardError => e
    @pic_hooked = true
    log("Picture trace skipped: #{e.class}")
  end

  def self.note_pic(outer)
    sp = outer.instance_variable_get(:@sprite)   # the game's picture holds its sprite inside
    return unless sp
    bm = sp.bitmap
    return unless bm
    # A picture whose visible part came out empty (width or height 0) draws
    # nothing; give it the whole picture back.
    empty = false
    begin
      r = sp.src_rect
      if r && bm.width > 0 && bm.height > 0 && (r.width <= 0 || r.height <= 0)
        r.set(0, 0, bm.width, bm.height)
        empty = true
      end
    rescue StandardError
      nil
    end
    key = [outer.instance_variable_get(:@picture_name), bm.object_id]
    return if @pic_seen.size >= 300 || @pic_seen[key]
    @pic_seen[key] = true
    log("Event picture had an empty visible area: restored") if empty
    vp = sp.viewport
    log(format("Event picture: %s bitmap %sx%s%s visible=%s x=%s y=%s z=%s opacity=%s zoom=%s,%s blend=%s viewport=%s pixel=%s class=%s",
               key[0].inspect, (bm.width rescue "?"), (bm.height rescue "?"), ((bm.disposed? rescue false) ? " DISPOSED" : ""),
               sp.visible, sp.x, sp.y, sp.z, sp.opacity, sp.zoom_x, sp.zoom_y, sp.blend_type,
               vp ? "#{vp.rect.x},#{vp.rect.y},#{vp.rect.width},#{vp.rect.height} z#{vp.z} vis#{vp.visible}" : "none",
               "-", sp.class))
  rescue StandardError => e
    log("Picture trace error: #{e.class} #{e.message[0, 60]}") if (@pic_err = (@pic_err || 0) + 1) <= 2
  end

  # Games that read the keyboard the Windows way (Pokemon Insurgence) go
  # through the engine's Windows key emulation. The first times a Windows key
  # reads as pressed, write which one and which engine keys were down, so a
  # report shows a button that presses more than it should.
  def self.hook_key_trace
    return if @kt_hooked
    return unless ::Object.private_method_defined?(:common_keystate) || ::Object.method_defined?(:common_keystate)
    @kt_hooked = true
    wrap_around(::Object, :common_keystate, tag: :keytrace) do |nxt, a, b|
      r = nxt.call(*a, &b)
      FanDex.note_vk(a[0], r) if r == 1
      r
    end
  rescue StandardError => e
    log("Key trace skipped: #{e.class}")
  end

  def self.note_vk(vkey, r)
    @vk_seen ||= {}
    return if @vk_seen.size >= 40 || @vk_seen[vkey]
    @vk_seen[vkey] = true
    down = []
    (::Input.raw_key_states rescue []).each_with_index { |v, i| down << i if v }
    log(format("Windows key read as pressed: 0x%02X (engine keys down: %s)", vkey.to_i, down[0, 12].join(",")))
  rescue StandardError
    nil
  end

  # Classes the game defines later (after this file): time building and
  # clearing a map's scenery, so a pause when walking between maps names it.
  def self.hook_prof_late
    return if @prof_late_done
    return unless defined?(::Spriteset_Map)
    @prof_late_done = true
    hook_hm7
    hook_key_trace
    %w[initialize dispose].each do |m|
      next unless ::Spriteset_Map.private_method_defined?(m) || ::Spriteset_Map.method_defined?(m)
      label = m == "dispose" ? "map scenery clear-up" : "map scenery set-up"
      wrap_around(::Spriteset_Map, m, tag: :late) do |nxt, a, b|
        t = Time.now
        begin
          nxt.call(*a, &b)
        ensure
          FanDex::Prof.add(label, Time.now - t)
        end
      end
    end
    if ::Graphics.respond_to?(:freeze)
      wrap_inplace(::Graphics.singleton_class, :freeze, tag: :proflate) do |nxt, a, b|
        t = Time.now
        begin
          nxt.call(*a, &b)
        ensure
          FanDex::Prof.add("screen freeze", Time.now - t)
        end
      end
    end
  rescue StandardError => e
    log("Map timing not added: #{e.class}")
  end
end

# For the report: which music and jingles play, and how loud, to trace a
# crackling sound back to its file.
if defined?(::Audio)
  class << ::Audio
    # The file's real type (.ogg, .mid, .wav...) tells which decoder plays it.
    def fandex_sound_kind(name)
      @fandex_sound_kinds ||= {}
      key = name.to_s
      return @fandex_sound_kinds[key] if @fandex_sound_kinds.key?(key)
      # Check only this sound's own file names. (Reading the whole folder
      # froze games with huge sound folders for seconds, e.g. Infinite
      # Fusion's cries.)
      ext = File.extname(key).delete(".").downcase
      hit = nil
      hit = ext if !ext.empty? && (::File.file?(key) rescue false)
      hit ||= %w[ogg wav mp3 mid midi wma flac].find { |e| (::File.file?("#{key}.#{e}") rescue false) }
      @fandex_sound_kinds[key] = hit || "?"
    rescue StandardError
      "?"
    end

    %w[bgm_play me_play se_play].each do |m|
      next unless method_defined?(m)
      is_se = (m == 'se_play')
      kind = m == 'me_play' ? 'jingle' : (is_se ? 'sound' : 'music')
      limit = is_se ? 40 : 30
      FanDex.wrap_inplace(self, m, tag: :soundlog) do |nxt, a, b|
        next nxt.call(*a, &b) if a.empty?
        name = a[0]
        n = (@fandex_sound_logs = (@fandex_sound_logs || 0) + 1)
        @fandex_se_logs = (@fandex_se_logs || 0) + 1 if is_se
        if (is_se ? @fandex_se_logs : n) <= limit
          FanDex.log("Sound: #{kind} #{name.to_s.split('/').last.to_s[0, 50]} (#{fandex_sound_kind(name)}) volume #{a[1] || 100} pitch #{a[2] || 100}")
        end
        nxt.call(*a, &b)
      end
    end
  end
end

# Map optimization (like JoiPlay's "Optimize map"): characters far off the
# screen are not moved or redrawn every frame until the player comes near.
# Events that must keep going (autorun and parallel scripts, cutscene moves,
# an event that is running) always update. Can be turned off in the app.
module FanDex
  MAP_OPT = "%FANDEX_MAP_OPT%" != "no"

  module MapOpt
    RANGE_X = 14
    RANGE_Y = 11

    # Called once per frame. The answers below are kept for the rest of the
    # frame: the game asks twice for each character (its update and its
    # picture's update), and the screen position does not change in between.
    def self.tick
      @tick = (@tick || 0) + 1
    end

    def self.far?(ev)
      pl = $game_player
      return false unless pl
      # The cheap distance test first: most events are near, so they stop here.
      dx = ev.x - pl.x
      unless dx > RANGE_X || dx < -RANGE_X
        dy = ev.y - pl.y
        return false unless dy > RANGE_Y || dy < -RANGE_Y
      end
      return false unless ev.is_a?(::Game_Event)
      t = @tick || 0
      return ev.fandex_far_val if ev.fandex_far_tick == t
      ev.fandex_far_tick = t
      # Far from the player is not far from the screen: a cutscene moves the
      # camera to other characters (Unbreakable Ties' conversations), and those
      # must stay visible and moving. Near the camera is never "far".
      # Events that must keep going are read inside the event, in one call.
      ev.fandex_far_val = !near_camera?(ev) && !ev.fandex_busy?
    rescue StandardError
      false
    end

    # The map's own scroll position is in 1/128 of a tile; the screen is
    # Graphics.width / 32 tiles wide. Worked out once per frame.
    def self.near_camera?(ev)
      if @cam_tick != @tick
        gm = $game_map
        @cam_x = gm.display_x / 128.0 + ::Graphics.width / 64.0
        @cam_y = gm.display_y / 128.0 + ::Graphics.height / 64.0
        @cam_tick = @tick
      end
      (ev.x - @cam_x).abs <= RANGE_X && (ev.y - @cam_y).abs <= RANGE_Y
    rescue StandardError
      false
    end

    def self.install
      return if @installed
      return unless defined?(::Game_Event) && ::Game_Event.method_defined?(:update)
      @installed = true
      ::Game_Event.class_eval do
        attr_accessor :fandex_far_tick, :fandex_far_val
        # True when this event must keep updating wherever it is: autorun and
        # parallel scripts, a forced move route, about to start, or running.
        def fandex_busy?
          return true if @trigger.to_i >= 3
          return true if @move_route_forcing || @starting
          int = @interpreter
          (int && int.respond_to?(:running?) && int.running?) ? true : false
        end
      end
      FanDex.wrap_gate(::Game_Event, :update, tag: :mapopt) do |o, _a|
        FanDex::MapOpt.far?(o) ? nil : FanDex::GATE_GO
      end
      if defined?(::Sprite_Character) && ::Sprite_Character.method_defined?(:update)
        FanDex.wrap_gate(::Sprite_Character, :update, tag: :mapopt) do |o, _a|
          ch = o.instance_variable_get(:@character)
          if ch && FanDex::MapOpt.far?(ch)
            o.visible = false
            nil
          else
            FanDex::GATE_GO
          end
        end
      end
      FanDex.log("Map optimization on (far-away characters wait until you come near)")
    rescue StandardError => e
      @installed = true
      FanDex.log("Map optimization skipped: #{e.class}")
    end
  end
end


# mkxp-z's HTTPLite::JSON (parse / stringify). Games use it for their own
# data files too, so it has to really work: use Ruby's json library when
# present, otherwise a small reader/writer here.
module FanDex
  module MiniJSON
    class Reader
      def initialize(s)
        @s = s.to_s
        @i = 0
      end

      def read
        v = value
        ws
        v
      end

      private

      def ws
        @i += 1 while @i < @s.length && " \t\r\n".include?(@s[@i])
      end

      def value
        ws
        c = @s[@i]
        case c
        when "{" then object
        when "[" then array
        when "\"" then string
        when "t" then (@i += 4; true)
        when "f" then (@i += 5; false)
        when "n" then (@i += 4; nil)
        else number
        end
      end

      def object
        @i += 1
        h = {}
        ws
        if @s[@i] == "}"
          @i += 1
          return h
        end
        loop do
          ws
          k = string
          ws
          @i += 1 # :
          h[k] = value
          ws
          c = @s[@i]
          @i += 1
          break if c == "}"
        end
        h
      end

      def array
        @i += 1
        a = []
        ws
        if @s[@i] == "]"
          @i += 1
          return a
        end
        loop do
          a << value
          ws
          c = @s[@i]
          @i += 1
          break if c == "]"
        end
        a
      end

      def string
        @i += 1
        out = +""
        while @i < @s.length
          c = @s[@i]
          if c == "\""
            @i += 1
            break
          elsif c == "\\"
            e = @s[@i + 1]
            @i += 2
            case e
            when "n" then out << "\n"
            when "t" then out << "\t"
            when "r" then out << "\r"
            when "b" then out << "\b"
            when "f" then out << "\f"
            when "u"
              out << [@s[@i, 4].to_i(16)].pack("U")
              @i += 4
            else out << e.to_s
            end
          else
            out << c
            @i += 1
          end
        end
        out
      end

      def number
        st = @i
        @i += 1 while @i < @s.length && "+-0123456789.eE".include?(@s[@i])
        t = @s[st...@i]
        raise ArgumentError, "bad JSON near #{@s[st, 20].inspect}" if t.empty?
        t =~ /[.eE]/ ? t.to_f : t.to_i
      end
    end

    def self.parse(s)
      Reader.new(s).read
    end

    def self.write(o)
      case o
      when Hash then "{" + o.map { |k, v| write(k.to_s) + ":" + write(v) }.join(",") + "}"
      when Array then "[" + o.map { |v| write(v) }.join(",") + "]"
      when String, Symbol
        "\"" + o.to_s.gsub(/["\\\u0000-\u001f]/) { |m| m == "\"" ? "\\\"" : m == "\\" ? "\\\\" : format("\\u%04x", m.ord) } + "\""
      when nil then "null"
      when true, false, Numeric then o.to_s
      else write(o.to_s)
      end
    end
  end

  def self.json_module
    @json_module ||= begin
      require "json"
      ::JSON
    rescue LoadError, StandardError
      nil
    end
  end
end

# The engine's own JSON reader accepts what games write in their settings
# files (// comments, a comma before the closing brace); Ruby's strict reader
# does not. Used only when the strict one fails.
module FanDex
  # Pass 1 drops comments, pass 2 drops a comma that sits right before } or ].
  # Both skip anything inside quotes. Plain loops: games redefine String helpers.
  def self.json_relaxed(s)
    json_drop_commas(json_drop_comments(s.to_s))
  end

  def self.json_drop_comments(src)
    out = +""
    i = 0
    n = src.length
    in_str = false
    while i < n
      c = src[i]
      if in_str
        out << c
        if c == "\\" && i + 1 < n
          out << src[i + 1]
          i += 1
        elsif c == "\""
          in_str = false
        end
        i += 1
      elsif c == "\""
        in_str = true
        out << c
        i += 1
      elsif c == "/" && src[i + 1] == "/"
        i += 1 while i < n && src[i] != "\n"
      elsif c == "/" && src[i + 1] == "*"
        i += 2
        i += 1 while i < n && !(src[i] == "*" && src[i + 1] == "/")
        i += 2
      else
        out << c
        i += 1
      end
    end
    out
  end

  def self.json_drop_commas(src)
    out = +""
    i = 0
    n = src.length
    in_str = false
    while i < n
      c = src[i]
      if in_str
        out << c
        if c == "\\" && i + 1 < n
          out << src[i + 1]
          i += 1
        elsif c == "\""
          in_str = false
        end
        i += 1
      elsif c == "\""
        in_str = true
        out << c
        i += 1
      elsif c == ","
        j = i + 1
        j += 1 while j < n && (src[j] == " " || src[j] == "\t" || src[j] == "\r" || src[j] == "\n")
        out << c unless j < n && (src[j] == "}" || src[j] == "]")
        i += 1
      else
        out << c
        i += 1
      end
    end
    out
  end
end

module HTTPLite; end
unless ::HTTPLite.const_defined?(:JSON, false)
  module HTTPLite
    module JSON
      # Games write "rescue HTTPLite::JSON::ParserError" around reading JSON.
      class ParserError < ::StandardError; end

      def self.parse(s, *_a)
        j = FanDex.json_module
        begin
          j ? j.parse(s) : FanDex::MiniJSON.parse(s)
        rescue ::StandardError
          begin
            t = FanDex.json_relaxed(s)
            j ? j.parse(t) : FanDex::MiniJSON.parse(t)
          rescue ::StandardError => e
            raise ParserError, "Failed to parse JSON: #{e.message}"[0, 300]
          end
        end
      end

      def self.stringify(o, *_a)
        j = FanDex.json_module
        j ? j.generate(o) : FanDex::MiniJSON.write(o)
      end

      class << self
        alias_method :generate, :stringify
        alias_method :dump, :stringify
        alias_method :load, :parse
      end
    end
  end
end

# Some games create a new Win32API object every frame (Pokemon Infinity asks
# for the battery level twice a frame), and the engine notes each unknown call
# in the log: thousands of lines that slow the game and bury the report.
# Note each one a few times only.
if defined?(::System) && ::System.respond_to?(:puts)
  FanDex.wrap_inplace(::System.singleton_class, :puts, tag: :quiet) do |nxt, a, b|
    msg = a.first.to_s
    if msg.start_with?("[Win32API]")
      @fandex_seen ||= Hash.new(0)
      key = msg[0, 60]
      next nil if (@fandex_seen[key] += 1) > 3
    end
    nxt.call(*a, &b)
  end
end

# Games made for newer mkxp-z call MiniFFI (its name for Win32API).
if defined?(::Win32API) && !defined?(::MiniFFI)
  MiniFFI = ::Win32API
end

# Tidy up memory when the player changes maps (as JoiPlay does), so big
# games don't run out of room.
module FanDex
  def self.tidy_memory
    GC.start
  rescue StandardError
    nil
  end
end

# Kernel#caller can end up without its optional arguments here (games call
# caller(1) to show where a message came from). If so, wrap it so both
# caller and caller(n, len) work.
module FanDex
  def self.fix_caller(log_it = false)
    m = ::Object.instance_method(:caller)
    return unless m.arity == 0
    owner = m.owner
    priv = owner.private_method_defined?(:caller)
    owner.send(:define_method, :caller) do |*a|
      if a.empty?
        m.bind(self).call
      else
        start = a[0].is_a?(Range) ? a[0].first.to_i + 1 : a[0].to_i + 1
        locs = a[1] ? caller_locations(start, a[1]) : caller_locations(start)
        (locs || []).map(&:to_s)
      end
    end
    owner.send(:private, :caller) if priv
    log("Fixed caller(n) (#{owner})") if log_it
  rescue StandardError => e
    log("caller fix failed: #{e.class}") if log_it
  end
end
FanDex.fix_caller(true)

# The engine ships Ruby without RubyGems. Games from the Reborn team (Reborn,
# Rejuvenation, Desolation) call `gem` for their bundled libraries, which loads
# rubygems and stops the game. Their libraries are plain Ruby files in the game
# folder, so marking RubyGems as already loaded and making `gem` a no-op lets
# them start. Games that don't call `gem` are unaffected.
begin
  unless defined?(::Gem::Specification)
    module ::Gem
      class LoadError < ::LoadError; end unless const_defined?(:LoadError, false)
      class MissingSpecError < LoadError; end unless const_defined?(:MissingSpecError, false)
      def self.try_activate(*) false end
      def self.loaded_specs; {} end
    end
    $LOAD_PATH.each do |dir|
      f = File.join(dir.to_s, "rubygems.rb")
      $LOADED_FEATURES << f if !$LOADED_FEATURES.include?(f) && (File.exist?(f) rescue false)
    end
    module ::Kernel
      private
      def gem(*) true end unless private_method_defined?(:gem) || method_defined?(:gem)
    end
    FanDex.log("RubyGems stand-in ready (gem is a no-op)")
  end
rescue StandardError, ScriptError => e
  FanDex.log("RubyGems stand-in failed: #{e.class}")
end

# Reborn's own engine adds System.file_exist? (it checks a file is there).
# This engine doesn't have it, so Reborn stopped while building its Pokédex
# cache and then showed a black screen. Answer it the same way the game's
# other file checks are answered here (with the right upper/lower case).
if defined?(::System)
  begin
    unless ::System.respond_to?(:file_exist?)
      ::System.define_singleton_method(:file_exist?) do |path|
        begin
          # Like Reborn's engine, also look in the "patch" folder its
          # updates go to.
          [path.to_s, "patch/#{path}"].any? do |p|
            p = FanDex::Paths.fix(p) if defined?(FanDex::Paths)
            ::File.exist?(p)
          end
        rescue StandardError
          false
        end
      end
      FanDex.log("System.file_exist? added for this game")
    end
  rescue StandardError, ScriptError => e
    FanDex.log("System.file_exist? stand-in failed: #{e.class}")
  end
end

# Reborn's own engine has TilemapUtils.updateAutoTiles, which it calls every
# frame on the map to move animated tiles like water. This engine's map
# drawing animates them by itself, so here it does nothing. Without it Reborn
# showed a black screen once a new game started.
unless defined?(::TilemapUtils)
  module ::TilemapUtils
    def self.updateAutoTiles(*) nil end
  end
end

# Reborn's own engine can also play a sound from a set point or position
# (Audio.se_play_position and friends). Here they play the sound normally,
# which is what you'd hear in nearly every case, instead of stopping the game.
if defined?(::Audio)
  begin
    %w[se bgm bgs me].each do |kind|
      name = :"#{kind}_play_position"
      base = :"#{kind}_play"
      next if ::Audio.respond_to?(name) || !::Audio.respond_to?(base)
      ::Audio.define_singleton_method(name) do |file, volume = 100, pitch = 100, *_rest|
        begin
          ::Audio.send(base, file, volume || 100, pitch || 100)
        rescue StandardError
          nil
        end
      end
    end
    FanDex.log("Sound-from-position calls added for this game") if ::Audio.respond_to?(:se_play_position)
  rescue StandardError, ScriptError => e
    FanDex.log("Sound-from-position stand-in failed: #{e.class}")
  end
end

# Discord "Playing ..." status libraries are Windows/PC add-ons the engine
# can't load (Reborn's Online/DiscordRichPresence stopped the game with
# "dlopen not implemented - discord.so"). When an optional Discord script asks
# for one, hand it a do-nothing stand-in so the game starts; the status simply
# doesn't show. Errors later on in those scripts are already skipped (Fix 7).
module FanDex
  class NullThing
    def method_missing(*) self end
    def respond_to_missing?(*) true end
    def to_s; "" end
    def inspect; "#<FanDex stand-in>" end
  end
  NULL_THING = NullThing.new

  def self.optional_native?(name, err)
    n = name.to_s.downcase
    native = n.end_with?(".so", ".dll", ".bundle") || err.message.to_s.index("dlopen") || err.message.to_s.index(".so")
    return false unless native
    return true if n =~ OPTIONAL_SCRIPT
    bt = ::Kernel.caller(0, 8) || []
    i = 0
    while i < bt.length
      line = bt[i].to_s.downcase
      return true if line.index("discord") || line.index("richpresence") || line.index("rich presence")
      i += 1
    end
    false
  rescue StandardError
    false
  end

  def self.null_module
    m = ::Module.new
    def m.method_missing(*) ::FanDex::NULL_THING end
    def m.respond_to_missing?(*) true end
    def m.const_missing(n)
      c = ::Class.new(::FanDex::NullThing)
      def c.new(*) ::FanDex::NULL_THING end
      def c.method_missing(*) ::FanDex::NULL_THING end
      def c.respond_to_missing?(*) true end
      const_set(n, c)
    end
    m
  end

  def self.stub_optional(name)
    ::Object.const_set(:Discord, null_module) unless ::Object.const_defined?(:Discord, false)
    ::Object.const_set(:DiscordRPC, null_module) unless ::Object.const_defined?(:DiscordRPC, false)
    unless @optional_stub_logged
      @optional_stub_logged = true
      log("Discord status add-on can't run here (#{File.basename(name.to_s)}), skipped")
    end
  rescue StandardError => e
    log("Discord stand-in failed: #{e.class}") rescue nil
  end
end

# Games from the Reborn team compare version numbers with RubyGems'
# Gem::Version (Rejuvenation does it to find its save folder and when
# loading). The engine has no RubyGems, so give them a small Gem::Version that
# compares versions the same way ("14.1.0-alpha.0" is older than "14.1.0").
begin
  module ::Gem
    unless const_defined?(:Version, false)
      class Version
        include ::Comparable
        def self.correct?(v) v.to_s =~ /\A\s*[0-9]+(?:[-.][0-9a-zA-Z]+)*\s*\z/ ? true : false end
        def self.create(v) v.is_a?(Version) ? v : new(v) end
        def initialize(v) @version = v.to_s.strip.empty? ? "0" : v.to_s.strip end
        def version; @version end
        alias to_s version
        def segments
          @segments ||= @version.gsub("-", ".pre.").scan(/[0-9]+|[a-zA-Z]+/).map { |x| x =~ /\A\d+\z/ ? x.to_i : x }
        end
        def prerelease?; segments.any? { |x| x.is_a?(String) } end
        def release
          return self unless prerelease?
          Version.new(segments.take_while { |x| x.is_a?(Integer) }.join("."))
        end
        def <=>(other)
          other = Version.new(other) unless other.is_a?(Version)
          a = segments.dup; b = other.segments.dup
          a.pop while a.size > 1 && a.last == 0
          b.pop while b.size > 1 && b.last == 0
          n = [a.size, b.size].max
          n.times do |i|
            x = a[i]; y = b[i]
            x = 0 if x.nil? && y.is_a?(Integer)
            y = 0 if y.nil? && x.is_a?(Integer)
            next if x == y
            return 1 if x.nil?   # "1.0" is newer than "1.0.alpha"
            return -1 if y.nil?
            return -1 if x.is_a?(String) && y.is_a?(Integer)
            return 1 if x.is_a?(Integer) && y.is_a?(String)
            return x <=> y
          end
          0
        end
        def hash; segments.hash end
        def eql?(o) o.is_a?(Version) && (self <=> o) == 0 end
      end
    end
  end
rescue StandardError, ScriptError => e
  FanDex.log("Gem::Version stand-in failed: #{e.class}") rescue nil
end

# Rejuvenation checks whether music can fade in by calling Audio.bgm_play
# with extra settings (fade in, track). This engine takes fewer settings and
# stopped the game's sound script with "wrong number of arguments". Accept
# them and pass on the ones the engine understands.
if defined?(::Audio) && ::Audio.respond_to?(:bgm_play)
  begin
    FanDex.wrap_inplace(::Audio.singleton_class, :bgm_play, tag: :extras) do |nxt, a, b|
      next nxt.call(*a, &b) if a.empty?
      file = a[0]
      volume = a.size > 1 ? a[1] : 100
      pitch = a.size > 2 ? a[2] : 100
      pos = a.size > 3 ? a[3] : 0
      track = (a[4..-1] || []).reverse.find { |x| x.is_a?(Integer) }
      if track.nil? then nxt.call(file, volume, pitch, pos, &b)
      else nxt.call(file, volume, pitch, pos, track, &b)
      end
    end
  rescue StandardError, ScriptError => e
    FanDex.log("Music settings stand-in failed: #{e.class}") rescue nil
  end
end

# The engine has no secure-internet (openssl) library. Games with a built-in
# online update check (Reborn's "Updater") ask for it and the game stopped
# with "cannot load such file -- openssl.so". Make that request fail the way
# "no internet" does, which those update checks already handle, so the game
# just carries on without checking for updates.
begin
  req_layer = FanDex.wrap_inplace(::Kernel, :require, tag: :openssl) do |nxt, a, b|
    name = a[0]
    begin
      nxt.call(*a, &b)
    rescue ::LoadError => e
      # No RubyGems in this engine; FanDex's stand-in (Gem, Gem::Version)
      # takes its place.
      next false if name.to_s == "rubygems"
      if FanDex.optional_native?(name, e)
        FanDex.stub_optional(name)
        next false
      end
      raise unless name.to_s =~ /(\A|\/)openssl(\.so)?\z/
      unless $fandex_no_ssl_logged
        $fandex_no_ssl_logged = true
        FanDex.log("Online check skipped: the game asked for secure internet (#{name}), treated as no internet") rescue nil
      end
      raise ::Errno::ENETUNREACH, "FanDex: secure internet isn't available, so the online check was skipped"
    end
  end
  FanDex.log("No-internet stand-in for secure downloads ready") if req_layer
rescue StandardError, ScriptError => e
  FanDex.log("No-internet stand-in failed: #{e.class}")
end

# Keyboard: this engine passes keys through but not typed text, and it only
# understands key names (:BACKSPACE, :A ...) in RPG Maker VX Ace games. Teach
# it the names for every game, and build typed text from the keys pressed, so
# games that ask for typing work with the on-screen or a real keyboard.
module FanDex
  KEYS = {}
  ("A".."Z").each_with_index { |c, i| KEYS[c.to_sym] = 4 + i }
  (1..9).each { |n| KEYS["NUMBER_#{n}".to_sym] = 29 + n }
  KEYS[:NUMBER_0] = 39
  { :RETURN => 40, :ENTER => 40, :ESCAPE => 41, :ESC => 41, :BACKSPACE => 42, :BACK => 42,
    :TAB => 43, :SPACE => 44, :MINUS => 45, :EQUALS => 46, :LEFTBRACKET => 47,
    :RIGHTBRACKET => 48, :BACKSLASH => 49, :SEMICOLON => 51, :APOSTROPHE => 52,
    :GRAVE => 53, :COMMA => 54, :PERIOD => 55, :SLASH => 56, :CAPSLOCK => 57,
    :RIGHT => 79, :LEFT => 80, :DOWN => 81, :UP => 82, :DELETE => 76, :HOME => 74,
    :END => 77, :PAGEUP => 75, :PAGEDOWN => 78, :INSERT => 73,
    :LCTRL => 224, :CTRL => 224, :CONTROL => 224, :LSHIFT => 225, :SHIFT => 225, :LALT => 226, :ALT => 226,
    :RCTRL => 228, :RSHIFT => 229, :RALT => 230 }.each { |k, v| KEYS[k] = v }
  (1..12).each { |n| KEYS["F#{n}".to_sym] = 57 + n }

  TYPED = []
  ("a".."z").each_with_index { |c, i| TYPED << [4 + i, c, c.upcase] }
  "1234567890".chars.each_with_index { |c, i| TYPED << [30 + i, c, "!@\#$%^&*()"[i]] }
  [[44, " ", " "], [45, "-", "_"], [46, "=", "+"], [47, "[", "{"], [48, "]", "}"],
   [49, "\\", "|"], [51, ";", ":"], [52, "'", "\""], [53, "`", "~"], [54, ",", "<"],
   [55, ".", ">"], [56, "/", "?"]].each { |e| TYPED << e }

  # Typing only while the FanDex keyboard is open or a real keyboard is in
  # use: a controller's A arrives as the Z key, which must not type a Z.
  # The answer is looked up again after 8 frames, or 300 asks in case frames
  # aren't passing. (It used to be every 30th ask, and every key check the game
  # makes asks, so a busy game wrote and read files several times a frame.)
  @typing_check = 0
  @typing_at = 0
  def self.typing_on?
    t = @typing
    unless t.nil?
      c = (@typing_check += 1)
      return t if c < 300 && @frame - @typing_at < 8
    end
    @typing_check = 0
    @typing_at = @frame
    unless PLATFORM == "android"
      return @typing = true
    end
    r = shared_read("fandex-companion/typing.json") rescue nil
    @typing = r.to_s.include?("true")
  end

  def self.typed_text
    return "" unless defined?(::Input) && ::Input.respond_to?(:fandex_triggerex?)
    return "" unless PLATFORM == "android"
    return "" unless typing_on?
    return "" if ::Input.fandex_pressex?(104)
    @caps = !@caps if ::Input.fandex_triggerex?(57)
    shift = ::Input.fandex_pressex?(225) || ::Input.fandex_pressex?(229)
    out = +""
    TYPED.each do |code, low, high|
      next unless ::Input.fandex_triggerex?(code) || (::Input.respond_to?(:fandex_repeatex?) && ::Input.fandex_repeatex?(code))
      up = shift
      up = !up if @caps && low =~ /[a-z]/
      out << (up ? high : low)
    end
    out
  rescue StandardError
    ""
  end
end

# The Reborn team's own engine (Reborn, Rejuvenation, Desolation) numbers
# keyboard keys the Windows way: 13 is Enter, 27 is Esc, 8 is Backspace. This
# engine numbers them differently (13 would be the J key), so typing a name or
# password there never finished: Enter did nothing. For those games, turn the
# Windows numbers into this engine's.
module FanDex
  VK = {
    0x08 => 42, 0x09 => 43, 0x0D => 40, 0x10 => 225, 0x11 => 224, 0x12 => 226, 0x13 => 72, 0x14 => 57,
    0x1B => 41, 0x20 => 44, 0x21 => 75, 0x22 => 78, 0x23 => 77, 0x24 => 74,
    0x25 => 80, 0x26 => 82, 0x27 => 79, 0x28 => 81, 0x2D => 73, 0x2E => 76,
    0xA0 => 225, 0xA1 => 229, 0xA2 => 224, 0xA3 => 228, 0xA4 => 226, 0xA5 => 230,
    0xBA => 51, 0xBB => 46, 0xBC => 54, 0xBD => 45, 0xBE => 55, 0xBF => 56, 0xC0 => 53,
    0xDB => 47, 0xDC => 49, 0xDD => 48, 0xDE => 52,
  }
  (0x41..0x5A).each { |v| VK[v] = 4 + (v - 0x41) }        # A-Z
  (0x31..0x39).each { |v| VK[v] = 30 + (v - 0x31) }       # 1-9
  VK[0x30] = 39                                           # 0
  (0x70..0x7B).each { |v| VK[v] = 58 + (v - 0x70) }       # F1-F12
  (0x60..0x69).each { |v| VK[v] = (v == 0x60 ? 98 : 89 + (v - 0x61)) } # keypad 0-9

  def self.vk_to_scancode(code) VK.fetch(code, code) end

  def self.windows_key_numbers?
    return @vk_game unless @vk_game.nil?
    r = windows_key_numbers_now?
    log("Keyboard: Windows key numbers #{r ? "on" : "off"} (KEY_RETURN #{(::Input::KEY_RETURN rescue "none").inspect})") unless @vk_game.nil?
    r
  end

  def self.windows_key_numbers_now?
    title = (defined?(::GAMETITLE) ? ::GAMETITLE.to_s : "") rescue ""
    # Some games don't set GAMETITLE: also ask the engine for the title in
    # the game's Game.ini.
    title = (::System.game_title.to_s rescue "") if title.empty? && defined?(::System) && ::System.respond_to?(:game_title)
    # Desolation asks for keys by the engine's own numbers (Backspace 42,
    # Enter 40); translating them broke Enter there (#73). It shares code with
    # Rejuvenation (it even defines Rejuv), so its name is checked first (#75).
    return (@vk_game = false) if title =~ /desolation/i
    return (@vk_game = true) if defined?(::Rejuv)
    # The Reborn team's scripts name Enter as Input::KEY_RETURN = 0x0D (the
    # Windows number); that alone marks one of their games.
    return (@vk_game = true) if defined?(::Input::KEY_RETURN) && ::Input::KEY_RETURN == 0x0D
    return false if title.empty?   # the game's scripts haven't said yet; ask again later
    @vk_game = (title =~ /reborn|rejuvenation/i) ? true : false
  rescue StandardError
    false
  end
end

module FanDex
  INPUT_WRAPPERS = {}

  # Some of the Reborn team's older games (Desolation) define their own
  # Input.triggerex? after FanDex starts, reading the keyboard through
  # Windows calls this engine doesn't have: Enter and Esc never registered.
  # Once the game's scripts are in, put FanDex's version back for those games.
  # Diagnostics while the keyboard is open: which key checks the game makes,
  # and whether the engine sees Enter/Esc at all (for reports).
  def self.key_trace(name, code, result)
    return unless PLATFORM == "android" && typing_on?
    @key_seen ||= {}
    k = "#{name}(#{code.inspect})"
    return if @key_seen.size > 60
    if !@key_seen[k] || (result && !@key_seen[k + "!"])
      @key_seen[k] = true
      @key_seen[k + "!"] = true if result
      log("Key check while typing: #{k} -> #{result.inspect}")
    end
  rescue StandardError
    nil
  end

  def self.engine_enter_check
    return unless PLATFORM == "android" && defined?(::Input) && ::Input.respond_to?(:fandex_pressex?)
    return unless typing_on?
    [[40, "Enter"], [41, "Esc"], [42, "Backspace"]].each do |c, n|
      down = ::Input.fandex_pressex?(c) rescue false
      next unless down
      @engine_keys ||= {}
      next if @engine_keys[n]
      @engine_keys[n] = true
      log("Engine sees #{n} pressed (KEY_RETURN #{(::Input::KEY_RETURN rescue "none").inspect}, joiplay #{$joiplay.inspect})")
    end
  rescue StandardError
    nil
  end

  def self.rehook_input
    engine_enter_check
    return if @input_rehooked
    @input_rehook_tries = (@input_rehook_tries || 0) + 1
    return unless @input_rehook_tries % 60 == 1
    @input_rehooked = true if @input_rehook_tries > 1800
    return unless defined?(::Input) && windows_key_numbers?
    sc = ::Input.singleton_class
    INPUT_WRAPPERS.each do |name, wrapper|
      cur = origin_method(sc, name) rescue next
      next if cur == wrapper
      plain = "fandex_#{name}"
      next unless sc.method_defined?(plain)
      # The game put its own method in our place: ours goes back (kept method = the
      # engine's own check, which fandex_<name> still holds).
      sc.send(:define_method, name) do |code, *rest|
        code = FanDex::KEYS.fetch(code, code) if code.is_a?(Symbol)
        code = FanDex.vk_to_scancode(code) if code.is_a?(Integer)
        send(plain, code, *rest)
      end
      INPUT_WRAPPERS[name] = origin_method(sc, name)
      log("Keyboard: the game's own Input.#{name} replaced with FanDex's")
    end
  rescue StandardError => e
    @input_rehooked = true
    log("Keyboard re-hook skipped: #{e.class}")
  end
end

# The engine knows a font by its family name and by its full name ("Barlow
# Condensed ExtraBold"), but it can't open one it only knows by the full name:
# it asks for an empty file name and the first text drawn stops the game with
# "failed to load font" (Xenoverse, at the boy or girl choice). Try each new name
# once; if it can't be opened, use the family it starts with, then the engine's own.
module FanDex
  FONT_NAMES = {}

  def self.font_opens?(name)
    b = ::Bitmap.new(8, 8)
    b.font.name = name
    b.text_size("A")
    true
  rescue ::StandardError, ::MKXPError, ::SDLError => e   # the engine's own error isn't a StandardError
    e.message.to_s !~ /failed to load font/i
  ensure
    (b.dispose if b) rescue nil
  end

  def self.usable_font(name)
    return name.map { |n| usable_font(n) } if name.is_a?(::Array)
    return name unless name.is_a?(::String) && !name.empty?
    known = FONT_NAMES[name]
    return known if known
    key = name.dup.freeze
    FONT_NAMES[key] = key   # also what the check below sees, so it runs once
    return name if !(::Font.exist?(key) rescue false) || font_opens?(key)
    words = key.split(" ")
    pick = nil
    (words.size - 1).downto(1) do |n|
      t = words[0, n].join(" ")
      next unless (::Font.exist?(t) rescue false) && font_opens?(t)
      pick = t
      break
    end
    FONT_NAMES[key] = (pick || "").freeze
    log("Font #{key.inspect} can't be opened by the engine: using #{pick ? pick.inspect : "its own font"}")
    FONT_NAMES[key]
  rescue ::StandardError
    name
  end

  if defined?(::Font) && defined?(::Bitmap) && ::Font.respond_to?(:exist?) && defined?(::MKXPError) && defined?(::SDLError)
    wrap_inplace(::Font, :name=, tag: :fontname) { |nxt, a, _b| nxt.call(FanDex.usable_font(a[0])) }
    wrap_inplace(::Font, :initialize, tag: :fontname) { |nxt, a, b| a.empty? ? nxt.call(&b) : nxt.call(FanDex.usable_font(a[0]), *a[1..-1], &b) }
    wrap_inplace(::Font.singleton_class, :default_name=, tag: :fontname) { |nxt, a, _b| nxt.call(FanDex.usable_font(a[0])) }
  end
rescue ::StandardError => e
  log("Font name check skipped: #{e.class}")
end

# Some games (Pokemon World Frontier) call Input.dir4(something) or
# Input.dir8(something); the engine's own versions take no argument and raise
# "wrong number of arguments (given 1, expected 0)". Take the argument and ignore it.
if defined?(::Input)
  class << ::Input
    %w[dir4 dir8].each do |name|
      next unless method_defined?(name)
      next unless (instance_method(name).arity == 0 rescue false)
      # The engine's version takes no argument (checked above), so any argument is dropped.
      FanDex.wrap_inplace(self, name, tag: :noarg) { |nxt, _a, b| nxt.call(&b) }
    end
  end
end

if defined?(::Input)
  class << ::Input
    %w[triggerex? pressex? repeatex? releaseex?].each do |name|
      next unless method_defined?(name)
      plain = :"fandex_#{name}"
      # The engine's own check under another name: FanDex's own calls use it directly.
      FanDex.keep_as(self, plain, name)
      FanDex.wrap_inplace(self, name, tag: :keys) do |nxt, a, b|
        next nxt.call(*a, &b) if a.empty?
        code = a[0]
        # Games that map the keyboard themselves (Essentials v21's
        # Input::DEFAULT_INPUT_MAPPINGS) already get the same keys as
        # controller buttons from FanDex, so a key would count twice; leave
        # their key names as the engine answers them.
        code = FanDex::KEYS.fetch(code, code) if code.is_a?(Symbol) && !defined?(::Input::DEFAULT_INPUT_MAPPINGS)
        raw = code
        code = FanDex.vk_to_scancode(code) if code.is_a?(Integer) && FanDex.windows_key_numbers?
        r = nxt.call(code, *a[1..-1])
        FanDex.key_trace(name, raw, r) if r || raw == 13 || raw == 27 || raw == 8 || raw.is_a?(Symbol)
        r
      end
      FanDex::INPUT_WRAPPERS[name] = FanDex.origin_method(self, name)
    end

    # Keys the stock RPG Maker reads as buttons (F5-F9, Enter/Space for C,
    # Esc/X for B, Shift for A...; Z can't be A here, since this engine shows
    # a controller's confirm button as Z). This engine only maps controller buttons to
    # them, so a keyboard key, or FanDex's Game keys, never counted: Gadir's
    # F5 Med Kit and Z Mounts did nothing. While the FanDex keyboard is open
    # for typing, letters are left alone so typing doesn't press buttons.
    if "%FANDEX_PLATFORM%" == "android" && method_defined?(:fandex_pressex?)
      FANDEX_BUTTON_KEYS = {}
      { :F5 => [62], :F6 => [63], :F7 => [64], :F8 => [65], :F9 => [66],
        :A => [0xE1, 0xE5], :B => [0x1B, 0x29], :C => [0x06, 0x28, 0x2C], :X => [0x04],
        :Y => [0x16], :Z => [0x07], :L => [0x14, 0x4B], :R => [0x1A, 0x4E] }.each do |b, codes|
        v = (::Input.const_get(b) rescue nil)
        FANDEX_BUTTON_KEYS[v] = codes if v
        FANDEX_BUTTON_KEYS[b] = codes
      end
      LETTER_KEYS = [0x1B, 0x06, 0x04, 0x16, 0x07, 0x14, 0x1A, 0x2C].freeze
      # Per button: the keys that are never letters, and the letter keys (which
      # are left alone while the FanDex keyboard types). Built once.
      FANDEX_BUTTON_SPLIT = {}
      FANDEX_BUTTON_KEYS.each do |b, codes|
        FANDEX_BUTTON_SPLIT[b] = [codes.reject { |c| LETTER_KEYS.include?(c) }.freeze,
                                  codes.select { |c| LETTER_KEYS.include?(c) }.freeze].freeze
      end
      { :trigger? => :fandex_triggerex?, :press? => :fandex_pressex?, :repeat? => :fandex_repeatex? }.each do |name, raw|
        next unless method_defined?(name) && method_defined?(raw)
        FanDex.wrap_inplace(self, name, tag: :buttons) do |nxt, a, b|
          r = nxt.call(*a, &b)
          next r if r || a.empty?
          codes = FANDEX_BUTTON_SPLIT[a[0]]
          next r unless codes
          others, letters = codes
          next true if others.any? { |c| (send(raw, c) rescue false) }
          next false if letters.empty?
          typing = FanDex.typing_on? rescue false
          next false if typing
          letters.any? { |c| (send(raw, c) rescue false) }
        end
      end
    end

    if method_defined?(:gets)
      FanDex.wrap_inplace(self, :gets, tag: :typed) do |nxt, a, b|
        text = nxt.call(*a, &b).to_s
        text.empty? ? FanDex.typed_text : text
      end
    end
  end
end

# Downloads (mkxp-z's HTTPLite, used by games like Infinite Fusion to check
# for updates and fetch sprites). The game's engine can't reach the internet
# itself. In the FanDex app, the app does it: the game leaves a request note in
# "fandex-http" in its folder, the app downloads and leaves the answer, and the
# game reads it. Elsewhere (the web player) every request answers "no
# connection", so games carry on offline.
module FanDex
  PLATFORM = "%FANDEX_PLATFORM%"
  DATA_MEMO = {} unless defined?(DATA_MEMO)
  HTTP_DIR = "fandex-companion"

  # Files the app leaves for the game (download answers, touch-battle notes)
  # land in the engine's save folder. Read them there directly ("/Save/..."):
  # through the game folder the engine may not see new files.
  # The engine remembers "file not found" answers to save time, and forgets
  # them only when the game writes something. So before looking for a file
  # the app may have just left, write a tiny file to make the engine look again.
  def self.refresh_files
    return unless PLATFORM == "android"
    ::File.open("#{HTTP_DIR}/.wake", "wb") { |f| f.write("1") }
  rescue StandardError
    nil
  end

  def self.shared_read(rel, binary = false)
    refresh_files
    ["/Save/#{rel}", rel].each do |p|
      begin
        # Look before opening: opening a missing file makes the engine think
        # its saved file index is out of date and scan the whole game again
        # (about 45 seconds in Pokemon Infinity).
        there = ::File.respond_to?(:fandex_raw_file?) ? ::File.fandex_raw_file?(p) : ::File.file?(p)
        next unless there
        return binary ? ::File.binread(p) : ::File.read(p)
      rescue StandardError
        next
      end
    end
    nil
  end

  # For the report: what the game can see of a file the app left for it.
  def self.shared_diagnose(rel)
    refresh_files
    dir = File.dirname(rel)
    ["/Save/#{dir}", dir, "/Game/#{dir}"].each do |d|
      list = (::Dir.entries(d).reject { |e| e.start_with?(".") }[0, 6].join(" ") rescue "error: #{$!.class}: #{$!.message.to_s[0, 60]}")
      log("  sees #{d}: #{list}")
    end
    ["/Save/#{rel}", rel].each do |p|
      r = begin
        "read #{::File.binread(p).bytesize} bytes"
      rescue StandardError => e
        "#{e.class}: #{e.message.to_s[0, 60]}"
      end
      log("  #{p}: #{r}")
    end
  rescue StandardError
    nil
  end

  def self.shared_delete(rel)
    ["/Save/#{rel}", rel].each { |p| (::File.delete(p) rescue nil) }
  end

  def self.http_answer(status, body = "", headers = {})
    r = { :status => status, :body => body, :headers => headers }
    r["status"] = status
    r["body"] = body
    r["headers"] = headers
    r
  end

  def self.http_online?
    PLATFORM == "android" && File.directory?(HTTP_DIR)
  rescue StandardError
    false
  end

  def self.http(method, url, body = nil, content_type = nil, timeout = 12)
    return http_answer(0) unless http_online?
    # If answers aren't getting through, don't freeze the game again: carry on
    # offline for the rest of the session.
    return http_answer(0) if @http_dead
    @http_n = (@http_n || 0) + 1
    id = "#{Time.now.to_i}-#{@http_n}"
    req = { "id" => id, "method" => method, "url" => url.to_s,
            "contentType" => content_type.to_s, "hasBody" => !body.nil? }
    File.open("#{HTTP_DIR}/req-#{id}.body", "wb") { |f| f.write(body.to_s) } if body
    # Written in one go (the engine's rename is a copy, which the app could
    # miss); the app retries a note it finds half-written.
    File.open("#{HTTP_DIR}/req-#{id}.json", "wb") { |f| f.write(MiniJSON.write(req)) }
    if (@http_n || 0) <= 2
      log("Download note req-#{id}.json written: #{File.exist?("#{HTTP_DIR}/req-#{id}.json")}, folder has #{(Dir.entries(HTTP_DIR).size rescue -1)} entries")
    end
    meta = "#{HTTP_DIR}/res-#{id}.json"
    started = Time.now
    @last_work = "download #{url.to_s.split('/').last.to_s[0, 40]}"
    text = nil
    loop do
      text = shared_read(meta)
      break if text && !text.empty?
      if Time.now - started > timeout
        log("Download #{method} #{url.to_s[0, 90]} -> no answer (timed out)")
        @http_dead = true
        shared_diagnose("#{HTTP_DIR}/res-#{id}.json") if (@http_diag = (@http_diag || 0) + 1) <= 2
        return http_answer(0)
      end
      (sleep(0.03) rescue nil)
    end
    info = MiniJSON.parse(text)
    @http_logged = (@http_logged || 0) + 1
    log(format("Download %s %s -> %s (%.1f s)", method, url.to_s[0, 90], info['status'], Time.now - started)) if @http_logged <= 120
    data = shared_read("#{HTTP_DIR}/res-#{id}.bin", true) || ""
    [meta, "#{HTTP_DIR}/res-#{id}.bin"].each { |f| shared_delete(f) }
    http_answer(info["status"].to_i, data, info["headers"] || {})
  rescue StandardError => e
    log("Download failed: #{e.class}")
    http_answer(0)
  end

  def self.form(data)
    return data.to_s unless data.is_a?(Hash)
    data.map { |k, v| "#{http_escape(k)}=#{http_escape(v)}" }.join("&")
  end

  def self.http_escape(s)
    s.to_s.b.gsub(/[^A-Za-z0-9_.~-]/) { |c| format("%%%02X", c.ord) }
  end
end

# Some games name keyboard keys as constants (Reborn's System script uses
# Input::E). This engine doesn't define those, so the game stopped with
# "uninitialized constant Input::E". Answer any key name FanDex knows with the
# key's name, which the key checks above understand.
# While the screen is "frozen" (between Graphics.freeze and
# Graphics.transition) the engine's Graphics.update hands no frame back to the
# app, so the game clock stands still. A game that waits on that clock while
# frozen (Decay's controls screen after New Game) then waits forever on a black
# screen. After a few frozen updates in a row, show the frozen picture for one
# frame so time moves on, as it does on a PC.
if defined?(::Graphics)
  gsc = ::Graphics.singleton_class
  FanDex.wrap_inplace(gsc, :freeze, tag: :fz) do |nxt, a, b|
    r = nxt.call(*a, &b)
    @fandex_frozen = true
    @fandex_fz_count = 0
    @fandex_fz_since = (Time.now.to_f rescue nil)
    r
  end
  FanDex.wrap_inplace(gsc, :transition, tag: :fz) do |nxt, a, b|
    r = nxt.call(*a, &b)
    @fandex_frozen = false
    r
  end
  FanDex.wrap_inplace(gsc, :update, tag: :fz) do |nxt, a, b|
    # A screen that gives no frames makes update return at once, so the game
    # spins at thousands of updates a second (World Frontier's black screen
    # after New Game, with the freeze not seen above). When that goes on for 3
    # seconds, end the engine's freeze with the engine's own transition (it does
    # nothing if the screen is not frozen) so the picture and the clock move.
    begin
      now = Time.now.to_f
      @fandex_rate_t ||= now
      @fandex_rate_n = (@fandex_rate_n || 0) + 1
      if now - @fandex_rate_t >= 1.0
        @fandex_spin = @fandex_rate_n > 500 ? (@fandex_spin || 0) + 1 : 0
        rate = @fandex_rate_n
        @fandex_rate_t = now
        @fandex_rate_n = 0
        if @fandex_spin >= 3 && (@fandex_unfrozen || 0) < 6
          @fandex_unfrozen = (@fandex_unfrozen || 0) + 1
          @fandex_spin = 0
          FanDex.log("Screen gave no frames for 3 s (#{rate} updates a second); ending the freeze")
          @fandex_frozen = false
          fandex_fz_transition(0)
        end
      end
    rescue StandardError => e
      unless @fandex_rate_err
        @fandex_rate_err = true
        (FanDex.log("Frame-rate watch failed: #{e.class}: #{e.message}"[0, 200]) rescue nil)
      end
    end
    if @fandex_frozen
      @fandex_fz_count = (@fandex_fz_count || 0) + 1
      on_map = (defined?(::Scene_Map) && $scene.is_a?(::Scene_Map)) rescue false
      # On the map a short freeze is normal (changing maps), so wait until the
      # screen has stood frozen for 3 whole seconds before stepping in: Decay on
      # the website and Pokemon World Frontier sat on a frozen black map for good.
      stuck_on_map = false
      if on_map && @fandex_fz_since && @fandex_fz_count > 30
        stuck_on_map = ((Time.now.to_f - @fandex_fz_since) > 3.0) rescue false
      end
      if (@fandex_fz_count > 30 && @fandex_fz_count < 1500 && !on_map) || stuck_on_map
        unless @fandex_fz_noted
          @fandex_fz_noted = true
          FanDex.log("Game kept updating a frozen screen#{stuck_on_map ? " on the map" : ""}; letting time run") rescue nil
        end
        bright = (brightness rescue 255)
        begin
          fadeout(1)
        rescue StandardError
        end
        (self.brightness = bright) rescue nil
        next nil
      end
    end
    nxt.call(*a, &b)
  end
end

# Games can ask for a bigger window (Graphics.scale = 1.5 in Pokemon
# Essentials v21's screen-size setting; Decay does). On a PC that enlarges
# the window; here it made the engine's picture frame bigger than what the
# game draws, so the game sat in its top-left corner. FanDex already fits the
# picture to the screen, so a game-asked window scale is kept at 1.
if defined?(::Graphics) && ::Graphics.respond_to?(:scale=)
  class << ::Graphics
    FanDex.keep_as(self, :fandex_scale_get, :scale) if method_defined?(:scale)
  end
  FanDex.wrap_inplace(::Graphics.singleton_class, :scale=, tag: :scale) do |nxt, a, _b|
    @fandex_scale_noted ||= ((FanDex.log("Window size request #{a[0]} kept at normal size") rescue nil) || true)
    nxt.call(1.0) if (fandex_scale_get rescue 1.0) != 1.0
    a[0]
  end
end

# Very large map grids (Unchained's map 168: 400 x 70 x 3 = 84,000 cells)
# crashed the engine's own grid decoding in the sandbox. Build those in
# game code instead; smaller ones keep the fast way.
if defined?(::Table) && ::Table.respond_to?(:_load)
  FanDex.wrap_inplace(::Table.singleton_class, :_load, tag: :big) do |nxt, a, blk|
      s = a[0]
      next nxt.call(*a, &blk) unless a.size == 1 && s.is_a?(String) && s.bytesize > 131_072
      dims, x, y, z, size = s.unpack("l5")
      next nxt.call(*a, &blk) unless size == x * y * z && s.bytesize == 20 + size * 2
      t = case dims
          when 1 then ::Table.new(x)
          when 2 then ::Table.new(x, y)
          else ::Table.new(x, y, z)
          end
      vals = s.byteslice(20, size * 2).unpack("s*")
      i = 0
      z.times do |k|
        y.times do |j|
          x.times do |n|
            v = vals[i]
            i += 1
            next if v == 0
            if dims == 1 then t[n] = v
            elsif dims == 2 then t[n, j] = v
            else t[n, j, k] = v
            end
          end
        end
      end
      (FanDex.log("Map grid #{x}x#{y}x#{z} built in game code") rescue nil)
      t
  end
end

if defined?(::Input)
  FanDex.wrap_inplace(::Input.singleton_class, :const_missing, tag: :keynames) do |nxt, a, b|
    name = a[0]
    if FanDex::KEYS.key?(name)
      FanDex.log("Key name Input::#{name} added for this game") rescue nil
      next const_set(name, name)
    end
    nxt.call(*a, &b)
  end
end

unless ::HTTPLite.respond_to?(:get)
  module HTTPLite
    class << self
      def get(url, *_a)
        FanDex.http("GET", url)
      end

      def post(url, data = {}, *_a)
        FanDex.http("POST", url, FanDex.form(data), "application/x-www-form-urlencoded")
      end

      def post_body(url, body, content_type = "application/octet-stream", *_a)
        FanDex.http("POST", url, body, content_type)
      end

      def post_json(url, data, *_a)
        FanDex.http("POST", url, HTTPLite::JSON.stringify(data), "application/json")
      end

      # JoiPlay's extra: download straight to a file. True when it worked.
      def download(url, path, *_a)
        r = FanDex.http("GET", url, nil, nil, 120)
        return false unless r[:status].to_i == 200
        File.open(path, "wb") { |f| f.write(r[:body]) }
        true
      rescue StandardError
        false
      end

      def method_missing(_name, *a)
        FanDex.http_answer(0)
      end

      def respond_to_missing?(*_a)
        true
      end
    end
  end
  FanDex.log(FanDex.http_online? ? "Downloads go through the FanDex app" : "Downloads answered offline (HTTPLite stand-in)")
end

# Some old games (a "Sprite_Resizer" script) make Graphics.width/height
# report their own size (512x384) but never set the real screen, which stays
# at the engine's 640x480: the game then draws in the top-left corner with a
# black border. Make the real screen the size the game says it is.
module FanDex
  def self.match_screen_size
    return if @size_matched_off
    return if FanDex::MODE == "wide"
    gw = ::Graphics.width
    gh = ::Graphics.height
    rw = ::Graphics.fandex_real_width
    rh = ::Graphics.fandex_real_height
    return if gw == rw && gh == rh
    return unless gw.is_a?(Integer) && gh.is_a?(Integer) && gw >= 160 && gh >= 120 && gw <= 2048 && gh <= 2048
    @size_fixes = (@size_fixes || 0) + 1
    if @size_fixes > 3
      @size_matched_off = true
      return
    end
    ::Graphics.fandex_original_resize_screen(gw, gh)
    log("Screen: game says #{gw}x#{gh} but the screen was #{rw}x#{rh}; matched")
  rescue StandardError
    @size_matched_off = true
  end
end

# Saved games keep the map's tileset name. A save made with another version
# of the game (or on another player) can name a tileset picture this copy of
# the game doesn't have, and the map draws with a black ground. When that
# picture is missing, use the tileset the game's own data gives for the map.
module FanDex
  def self.tileset_there?(name)
    return true if name.nil? || name.to_s.empty?
    base = "Graphics/Tilesets/#{name}"
    [base, "#{base}.png", "#{base}.PNG"].any? { |p| ::File.file?(p) rescue false }
  end

  def self.check_map_tileset(m)
    return unless m && m.respond_to?(:tileset_name)
    name = m.tileset_name
    return if tileset_there?(name)
    raw = m.instance_variable_get(:@map)
    tid = raw.respond_to?(:tileset_id) ? raw.tileset_id : nil
    ts = tid && $data_tilesets ? $data_tilesets[tid] : nil
    fresh = ts ? ts.tileset_name : nil
    @tileset_logs = (@tileset_logs || 0) + 1
    log("Map #{(m.map_id rescue '?')} tileset picture #{name.inspect} missing; game data says tileset #{tid.inspect} #{fresh.inspect}") if @tileset_logs <= 4
    unless fresh && tileset_there?(fresh)
      # The map kept in the save names a tileset this game doesn't have (an
      # old save, or one from another version): read the map's own file.
      file = (load_data(format("Data/Map%03d.rxdata", m.map_id)) rescue nil)
      ftid = file.respond_to?(:tileset_id) ? file.tileset_id : nil
      fts = ftid && $data_tilesets ? $data_tilesets[ftid] : nil
      log("  map file says tileset #{ftid.inspect} #{(fts ? fts.tileset_name : nil).inspect} (#{($data_tilesets.size rescue '?')} tilesets)") if @tileset_logs <= 4
      return unless fts && tileset_there?(fts.tileset_name)
      ts = fts
      fresh = fts.tileset_name
      # The saved map's other data is likely broken the same way: use the file.
      m.instance_variable_set(:@map, file) if m.instance_variable_defined?(:@map)
    end
    return if fresh == name
    m.instance_variable_set(:@tileset_name, fresh)
    %w[autotile_names passages priorities terrain_tags].each do |k|
      m.instance_variable_set(:"@#{k}", ts.send(k)) if ts.respond_to?(k) && m.instance_variable_defined?(:"@#{k}")
    end
    log("  using #{fresh.inspect} instead") if @tileset_logs <= 4
  end

  def self.hook_map_tileset
    return if @map_tileset_hooked
    return unless defined?(::Spriteset_Map) && defined?(::Game_Map)
    @map_tileset_hooked = true
    wrap_around(::Spriteset_Map, :initialize, tag: :tileset) do |nxt, args, b|
      (FanDex.check_map_tileset(args[0].is_a?(::Game_Map) ? args[0] : $game_map) rescue nil)
      nxt.call(*args, &b)
    end
  rescue StandardError
    nil
  end
end

FanDex.log("Compatibility layer loaded (screen: #{FanDex::MODE})")

# For reports: the lines in this game's own scripts that set its screen size or
# draw its map, so a "wrong size" or "black ground" report shows the cause.
# Written once to fandex-companion/scripts-note.txt; the app adds it to
# reports sent from the game menu. Read-only: nothing in the game changes.
begin
  if $RGSS_SCRIPTS.is_a?(Array)
    pat = /resize_screen|SetWindowPos|MoveWindow|GetSystemMetrics|SCREEN_?(WIDTH|HEIGHT)|VIEWPORT_(WIDTH|HEIGHT|OFFSET)|Viewport\.new|Graphics\.(width|height)|tileset|Tilesets|pbGetTileset|==\s*["']\?["']|class\s+(Tilemap|Spriteset_Map|Game_Map)\b|def\s+(screen_x|screen_y|adjust_x|adjust_y)/
    out = []
    $RGSS_SCRIPTS.each_with_index do |sc, i|
      next unless sc.is_a?(Array) && sc[3].is_a?(String)
      name = sc[1].to_s.dup.force_encoding("UTF-8").scrub("?")
      text = sc[3].dup.force_encoding("UTF-8").scrub("?")
      lines = text.split(/\r\n|\n|\r/)
      hits = []
      lines.each_with_index do |l, n|
        next if l.strip.start_with?("#")
        hits << "  #{n + 1}: #{l.strip[0, 150]}" if l =~ pat
      end
      lone_cr = text.scan(/\r(?!\n)/).size
      next if hits.empty? && lone_cr == 0
      out << "#{format('%03d', i)} #{name}#{lone_cr > 0 ? " (#{lone_cr} lone CR)" : ''}"
      out.concat(hits[0, 25])
      out << "  ... #{hits.size - 25} more" if hits.size > 25
      break if out.size > 400
    end
    # First: anything about MapMaker, map pictures or "?" tilesets, with the
    # lines around it (Gadir Deluxe draws some maps this way).
    key = /MapMaker|["']Maps\/|tileset_name\s*==|==\s*["']\?["']|Tilesets\/["']?\s*\+\s*[@$a-z_.]*map_id|map_id\.to_s/
    first = []
    $RGSS_SCRIPTS.each_with_index do |sc, i|
      next unless sc.is_a?(Array) && sc[3].is_a?(String)
      text = sc[3].dup.force_encoding("UTF-8").scrub("?")
      lines = text.split(/\r\n|\n|\r/)
      lines.each_with_index do |l, n|
        next unless l =~ key
        first << "#{format('%03d', i)} #{sc[1].to_s.dup.force_encoding('UTF-8').scrub('?')} line #{n + 1}:"
        ([n - 4, 0].max..[n + 6, lines.size - 1].min).each { |m| first << "  #{m + 1}: #{lines[m].rstrip[0, 160]}" }
        break if first.size > 260
      end
      break if first.size > 260
    end
    out = ["== Map pictures ==", *first, "== Screen and map lines =="] + out
    Dir.mkdir("fandex-companion") rescue nil
    File.open("fandex-companion/scripts-note.txt", "wb") { |f| f.write(out.join("\n")[0, 20000]) }
    FanDex.log("Script note: #{out.size} lines")
  end
rescue StandardError => e
  FanDex.log("Script note failed: #{e.class}")
end

# Windows calls some games make to find their own game window ("RGSS Player"),
# for example for mouse support. The engine answers FindWindow already; these
# answer the other forms the same way, so the game doesn't stop with
# "Can't find RGSS player window". This runs before the engine's own Windows
# stand-ins, which add to the same module afterwards.
module Win32API_Impl
  module User32
    class FanDexFindWindow
      def call(args)
        args.any? { |a| a.is_a?(String) && a.include?("RGSS Player") } ? 42 : 0
      end
    end
    %w[FindWindowEx FindWindowExA FindWindowExW FindWindowW].each do |name|
      const_set(name, Class.new(FanDexFindWindow)) unless const_defined?(name, false)
    end
  end
end

# Opening files or pipes through Windows (for example the Discord app's
# "discord-ipc" pipe for "Playing ..." status) isn't possible here. The engine's
# default answer, 0, looks like success to games; Windows' failure answer is -1
# (INVALID_HANDLE_VALUE) with "file not found". Answer that, so games act as if
# Discord isn't running and carry on.
module Win32API_Impl
  module Kernel32
    class FanDexNoFile
      def call(args)
        -1
      end
    end
    class FanDexLastError
      def call(args)
        2
      end
    end
    %w[CreateFileA CreateFileW CreateFile].each do |name|
      const_set(name, Class.new(FanDexNoFile)) unless const_defined?(name, false)
    end
    const_set(:GetLastError, Class.new(FanDexLastError)) unless const_defined?(:GetLastError, false)
  end
end

# Companion panel (FanDex app only). A few times a second, write what the
# companion shows (where the player is, the party) to "fandex-companion" in the
# game's folder, where the app reads it. Only facts the player's own game
# already has; nothing here changes the game.
module FanDex
  module Companion
    DIR = "fandex-companion"
    STAT_KEYS = [:HP, :ATTACK, :DEFENSE, :SPECIAL_ATTACK, :SPECIAL_DEFENSE, :SPEED]
    OLD_STATUS = %w[none sleep poison burn paralysis frozen]

    class << self
      def t
        yield
      rescue StandardError, NameError
        nil
      end

      def on?
        @on = (PLATFORM == "android" && File.directory?(DIR)) if @on.nil?
        @on
      rescue StandardError
        false
      end

      # When the game was last saved (seconds since 1970), for the companion's
      # "Saved 12 min ago". Before the first save this session: the save
      # file's own time.
      attr_accessor :saved_now

      # Until the first save this session, count from when the save was
      # loaded (the first time the player stands on a map).
      def saved_kind
        @saved_now ? "saved" : "loaded"
      end

      # Minutes since then, worked out here: the game's clock and the phone's
      # can disagree by the time zone.
      def saved_minutes
        at = saved_at
        at ? [((Time.now.to_i - at) / 60), 0].max : nil
      end

      def saved_at
        return @saved_now if @saved_now
        @loaded_at ||= Time.now.to_i
        return @loaded_at
        @save_file_time ||= begin
          f = (t { ::SaveData::FILE_PATH } rescue nil) || (t { ::RTP.getSaveFileName("Game.rxdata") } rescue nil)
          f && t { ::File.file?(f) } ? (t { ::File.mtime(f).to_i } || false) : false
        end
        @save_file_time || nil
      end

      def hook_saves
        return if @saves_hooked
        @saves_hooked = true
        mark = proc { FanDex::Companion.saved_now = Time.now.to_i }
        if defined?(::Game) && ::Game.respond_to?(:save)
          FanDex.wrap_around(::Game.singleton_class, :save, tag: :saved) do |nxt, a, b|
            r = nxt.call(*a, &b)
            mark.call if r
            r
          end
        elsif Object.private_method_defined?(:pbSave) || Object.method_defined?(:pbSave)
          FanDex.wrap_around(Object, :pbSave, tag: :saved) do |nxt, a, b|
            r = nxt.call(*a, &b)
            mark.call if r
            r
          end
        end
      rescue StandardError
        nil
      end

      def tick
        return if @broken
        return unless on?
        @frame = (@frame || 0) + 1
        battle_command
        export_icon
        where_tick unless @battle || @where_done # (where_tick catches its own errors)
        if defined?(::Game_Map) && $game_map && $game_player && @grid_id != $game_map.map_id
          t { grid_step($game_map.map_id) }
        end
        # Each part is made on its own frame, so their costs never stack up
        # into one long pause (that stuttered battles in Gadir Deluxe).
        step = @frame % 20
        return unless step % 4 == 0 # 0, 4, 8, 12, 16
        return unless defined?(::Game_Map) && $game_map && $game_player
        @parts ||= {}
        @extra ||= {}
        case step
        when 0
          hook_battle
          hook_saves
          @parts["map"] = timed("map") { map_state }
        when 4
          @parts["party"] = timed("party") { party_state }
        when 8
          @parts["battle"] = timed("battle") { battle_state }
        when 12
          case (@frame / 20) % 6
          when 1 then @extra["wild"] = timed("wild") { wild_state }
          when 2 then @extra["bag"] = timed("bag") { bag_state }
          when 3 then @extra["dex"] = timed("dex") { dex_state }
          when 4 then timed("types") { write_types }
          end
        end
        return unless step == 16 || @parts.size < 3
        state = { "v" => 1, "map" => @parts["map"], "party" => @parts["party"], "trainer" => trainer_state,
                  "battle" => @parts["battle"], "savedMin" => saved_minutes, "savedKind" => saved_kind }
        state.merge!(@extra)
        json = MiniJSON.write(state)
        return if json == @last
        @last = json
        put("state.json", json)
      rescue StandardError => e
        unless @warned
          @warned = true
          FanDex.log("Companion: #{e.class}: #{e.message.to_s[0, 120]}")
        end
      rescue SystemStackError, NoMemoryError => e
        # A companion fault must never stop the game: switch the companion off.
        @broken = true
        FanDex.log("Companion switched off for this session: #{e.class}")
      end

      # Each part of the companion's picture of the game is timed (real time).
      # A part that takes long (Infinite Fusion's huge Pokédex, say) is made
      # less often, so walking never pauses for it.
      # Which companion tab is open (the app leaves view.json). Parts the
      # open tab doesn't show are made only now and then.
      NEEDS = { "map" => %w[home map], "party" => %w[home party team boxes battle], "wild" => %w[home wild dex],
                "bag" => %w[bag], "dex" => %w[dex wild home] }.freeze

      def open_tab
        @view_n = (@view_n || 0) + 1
        if @view_n % 6 == 1
          v = (FanDex.shared_read("fandex-companion/view.json") rescue nil).to_s
          tab = v[/"tab"\s*:\s*"(\w+)"/, 1]
          if tab && tab != @tab
            @tab = tab
            @part_at = {} # what the new tab shows is made right away
          end
        end
        @tab
      end

      def timed(part)
        @slow_parts ||= {}
        @part_at ||= {}
        now = Time.now
        tab = open_tab
        idle = tab && NEEDS[part] && !NEEDS[part].include?(tab) && !@battle
        gap = @slow_parts[part]
        gap = [gap || 0, part == "map" || part == "party" ? 10 : 30].max if idle
        # A Pokedex list being built a slice at a time carries on each time
        # round while its page is open.
        gap = nil if part == "dex" && @dex_build && !idle
        if gap && @part_at[part] && now - @part_at[part] < gap
          return @last_part && @last_part[part]
        end
        r = yield
        took = Time.now - now
        @part_at[part] = now
        (@last_part ||= {})[part] = r
        @slow_parts.delete(part) if took <= 0.04
        if took > 0.04
          # Map, party and battle are what the player watches change: a slow
          # one-off (a new map's grid, a new foe's picture) mustn't leave them
          # stale for long.
          @slow_parts[part] = if %w[map party battle].include?(part)
                                took > 0.3 ? 5 : 2
                              else
                                took > 0.15 ? 60 : 15
                              end
          @slow_logged = (@slow_logged || 0) + 1
          FanDex.log(format("Companion: %s took %d ms, now made every %d s", part, took * 1000, @slow_parts[part])) if @slow_logged <= 20
        end
        r
      end

      def put(name, text)
        (Dir.mkdir(DIR) rescue nil) unless @made_dir
        @made_dir = true
        File.open("#{DIR}/#{name}.tmp", "wb") { |f| f.write(text) }
        File.rename("#{DIR}/#{name}.tmp", "#{DIR}/#{name}")
      end

      def str(s)
        s = s.to_s.dup
        s.force_encoding("UTF-8")
        s.valid_encoding? ? s : s.encode("UTF-8", "binary", :invalid => :replace, :undef => :replace, :replace => "?")
      rescue StandardError
        ""
      end

      # -- Where the player is ------------------------------------------------
      def map_state
        id = $game_map.map_id
        events = []
        t { $game_map.events.values }.to_a.each do |e|
          break if events.size >= 80
          next if t { e.character_name }.to_s.empty?
          next if t { e.erased? } || t { e.instance_variable_get(:@erased) }
          events << [e.x, e.y]
        end
        { "id" => id, "name" => map_name(id), "w" => $game_map.width, "h" => $game_map.height,
          "x" => $game_player.x, "y" => $game_player.y, "dir" => $game_player.direction,
          "events" => events, "grid" => "map-#{id}.txt", "region" => region_anywhere(id) }
      end

      # The region map everywhere: a place the game doesn't put on its Town
      # Map (inside a building, a cave floor) shows the spot of the map it
      # belongs to in the game's map list (the town around the building), or
      # else the last outdoor spot, like a real Town Map would.
      def region_anywhere(id)
        here = region_state(id)
        if here
          @last_region = here
          return here
        end
        @region_parent ||= {}
        pid = @region_parent.fetch(id) do
          @infos ||= t { load_data("Data/MapInfos.rxdata") } || {}
          found = nil
          cur = id
          6.times do
            cur = t { @infos[cur].parent_id }.to_i
            break if cur <= 0
            if region_state(cur, false)
              found = cur
              break
            end
          end
          @region_parent[id] = found
        end
        r = pid ? region_state(pid, false) : @last_region
        return r.merge("inside" => true) if r
        whole_region
      end

      # Nowhere to point yet (a prologue, a save loaded indoors): the game's
      # first region map, without a marker.
      def whole_region
        return @whole_region if defined?(@whole_region)
        pic = region_picture(0)
        @whole_region = pic && {
          "x" => 0, "y" => 0, "nomark" => true, "inside" => true, "picture" => pic, "points" => region_points(0),
          "square" => t { ::UI::TownMap::SQUARE_WIDTH } || t { ::PokemonRegionMap_Scene::SQUAREWIDTH } ||
                      t { ::PokemonRegionMapScene::SQUAREWIDTH } || 16,
          "name" => str(t { ::GameData::TownMap.get(0).name } || "")
        }
      rescue StandardError
        @whole_region = nil
      end

      def map_name(id)
        n = t { pbGetMapNameFromId(id) } || t { $game_map.name }
        if n.nil? || n.to_s.empty?
          @infos ||= t { load_data("Data/MapInfos.rxdata") } || {}
          n = t { @infos[id].name }
        end
        str(n)
      end

      # One letter per tile: # wall, . floor, g grass, w water, l ledge.
      # Made a few rows per frame (a few milliseconds at most), so walking
      # into a new town or route never pauses for it, and made only once per
      # map in a session: walking back and forth between a town and a route
      # reuses the grid already written.
      def grid_step(id)
        @grids_done ||= {}
        if @grids_done.key?(id)
          @grid_id = id
          @grid_kinds = @grids_done[id]
          return
        end
        m = $game_map
        b = @grid_build
        if b.nil? || b[:id] != id
          b = @grid_build = { :id => id, :rows => [], :y => 0,
                              :pass => t { m.passages } || t { m.instance_variable_get(:@passages) },
                              :prio => t { m.priorities } || t { m.instance_variable_get(:@priorities) } }
        end
        data = m.data
        pass = b[:pass]
        prio = b[:prio]
        started = Time.now
        while b[:y] < m.height
          y = b[:y]
          row = +""
          m.width.times do |x|
            kind = terrain_kind(t { m.terrain_tag(x, y) })
            if kind
              row << kind
              next
            end
            open = true
            if pass && prio
              [2, 1, 0].each do |i|
                tile = data[x, y, i]
                next if tile.nil? || tile == 0
                p = pass[tile].to_i
                if p & 0x0f == 0x0f
                  open = false
                  break
                end
                break if prio[tile].to_i == 0
              end
            else
              open = t { m.passable?(x, y, 0) } != false
            end
            row << (open ? "." : "#")
          end
          b[:rows] << row
          b[:y] += 1
          break if Time.now - started > 0.006
        end
        return if b[:y] < m.height
        rows = b[:rows]
        put("map-#{id}.txt", rows.join("\n"))
        @grid_kinds = rows.join.chars.uniq.join
        @grids_done[id] = @grid_kinds
        @grid_id = id
        @grid_build = nil
      rescue StandardError
        @grids_done[id] = nil if @grids_done
        @grid_build = nil
      end

      # The region's Town Map picture and where the player is on it, in map
      # squares (fractions while walking, so the marker can glide).
      def region_state(id, follow = true)
        pos = t { ::GameData::MapMetadata.get(id).town_map_position } ||
              t { pbGetMetadata(id, ::MetadataMapPosition) } ||
              t { $cache.mapdata[id].MapPosition } # Reborn-team games
        return nil unless pos.is_a?(Array) && pos.size >= 3
        region = pos[0].to_i
        x = pos[1].to_f
        y = pos[2].to_f
        size = t { ::GameData::MapMetadata.get(id).town_map_size } || t { pbGetMetadata(id, ::MetadataMapSize) } ||
               t { $cache.mapdata[id].MapSize }
        if follow && size.is_a?(Array) && size[0].to_i > 0
          sw = size[0].to_i
          sh = (size[1].to_s.length.to_f / sw).ceil
          x += $game_player.x.to_f * sw / [$game_map.width, 1].max if sw > 1
          y += $game_player.y.to_f * sh / [$game_map.height, 1].max if sh > 1
        end
        pic = region_picture(region)
        return nil unless pic
        sq = t { ::UI::TownMap::SQUARE_WIDTH } || t { ::PokemonRegionMap_Scene::SQUAREWIDTH } ||
             t { ::PokemonRegionMapScene::SQUAREWIDTH } || 16
        { "x" => x.round(2), "y" => y.round(2), "square" => sq, "picture" => pic, "points" => region_points(region),
          "name" => str(t { ::GameData::TownMap.get(region).name } || "") }
      rescue StandardError
        nil
      end

      # The places on the Town Map (towns, routes, caves) with their squares,
      # written once per region for the app to show names when tapped.
      def region_points(region)
        @region_points ||= {}
        return @region_points[region] if @region_points.key?(region)
        pts = t { ::GameData::TownMap.get(region).point } || t { pbLoadTownMapData[region][2] } ||
              t { load_data("Data/town_map.dat")[region][2] } || t { load_data("Data/townmap.dat")[region][2] } ||
              t { a = $cache.town_map[region]; a.is_a?(Array) ? a[2] : nil } || reborn_points || []
        list = pts.map do |pt|
          next nil unless pt.is_a?(Array) && pt.size >= 3
          [pt[0].to_i, pt[1].to_i, str(pt[2]), pt[3] ? str(pt[3]) : ""]
        end.compact
        name = "region-#{region}.json"
        put(name, MiniJSON.write(list))
        @region_points[region] = name
      rescue StandardError
        @region_points[region] = nil
      end

      # Reborn-team games: $cache.town_map holds each region (by number, with
      # :filename) and each place on it (by [x, y], with a name).
      def reborn_points
        tm = t { $cache.town_map }
        return nil unless tm.is_a?(Hash)
        tm.select { |k, _| k.is_a?(Array) && k.size >= 2 }.map do |(x, y), v|
          [x, y, (t { v.name } || (v.is_a?(Hash) ? v[:name] : nil) || "").to_s, ""]
        end
      end

      def region_picture(region)
        @region_pics ||= {}
        return @region_pics[region] if @region_pics.key?(region)
        file = t { ::GameData::TownMap.get(region).filename }
        file ||= t { pbLoadTownMapData[region][1] }
        file ||= t { load_data("Data/townmap.dat")[region][1] }
        file ||= t { r = $cache.town_map[region]; r.is_a?(Hash) ? r[:filename] : (t { r.filename } || r[1]) }
        path = nil
        if file
          ["Graphics/UI/Town Map/#{file}", "Graphics/UI/Town Map/Regions/#{file}", "Graphics/Pictures/#{file}", "Graphics/Pictures/RegionMap/#{file}"].each do |p|
            base = p.sub(/\.png\z/i, "")
            if t { File.file?(base + ".png") } || t { File.file?(base) }
              path = t { File.file?(base + ".png") } ? base + ".png" : base
              break
            end
          end
          path ||= "Graphics/Pictures/#{file}"
        end
        @region_pics[region] = path ? icon_for(path, true) : nil
      end

      def terrain_kind(tag)
        return nil if tag.nil?
        if tag.is_a?(Integer)
          return nil if tag == 0
          return "w" if t { ::PBTerrain.isSurfable?(tag) }
          return "l" if t { ::PBTerrain.isLedge?(tag) }
          return "g" if t { ::PBTerrain.isGrass?(tag) }
          return nil
        end
        return "w" if t { tag.can_surf }
        return "l" if t { tag.ledge }
        return "g" if t { tag.land_wild_encounters } || t { tag.shows_grass_rustle }
        nil
      end

      # -- The party ----------------------------------------------------------
      def player
        t { $player } || t { $Trainer }
      end

      def trainer_state
        pl = player
        return {} unless pl
        badges = t { pl.badge_count } || t { pl.numbadges } || t { pl.badges.count(true) }
        { "name" => str(t { pl.name }), "money" => t { pl.money }, "badges" => badges }
      end

      def party_state
        pl = player
        list = (pl && t { pl.party }) || []
        @party_cache ||= {}
        list.compact[0, 6].map do |pk|
          sig = [pk.object_id, t { pk.species }, t { pk.level }, t { pk.hp }, t { pk.exp }, t { pk.status },
                 t { pk.item }, t { pk.moves.map { |m| [t { m.id } || t { m.move }, t { m.pp }] } }, t { pk.name }, t { pk.form }]
          c = @party_cache[pk.object_id]
          # A missing picture is tried again a few times, then the card is
          # kept as it is: some games' pictures never load here, and making
          # the whole card again every 2 s was a steady stutter (Gadir Deluxe).
          if c && c[0] == sig
            retry_pic = c[1]["sprite"].nil? && !c[1]["egg"] && !@slow_loader && (c[2] || 0) < 3
            next c[1] unless retry_pic
          end
          tries = c && c[0] == sig ? (c[2] || 0) + 1 : 0
          h = pokemon(pk)
          h["sprite"] = party_sprite(pk) unless h["egg"]
          @party_cache[pk.object_id] = [sig, h, tries]
          h
        end
      end

      # The Pokémon's battle picture, made by the game's own sprite loader (so
      # fusions and custom sprites look as they do in battle). Copied out once
      # per look, a few rows a frame.
      # Pokémon pictures saved by earlier sessions can be stale (a game that
      # downloads its sprites shows "?" until the download is done), so they
      # are made again once per session.
      def sweep_sprites
        return if @sprites_swept
        @sprites_swept = true
        fresh = !(::File.file?("#{DIR}/icons/sprites-v2") rescue false)
        (::Dir.entries("#{DIR}/icons") rescue []).each do |f|
          next unless f.start_with?("battle_") || (fresh && f.start_with?("front_"))
          (::File.delete("#{DIR}/icons/#{f}") rescue nil)
        end
        (::File.open("#{DIR}/icons/sprites-v2", "wb") { |x| x.write("1") } rescue nil) if fresh
      end

      def party_sprite(pk)
        sweep_sprites
        sp = t { pk.species }
        key = "front_#{sp.to_s.gsub(/[^A-Za-z0-9_]/, '_')}_#{t { pk.form } || 0}_#{t { pk.gender } || 0}_#{(t { pk.shiny? } || t { pk.isShiny? }) ? 1 : 0}"
        key += "_#{t { pk.head_id } || ''}_#{t { pk.body_id } || ''}" if pk.respond_to?(:head_id)
        out = "icons/#{key[0, 90]}.raw"
        @sprite_cache ||= {}
        return @sprite_cache[out] if @sprite_cache.key?(out)
        unless t { File.file?("#{DIR}/#{out}") }
          return nil if @slow_loader
          started = Time.now
          anim = t { ::GameData::Species.sprite_bitmap_from_pokemon(pk) } || t { pbLoadPokemonBitmap(pk) }
          if Time.now - started > 0.4
            # This game's own sprite loader is slow (it may build or download
            # the picture): don't hold the game up for the companion again.
            @slow_loader = true
            FanDex.log(format("Companion: party picture took %.1f s, using small icons instead", Time.now - started))
          end
          bmp = anim && (t { anim.bitmap } || (anim.is_a?(::Bitmap) ? anim : nil))
          return (@sprite_cache[out] = nil) unless bmp
          @icon_queue ||= []
          @icon_queue << [bmp, out, false, nil, anim] unless @icon_queue.any? { |q| q[1] == out }
        end
        @sprite_cache[out] = { "raw" => out, "whole" => true }
      rescue StandardError
        nil
      end

      # Names are looked up once and remembered: some games (Infinite Fusion)
      # read their data files again on every lookup.
      def name_of(kind, x)
        return nil if x.nil?
        if x.respond_to?(:name) && !x.is_a?(Integer) && !x.is_a?(Symbol)
          n = str(x.name)
          return kind == "Type" ? english_type(n) : n
        end
        @names ||= {}
        k = [kind, x]
        return @names[k] if @names.key?(k)
        @names.clear if @names.size > 5000
        n = name_lookup(kind, x)
        n = english_type(n) if kind == "Type" && n
        @names[k] = n
      end

      # Type names from Spanish, French, Italian, German and Portuguese copies of
      # Essentials, in English, so the companion's colours, cards and matchups
      # know them ("Fuego" -> "Fire").
      TYPES_EN = {}
      {
        "Normal" => %w[normal], "Fire" => %w[fuego feu fuoco feuer fogo],
        "Water" => %w[agua eau acqua wasser], "Grass" => %w[planta plante erba pflanze grama],
        "Electric" => %W[el\u00e9ctrico electrico \u00e9lectrik electrik elettro elektro el\u00e9trico eletrico],
        "Ice" => %w[hielo glace ghiaccio eis gelo],
        "Fighting" => %w[lucha combat lotta kampf lutador], "Poison" => %w[veneno poison veleno gift],
        "Ground" => %w[tierra sol terra boden], "Flying" => %w[volador vol volante flug voador],
        "Psychic" => %W[ps\u00edquico psiquico psy psico psycho],
        "Bug" => %W[bicho insecte coleottero k\u00e4fer kafer inseto],
        "Rock" => %w[roca roche roccia gestein pedra], "Ghost" => %w[fantasma spectre spettro geist],
        "Dragon" => %W[drag\u00f3n dragon drago drache drag\u00e3o dragao],
        "Dark" => %W[siniestro t\u00e9n\u00e8bres tenebres buio unlicht sombrio],
        "Steel" => %W[acero acier acciaio stahl a\u00e7o aco], "Fairy" => %W[hada f\u00e9e fee folletto feen fada]
      }.each do |en, words|
        words.each { |w| [w, w.capitalize, w.upcase].each { |v| TYPES_EN[v] = en } }
      end
      TYPES_EN.freeze

      # Only a plain lookup while the game runs: some old games (Pokemon Z)
      # change String methods like gsub and downcase, and calling them from
      # here froze the start of a battle (#77-81). The spellings above are
      # worked out once, before the game's scripts load.
      def english_type(name)
        name.is_a?(::String) ? (TYPES_EN[name] || name) : name
      end

      def name_lookup(kind, x)
        g = t { Object.const_get("GameData").const_get(kind).get(x).name }
        return str(g) if g
        old = { "Type" => "PBTypes", "Move" => "PBMoves", "Nature" => "PBNatures",
                "Ability" => "PBAbilities", "Item" => "PBItems" }[kind]
        n = old && t { Object.const_get(old).getName(x) }
        return str(n) if n
        # Reborn-team games keep their data in $cache, keyed by short codes
        # like :EMBER.
        slot = { "Move" => :moves, "Ability" => :abil, "Item" => :items, "Type" => :types,
                 "Nature" => :natures }[kind]
        c = slot && t { $cache.send(slot)[x] }
        c = t { c.name } || (c.is_a?(Hash) ? c[:name] : nil) if c
        return str(c) if c
        # Last resort: make the code itself readable (:FIRE_FANG -> "Fire Fang").
        x.is_a?(Symbol) ? x.to_s.split("_").map(&:capitalize).join(" ") : nil
      end

      def pokemon(pk)
        egg = t { pk.egg? } || t { pk.isEgg? } || false
        types = t { pk.types } || [t { pk.type1 }, t { pk.type2 }]
        types = types.compact.map { |x| name_of("Type", x) }.compact.uniq
        status = t { pk.status }
        status = status.is_a?(Integer) ? OLD_STATUS[status] : status.to_s.downcase
        moves = (t { pk.moves } || []).compact.map do |mv|
          id = t { mv.id } || t { mv.move }
          next nil if id.nil? || id == 0
          { "name" => name_of("Move", id), "type" => name_of("Type", t { mv.type }),
            "pp" => t { mv.pp }, "max" => t { mv.total_pp } || t { mv.totalpp } }
        end.compact
        species = t { pk.species_name } || t { pk.speciesName } || name_of("Species", t { pk.species }) ||
                  t { ::PBSpecies.getName(pk.species) }
        item = t { pk.item }
        item = nil if item == 0
        {
          "name" => str(t { pk.name }), "species" => str(species), "level" => t { pk.level },
          "hp" => t { pk.hp }, "max" => t { pk.totalhp }, "status" => status,
          "egg" => egg, "shiny" => (t { pk.shiny? } || t { pk.isShiny? }) ? true : false,
          "gender" => t { pk.gender }, "types" => types, "moves" => moves,
          "nature" => name_of("Nature", t { pk.nature }), "ability" => name_of("Ability", t { pk.ability }),
          "item" => name_of("Item", item),
          "stats" => [t { pk.totalhp }, t { pk.attack }, t { pk.defense }, t { pk.spatk }, t { pk.spdef }, t { pk.speed }],
          "iv" => six(t { pk.iv }), "ev" => six(t { pk.ev }), "nature_up_down" => nature_stats(t { pk.nature }),
          "icon" => icon(pk, egg), "abilities" => ability_choices(pk)
        }
      end

      # The abilities this Pokemon's species can have, for the editor:
      # [{"name", "pick"}], pick being what the game expects back.
      def ability_choices(pk)
        out = []
        if (list = t { pk.getAbilityList })            # Essentials v16-v18: [[id, index], ...]
          list.each { |id, idx| out << { "name" => name_of("Ability", id), "pick" => idx } }
        elsif (sd = t { pk.species_data })               # v19+
          ((t { sd.abilities } || []) + (t { sd.hidden_abilities } || [])).uniq.each do |a|
            out << { "name" => name_of("Ability", a), "pick" => a.to_s }
          end
        end
        out.reject { |h| h["name"].nil? }
      rescue StandardError
        []
      end

      # Which stat the nature raises and lowers, as places in HP/Atk/Def/SpA/SpD/Spe.
      def nature_stats(n)
        return nil if n.nil?
        order = { :ATTACK => 1, :DEFENSE => 2, :SPECIAL_ATTACK => 3, :SPECIAL_DEFENSE => 4, :SPEED => 5 }
        ch = t { n.stat_changes } || t { ::GameData::Nature.get(n).stat_changes }
        if ch.is_a?(Array)
          up = ch.find { |c| c[1].to_i > 0 }
          down = ch.find { |c| c[1].to_i < 0 }
          return nil unless up && down
          return [order[up[0]], order[down[0]]]
        end
        if n.is_a?(Integer)
          old = [1, 2, 5, 3, 4] # Atk, Def, Spe, SpA, SpD
          u = n / 5
          d = n % 5
          return u == d ? nil : [old[u], old[d]]
        end
        nil
      end

      # v19+ keeps IVs/EVs by stat name; older versions in a list with speed 4th.
      def six(v)
        return nil if v.nil?
        return STAT_KEYS.map { |k| v[k] } if v.is_a?(Hash)
        [v[0], v[1], v[2], v[4], v[5], v[3]]
      end

      # The app shows the game's own party icon. Loose files it reads itself;
      # icons packed inside the game's archive are copied out here, a pixel at
      # a time, one icon per frame.
      # The small party-style picture of a species (for the Wild tab)
      def species_icon(sp)
        path = t { ::GameData::Species.icon_filename(sp) }
        if path.nil? && sp.is_a?(Integer)
          # Older Essentials: Graphics/Icons/icon025.png
          plain = format("Graphics/Icons/icon%03d", sp)
          path = plain if t { FanDex::Paths.fix("#{plain}.png") }.then { |f| f && t { File.file?(f) } }
        end
        path ||= t { pbCheckPokemonIconFiles([sp, false, false, 0, false], false) }
        path ||= code_icon(sp)
        if (@wild_icon_logs = (@wild_icon_logs || 0) + 1) <= 3
          FanDex.log("Wild picture for #{sp.inspect}: #{path.inspect}")
        end
        icon_for(path)
      rescue StandardError
        nil
      end

      def icon(pk, egg)
        icon_for(t { ::GameData::Species.icon_filename_from_pokemon(pk) } || t { pbPokemonIconFile(pk) } ||
                 code_icon(t { pk.species }, pk, egg))
      end

      # Reborn-team games keep species as codes (:TORCHIC) and their icons as
      # Graphics/Icons/torchic.png (torchicf, torchic_1, torchicegg...); their
      # own icon lookup only knows numbers, so it finds nothing for us.
      def code_icon(sp, pk = nil, egg = false)
        return nil unless sp.is_a?(Symbol)
        base = "Graphics/Icons/#{sp.to_s.downcase}"
        form = (t { pk.form } || 0).to_i
        female = pk && (t { pk.isFemale? } || t { pk.female? })
        names = []
        names << "#{base}_#{form}" if form > 0
        names << "#{base}f" if female
        names << base
        names = names.map { |n| "#{n}egg" } + names if egg
        names.find { |n| t { f = FanDex::Paths.fix("#{n}.png"); f && File.file?(f) } } || names.last
      end

      # Looked up once per picture: checking files costs the game time.
      def icon_for(path, whole = false)
        return nil if path.nil? || path.to_s.empty?
        path = path.to_s
        @icon_cache ||= {}
        hit = @icon_cache[path]
        return hit if hit
        @icon_cache[path] = icon_lookup(path, whole)
      end

      def icon_lookup(path, whole)
        loose = [path, "#{path}.png"].map { |p| FanDex::Paths.fix(p) }.find { |p| t { File.file?(p) } }
        return { "file" => loose, "whole" => whole } if loose
        key = path.gsub(/[^A-Za-z0-9_-]/, "_")[-80, 80] || path.gsub(/[^A-Za-z0-9_-]/, "_")
        out = "icons/#{key}.raw"
        unless t { File.file?("#{DIR}/#{out}") }
          @icon_queue ||= []
          @icon_queue << [path, out, whole] unless @icon_queue.any? { |q| q[1] == out }
        end
        { "raw" => out, "whole" => whole }
      end

      # Copies pictures packed in the game's archive out for the app, a few
      # rows a frame so the game never stalls (big pictures like the region
      # map take a few seconds in the background).
      def export_icon
        return if @icon_queue.nil? || @icon_queue.empty?
        job = @icon_queue.first
        path, out, whole, rect, owner = job
        unless @exporting && @exporting[:out] == out
          given = path.is_a?(::Bitmap)
          bmp = given ? path : t { ::Bitmap.new(path) }
          if bmp.nil? || t { bmp.disposed? }
            @icon_queue.shift
            return
          end
          x0 = 0
          y0 = 0
          h = bmp.height
          w = whole ? bmp.width : [bmp.width, h].min
          # The cut-out rectangle may be a Rect or a plain [x, y, w, h] copy.
          # A sprite's own src_rect keeps changing (sprite sheets, 2.5D
          # sprites), so battle_sprite hands over a copy made at the time.
          # A rectangle that is empty or sits outside the picture is ignored
          # and the whole picture is copied instead: a zero-size copy made
          # the companion show an empty square.
          rx, ry, rw, rh = rect.is_a?(Array) ? rect.map(&:to_i) : (rect ? [t { rect.x }.to_i, t { rect.y }.to_i, t { rect.width }.to_i, t { rect.height }.to_i] : [0, 0, 0, 0])
          if rw > 0 && rh > 0 && rx >= 0 && ry >= 0 && rx < bmp.width && ry < bmp.height
            x0 = rx
            y0 = ry
            w = [rw, bmp.width - x0].min
            h = [rh, bmp.height - y0].min
          end
          if w <= 0 || h <= 0
            # Nothing to copy (an empty picture): note it as blank and move on.
            (@blank_out ||= {})[out] = true
            t { bmp.dispose } unless given
            t { owner.dispose } if owner
            @icon_queue.shift
            return
          end
          # Big pictures (some games draw battlers at 3x) are copied at about
          # 96 pixels across, which is plenty for the companion.
          # Any big picture (a battler cut from a large sprite sheet) is
          # copied at about 160 pixels: copying every pixel took minutes.
          step = owner ? [(w / 96.0).floor, 1].max : [([w, h].max / 160.0).floor, 1].max
          @exporting = { :out => out, :bmp => bmp, :w => w / step, :h => h / step, :step => step, :y => 0, :bytes => [],
                         :x0 => x0, :y0 => y0, :given => given, :owner => owner }
        end
        e = @exporting
        rows = [[4096 / [e[:w], 1].max, 1].max, e[:h] - e[:y]].min
        rows.times do
          y = e[:y]
          e[:w].times do |x|
            st = e[:step] || 1
            c = e[:bmp].get_pixel(e[:x0] + x * st, e[:y0] + y * st)
            e[:bytes] << c.red.to_i << c.green.to_i << c.blue.to_i << c.alpha.to_i
            e[:seen] = true if c.alpha.to_i > 0
          end
          e[:y] += 1
        end
        return if e[:y] < e[:h]
        t { e[:bmp].dispose } unless e[:given]
        t { e[:owner].dispose } if e[:owner]
        Dir.mkdir("#{DIR}/icons") unless File.directory?("#{DIR}/icons")
        File.open("#{DIR}/#{out}.tmp", "wb") { |f| f.write("FDXI" + [e[:w], e[:h]].pack("NN") + e[:bytes].pack("C*")) }
        File.rename("#{DIR}/#{out}.tmp", "#{DIR}/#{out}")
        (@blank_out ||= {})[out] = true unless e[:seen]
        @exporting = nil
        @icon_queue.shift
        @last = nil
      rescue StandardError
        @exporting = nil
        @icon_queue.shift if @icon_queue
        nil
      end
    end
  end

  module Companion
    class << self
      attr_accessor :battle

      # -- Battles ------------------------------------------------------------
      # Remember the battle while it runs (pbStartBattle runs the whole battle).
      def battles_done
        @battles_done ||= 0
      end

      attr_writer :battles_done

      # Pokédex counts: Infinite Fusion's Pokédex is huge, so counting it
      # takes long. They only change in battles, so count again only after a
      # battle or on a new map.
      def dex_counts(pl)
        sig = [t { $game_map.map_id }, battles_done]
        return @dex_counts[1] if @dex_counts && @dex_counts[0] == sig
        seen = t { pl.pokedex.seen_count } || t { pl.pokedexSeen } || 0
        owned = t { pl.pokedex.owned_count } || t { pl.pokedexOwned } || 0
        @dex_counts = [sig, [seen, owned]]
        [seen, owned]
      end

      def hook_battle
        return if @battle_hooked
        @battle_tries = (@battle_tries || 0) + 1
        return unless @battle_tries % 30 == 1
        klasses = []
        klasses << ::Battle if defined?(::Battle) && ::Battle.is_a?(Class)
        klasses << ::PokeBattle_Battle if defined?(::PokeBattle_Battle) && ::PokeBattle_Battle.is_a?(Class)
        klasses.each do |k|
          next unless k.method_defined?(:pbStartBattle)
          next if (@battle_wrapped ||= {})[k]
          @battle_wrapped[k] = true
          FanDex.wrap_method(k, :pbStartBattle,
                             before: ->(o, _a) { FanDex::Companion.battle = o; FanDex::Companion.chooser = nil; FanDex::Companion.new_swap; FanDex.watch_loop },
                             after: ->(_o) { FanDex::Companion.battle = nil; FanDex::Companion.battles_done += 1 })
        end
        @battle_hooked = true unless klasses.empty?
        hook_battle_requests
        guard_randomizer
        FanDex.memo_move_classes
      rescue StandardError
        @battle_hooked = true
      end

      # Randomizer safety net (Pokemon Z's RandomMain): find_valid_move rolls
      # random moves until invalid_move? accepts one. After loading a save
      # it turned every move down, forever (#84). Note why the first few were
      # turned down, and after 3000 in a row hand back a plain move so the
      # game carries on.
      def guard_randomizer
        return if @rand_guarded
        @rand_guarded = true
        o = ::Object
        return unless (o.private_method_defined?(:find_valid_move) || o.method_defined?(:find_valid_move)) &&
                      (o.private_method_defined?(:invalid_move?) || o.method_defined?(:invalid_move?))
        FanDex.wrap_around(o, :invalid_move?, tag: :rand) do |nxt, a, b|
          r = nxt.call(*a, &b)
          FanDex::Companion.rand_note(a) if r
          if r && (FanDex::Companion.rand_rejects += 1) > 3000
            raise FanDex::RandomizerStuck
          end
          r
        end
        FanDex.wrap_around(o, :find_valid_move, tag: :rand) do |nxt, a, b|
          FanDex::Companion.rand_rejects = 0
          begin
            nxt.call(*a, &b)
          rescue FanDex::RandomizerStuck
            FanDex::Companion.rand_fallback
          end
        end
        FanDex.log("Randomizer safety net ready")
      rescue StandardError => e
        FanDex.log("Randomizer safety net skipped: #{e.class}")
      end

      attr_writer :rand_rejects
      def rand_rejects
        @rand_rejects ||= 0
      end

      def rand_note(args)
        @rand_notes = (@rand_notes || 0) + 1
        return unless @rand_notes <= 6
        mv = args[1]
        id = (mv.respond_to?(:id) && !mv.is_a?(::Integer)) ? (mv.id rescue mv) : mv
        md = (::PBMoveData.new(id) rescue nil)
        name = (::PBMoves.getName(id) rescue "error")
        bl = (::RandomizedChallenge::MOVEBLACKLIST.include?(id) rescue "?")
        FanDex.log("Randomizer turned down move #{id.inspect} (#{id.class}): name #{name.inspect}, data #{md ? 'ok' : 'none'}, " \
                   "power #{(md.basedamage rescue '?').inspect}, type #{(md.type rescue '?').inspect}, blacklisted #{bl}, " \
                   "args #{args.map { |x| x.is_a?(::Array) ? "list(#{x.size})" : x.inspect[0, 20] }.join(', ')}, " \
                   "PBMoves.maxValue #{(::PBMoves.maxValue rescue 'error').inspect}")
      rescue StandardError => e
        FanDex.log("Randomizer note failed: #{e.class}")
      end

      def rand_fallback
        @rand_fallbacks = (@rand_fallbacks || 0) + 1
        mv = nil
        %i[TACKLE PLACAJE POUND DESTRUCTOR SCRATCH ARANAZO].each do |c|
          mv = (::PBMoves.const_get(c) rescue nil)
          break if mv
        end
        mv ||= 1
        FanDex.log("Randomizer turned down 3000 moves in a row; gave move #{mv} instead (#{@rand_fallbacks} times so far)") if @rand_fallbacks <= 5
        mv
      end

      # Switch the loop finder on as soon as a battle is asked for: Pokemon Z
      # froze between "The wild Bidoof attacks!" and the battle scene (#81).
      def hook_battle_requests
        return if @requests_hooked
        @requests_hooked = true
        %i[pbWildBattle pbDoubleWildBattle pbTrainerBattle pbDoubleTrainerBattle pbBattleAnimation pbPrepareBattle].each do |nm|
          [::Object, ::Kernel.singleton_class].each do |owner|
            next unless owner.private_method_defined?(nm) || owner.method_defined?(nm)
            next if (@req_wrapped ||= {})[[owner, nm]]
            @req_wrapped[[owner, nm]] = true
            FanDex.wrap_method(owner, nm, before: ->(_o, _a) { FanDex.watch_loop })
          end
        end
      rescue StandardError
        nil
      end

      def battle_state
        b = @battle
        return nil unless b
        list = t { b.battlers } || []
        foes = []
        mine = nil
        # The first foe still standing: the move buttons estimate damage on it.
        target = nil
        ch = FanDex::Companion.chooser
        ch = nil unless ch.is_a?(Integer) && ch.even? && ch < list.length && list[ch] && !t { list[ch].fainted? }
        targets = []   # every foe still standing, in the same order as "foes" below
        list.each_with_index { |x, i| targets << x if i.odd? && x && !t { x.fainted? } && t { x.hp }.to_i > 0 }
        target = targets.first
        list.each_with_index do |x, i|
          next if x.nil? || t { x.fainted? } || t { x.hp }.to_i <= 0
          types = battler_types(x).map { |y| name_of("Type", y) }.compact.uniq
          info = { "name" => str(t { x.name }), "level" => t { x.level }, "hp" => t { x.hp }, "max" => t { x.totalhp },
                   "types" => types, "status" => status_name(t { x.status }),
                   "spd" => (t { x.pbSpeed } || t { x.speed }) }
          if i.odd?
            pk = t { x.pokemon }
            if pk
              info["info"] = t { pokemon(pk) }
              info["ability"] = name_of("Ability", t { x.ability } || t { pk.ability })
            end
            info["sprite"] = battle_sprite(b, i, t { x.species } || t { pk.species }, pk)
            foes << info
          elsif mine.nil? && (ch.nil? || ch == i)
            info["moves"] = (t { x.moves } || []).compact.map do |m|
              id = t { m.id } || t { m.move }
              next nil if id.nil? || id == 0
              cat = t { m.category }
              cat = %w[physical special status][cat] if cat.is_a?(Integer)
              power = t { m.power } || t { m.baseDamage } || t { m.base_damage } || t { m.basedamage }
              { "name" => name_of("Move", id), "type" => name_of("Type", t { m.type }),
                "power" => power, "cat" => cat.to_s.downcase, "pp" => t { m.pp }, "max" => t { m.total_pp } || t { m.totalpp },
                "dmg" => (t { damage_range(x, target, t { m.type }, power, cat.to_s.downcase) } if target),
                # The same estimate against each foe (a double battle has two).
                "dmgs" => targets.map { |tg| t { damage_range(x, tg, t { m.type }, power, cat.to_s.downcase) } },
                "prio" => (t { m.priority } || 0) }
            end.compact
            mine = info
          end
        end
        # Worked out only while the player is choosing (not in the middle of a
        # turn's animations); the last answer stands until then.
        @swap = t { swap_state(list, targets) } if @party_open || @menu_open || @swap.nil?
        { "wild" => (t { b.wildBattle? } ? true : false), "foes" => foes, "mine" => mine,
          "swap" => @swap, "picking" => (@party_open ? true : false) }
      end

      # -- Who to switch to ---------------------------------------------------
      def new_swap
        @swap = @swap_sig = @swap_last = nil
        @party_open = false
      end

      # The battle's party screen is open (set by the hook below).
      attr_reader :party_open
      def party_open=(on)
        @party_open = on
        # Made right away, even in a game whose battle data is made less often.
        @part_at.delete("battle") if on && @part_at
      end

      # Every party member that can fight, best choice first. "take" is how hard
      # the foe's own types hit it, "moves" what each of its moves would do. The
      # foe's actual moves are not used: the player can't see them either.
      def swap_state(list, targets)
        return nil if targets.empty?
        mates = ((t { player.party }) || []).compact[0, 6]
        out = {}
        list.each_with_index { |x, i| (pk = t { x.pokemon }) && out[pk.object_id] = x if i.even? && x }
        sig = [targets.map { |f| [f.object_id, t { f.species }, t { f.hp }, t { f.status }, t { f.stages }.inspect, battler_types(f)] },
               mates.map { |m| [m.object_id, t { m.hp }, t { m.status }, t { m.level }, t { out[m.object_id].stages }.inspect] }]
        return @swap_last if @swap_sig == sig
        foes = targets.map do |f|
          { :b => f, :types => battler_types(f), :hp => t { f.hp }.to_i, :max => [t { f.totalhp }.to_i, 1].max,
            :spd => (t { f.pbSpeed } || t { f.speed }).to_i }
        end
        rows = []
        mates.each_with_index do |pk, i|
          next if t { pk.egg? } || t { pk.isEgg? } || t { pk.hp }.to_i <= 0
          user = out[pk.object_id] || pk
          types = battler_types(user)
          moves = (t { user.moves } || t { pk.moves } || []).compact.map { |m| move_facts(m) }.compact
          speed = (t { user.pbSpeed } || t { user.speed }).to_i
          score = 0.0
          vs = foes.map do |f|
            take = f[:types].map { |ty| type_mult(ty, types) * (ability_blocks?(user, ty) ? 0 : 1) }.max || 1.0
            hits = moves.map do |m|
              next [m[:name], m[:type], nil, nil, nil] if m[:cat] == "status" || m[:power].to_i <= 0
              x = type_mult(m[:tid], f[:types]) * (ability_blocks?(f[:b], m[:tid]) ? 0 : 1)
              d = m[:pp] == 0 ? nil : t { damage_range(user, f[:b], m[:tid], m[:power], m[:cat]) }
              d = [0, 0] if d && x <= 0
              [m[:name], m[:type], x.round(2), d && d[0], d && d[1]]
            end
            top = hits.each_index.select { |k| hits[k][4] }.max_by { |k| hits[k][3] + hits[k][4] }
            avg = top ? (hits[top][3] + hits[top][4]) / 2.0 : 0
            score += [avg * 100 / [f[:hp], 1].max, 100].min * 0.8
            score += take <= 0 ? 55 : take <= 0.25 ? 45 : take < 1 ? 28 : take < 2 ? 0 : take < 4 ? -35 : -75
            score += 20 if top && hits[top][3] >= f[:hp] && speed > f[:spd]
            { "take" => take.round(2), "best" => top, "moves" => hits, "faster" => speed > f[:spd] }
          end
          score /= foes.size
          score -= (1 - t { pk.hp }.to_f / [t { pk.totalhp }.to_i, 1].max) * 35
          score -= 25 if %w[sleep frozen].include?(status_name(t { pk.status }).to_s)
          rows << { "i" => i, "cur" => out.key?(pk.object_id), "score" => score.round, "vs" => vs }
        end
        rows = rows.each_with_index.sort_by { |h, k| [-h["score"], k] }.map { |h, _k| h }
        FanDex.log("Switch ideas: #{rows.size} party members ranked") unless @swap_logged
        @swap_logged = true
        @swap_sig = sig
        @swap_last = rows
      end

      # A move's type, power and kind, from a battle move or a party move, in any Essentials version.
      def move_facts(m)
        id = t { m.id } || t { m.move }
        return nil if id.nil? || id == 0
        power = t { m.power } || t { m.baseDamage } || t { m.base_damage } || t { m.basedamage }
        cat = t { m.category }
        tid = t { m.type }
        if (power.nil? || cat.nil?) && id.is_a?(Integer)
          if (d = t { ::PBMoveData.new(id) })                  # up to v17
            power ||= t { d.basedamage }
            cat ||= t { d.category }
            tid ||= t { d.type }
          elsif (d = t { pbGetMoveData(id) })                  # v18
            power ||= t { d[::MOVE_BASE_DAMAGE] }
            cat ||= t { d[::MOVE_CATEGORY] }
            tid ||= t { d[::MOVE_TYPE] }
          end
        end
        cat = %w[physical special status][cat] if cat.is_a?(Integer)
        { :name => name_of("Move", id), :type => name_of("Type", tid), :tid => tid, :power => power,
          :cat => cat.to_s.downcase, :pp => t { m.pp } }
      end

      def type_mult(atk, types)
        return 1.0 if atk.nil?
        normal = defined?(::GameData::Type) ? :NORMAL : 0
        one = eff(normal, normal).to_f
        one = 1.0 if one <= 0
        types.inject(1.0) { |m, ty| m * eff(atk, ty).to_f / one }
      end

      # Abilities that make a whole type do nothing.
      TYPE_BLOCKERS = { "Ground" => %i[LEVITATE EARTHEATER], "Water" => %i[WATERABSORB DRYSKIN STORMDRAIN],
                        "Electric" => %i[VOLTABSORB LIGHTNINGROD MOTORDRIVE], "Fire" => %i[FLASHFIRE WELLBAKEDBODY],
                        "Grass" => %i[SAPSIPPER] }.freeze

      def ability_blocks?(x, type)
        names = TYPE_BLOCKERS[name_of("Type", type)] or return false
        ab = t { x.ability_id } || t { x.ability }
        return names.any? { |n| t { ::PBAbilities.const_get(n) } == ab } if ab.is_a?(Integer)
        ab = t { ab.id } unless ab.nil? || ab.is_a?(Symbol)
        names.include?(ab)
      end

      # The foe's picture, copied from the battle screen itself (so fusions and
      # custom sprites come out right), a few rows a frame.
      def battle_sprite(b, i, species, pk = nil)
        sc = t { b.scene }
        sprites = sc && t { sc.instance_variable_get(:@sprites) }
        # "pokemon_1" in newer Essentials, "pokemon1" in older ones (Pokemon Infinity)
        spr = sprites && (sprites["pokemon_#{i}"] || sprites["pokemon#{i}"])
        bmp = spr && t { spr.bitmap }
        # No picture on the battle screen (yet): the species' own picture.
        return battle_fallback(pk, species) unless bmp && !t { bmp.disposed? }
        sweep_sprites
        # Keyed by the picture itself: when the game swaps a "?" for the
        # downloaded sprite mid-battle, the new picture is copied too.
        key = "battle_#{i}_#{bmp.object_id}_#{bmp.width}x#{bmp.height}"
        # Animated battle sprites (Elite Battle DX and similar) hand the
        # sprite a new picture every few frames. Keep the first one unless the
        # picture has stayed the same for a while (a real swap, like a "?"
        # replaced by a downloaded sprite).
        # The same Pokémon with a picture of the same size keeps its first
        # copy for the whole battle: the battle state is only made every few
        # seconds in busy games, so a time limit made the picture vanish and
        # come back while a new copy was made.
        # Animated sprites hand over a new picture every few frames, so two
        # looks a few seconds apart see different pictures: keep the first.
        # A picture that is still the same one on the next look is a real
        # change (a downloaded sprite replacing a stand-in): use that.
        @bs_keys ||= {}
        prev = @bs_keys[i]
        size = [t { bmp.width }, t { bmp.height }]
        oid = bmp.object_id
        if prev && prev[2] == species && prev[3] == size
          # The first copy came out empty (a stand-in still loading): take
          # the new picture.
          blank = @blank_out && @blank_out["icons/#{prev[0][0, 90]}.raw"]
          if prev[0] != key && (prev[4] == oid || blank)
            @bs_keys[i] = [key, @frame, species, size, oid]
          else
            prev[4] = oid
            key = prev[0]
          end
        else
          @bs_keys[i] = [key, @frame, species, size, oid]
        end
        out = "icons/#{key[0, 90]}.raw"
        @bs_tries ||= {}
        have = t { File.file?("#{DIR}/#{out}") }
        if have && @blank_out && @blank_out[out]
          # The copy came out empty (the battle screen had not drawn the
          # picture yet, or this frame of an animated sprite was empty): throw
          # it away and copy again a little later, a few times.
          tr = @bs_tries[out]
          if tr && tr[0] < 4 && @frame.to_i - tr[1].to_i >= 20
            (::File.delete("#{DIR}/#{out}") rescue nil)
            @blank_out.delete(out)
            have = false
          end
        end
        if have
          return { "raw" => out, "whole" => true } unless @blank_out && @blank_out[out]
          # Still empty after the retries: use the species' own picture.
          return battle_fallback(pk, species) || { "raw" => out, "whole" => true }
        end
        tr = (@bs_tries[out] ||= [0, @frame.to_i])
        if tr[0] >= 4 && !@icon_queue.to_a.any? { |q| q[1] == out }
          # Copying keeps failing (the picture is swapped or disposed while it
          # is read): use the species' own picture.
          fb = battle_fallback(pk, species)
          return fb if fb
        end
        unless @icon_queue.to_a.any? { |q| q[1] == out }
          @battle_files ||= []
          @battle_files << out unless @battle_files.include?(out)
          while @battle_files.size > 8
            old = @battle_files.shift
            (::File.delete("#{DIR}/#{old}") rescue nil)
            @bs_tries.delete(old)
          end
          @icon_queue ||= []
          # A copy of the sprite's cut-out rectangle taken now (it is the same
          # object the sprite keeps changing). Every other try copies the
          # whole picture instead, in case the rectangle is what is wrong.
          r = t { spr.src_rect }
          rect = (r && tr[0].even?) ? [t { r.x }.to_i, t { r.y }.to_i, t { r.width }.to_i, t { r.height }.to_i] : nil
          tr[0] += 1
          tr[1] = @frame.to_i
          @icon_queue << [bmp, out, true, rect]
        end
        { "raw" => out, "whole" => true }
      rescue StandardError
        nil
      end

      # The species' own front picture (or small icon) for a foe whose copied
      # battle picture is empty.
      def battle_fallback(pk, species)
        pic = (t { party_sprite(pk) } if pk)
        pic || t { species_icon(species) }
      end

      # Touch battle: the companion leaves a note ("use move 2", "bag", "run")
      # and the game picks it as if the cursor moved there and A was pressed.
      attr_accessor :press_use

      # The app holds F13 and taps a number-pad key: 1 3 5 7 = moves 1-4, 9 = Bag,
      # / = Pokémon, * = Run. (Keys reach the game at once; files can lag.) These
      # were letters, but games use those: move 1 was Q, the speed-up key (Riviera).
      TOUCH_KEYS = { 89 => ["move", 0], 91 => ["move", 1], 93 => ["move", 2], 95 => ["move", 3],
                     97 => ["bag", 0], 84 => ["party", 0], 85 => ["run", 0] }

      def touch_keys
        return unless defined?(::Input) && ::Input.respond_to?(:fandex_pressex?)
        held = ::Input.fandex_pressex?(104)
        @touch_down ||= {}
        TOUCH_KEYS.each do |code, (act, idx)|
          down = held && ::Input.fandex_pressex?(code)
          if down && !@touch_down[code]
            @pending = { "act" => act, "index" => idx }
            @pending_since = @frame
            hook_use_button
          end
          @touch_down[code] = down
        end
      end

      def battle_command
        touch_keys if @battle
        hook_battle_menus(t { @battle.scene }) if @battle && !@menus_hooked
        if false
          f = "#{DIR}/cmd.json"
          text = FanDex.shared_read(f)
          if (@battle_diag = (@battle_diag || 0) + 1) == 300
            FanDex.log("Touch battle: listening (#{text ? 'a note is waiting' : 'no note yet'})")
            FanDex.shared_diagnose(f)
          end
          if text && !text.empty?
            @pending = (MiniJSON.parse(text) rescue nil)
            FanDex.shared_delete(f)
            @pending_since = @frame
            hook_use_button
          end
        end
        return unless @pending
        if @battle.nil? || @frame - @pending_since > 400
          @pending = nil
          return
        end
        sc = t { @battle.scene }
        sprites = sc && t { sc.instance_variable_get(:@sprites) }
        return unless sprites
        act = @pending["act"].to_s
        # Newer Essentials: fightWindow / commandWindow; older ones (Pokemon
        # Infinity): fightwindow / commandwindow.
        # Elite Battle DX keeps them on the scene itself (@fightWindow,
        # @commandWindow) and may not show them through .visible, so the
        # battle-menu methods below say which menu is open.
        fight = sprites["fightWindow"] || sprites["fightwindow"] || t { sc.instance_variable_get(:@fightWindow) }
        cmd = sprites["commandWindow"] || sprites["commandwindow"] || t { sc.instance_variable_get(:@commandWindow) }
        hook_battle_menus(sc)
        FanDex.log("Touch battle: #{act} #{@pending['index']} (fight menu #{fight && t { fight.visible } ? 'open' : 'closed'}, command menu #{cmd && t { cmd.visible } ? 'open' : 'closed'})") if (@cmd_logs = (@cmd_logs || 0) + 1) <= 10
        fight_open = @menu_open == :fight || (@menu_open.nil? && fight && t { fight.visible })
        cmd_open = @menu_open == :command || (@menu_open.nil? && cmd && t { cmd.visible })
        if fight && fight_open && act == "move"
          set_index(fight, @pending["index"].to_i)
          @press_use = true
          @pending = nil
        elsif cmd && cmd_open
          target = { "move" => 0, "bag" => 1, "party" => 2, "run" => 3 }[act]
          return (@pending = nil) unless target
          set_index(cmd, target)
          @press_use = true
          @pending = nil unless act == "move"
        end
      rescue StandardError
        @pending = nil
      end

      def set_index(win, n)
        return if t { win.index = n; true }
        win.instance_variable_set(:@index, n)
        t { win.refresh }
      rescue StandardError
        nil
      end

      # Which battle menu is waiting for a choice, told by the scene's own
      # menu methods (works for custom battle screens too).
      attr_accessor :menu_open
      # The battler the game is asking for a choice right now (a double battle asks for each in turn).
      attr_accessor :chooser

      def hook_battle_menus(sc)
        return if @menus_hooked || sc.nil?
        @menus_hooked = true
        klass = sc.class
        { :pbCommandMenuEx => :command, :pbFightMenu => :fight }.each do |m, kind|
          next unless klass.method_defined?(m)
          next if (@menus_wrapped ||= {})[[klass, m]]
          @menus_wrapped[[klass, m]] = true
          FanDex.wrap_method(klass, m,
                             before: ->(_o, a) { FanDex::Companion.menu_open = kind; FanDex::Companion.chooser = a[0] if a[0].is_a?(Integer) },
                             after: ->(_o) { FanDex::Companion.menu_open = nil })
        end
        # The battle's party screen: pbPartyScreen, or pbSwitch in Essentials v17
        # and older. (Its third argument 1 means "send to the Boxes", not a switch.)
        pick = %i[pbPartyScreen pbSwitch].find { |m| klass.method_defined?(m) }
        if pick && !(@menus_wrapped ||= {})[[klass, pick]]
          @menus_wrapped[[klass, pick]] = true
          FanDex.wrap_method(klass, pick,
                             before: ->(_o, a) {
                               FanDex::Companion.chooser = a[0] if a[0].is_a?(Integer)
                               FanDex::Companion.party_open = !(pick == :pbPartyScreen && a[2] == 1)
                             },
                             after: ->(_o) { FanDex::Companion.party_open = false })
        end
        FanDex.log("Touch battle: menus found (#{klass}), party screen #{pick || 'not found'}")
      rescue StandardError => e
        FanDex.log("Touch battle: menu hook skipped (#{e.class})")
      end

      def hook_use_button
        return if @use_hooked
        @use_hooked = true
        use = defined?(::Input::USE) ? ::Input::USE : ::Input::C
        @use_button = use
        # Added after the game's scripts are in: kept in place over whatever the game has now
        # (a layer a plugin prepended stays in front of it; nothing goes through a name).
        FanDex.wrap_inplace_gate(::Input.singleton_class, :trigger?, tag: :touch) do |_o, a|
          if FanDex::Companion.press_use && a[0] == FanDex::Companion.use_button
            FanDex::Companion.press_use = false
            true
          else
            FanDex::GATE_GO
          end
        end
      rescue StandardError
        nil
      end

      def use_button
        @use_button
      end

      # A rough damage range, lowest and highest roll in HP, with the main
      # formula: level, power, the two stats (with their stage changes),
      # same-type bonus, type match-up and burn. Crits, abilities, items and
      # weather aren't counted.
      def damage_range(user, foe, mtype, power, cat)
        power = power.to_i
        return nil if power <= 1 || cat == "status" || mtype.nil?
        phys = cat == "physical"
        a = phys ? (t { user.attack } || t { user.atk }) : (t { user.spatk } || t { user.spAtk })
        dfn = phys ? (t { foe.defense } || t { foe.df }) : (t { foe.spdef } || t { foe.spDef })
        return nil unless a.to_i > 0 && dfn.to_i > 0
        a = a.to_f * stage_mult(user, phys ? :ATTACK : :SPECIAL_ATTACK, phys ? 1 : 4)
        dfn = dfn.to_f * stage_mult(foe, phys ? :DEFENSE : :SPECIAL_DEFENSE, phys ? 2 : 5)
        lvl = t { user.level }.to_i
        base = ((((2 * lvl / 5 + 2) * power * a / dfn).floor / 50).floor + 2).to_f
        stab = (t { user.pbHasType?(mtype) } || battler_types(user).include?(mtype)) ? 1.5 : 1.0
        mult = 1.0
        normal = defined?(::GameData::Type) ? :NORMAL : 0
        one = eff(normal, normal).to_f
        one = 1.0 if one <= 0
        battler_types(foe).each { |ty| mult *= eff(mtype, ty).to_f / one }
        burn = phys && status_name(t { user.status }).to_s.include?("burn") ? 0.5 : 1.0
        hi = (base * stab * mult * burn).floor
        lo = (base * 0.85 * stab * mult * burn).floor
        hi = 1 if hi < 1 && mult > 0
        lo = 1 if lo < 1 && mult > 0
        [lo, hi]
      end

      # A battler's types: newer games have pbTypes, older ones type1/type2.
      def battler_types(x)
        list = t { x.pbTypes(true) } || t { x.pbTypes } || t { x.types } || [t { x.type1 }, t { x.type2 }]
        list.compact.uniq
      end

      def stage_mult(battler, sym, old_index)
        st = t { battler.stages[sym] } || t { battler.stages[old_index] } || 0
        st = st.to_i
        st >= 0 ? (2 + st) / 2.0 : 2.0 / (2 - st)
      end

      def status_name(st)
        st.is_a?(Integer) ? OLD_STATUS[st] : st.to_s.downcase
      end

      # The game's own type chart, written once: how much each type hits each.
      def write_types
        return if @types_written
        ids = []
        if defined?(::GameData::Type)
          t { ::GameData::Type.each { |ty| ids << ty.id unless t { ty.pseudo_type } } }
        elsif defined?(::PBTypes)
          (0..(t { ::PBTypes.maxValue } || 17)).each { |i| ids << i unless t { ::PBTypes.isPseudoType?(i) } }
        end
        return if ids.empty?
        normal = ids.first
        base = eff(normal, normal).to_f
        base = 1.0 if base <= 0
        chart = ids.map { |a| ids.map { |d| (eff(a, d).to_f / base).round(2) } }
        put("types.json", MiniJSON.write({ "names" => ids.map { |i| name_of("Type", i) }, "chart" => chart }))
        @types_written = true
      rescue StandardError
        nil
      end

      def eff(a, d)
        t { ::Effectiveness.calculate(a, d) } || t { ::PBTypes.getCombinedEffectiveness(a, d) } ||
          t { ::PBTypes.getEffectiveness(a, d) } || 1
      end

      # -- Wild Pokémon on this map --------------------------------------------
      def dex_mark(species)
        pl = player
        own = t { pl.pokedex.owned?(species) } || t { pl.owned[species] }
        seen = t { pl.pokedex.seen?(species) } || t { pl.seen[species] }
        own ? "caught" : (seen ? "seen" : "new")
      end

      def species_name(sp)
        name_of("Species", sp) || str(t { ::PBSpecies.getName(sp) })
      end

      # "Where to find": every map's wild Pokemon, built a few maps a frame,
      # once a session, into where.json for the companion's Pokedex.
      # {"species name": [[place, kind, lo, hi, chance], ...]}
      def where_tick
        return if @where_done
        @where_tick = (@where_tick || 0) + 1
        return unless @where_tick > 600 && @where_tick % 3 == 0 # start once the game has settled
        @where_todo ||= begin
          list = []
          if defined?(::GameData::Encounter)
            t { ::GameData::Encounter.each { |e| list << [:new, e] } }
          else
            data = t { load_data("Data/encounters.dat") }
            data.each { |id, v| list << [:old, [id, v]] } if data.is_a?(::Hash)
          end
          @where = {}
          list
        end
        @where_todo.shift(8).each do |kind, e|
          if kind == :new
            place = map_name(t { e.map }) || ""
            (t { e.types } || {}).each do |ek, slots|
              total = slots.sum { |sl| sl[0].to_i }
              total = 1 if total <= 0
              slots.each { |ch, sp, lo, hi| where_add(sp, place, ek.to_s, lo, hi || lo, ch.to_i * 100 / total) }
            end
          else
            id, v = e
            place = map_name(id) || ""
            types = v.is_a?(::Array) ? v[1] : nil
            chances = t { ::EncounterTypes::EnctypeChances }
            names = t { ::EncounterTypes::Names }
            (types || []).each_with_index do |slots, k|
              next unless slots.is_a?(::Array)
              slots.each_with_index do |(sp, lo, hi), j|
                next if sp.nil? || sp == 0
                where_add(sp, place, (names && names[k]).to_s, lo, hi || lo, (chances && chances[k] && chances[k][j]).to_i)
              end
            end
          end
        end
        return unless @where_todo.empty?
        @where_done = true
        put("where.json", MiniJSON.write(@where))
        FanDex.log("Companion: where-to-find list made (#{@where.size} Pokemon)")
      rescue StandardError => e
        @where_done = true
        FanDex.log("Companion: where-to-find skipped: #{e.class}")
      end

      def where_add(sp, place, kind, lo, hi, chance)
        name = species_name(sp)
        return if name.nil? || place.to_s.empty?
        rows = (@where[name] ||= [])
        row = rows.find { |r| r[0] == place && r[1] == kind }
        if row
          row[2] = [row[2], lo.to_i].min; row[3] = [row[3], hi.to_i].max; row[4] += chance.to_i
        elsif rows.size < 40
          rows << [place, kind, lo.to_i, hi.to_i, chance.to_i]
        end
      end

      def wild_state
        id = $game_map.map_id
        pl = player
        key = [id] + dex_counts(pl)
        return @wild[1] if @wild && @wild[0] == key
        out = []
        version = t { $PokemonGlobal.encounter_version } || 0
        enc = t { ::GameData::Encounter.get(id, version) } || t { ::GameData::Encounter.get(id, 0) }
        if enc
          (t { enc.types } || {}).each do |kind, slots|
            rows = {}
            total = slots.sum { |sl| sl[0].to_i }
            total = 1 if total <= 0
            slots.each do |chance, sp, lo, hi|
              r = rows[sp] ||= { "name" => species_name(sp), "chance" => 0, "lo" => lo, "hi" => hi || lo, "mark" => dex_mark(sp), "icon" => species_icon(sp) }
              r["chance"] += chance.to_i * 100 / total
              r["lo"] = [r["lo"], lo].min
              r["hi"] = [r["hi"], hi || lo].max
            end
            out << { "kind" => kind.to_s, "list" => rows.values.sort_by { |r| -r["chance"] } }
          end
        else
          e = t { $PokemonEncounters }
          types = e && t { e.instance_variable_get(:@enctypes) }
          chances = t { ::EncounterTypes::EnctypeChances }
          names = t { ::EncounterTypes::Names }
          if types.is_a?(Array)
            types.each_with_index do |slots, k|
              next unless slots.is_a?(Array) && !slots.empty?
              rows = {}
              slots.each_with_index do |(sp, lo, hi), j|
                next if sp.nil? || sp == 0
                r = rows[sp] ||= { "name" => species_name(sp), "chance" => 0, "lo" => lo, "hi" => hi || lo, "mark" => dex_mark(sp), "icon" => species_icon(sp) }
                r["chance"] += (chances && chances[k] && chances[k][j]).to_i
                r["lo"] = [r["lo"], lo].min
                r["hi"] = [r["hi"], hi || lo].max
              end
              out << { "kind" => (names && names[k]).to_s, "list" => rows.values.sort_by { |r| -r["chance"] } }
            end
          end
        end
        # Only what can really be met here: grass Pokémon need grass on the
        # map, water ones need water (some games keep other lists on a map,
        # such as starters on the first town).
        # (Until this map's grid is made, nothing is left out.)
        grid = @grid_id == id ? @grid_kinds : nil
        out = out.select do |g|
          next true unless grid
          k = g["kind"].to_s.downcase
          if k =~ /rod|water|surf|fish/ then grid.include?("w")
          elsif k =~ /land|grass/ then grid.include?("g")
          else true
          end
        end
        @wild = [key, out] if grid
        out
      rescue StandardError
        []
      end

      # -- Bag ------------------------------------------------------------------
      # Some games keep pocket names from a Spanish copy of Essentials.
      POCKETS_EN = {
        "objetos" => "Items", "objeto" => "Items", "medicinas" => "Medicine", "medicina" => "Medicine",
        "pokeballs" => "Pok\u00e9 Balls", "poke balls" => "Pok\u00e9 Balls", "balls" => "Pok\u00e9 Balls",
        "mt y mo" => "TMs & HMs", "mts y mos" => "TMs & HMs", "mt/mo" => "TMs & HMs", "mt" => "TMs", "mts" => "TMs",
        "maquinas" => "TMs", "discos" => "TMs", "bayas" => "Berries", "correo" => "Mail", "cartas" => "Mail",
        "objeto batalla" => "Battle Items", "objetos batalla" => "Battle Items", "objetos de batalla" => "Battle Items",
        "obj. batalla" => "Battle Items", "objetos clave" => "Key Items", "objeto clave" => "Key Items",
        "obj. clave" => "Key Items", "tesoros" => "Treasures", "ingredientes" => "Ingredients",
        "piedras" => "Stones", "piedras evolutivas" => "Evolution Stones", "otros" => "Other", "varios" => "Other"
      }
      def english_pocket(name)
        key = name.to_s.downcase.strip
        { "\u00e1" => "a", "\u00e9" => "e", "\u00ed" => "i", "\u00f3" => "o", "\u00fa" => "u" }.each { |a, b| key = key.gsub(a, b) }
        POCKETS_EN[key] || name
      end

      def bag_state
        bag = t { $bag } || t { $PokemonBag }
        return [] unless bag
        pockets = t { bag.pockets } || []
        # Only rebuild the list when something in the bag changed.
        sig = pockets.map { |p| p.nil? ? 0 : p.size * 1000 + p.sum { |it| it.is_a?(Array) ? it[1].to_i : 1 } }
        return @bag[1] if @bag && @bag[0] == sig
        names = t { ::Settings.bag_pocket_names } || t { pbPocketNames } || []
        out = []
        # Finding an item's picture can mean hundreds of file checks in older
        # games (a 1.3 s pause in Gadir), so each item's picture is looked up
        # once, and only a few new ones per build; the rest follow next time.
        @item_icon ||= {}
        budget = 6
        pending = false
        pockets.each_with_index do |items, i|
          next if items.nil? || items.empty?
          list = items.map do |it|
            id, qty = it.is_a?(Array) ? it : [it, 1]
            n = name_of("Item", id)
            next nil unless n
            icon = if @item_icon.key?(id)
                     @item_icon[id]
                   elsif budget > 0
                     budget -= 1
                     @item_icon[id] = icon_for(t { ::GameData::Item.icon_filename(id) } || t { pbItemIconFile(id) })
                   else
                     pending = true
                     nil
                   end
            [n, qty.to_i, icon]
          end.compact
          next if list.empty?
          label = names.is_a?(Array) ? names[i] || names[i - 1] : nil
          label = english_pocket(str(label)) if label
          # A pocket holding only Pok\u00e9 Balls is the Poké Ball pocket, whatever
          # name the game left on it.
          balls = items.all? do |it|
            id = it.is_a?(Array) ? it[0] : it
            t { ::GameData::Item.get(id).is_poke_ball? } || t { pbIsPokeBall?(id) }
          end
          label = "Pok\u00e9 Balls" if balls
          out << { "name" => str(label || "Pocket #{i}"), "items" => list }
        end
        @bag = [pending ? nil : sig, out]
        out
      rescue StandardError
        []
      end

      # -- Pokédex ------------------------------------------------------------
      def dex_state
        pl = player
        return nil unless pl
        seen, owned = dex_counts(pl)
        key = [seen, owned]
        if @dex.nil? || @dex[0] != key
          # Built a slice at a time (some games' full list took 7 s in one
          # go and froze the game): at most 40 Pokemon each time round.
          b = @dex_build
          if b.nil? || b[:key] != key
            ids = []
            if defined?(::GameData::Species)
              t do
                each = ::GameData::Species.respond_to?(:each_species) ? :each_species : :each
                ::GameData::Species.send(each) { |sp| ids << sp if t { sp.form }.to_i == 0 }
              end
            elsif defined?(::PBSpecies)
              ids = (1..(t { ::PBSpecies.maxValue } || 0)).to_a
            end
            b = @dex_build = { :key => key, :ids => ids, :i => 0, :list => [] }
          end
          stop = [b[:i] + 40, b[:ids].size].min
          while b[:i] < stop
            sp = b[:ids][b[:i]]
            b[:i] += 1
            if sp.is_a?(Integer)
              mark = dex_mark(sp)
              b[:list] << [sp, mark == "new" ? nil : str(t { ::PBSpecies.getName(sp) }), mark]
            else
              mark = dex_mark(sp.species)
              b[:list] << [b[:i], mark == "new" ? nil : str(t { sp.name }), mark]
            end
          end
          return(@dex ? { "seen" => seen, "owned" => owned, "list" => "dex.json" } : nil) if b[:i] < b[:ids].size
          put("dex.json", MiniJSON.write(b[:list]))
          @dex_build = nil
          @dex = [key, nil]
        end
        { "seen" => seen, "owned" => owned, "list" => "dex.json" }
      rescue StandardError
        nil
      end
    end
  end

  def self.companion_tick
    Companion.tick
  end

  # The companion's dialogue log: every message the game shows, cleaned of
  # its control codes, with who said it (when the game says) and where.
  # Appended one line per message to fandex-companion/talk.jsonl; the app
  # shows the newest few hundred.
  module Talk
    class << self
      def hook
        return if @hooked
        # Called by FanDex.frame_hooks on frames 1, 31, 61... (the count of
        # frames, as the 30-call count it used to keep itself).
        @tries = FanDex.hook_n
        return unless Companion.on?
        # Newer Essentials: a plain method (def pbMessageDisplay). Older
        # Essentials (GS Vitro and other games of that age): Kernel.pbMessageDisplay.
        # Some games only have pbMessage, or rename things; the last resort is
        # the event command that shows text (works in any RPG Maker XP game).
        name, arg = nil, 0
        owners = []
        [[:pbMessageDisplay, 1], [:pbMessage, 0]].each do |nm, ai|
          found = [::Object, ::Kernel, ::Kernel.singleton_class].select { |m| m.private_method_defined?(nm) || m.method_defined?(nm) }
          next if found.empty?
          # Wrap a method only where it is really defined. Kernel's singleton class
          # also "has" a method that Object defines (it inherits it), and wrapping
          # that too made the wrapper call itself forever (World Frontier's
          # pbGenderSelector: stack level too deep).
          own = found.select { |m| (m.instance_method(nm).owner == m) rescue true }
          found = own unless own.empty?
          name, arg, owners = nm, ai, found
          break
        end
        if owners.empty?
          interp = [:Game_Interpreter, :Interpreter].map { |c| ::Object.const_defined?(c) ? ::Object.const_get(c) : nil }
                     .compact.find { |c| c.method_defined?(:command_101) || c.private_method_defined?(:command_101) }
          if interp && @tries > 300
            @hooked = true
            hook_event_text
            return
          end
          if @tries == 1 || @tries == 301
            cands = (::Kernel.singleton_class.instance_methods(false) + ::Object.private_instance_methods(false))
                      .map(&:to_s).grep(/mess|msg|text/i)[0, 20]
            FanDex.log("Dialogue log: no message method yet (seen: #{cands.join(' ')})")
          end
          return
        end
        @hooked = true
        owners.each do |owner|
          ai = arg
          FanDex.wrap_method(owner, name, before: ->(_o, a) { FanDex::Talk.add(a[ai]) })
        end
        FanDex.log("Dialogue log on (#{name}: #{owners.map { |o| o.inspect[0, 30] }.join(', ')})")
        # Also take event text straight from the event commands: some games
        # (Gadir Deluxe) show dialogue through their own message code, so the
        # hook above never hears it. The same line twice is dropped in add.
        hook_event_text
      rescue StandardError => e
        @hooked = true
        FanDex.log("Dialogue log not added: #{e.class}")
      end

      # Every interpreter class that has its own "show text" command: older
      # games keep both Interpreter and Game_Interpreter (Gadir Deluxe), and
      # the map's events may run on either.
      def hook_event_text
        return if @event_hooked
        @event_hooked = true
        [:Game_Interpreter, :Interpreter].each do |cn|
          next unless ::Object.const_defined?(cn)
          k = ::Object.const_get(cn)
          next unless k.is_a?(::Class) && (k.method_defined?(:command_101) || k.private_method_defined?(:command_101))
          next unless k.instance_method(:command_101).owner == k
          next if (@event_wrapped ||= {})[k]
          @event_wrapped[k] = true
          hook_event_text_in(k)
        end
      rescue StandardError
        nil
      end

      def hook_event_text_in(interp)
        FanDex.wrap_method(interp, :command_101, before: lambda { |o, _a|
          begin
            list = o.instance_variable_get(:@list)
            idx = o.instance_variable_get(:@index)
            if list && list[idx]
              lines = [list[idx].parameters[0].to_s]
              i = idx + 1
              while list[i] && list[i].code == 401
                lines << list[i].parameters[0].to_s
                i += 1
              end
              raw = lines.join(" ")
              # Translated games keep event text in the original language
              # and translate it on the way to the screen: do the same.
              shown = (o.respond_to?(:_MAPINTL, true) ? (o.send(:_MAPINTL, $game_map.map_id, raw) rescue raw) : raw)
              FanDex::Talk.add(shown.to_s.empty? ? raw : shown)
            end
          rescue StandardError
            nil
          end
        })
        FanDex.log("Dialogue log: event text too (#{interp})")
      rescue StandardError
        nil
      end

      def player_name
        n = Companion.t { $player.name } || Companion.t { $Trainer.name }
        n.to_s
      end

      # "\\PN got a \\c[2]Potion\\c[0]!" -> "Wiczy got a Potion!"
      def clean(raw)
        t = Companion.str(raw).dup
        who = nil
        t = t.gsub(/\\[Xx][Nn]\[([^\]]*)\]/) { who ||= $1; "" }
        t = t.gsub(/\\[Pp][Nn]/) { player_name }
        t = t.gsub(/\\[Vv]\[(\d+)\]/) { (Companion.t { $game_variables[$1.to_i] }).to_s }
        t = t.gsub(/\\[Nn]\[(\d+)\]/) { (Companion.t { $game_actors[$1.to_i].name }).to_s }
        t = t.gsub(/\\[A-Za-z]{1,5}\[[^\]]*\]/, "")   # colours, waits, sounds, windows...
        t = t.gsub(/\\n/, " ")                          # line break
        t = t.gsub(/\\(op|cl|wu|wd|wm|ar|ac|ts|sh|b|r|g|G)/, "")
        t = t.gsub(/\\[.|!^<>{}]/, "")
        t = t.gsub(/<\/?[A-Za-z][^>]*>/, "")            # <b>, <ac>, <c2=...> and friends
        t = t.gsub(/[\r\n]+/, " ").gsub(/\s{2,}/, " ").strip
        # "Name: what they said"
        if who.nil? && (m = /\A([^\s:][^:]{0,22}?):\s+(.+)\z/m.match(t)) && m[1].split.size <= 3
          who = m[1]
          t = m[2]
        end
        [t, who && who.strip]
      end

      def add(raw)
        @seen_n = (@seen_n || 0) + 1
        FanDex.log("Dialogue: heard #{Companion.str(raw)[0, 50].inspect}#{Companion.on? ? '' : ' (companion off)'}") if @seen_n <= 3
        return if raw.nil? || !Companion.on?
        text, who = clean(raw)
        return if text.empty? || text == @last
        now = Time.now.to_f
        @recent ||= {}
        @recent.delete_if { |_k, at| now - at > 3 }
        squash = text.gsub(/\s+/, " ")
        return if @recent[squash]
        @recent[squash] = now
        @last = text
        @n = (@n || 0) + 1
        sys = who.nil? && text =~ /\b(received|obtained|got|found|put the|learned|grew to|evolved|caught)\b/i ? true : false
        place = Companion.t { Companion.map_name($game_map.map_id) } || ""
        line = { "t" => text, "w" => who, "p" => place, "k" => (sys ? "sys" : nil), "at" => Time.now.to_i }
        (Dir.mkdir(Companion::DIR) rescue nil)
        File.open("#{Companion::DIR}/talk.jsonl", "ab") { |f| f.write(MiniJSON.write(line) + "\n") }
        FanDex.log("Dialogue: saved line #{@n}") if @n <= 2
      rescue StandardError => e
        @fails = (@fails || 0) + 1
        FanDex.log("Dialogue: line not saved: #{e.class}: #{e.message.to_s[0, 80]}") if @fails <= 3
        nil
      end
    end
  end
end

# When a game quits by itself (exit, abort, SystemExit), say where from. On the
# native engine a quit like this leaves no message at all (GS Vitro, right after
# the language is picked), so the report would otherwise say nothing.
module FanDex
  def self.hook_exit_trace
    return if @exit_traced
    @exit_traced = true
    [:exit, :exit!, :abort].each do |m|
      next unless ::Kernel.private_method_defined?(m) || ::Kernel.method_defined?(m)
      wrap_inplace(::Kernel, m, tag: :exittrace) do |nxt, a, b|
        unless (FanDex.instance_variable_get(:@exit_said) || 0) >= 3
          FanDex.instance_variable_set(:@exit_said, (FanDex.instance_variable_get(:@exit_said) || 0) + 1)
          FanDex.log("Game called #{m}(#{a.map { |x| x.inspect[0, 40] }.join(', ')}) from: #{FanDex.outside_callers(8, 40).map(&:to_s).join(' < ')[0, 700]}")
        end
        nxt.call(*a, &b)
      end
    end
  rescue StandardError
    nil
  end
end
FanDex.hook_exit_trace

# A quit with no message at all and "Fatal signal 16384 (?), code 0 (SI_USER)" in the
# system log (GS Vitro on the native engine, #226-#228) is not a game exit. The
# engine's Ruby catches a real crash signal (segmentation fault and the like),
# writes its own report ("[BUG] Segmentation fault ... Ruby level backtrace",
# which names the game script and line) to the process's standard error, and then
# hands the signal to Android's crash logger with the wrong arguments, so Android
# prints that number and no crash dump. On Android standard error goes nowhere.
# Point it at a file the player can read (it is added to crash reports), and say
# in the log which script is running when the engine starts a new script.
module FanDex
  RUBY_REPORT = "%FANDEX_FILES%"

  def self.capture_ruby_report
    return if @ruby_report_on
    @ruby_report_on = true
    return if RUBY_REPORT.empty? || RUBY_REPORT.start_with?("%") || !defined?(::STDERR)
    path = File.join(RUBY_REPORT, "ruby-stderr.txt")
    ::STDERR.reopen(path, "w")
    ::STDERR.sync = true
    ::STDERR.write("FanDex: engine standard error starts here\n")
    log("Ruby's own crash report (if the engine crashes) goes to ruby-stderr.txt")
  rescue StandardError, NotImplementedError => e
    log("Ruby crash report not saved: #{e.class}: #{e.message.to_s[0, 80]}")
  end

  # Quits that skip Kernel#exit: Kernel.exit!, Process.exit!, Process.abort, ...
  # (Kernel.exit! is what Essentials' plugin loader calls on a plugin error), and
  # exceptions that rescue-everything code can hide (SystemExit, fatal, load errors).
  def self.hook_exit_trace_more
    return if @exit_traced_more
    @exit_traced_more = true
    [[::Kernel, [:exit, :exit!, :abort]], [::Process, [:exit, :exit!, :abort]]].each do |mod, names|
      names.each do |m|
        next unless mod.respond_to?(m, true)
        sc = mod.singleton_class
        mname = "#{mod}.#{m}"
        wrap_inplace(sc, m, tag: :exittrace2) do |nxt, a, b|
          unless (FanDex.instance_variable_get(:@exit_said) || 0) >= 6
            FanDex.instance_variable_set(:@exit_said, (FanDex.instance_variable_get(:@exit_said) || 0) + 1)
            FanDex.log("Game called #{mname}(#{a.map { |x| x.inspect[0, 40] }.join(', ')}) from: #{FanDex.outside_callers(8, 40).map(&:to_s).join(' < ')[0, 700]}")
          end
          nxt.call(*a, &b)
        end
      end
    end
    return unless defined?(::TracePoint)
    said = 0
    @raise_tp = ::TracePoint.new(:raise) do |tp|
      e = tp.raised_exception
      next if e.is_a?(::StandardError) || said >= 8
      next if e.is_a?(::SyntaxError) # the script loader retries these on purpose
      said += 1
      FanDex.log("Raised #{e.class}: #{e.message.to_s[0, 120]} at #{tp.path}:#{tp.lineno} from: #{(caller(0) || [])[0, 8].reject { |l| l.include?('fandex') }.join(' < ')[0, 600]}")
    end
    @raise_tp.enable
  rescue StandardError, NotImplementedError
    nil
  end
end
FanDex.capture_ruby_report
FanDex.hook_exit_trace_more
