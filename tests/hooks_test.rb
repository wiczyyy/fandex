# Loop-detection tests for FanDex's Ruby layer.
#   ruby tests/hooks_test.rb [path/to/fandex.rb] [--quiet]
# Loads the REAL prelude (placeholders filled in) on top of a fake engine, with game-plugin
# patterns applied BEFORE and AFTER FanDex installs its hooks. Every scenario runs in its own
# child process with a time limit, so a loop shows up as HANG / STACK instead of freezing the run.
require "timeout"
require "tmpdir"

SRC = File.expand_path(ARGV.find { |a| !a.start_with?("--") } || File.join(__dir__, "..", "site/src/fandex.rb"))
QUIET = ARGV.include?("--quiet")
RT = File.join(Dir.tmpdir, "fandex_rt_#{Process.pid}.rb")
File.write(RT, File.read(SRC).gsub("%FANDEX_PLATFORM%", "android").gsub("%FANDEX_SCREEN%", "fit")
                              .gsub("%FANDEX_STILL_TILES%", "no").gsub("%FANDEX_FILES%", ""))
LIMIT = 8

module Plug
  # how a game plugin touches a method
  MODES = %i[prepend alias redefine prepend_then_alias alias_then_prepend two_aliases]

  def self.apply(mode, owner, name)
    case mode
    when :prepend then prepend(owner, name, :p1)
    when :alias then als(owner, name, :a1)
    when :redefine then redef(owner, name)
    when :prepend_then_alias then prepend(owner, name, :p1); als(owner, name, :a1)
    when :alias_then_prepend then als(owner, name, :a1); prepend(owner, name, :p1)
    when :two_aliases then als(owner, name, :a1); als(owner, name, :a2)
    end
  end

  def self.prepend(owner, name, tag)
    m = Module.new
    m.send(:define_method, name) { |*a, &b| $plug[tag] += 1; super(*a, &b) }
    m.send(:ruby2_keywords, name)
    priv = owner.private_method_defined?(name)
    m.send(:private, name) if priv
    owner.prepend(m)
  end

  def self.als(owner, name, tag)
    old = :"#{tag}_old_#{name.to_s.gsub(/\W/) { |c| c.ord.to_s }}"
    owner.send(:alias_method, old, name)
    owner.send(:define_method, name) { |*a, &b| $plug[tag] += 1; send(old, *a, &b) }
    owner.send(:ruby2_keywords, name)
  end

  def self.redef(owner, name)
    owner.send(:define_method, name) { |*a, &b| $plug[:r] += 1; :game_version }
  end
end

# target: [label, owner (lambda), method, call (lambda), engine-counter key or nil, expectation lambda]
T = {}
def target(label, owner, name, call = nil, ok: nil, eng: nil, count_plugins: true, setup: nil, **kw)
  call ||= kw[:call]
  T[label] = { owner: owner, name: name, call: call, ok: ok, eng: eng, count_plugins: count_plugins, setup: setup }
end

