# encoding: utf-8
# Checks FanDex.scripts_restarted alone: normal first run, one real reset, a stale one, a reset loop.
src = File.read(File.join(__dir__, "../site/src/fandex.rb"), :encoding => "utf-8")
mod = src[/^module FanDex\n  # The engine runs all the game's scripts again.*?^end\n/m] or abort "not found"
class Reset < Exception; end
def fresh(mod)
  Object.send(:remove_const, :FanDex) if defined?(FanDex)
  eval(mod, TOPLEVEL_BINDING); FanDex.define_singleton_method(:log) { |*a| }
end
ok = lambda { |n, c| puts "#{c ? 'ok  ' : 'FAIL'} #{n}"; exit 1 unless c }
run = lambda { |e| begin; FanDex.scripts_restarted("000:Settings", e); FanDex.scripts_restarted("001:B", e); :ran; rescue Exception => x; x.class; end }
fresh(mod); a = Reset.new("x"); b = Reset.new("y")
ok["first run", run[nil] == :ran]
ok["one reset restarts", run[a] == :ran]
ok["same error again quits", run[a] == SystemExit]
fresh(mod); run[nil]; run[a]
ok["second real reset restarts", run[b] == :ran]
fresh(mod); run[nil]
r = (1..5).map { run[Reset.new("z")] }
ok["reset loop stops with an error", r == [:ran] * 4 + [RuntimeError]]
puts "ALL OK"
