# Breadcrumb ("last Ruby position") tests.   ruby tests/breadcrumb_test.rb
# Loads the real prelude on the stub engine; checks the file is written, ends in "done",
# survives a raising script, never raises when the folder is read-only, and is cheap.
require "tmpdir"
require "fileutils"
SRC = File.expand_path(File.join(__dir__, "..", "site/src/fandex.rb"))
RT = File.join(Dir.tmpdir, "fandex_bc_#{Process.pid}.rb")
File.write(RT, File.read(SRC).gsub("%FANDEX_PLATFORM%", "android").gsub("%FANDEX_SCREEN%", "fit")
                              .gsub("%FANDEX_STILL_TILES%", "no").gsub("%FANDEX_FILES%", ""))
$fails = 0
def check(name, ok, extra = "")
  puts "#{ok ? 'ok  ' : 'FAIL'} #{name} #{extra}"
  $fails += 1 unless ok
end

Dir.chdir(Dir.mktmpdir)
$stdout.sync = true
load File.join(__dir__, "engine_stub.rb")
load RT
BC = FanDex::Breadcrumb

# 1. written, with the script name, finished
dir = Dir.mktmpdir
BC.reset!; BC.dir = dir
eval("1 + 1", nil, "407 Pokemon_WildMap", 1)
txt = File.read(File.join(dir, "ruby-position.txt"))
check "file written with script name", txt.include?("407 Pokemon_WildMap")
check "finished marked done", txt.include?("done: 407 Pokemon_WildMap")
check "fixed size, one line per step", File.size(File.join(dir, "ruby-position.txt")) == 1024

# 2. a script that never returns stays 'running' (simulated: enter without done)
BC.enter("408 Crashy")
txt = File.read(File.join(dir, "ruby-position.txt"))
check "unfinished step shows running", txt.include?("running: 408 Crashy")

# 3. raising script
begin; eval("raise 'x'", nil, "409 Raises", 1); rescue RuntimeError; end
check "raised script marked", File.read(File.join(dir, "ruby-position.txt")).include?("raised RuntimeError: 409 Raises")

# 4. ring keeps last 5, newest last
BC.reset!; BC.dir = dir
8.times { |i| eval("#{i}", nil, "S#{i}", 1) }
lines = File.read(File.join(dir, "ruby-position.txt")).lines.map(&:strip).reject(&:empty?)
check "ring holds 5, newest last", lines.size == 5 && lines.last.end_with?("S7") && lines.first.end_with?("S3"), lines.inspect

# 5. markers: first frame + scene change
BC.reset!; BC.dir = dir
Graphics.instance_variable_set(:@fandex_first_frame, nil)
class Scene_Fake; end
$scene = Scene_Fake.new
Graphics.update
txt = File.read(File.join(dir, "ruby-position.txt"))
check "first Graphics.update marked", txt.include?("first Graphics.update")
check "scene change marked", txt.include?("scene Scene_Fake")

# 6. read-only / missing dir never raises, and game eval still works
ro = Dir.mktmpdir; File.chmod(0555, ro)
[ro, File.join(ro, "nope"), "/proc/nonexistent"].each do |d|
  BC.reset!; BC.dir = d
  begin
    v = eval("40 + 2", nil, "RO", 1)
    BC.mark("x"); BC.scene_check
    check "no raise for #{d}#{' (root can write, so this is not a real read-only test)' if Process.uid == 0 && d == ro}", v == 42
  rescue Exception => e
    check "no raise for #{d}", false, e.inspect
  end
end
# closed handle / full disk style failure mid-run
BC.reset!; BC.dir = dir
eval("1", nil, "A", 1)
BC.instance_variable_get(:@io).close
begin; eval("2", nil, "B", 1); check "write to closed handle never raises", true; rescue Exception => e; check "closed handle", false, e.inspect; end

# 7. overhead: 500 evals with the breadcrumb vs off
def bench(n = 500)
  t = Process.clock_gettime(Process::CLOCK_MONOTONIC)
  n.times { |i| eval("1", nil, "Script#{i}", 1) }
  (Process.clock_gettime(Process::CLOCK_MONOTONIC) - t) * 1000
end
BC.reset!; BC.dir = dir
on = [bench, bench, bench].min
BC.reset!; BC.dir = nil   # disabled: first enter turns it off
off = [bench, bench, bench].min
check "500 evals: overhead well under 50 ms", on - off < 50, format("(on %.1f ms, off %.1f ms, +%.1f ms)", on, off, on - off)
File.chmod(0755, ro)
puts $fails.zero? ? "ALL OK" : "#{$fails} FAILED"
exit($fails.zero? ? 0 : 1)