IS = -> { Input.singleton_class }
GS = -> { Graphics.singleton_class }
target "Graphics.update",        GS, :update,        -> { Graphics.update },            eng: :g_update, ok: -> { Graphics.instance_variable_get(:@fandex_first_frame) == true }
target "Graphics.transition",    GS, :transition,    -> { Graphics.transition(0) },     eng: :transition
target "Graphics.freeze",        GS, :freeze,        -> { Graphics.freeze },            eng: :freeze
target "Graphics.resize_screen", GS, :resize_screen, -> { Graphics.resize_screen(512, 384) }, eng: :resize
target "Graphics.scale=",        GS, :scale=,        -> { Graphics.scale = 1.5 }, count_plugins: false  # FanDex keeps the window at 1.0 on purpose, so a plugin that sits under it is not reached
target "Input.trigger?",         IS, :trigger?,      -> { Input.trigger?(Input::C) },   eng: :i_trigger
target "Input.press?",           IS, :press?,        -> { Input.press?(Input::C) }
target "Input.repeat?",          IS, :repeat?,       -> { Input.repeat?(Input::C) }
target "Input.triggerex?(:A)",   IS, :triggerex?,    -> { Input.triggerex?(:A) },       eng: :triggerex, ok: -> { $last[:triggerex] == 4 }
target "Input.pressex?(:A)",     IS, :pressex?,      -> { Input.pressex?(:A) },         eng: :pressex,   ok: -> { $last[:pressex] == 4 }
target "Input.dir4",             IS, :dir4,          -> { Input.dir4 },                 eng: :dir4, ok: -> { Input.dir4 == 2 }
target "Input.dir4(1)",          IS, :dir4,          -> { Input.dir4(1) },              eng: :dir4, ok: -> { true }
target "Input.dir8(1)",          IS, :dir8,          -> { Input.dir8(1) }
target "Input.gets",             IS, :gets,          -> { Input.gets }
target "Input::E (const_missing)", IS, :const_missing, -> { Input::E },                 ok: -> { Input::E == :E }
target "Audio.bgm_play extras",  -> { Audio.singleton_class }, :bgm_play, -> { Audio.bgm_play("x", 90, 100, 0, 7, :junk) }, eng: :bgm, ok: -> { $last[:bgm] == ["x", 90, 100, 0, 7] }
target "Audio.se_play",          -> { Audio.singleton_class }, :se_play, -> { Audio.se_play("x") }
# hooks FanDex puts on LATER (after the game's scripts are in), added through setup:
target "Table#[]= (late hook)",  -> { Table }, :[]=, setup: -> { FanDex.memo_map_lookups }, call: -> { $t = Table.new(2); $v0 = (FanDex.tver rescue 0); $t[0] = 5 }, ok: -> { FanDex.tver > $v0 && $t[0] == 5 }
target "Input.trigger? (touch, late hook)", IS, :trigger?, setup: -> { $stub_calls.clear; FanDex::Companion.send(:hook_use_button) }, call: -> { (FanDex::Companion.press_use = true) if defined?(FanDex); ub = defined?(FanDex) ? FanDex::Companion.use_button : :C; $r1 = Input.trigger?(ub); $r2 = Input.trigger?(ub); [$r1, $r2] }, ok: -> { $r1 == true && $r2 == false }, count_plugins: false
target "Graphics.freeze (timing, late hook)", GS, :freeze, setup: -> { FanDex.hook_prof_late }, call: -> { Graphics.freeze }, eng: :freeze
target "Table._load",            -> { Table.singleton_class }, :_load, -> { Table._load("x") }, eng: :tload
target "Dir.chdir(nil)",         -> { Dir.singleton_class }, :chdir, -> { Dir.chdir(nil) }, ok: -> { Dir.chdir(nil) == 0 }
target "Viewport.new",           -> { Viewport }, :initialize, -> { Viewport.new(0, 0, 10, 10) }
target "Bitmap#dispose",         -> { Bitmap }, :dispose, -> { b = Bitmap.new; b.dispose; $b = b }, ok: -> { $b.disposed? }
target "System.puts",            -> { System.singleton_class }, :puts, -> { 6.times { System.puts("[Win32API] x") } }, ok: -> { $stub_calls[:sys_puts] == 3 }, count_plugins: false
target "Kernel#require (normal)", -> { Kernel }, :require, -> { require "set" }
target "Kernel#require (openssl)", -> { Kernel }, :require, -> { begin; require "nonexistent/openssl"; :no_error; rescue Errno::ENETUNREACH; :net; end }, ok: -> { true }
target "main eval (syntax fix)", -> { TOPLEVEL_BINDING.receiver.singleton_class }, :eval, -> { eval("case 1\nwhen 1: 5\nend") }, ok: -> { eval("case 1\nwhen 1: 5\nend") == 5 }
target "Kernel#exit (traced)",   -> { Kernel }, :exit, -> { begin; exit(3); rescue SystemExit => e; e.status; end }, ok: -> { true }
# the file / picture / timing layers (they used the old rename method before this round)
target "File.exist? [file/picture layers]", -> { File.singleton_class }, :exist?, -> { File.exist?("/tmp") }, count_plugins: false
target "File.read [file/picture layers]",  -> { File.singleton_class }, :read, -> { File.read(RT, 4) }, count_plugins: false
target "File.new [file/picture layers]",   -> { File }, :initialize, -> { File.new(RT).close }, count_plugins: false
target "Dir.entries [file/picture layers]", -> { Dir.singleton_class }, :entries, -> { Dir.entries("/tmp") }, count_plugins: false
target "Bitmap.new [file/picture layers]", -> { Bitmap }, :initialize, -> { Bitmap.new("nonexistent_pic") }, count_plugins: false
target "Bitmap#blt [file/picture layers]", -> { Bitmap }, :blt, -> { Bitmap.new.blt(0, 0, nil, nil) }, count_plugins: false
target "Marshal.load [file/picture layers]", -> { Marshal.singleton_class }, :load, -> { Marshal.load(Marshal.dump([1, 2])) }, count_plugins: false, ok: -> { Marshal.load(Marshal.dump([1, 2])) == [1, 2] }
# Not wrapped by FanDex at all: must simply keep working next to everything else.
target "Input.update (not wrapped, plugin redefines)", IS, :update, -> { Input.update }
# Controls: the two kinds of layer FanDex has, on a made-up class. (They show what each kind does
# when two plugins chain aliases on the same method AFTER FanDex: see REPORT.md.)
class Probe; def go(x = 1); $stub_calls[:probe] += 1; x; end; end
class Probe2; def go(x = 1); $stub_calls[:probe] += 1; x; end; end
target "control: wrap_around (prepend kind)", -> { Probe }, :go, -> { Probe.new.go }, eng: :probe, setup: -> { FanDex.wrap_around(Probe, :go, tag: :t) { |nxt, a, b| nxt.call(*a, &b) } }
target "control: wrap_inplace (kept-method kind)", -> { Probe2 }, :go, -> { Probe2.new.go }, eng: :probe, setup: -> { FanDex.wrap_inplace(Probe2, :go, tag: :t) { |nxt, a, b| nxt.call(*a, &b) } }
OLD_STYLE = T.keys.select { |k| k.include?("[file/picture layers]") } + ["Audio.se_play"]
KNOWN = ["control: wrap_around (prepend kind)"]   # known limit of the older helper, see REPORT.md

