# Same calls, old prelude vs new prelude, on the same fake engine: answers, errors, engine calls
# and FanDex's own log lines must match (what the hooks DO must not change, only how they are
# attached).   ruby tests/behaviour_test.rb OLD_fandex.rb [NEW_fandex.rb]
require "tmpdir"
require "stringio"
OLD = File.expand_path(ARGV[0] || abort("usage: behaviour_test.rb OLD.rb [NEW.rb]"))
NEW = File.expand_path(ARGV[1] || File.join(__dir__, "..", "site/src/fandex.rb"))

def prep(src, screen)
  out = File.join(Dir.tmpdir, "fdx_beh_#{Process.pid}_#{File.basename(src)}_#{screen}.rb")
  File.write(out, File.read(src).gsub("%FANDEX_PLATFORM%", "android").gsub("%FANDEX_SCREEN%", screen)
                               .gsub("%FANDEX_STILL_TILES%", "no").gsub("%FANDEX_FILES%", ""))
  out
end

SCRIPT = <<'RUBY'
$results = []
def rec(label)
  v = begin
    r = yield
    [:ok, r]
  rescue SystemExit => e
    [:exit, e.status]
  rescue Exception => e
    # the wording of an argument-count error depends on which layer noticed it; the class is what counts
    [:err, e.class.name, e.is_a?(ArgumentError) ? "(argument count)" : e.message.gsub(/0x\h+/, "0x").gsub(%r{/tmp/\S+?\.rb(:\d+)?}, "FILE").gsub(/\(eval at [^)]*\)/, "(eval at X)").gsub(/\s+\z/, "")[0, 100]]
  end
  $results << [label, v]
end
class Object; private def load_data(f); [:data, f]; end; end   # a game-style loader the timers wrap
$stdout.sync = true
real_out = $stdout
buf = StringIO.new
$stdout = buf
load $stub; load $rt
$stub_calls.clear; $last.clear
tmp = Dir.mktmpdir
File.write("#{tmp}/a.txt", "hello")
blk = proc { :blk }
rec("update") { Graphics.update }
rec("update+blk") { Graphics.update(&blk) }
rec("update arity") { Graphics.update(1) }
rec("transition") { Graphics.transition }
rec("transition 20 'x'") { Graphics.transition(20, "x") }
rec("freeze") { Graphics.freeze }
rec("resize 640x480") { Graphics.resize_screen(640, 480) }
rec("resize 512x384") { Graphics.resize_screen(512, 384); [Graphics.width, Graphics.height] }
rec("resize arity") { Graphics.resize_screen(1) }
rec("scale=1.5") { Graphics.scale = 1.5; Graphics.scale }
rec("scale=1.0") { (Graphics.scale = 1.0) }
%i[trigger? press? repeat?].each do |m|
  [:C, :B, :F5, Input::C, 99].each { |b| rec("Input.#{m}(#{b.inspect})") { Input.send(m, b) } }
  rec("Input.#{m}()") { Input.send(m) }
end
%i[triggerex? pressex? repeatex? releaseex?].each do |m|
  [:A, :Z, 99, 4, 13, 27, 8, "x"].each { |c| rec("Input.#{m}(#{c.inspect})") { r = Input.send(m, c); [r, $last[m.to_s.chomp("?").to_sym]] } }
  rec("Input.#{m}()") { Input.send(m) }
  rec("Input.#{m}(1,2)") { Input.send(m, 1, 2) }
