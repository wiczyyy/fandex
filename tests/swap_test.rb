# encoding: utf-8
# Checks the switch ideas (Companion.swap_state) with a small made-up battle, new-style and old-style.
src = File.read(File.join(__dir__, "../site/src/fandex.rb"), :encoding => "utf-8")
a = src.index("      # Every party member that can fight, best choice first."); z = src.index("      # A battler's types: newer games")
z = src.index("      def status_name(st)", z)
body = src[a...z]
CH = { [:WATER, :FIRE] => 2, [:WATER, :GRASS] => 0.5, [:WATER, :WATER] => 0.5, [:GRASS, :WATER] => 2, [:GRASS, :FIRE] => 0.5, [:FIRE, :WATER] => 0.5,
       [:FIRE, :GRASS] => 2, [:ELECTRIC, :WATER] => 2, [:GRASS, :GRASS] => 0.5, [:FIRE, :FIRE] => 0.5 }
module GameData; class Type; end; end
OLD = [:NORMAL, :FIRE, :WATER, :GRASS, :ELECTRIC]
module FanDex; def self.log(*) end; module Companion; class << self
  attr_accessor :player
  def t; yield; rescue StandardError, NameError; nil; end
  def eff(a, d); a = OLD[a] if a.is_a?(Integer); d = OLD[d] if d.is_a?(Integer); CH[[a, d]] || 1; end
  def name_of(k, x); x = OLD[x] if k == "Type" && x.is_a?(Integer); x && x.to_s.capitalize; end
  def status_name(s); s.to_s.downcase; end
end; end; end
eval("module FanDex\nmodule Companion\nclass << self\n#{body}\nend\nend\nend", TOPLEVEL_BINDING)
C = FanDex::Companion
M = Struct.new(:id, :type, :power, :category, :pp)
OM = Struct.new(:id, :type, :pp)
class PBMoveData; attr_reader :basedamage, :category, :type; def initialize(id); @basedamage, @category, @type = { 1 => [40, 1, 2], 2 => [40, 1, 3], 3 => [0, 2, 0] }.fetch(id); end; end
P = Struct.new(:name, :types, :moves, :hp, :totalhp, :level, :attack, :defense, :spatk, :spdef, :speed, :status, :ability_id, :species, :egg, keyword_init: true) { def egg?; egg; end }
B = Struct.new(:pokemon, :stages) { %i[types moves hp totalhp level attack defense spatk spdef speed status ability_id species].each { |m| define_method(m) { pokemon[m] } } }
mk = lambda { |n, ty, mv, h = {}| P.new(**{ :name => n, :types => ty, :moves => mv, :hp => 40, :totalhp => 40, :level => 12, :attack => 20, :defense => 20, :spatk => 20, :spdef => 20, :speed => 20, :status => :NONE, :species => n }.merge(h)) }
ok = lambda { |n, c| puts "#{c ? 'ok  ' : 'FAIL'} #{n}"; exit 1 unless c }
fire = mk["Fire", [:FIRE], [M.new(:EMBER, :FIRE, 40, 1, 25)]]
grass = mk["Grass", [:GRASS], [M.new(:ABSORB, :GRASS, 40, 1, 20), M.new(:GROWTH, :NORMAL, 0, 2, 20)]]
norm = mk["Norm", [:NORMAL], [M.new(:TACKLE, :NORMAL, 40, 0, 35)]]
hurt = mk["Fainted", [:GRASS], [], :hp => 0]
egg = mk["Egg", [:GRASS], [], :egg => true]
blk = mk["Blocker", [:NORMAL], [M.new(:TACKLE, :NORMAL, 40, 0, 35)], :ability_id => :WATERABSORB]
C.player = Struct.new(:party).new([fire, norm, hurt, egg, blk, grass])
foe = B.new(mk["Foe", [:WATER], [], :spdef => 15], {})
r = C.swap_state([B.new(fire, {}), foe], [foe])
by = r.map { |h| C.player.party[h["i"]].name }
puts by.zip(r.map { |h| h["score"] }).inspect
ok["fainted and egg left out", (by & %w[Fainted Egg]).empty? && by.size == 4]
ok["grass is best against water", by[0] == "Grass"]
ok["type-blocking ability takes nothing", r.find { |h| h["i"] == 4 }["vs"][0]["take"] == 0]
ok["the one in battle is marked and last", r[-1]["cur"] && by[-1] == "Fire"]
ok["status move has no damage", r[0]["vs"][0]["moves"][1][2].nil?]
ok["same position is remembered", C.swap_state([B.new(fire, {}), foe], [foe]).equal?(r)]
o = mk["Old", [3], [OM.new(1, 2, 10), OM.new(2, 3, 10), OM.new(3, 0, 10)]]
C.player.party = [o]; of = B.new(mk["OF", [2], []], {})
r = C.swap_state([nil, of], [of])
ok["old-style moves read", r[0]["vs"][0]["best"] == 1 && r[0]["vs"][0]["moves"][1][4].to_i > 0]
f2 = B.new(mk["Foe2", [:FIRE], []], {})
C.player.party = [fire, grass, norm]
r = C.swap_state([nil, foe, nil, f2], [foe, f2])
ok["two foes give two lines", r.all? { |h| h["vs"].size == 2 }]
ms = Time.now; 200.times { |i| foe.pokemon.hp = 40 - i % 2; C.swap_state([nil, foe, nil, f2], [foe, f2]) }
puts format("%.2f ms each", (Time.now - ms) * 5)
puts "ALL OK"
