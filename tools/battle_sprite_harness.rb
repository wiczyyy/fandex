require 'tmpdir'
SRC = File.read(ARGV[0])
def grab(name, nxt)
  a = SRC.index(/^      def #{name}\b/); b = SRC.index(/^      (def #{nxt}\b|# Touch battle)/, a+1); SRC[a...b]
end
code = grab("export_icon", "zzz") rescue nil
a = SRC.index("      def export_icon"); b = SRC.index("      rescue StandardError\n        @exporting = nil", a); b = SRC.index("      end\n", b)+10
exp = SRC[a...b]
a = SRC.index("      def battle_sprite"); b = SRC.index("      # Touch battle: the companion", a)
bs = SRC[a...b]
class Bitmap
  attr_reader :width, :height; attr_accessor :blank
  def initialize(w,h,blank=false); @width=w;@height=h;@blank=blank;@d=false;end
  def disposed?; @d; end
  def dispose; @d=true; end
  Col = Struct.new(:red,:green,:blue,:alpha)
  def get_pixel(x,y); raise "disposed" if @d; Col.new(1,2,3, @blank ? 0 : 255); end
end
Rect = Struct.new(:x,:y,:width,:height)
class Spr; attr_accessor :bitmap, :src_rect; end
DIR = Dir.mktmpdir
module FanDex; module Paths; def self.fix(p) p end; end; end
EXP=exp; BS=bs
class Comp
  eval("def t; yield; rescue StandardError; nil; end\ndef sweep_sprites; end\ndef species_icon(s); {'raw'=>'icons/species.raw','whole'=>false}; end\ndef party_sprite(pk); nil; end\n")
  class_eval(EXP); class_eval(BS)
  attr_accessor :frame, :icon_queue, :blank_out, :sc
  def initialize(sprites); @frame=0; @sprites=sprites; end
  def scene; self; end
  def instance_variable_get(n); @sprites; end
  def run(b, i, sp); battle_sprite(self, i, sp, :pk); end
  def drain; 400.times { export_icon; break if @icon_queue.to_a.empty? }; end
end
def check(c, m) puts((c ? "PASS " : "FAIL ") + m); $f = true unless c; end
FileUtils = nil rescue nil
Dir.mkdir("#{DIR}/icons")
def hdr(f); d=File.binread("#{DIR}/#{f}"); d[0,4]=="FDXI" ? d[4,8].unpack("NN") : nil; end

# 1 normal foe + second foe with empty src_rect (0 size): must copy whole bitmap
s1 = Spr.new; s1.bitmap = Bitmap.new(96,96); s1.src_rect = Rect.new(0,0,96,96)
s3 = Spr.new; s3.bitmap = Bitmap.new(200,100); s3.src_rect = Rect.new(0,0,0,0)
c = Comp.new({"pokemon_1"=>s1,"pokemon_3"=>s3})
r1 = c.run(nil,1,:CROCONAW); r3 = c.run(nil,3,:FLOETTE); c.drain
check hdr(r3["raw"]) && hdr(r3["raw"])[0] > 0, "empty src_rect -> whole picture copied (#{hdr(r3['raw']).inspect})"
check r1["raw"] != r3["raw"], "two foes different keys"
# 2 rect outside bitmap (sprite sheet frame moved)
s3.src_rect = Rect.new(500,0,100,100); s3.bitmap = Bitmap.new(200,100)
r = c.run(nil,3,:FLOETTE); c.drain
check hdr(r["raw"]) && hdr(r["raw"])[0] > 0, "rect outside picture -> whole picture (#{hdr(r['raw']).inspect})"
# 3 live rect mutated after queueing
s4 = Spr.new; s4.bitmap = Bitmap.new(300,100); s4.src_rect = Rect.new(100,0,100,100)
c2 = Comp.new({"pokemon_3"=>s4}); r = c2.run(nil,3,:X); s4.src_rect.x = 900; s4.src_rect.width = 0; c2.drain
check hdr(r["raw"]) == [100,100], "rect snapshot survives mutation #{hdr(r['raw']).inspect}"
# 4 blank first copy, later draws content: retried
s5 = Spr.new; s5.bitmap = Bitmap.new(96,96,true); s5.src_rect = Rect.new(0,0,96,96)
c3 = Comp.new({"pokemon_3"=>s5}); r = c3.run(nil,3,:FLOETTE); c3.drain
check c3.blank_out[r["raw"]], "first copy blank flagged"
s5.bitmap.blank = false; c3.frame = 30
r = c3.run(nil,3,:FLOETTE); c3.drain
check !c3.blank_out[r["raw"]] && File.exist?("#{DIR}/#{r['raw']}"), "blank retried and now good"
# 5 permanently blank -> fallback to species icon after retries
s6 = Spr.new; s6.bitmap = Bitmap.new(96,96,true); s6.src_rect = Rect.new(0,0,96,96)
c4 = Comp.new({"pokemon_3"=>s6}); out=nil
8.times { |k| c4.frame = k*30; out = c4.run(nil,3,:FLOETTE); c4.drain }
check out["raw"] == "icons/species.raw", "permanently blank -> species fallback (#{out.inspect})"
# 6 no bitmap at all
s7 = Spr.new; c5 = Comp.new({"pokemon_3"=>s7})
check c5.run(nil,3,:FLOETTE)["raw"] == "icons/species.raw", "no bitmap -> fallback"
# 7 bitmap disposed mid-copy repeatedly -> fallback
s8 = Spr.new; s8.bitmap = Bitmap.new(96,96); s8.src_rect=Rect.new(0,0,96,96)
c6 = Comp.new({"pokemon_3"=>s8}); out=nil
7.times { |k| c6.frame=k*30; out=c6.run(nil,3,:FLOETTE); c6.export_icon; s8.bitmap.dispose; c6.drain; s8.bitmap=Bitmap.new(96,96) }
puts "disposed-mid-copy result: #{out.inspect}"
# 8 single normal sprite unchanged: one file, no extra tries
s9 = Spr.new; s9.bitmap = Bitmap.new(64,64); s9.src_rect=Rect.new(0,0,64,64)
c7 = Comp.new({"pokemon_1"=>s9}); r=c7.run(nil,1,:A); c7.drain; r2=c7.run(nil,1,:A)
check r==r2 && hdr(r["raw"])==[64,64] && c7.icon_queue.empty?, "normal sprite copied once"
exit($f ? 1 : 0)