end
rec("dir4") { Input.dir4 }
rec("dir4(1)") { Input.dir4(1) }
rec("dir8(1,2)") { Input.dir8(1, 2) }
rec("dir8(&blk)") { Input.dir8(&blk) }
rec("gets") { Input.gets }
rec("Input::E") { Input::E }
rec("Input::NOPE") { Input::NOPE }
rec("bgm 1") { Audio.bgm_play("x"); $last[:bgm] }
rec("bgm 4") { Audio.bgm_play("x", 80, 90, 5); $last[:bgm] }
rec("bgm 6") { Audio.bgm_play("x", 80, 90, 5, 3, 9); $last[:bgm] }
rec("bgm 7 junk") { Audio.bgm_play("x", 80, 90, 5, :a, "b", 2); $last[:bgm] }
rec("bgm 0") { Audio.bgm_play }
rec("se") { Audio.se_play("z", 70) }
rec("me") { Audio.me_play("z") }
rec("se0") { Audio.se_play }
t = Table.new(3)
rec("table set") { t[1] = 4; t[1] }
rec("table _load") { Table._load("short").class }
rec("chdir nil") { Dir.chdir(nil) }
rec("chdir ''") { Dir.chdir("") }
rec("chdir nil blk") { Dir.chdir(nil) { |d| :in_block } }
rec("chdir tmp blk") { Dir.chdir(tmp) { |d| File.basename(d) == File.basename(tmp) } }
rec("chdir bad") { Dir.chdir("/nonexistent_zz") }
rec("Viewport") { Viewport.new(0, 0, 640, 480).class }
rec("Viewport arity") { Viewport.new }
bm = nil
rec("Bitmap.new miss") { bm = Bitmap.new("no_such_pic"); bm.width }
rec("Bitmap.new 2 args") { Bitmap.new(10, 20).class }
rec("Bitmap dispose") { bm.dispose; bm.disposed? }
rec("blt etc") { bm.blt(0, 0, bm, nil); bm.draw_text(0, 0, 1, 1, "x"); bm.get_pixel(0, 0); bm.set_pixel(0, 0, 1) }
rec("System.puts") { 5.times { System.puts("[Win32API] a") }; System.puts("other"); $stub_calls[:sys_puts] }
rec("require set") { require "set" }
rec("require again") { require "set" }
rec("require missing") { require "nonexistent_zzz" }
rec("require openssl") { require "nonexistent/openssl" }
rec("require rubygems?") { require "rubygems" }
rec("require arity") { require }
rec("eval simple") { eval("1 + 2") }
rec("eval syntax fix") { eval("case 1\nwhen 1: 5\nend") }
rec("eval syntax err") { eval("def (") }
rec("eval binding") { x = 7; eval("x", binding) }
rec("eval file/line") { eval("__FILE__ + __LINE__.to_s", TOPLEVEL_BINDING, "zz.rb", 40) }
rec("exit 3") { exit(3) }
rec("exit") { exit }
rec("abort") { abort("bye") }
rec("File.exist?") { [File.exist?(tmp), File.exist?("#{tmp}/nope"), File.file?("#{tmp}/a.txt"), FileTest.exist?(tmp), FileTest.file?("#{tmp}/a.txt")] }
rec("File.exist? arity") { File.exist? }
rec("File.read") { [File.read("#{tmp}/a.txt"), File.binread("#{tmp}/a.txt", 2), File.readlines("#{tmp}/a.txt"), File.size("#{tmp}/a.txt"), File.size?("#{tmp}/a.txt")] }
rec("File.read miss") { File.read("#{tmp}/none") }
rec("File.foreach blk") { a = []; File.foreach("#{tmp}/a.txt") { |l| a << l }; a }
rec("File.write") { [File.write("#{tmp}/b.txt", "xyz"), File.binwrite("#{tmp}/c.txt", "q"), File.read("#{tmp}/b.txt")] }
rec("File.open") { File.open("#{tmp}/a.txt") { |f| f.read } }
rec("File.open w") { File.open("#{tmp}/d.txt", "w") { |f| f.write("1") }; File.read("#{tmp}/d.txt") }
rec("File.new kw") { f = File.new("#{tmp}/e.txt", "w", encoding: "UTF-8"); f.write("é"); f.close; File.read("#{tmp}/e.txt") }
rec("File.delete") { File.delete("#{tmp}/e.txt"); File.exist?("#{tmp}/e.txt") }
rec("File.rename") { File.rename("#{tmp}/d.txt", "#{tmp}/d2.txt"); File.exist?("#{tmp}/d2.txt") }
rec("Dir.entries") { Dir.entries(tmp).sort }
rec("Dir.entries /") { Dir.entries("/").class }
rec("Dir.glob") { Dir.glob("#{tmp}/*.txt").size }
rec("Dir.exist?") { Dir.exist?(tmp) }
rec("Marshal.load") { Marshal.load(Marshal.dump([1, :a, "s"])) }
rec("Marshal.load junk2") { Marshal.load(Marshal.dump([1]), "junk") }
rec("Marshal.load proc") { Marshal.load(Marshal.dump([1]), proc { |x| x }) }
rec("Marshal.load blk") { Marshal.load(Marshal.dump([1])) { |x| x } }
rec("load_data") { load_data("Data/Map001.rxdata") }
rec("load_data memo") { [load_data("Data/PkmnAnimations.rxdata"), load_data("Data/PkmnAnimations.rxdata")] }
rec("load_data arity") { load_data }
rec("frozen screen") { Graphics.freeze; 40.times { Graphics.update }; [$stub_calls[:g_update], Graphics.instance_variable_get(:@fandex_frozen)] }
rec("transition ends freeze") { Graphics.transition(0); Graphics.update; Graphics.instance_variable_get(:@fandex_frozen) }
FanDex.instance_variable_set(:@vk_game, true)
class << Input; def pressex?(c); :game_version; end; def triggerex?(c, extra = nil); [:game, c, extra]; end; end
rec("pressex? game replaced it") { Input.pressex?(:A) }
rec("rehook") { FanDex.rehook_input; [Input.pressex?(:A), $last[:pressex], Input.triggerex?(:A)] }
rec("rehook twice (nothing more to do)") { 70.times { FanDex.rehook_input }; Input.pressex?(:B) }
rec("touch trigger") { FanDex::Companion.send(:hook_use_button); FanDex::Companion.press_use = true; ub = FanDex::Companion.use_button; [Input.trigger?(ub), Input.trigger?(ub), Input.trigger?(:B)] }
rec("late freeze timer") { FanDex.hook_prof_late; Graphics.freeze }
rec("memo lookups") { FanDex.memo_map_lookups; t2 = Table.new(2); t2[0] = 1; [t2[0], Game_Map.new.bush?(1, 1), Game_Map.new.terrain_tag(1, 1), Game_Map.new.terrain_tag(1, 1, true)] }
rec("caller") { caller(0, 1).class }
$stdout = real_out
logs = buf.string.lines.map { |l| l.sub(/\A(\[FanDex\] Raised [^:]+: .*?) at .*/m, '\\1').gsub(/\d+(\.\d+)? ?(s|ms)\b/, "T").gsub(/0x\h+/, "0x").gsub(tmp, "TMP").rstrip }.reject { |l| l.empty? }
print Marshal.dump([$results.map { |l, v| [l, v.inspect.gsub(tmp, "TMP").gsub(/0x\h+/, "0x")] }, logs, $stub_calls.to_a.sort_by(&:to_s)])
RUBY

