# encoding: utf-8
# Two game scripts that alias the same method after our hook went on must both keep running
# (Pokemon Z "Sombras" then "Huellas", GS Vitro "ZIK FIX"; reports #245, #247).
src = File.read(File.join(__dir__, "../site/src/fandex.rb"), :encoding => "utf-8")
a = src.index("module FanDex\n  # wrap_around(owner, :name"); z = src.index("# Fix 2: widescreen", a)
eval(src[a...src.rindex("# ----", z)], TOPLEVEL_BINDING)
ok = lambda { |n, c| puts "#{c ? 'ok  ' : 'FAIL'} #{n}"; exit 1 unless c }
class Sp; attr_reader :log
  def initialize; @log = [:base]; update; end
  def update; @log << :up; end
end
hooks = 0
FanDex.wrap_around(Sp, :initialize, tag: :tileset) { |nxt, x, b| hooks += 1; nxt.call(*x, &b) }
FanDex.wrap_around(Sp, :initialize, tag: :late) { |nxt, x, b| nxt.call(*x, &b) }
class Sp # "Sombras": its list must exist before the base set-up calls update
  alias sombras_init initialize
  def initialize; @shadows = [1]; sombras_init; end
  alias sombras_update update
  def update; @shadows.each { |s| @log << :shadow }; sombras_update; end
end
class Sp # "Huellas"
  alias huellas_init initialize
  def initialize; @steps = [1]; huellas_init; end
  alias huellas_update update
  def update; @steps.each { |s| @log << :step }; huellas_update; end
end
s = (Sp.new rescue $!)
ok["both scripts' set-up runs (#{s.is_a?(Sp) ? s.log.inspect : s.message})", s.is_a?(Sp) && s.log == %i[base step shadow up]]
ok["our hook runs once", hooks == 1]
class Sc; def update(n = 0); n < 1 ? update(n + 1) : :deep; end; end
FanDex.wrap_around(Sc, :update, tag: :pc, reentry: ->(_o, _a, _b) { :again }) { |nxt, x, b| nxt.call(*x, &b) }
ok["reentry answer still used", Sc.new.update == :again]
ok["and cleared afterwards", Sc.new.update == :again]
module Plug; def go; [:plug, super]; end; end
class Pg; def go; :base; end; prepend Plug; end
FanDex.wrap_around(Pg, :go, tag: :x) { |nxt, x, b| [:hook, nxt.call(*x, &b)] }
ok["a plugin layer put on before us doesn't loop", Pg.new.go == [:plug, [:hook, :base]]]
puts "ALL OK"
