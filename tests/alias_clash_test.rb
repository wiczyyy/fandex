# ruby tests/alias_clash_test.rb site/src/fandex.rb
src = File.read(ARGV[0], encoding: "UTF-8")
m = src[/^module FanDex\n  # Two add-ons that both.*?^end\n/m] or abort "FAIL: not found"
module FanDex; def self.log(m); (@l ||= []) << m; end; def self.l; @l || []; end; end
eval(m)
class Sys; def initialize; @a = 1; end; end
A = "class Sys\n  alias _x_init initialize\n  def initialize(*r)\n    _x_init(*r)\n    @b = 2\n  end\nend\n"
B = A.sub("@b = 2", "@c = 3")
module PluginManager; def self.runPlugins(l); l.each { |f, c| eval(c, TOPLEVEL_BINDING, f) }; end; end
FanDex.hook_plugin_eval
PluginManager.runPlugins([["a.rb", A], ["b.rb", B]])
s = Sys.new
ok = s.instance_variables.sort == %i[@a @b @c] && FanDex.l.size == 1
ok &&= FanDex.fix_alias_clash(A, "a.rb").equal?(A)                                  # same file again
ok &&= (t = "class Other\n  alias _x_init initialize\nend\n"; FanDex.fix_alias_clash(t, "c.rb").equal?(t)) # other class
puts ok ? "ALL OK" : "FAIL #{s.inspect} #{FanDex.l}"