# Runs one scenario in a child process. timing: :bare (no FanDex, plugin alone), :before or :after.
# Answer: [status, plugin_calls, engine_calls]; status is "OK" or a problem text.
def run_scenario(label, mode, timing)
  t = T[label]
  r, w = IO.pipe
  pid = fork do
    r.close
    Dir.chdir(Dir.mktmpdir)   # the prelude writes small files next to the game
    $stdout.reopen(File::NULL); $stderr.reopen(File::NULL)
    out = begin
      Timeout.timeout(LIMIT) do
        $plug = Hash.new(0)
        load File.join(__dir__, "engine_stub.rb")
        # before: plugin, then FanDex, then FanDex's late hooks (setup). after: the other way round.
        Plug.apply(mode, t[:owner].call, t[:name]) if (timing == :before || timing == :bare) && mode != :none
        load RT unless timing == :bare
        load RT if timing == :twice   # an older copy of the prelude in the game folder runs again
        $stub_calls.clear if timing == :twice
        t[:setup].call if t[:setup] && timing != :bare
        t[:setup].call if t[:setup] && timing == :twice   # (second time)
        Plug.apply(mode, t[:owner].call, t[:name]) if timing == :after && mode != :none
        $stub_calls.clear
        FanDex.instance_variable_set(:@exit_said, 0) if defined?(FanDex)
        t[:call].call
        plugs = $plug.values.sum
        eng = t[:eng] ? $stub_calls[t[:eng]] : nil
        bad = (t[:ok] && timing != :bare && mode != :redefine && !t[:ok].call) ? "hook effect missing" : nil
        Marshal.dump([bad ? "BAD: #{bad}" : "OK", plugs, eng])
      end
    rescue Timeout::Error
      Marshal.dump(["HANG (loop)", 0, nil])
    rescue SystemStackError
      Marshal.dump(["STACK (loop: stack level too deep)", 0, nil])
    rescue Exception => e
      Marshal.dump(["ERROR #{e.class}: #{e.message[0, 90]}", 0, nil])
    end
    w.write(out); w.close
    exit!(0)
  end
  w.close
  res = nil
  begin
    Timeout.timeout(LIMIT + 4) { res = r.read; Process.wait(pid) }
  rescue Timeout::Error
    Process.kill("KILL", pid) rescue nil
    Process.wait(pid) rescue nil
    return ["HANG (killed)", 0, nil]
  end
  res.to_s.empty? ? ["CRASH (no answer)", 0, nil] : Marshal.load(res)
end

modes = [:none] + Plug::MODES
fails = Hash.new { |h, k| h[k] = [] }
skipped = Hash.new(0)
count = 0
T.each_key do |label|
  modes.each do |mode|
    bare = run_scenario(label, mode, :bare)
    ([:before, :after] + (mode == :none ? [:twice] : [])).each do |timing|
      next if mode == :none && timing == :before
      st, plugs, eng = run_scenario(label, mode, timing)
      count += 1
      if bare[0] != "OK"
        # the plugin pattern is broken even with no FanDex at all: FanDex must simply not make it worse
        skipped[label] += 1
        fails[label] << "#{timing}/#{mode}: #{st} (plugin pattern alone: #{bare[0]})" if st =~ /\A(HANG|STACK|CRASH)/ && bare[0] !~ /\A(HANG|STACK|CRASH)/
        next
      end
      probs = []
      probs << st unless st == "OK"
      probs << "plugin layers ran #{plugs}x, expected #{bare[1]}x" if st == "OK" && plugs != bare[1] && mode != :redefine && T[label][:count_plugins]
      probs << "engine ran #{eng}x, expected #{bare[2]}x" if st == "OK" && eng != bare[2] && !%w[System.puts Table#[]=].include?(label) && !label.include?("Table#")
      fails[label] << "#{timing}/#{mode}: #{probs.join('; ')}" unless probs.empty?
    end
  end
  puts format("%-30s %s", label, fails.key?(label) ? "FAIL (#{fails[label].size})" : "ok#{skipped[label] > 0 ? " (#{skipped[label]} plugin-only-broken combos skipped)" : ""}") unless QUIET && !fails.key?(label)
  fails[label].each { |f| puts "     #{f}" }
end
File.delete(RT) rescue nil
bad_new = fails.reject { |k, v| v.empty? || OLD_STYLE.include?(k) || KNOWN.include?(k) }
puts "\n#{count} FanDex scenarios, #{fails.values.sum(&:size)} problems (#{bad_new.values.sum(&:size)} in FanDex hooks that should be loop-proof, #{fails.values.sum(&:size) - bad_new.values.sum(&:size)} known or control), #{skipped.values.sum} combos skipped because the plugin pattern breaks even without FanDex"
exit(bad_new.empty? ? 0 : 1)