def run(rt, label)
  script = File.join(Dir.tmpdir, "fdx_beh_script_#{Process.pid}.rb")
  File.write(script, "$stub = #{File.join(__dir__, 'engine_stub.rb').inspect}; $rt = #{rt.inspect}\nrequire 'stringio'; require 'tmpdir'\n" + SCRIPT)
  out = IO.popen(["ruby", script], err: File::NULL, chdir: Dir.mktmpdir, &:read)
  Marshal.load(out)
rescue StandardError => e
  abort "#{label}: could not run (#{e.class}: #{e.message[0, 100]})"
end

ok = true
%w[fit wide].each do |screen|
  old = run(prep(OLD, screen), "old")
  new = run(prep(NEW, screen), "new")
  res_diff = old[0].zip(new[0]).reject { |a, b| a == b }
  log_diff = (old[1] - new[1]) + (new[1] - old[1])
  call_diff = old[2] == new[2] ? [] : [[:engine_calls, old[2], new[2]]]
  puts "screen=#{screen}: #{old[0].size} calls compared; answers differing: #{res_diff.size}; log lines differing: #{log_diff.size}; engine-call tally #{call_diff.empty? ? 'same' : 'DIFFERENT'}"
  res_diff.each { |a, b| puts "  - #{a[0]}: old #{a[1]}\n    #{' ' * a[0].size}  new #{b[1]}" }
  log_diff.first(10).each { |l| puts "  log: #{l[0, 160]}" }
  call_diff.each { |c| puts "  #{c.inspect[0, 400]}" }
  ok &&= res_diff.empty? && log_diff.empty? && call_diff.empty?
end
exit(ok ? 0 : 1)
