# Per-call cost of the hot hooks: no FanDex (bare engine stub), old prelude, new prelude.
#   ruby tests/bench.rb OLD_fandex.rb [NEW_fandex.rb]
require "benchmark"
require "tmpdir"
OLD = File.expand_path(ARGV[0] || abort("usage: bench.rb OLD.rb [NEW.rb]"))
NEW = File.expand_path(ARGV[1] || File.join(__dir__, "..", "site/src/fandex.rb"))
def prep(src)
  out = File.join(Dir.tmpdir, "fdx_bench_#{Process.pid}_#{File.basename(src)}.rb")
  File.write(out, File.read(src).gsub("%FANDEX_PLATFORM%", "android").gsub("%FANDEX_SCREEN%", "fit").gsub("%FANDEX_STILL_TILES%", "no").gsub("%FANDEX_FILES%", ""))
  out
end
CHILD = <<'RUBY'
rt = ARGV[0]
require "benchmark"
load File.join(ARGV[1], "engine_stub.rb")
real = $stdout
$stdout = File.open(File::NULL, "w") # the prelude's log lines
load rt unless rt == "none"
FanDex.instance_variable_set(:@vk_game, true) if defined?(FanDex)
n = 200_000
bm = Bitmap.new; t = Table.new(2)
cases = {
  "Graphics.update"      => -> { Graphics.update },
  "Input.trigger?(:C)"   => -> { Input.trigger?(:C) },
  "Input.press?(:C)"     => -> { Input.press?(:C) },
  "Input.pressex?(:A)"   => -> { Input.pressex?(:A) },
  "Input.dir4"           => -> { Input.dir4 },
  "Bitmap#get_pixel"     => -> { bm.get_pixel(1, 1) },
  "Bitmap#blt"           => -> { bm.blt(0, 0, bm, nil) },
  "File.exist?"          => -> { File.exist?("/tmp") },
  "Table#[]= (map load)" => -> { t[0] = 1 },
  "Audio.se_play"        => -> { Audio.se_play("x") },
}
FanDex.memo_map_lookups if defined?(FanDex) && defined?(Game_Map)   # puts the Table hook on (as a map load does)
res = {}
cases.each do |label, f|
  f.call
  res[label] = Benchmark.realtime { i = 0; while i < n; f.call; i += 1; end } / n * 1e6   # microseconds per call
end
$stdout = real
print Marshal.dump(res)
RUBY
def go(rt)
  runs = 3.times.map { Marshal.load(IO.popen(["ruby", "-e", CHILD, rt, __dir__], err: File::NULL, chdir: Dir.mktmpdir, &:read)) }
  runs.first.keys.to_h { |k| [k, runs.map { |r| r[k] }.min] }
end
bare = go("none"); old = go(prep(OLD)); new = go(prep(NEW))
puts format("%-24s %9s %9s %9s %12s", "microseconds per call", "bare", "old", "new", "new - old")
bare.each_key { |k| puts format("%-24s %9.2f %9.2f %9.2f %+12.2f", k, bare[k], old[k], new[k], new[k] - old[k]) }
