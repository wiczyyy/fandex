# Fake engine pieces (what mkxp-z provides in C), just enough for fandex.rb to load.
# Methods are defined as plain Ruby methods; arities match the engine's.
require "etc"
$stub_calls = Hash.new(0)
$last = {}

module Graphics
  @w, @h = 640, 480
  class << self
    def update; $stub_calls[:g_update] += 1; nil; end
    def width; @w; end
    def height; @h; end
    def resize_screen(w, h); @w, @h = w, h; $stub_calls[:resize] += 1; nil; end
    def freeze; $stub_calls[:freeze] += 1; nil; end
    def transition(*a); $stub_calls[:transition] += 1; nil; end
    def fadeout(n); nil; end
    def brightness; 255; end
    def brightness=(v); v; end
    def scale; @scale || 1.0; end
    def scale=(v); @scale = v; $stub_calls[:scale_set] += 1; v; end
    def delta; 0.016; end
  end
end

module Input
  KEY_RETURN = 40
  USE = :C
  %i[C B A X Y Z L R F5 F6 F7 F8 F9].each { |b| const_set(b, b) }
  class << self
    def update; $stub_calls[:i_update] += 1; nil; end
    def trigger?(b); $stub_calls[:i_trigger] += 1; $last[:trigger] = b; false; end
    def press?(b); false; end
    def repeat?(b); false; end
    def triggerex?(c); $stub_calls[:triggerex] += 1; $last[:triggerex] = c; c == 99; end
    def pressex?(c); $stub_calls[:pressex] += 1; $last[:pressex] = c; c == 99; end
    def repeatex?(c); $last[:repeatex] = c; false; end
    def releaseex?(c); $last[:releaseex] = c; false; end
    def dir4; $stub_calls[:dir4] += 1; 2; end
    def dir8; 0; end
    def gets; ""; end
  end
end

module Audio
  class << self
    def bgm_play(file, volume = 100, pitch = 100, pos = 0, track = nil); $stub_calls[:bgm] += 1; $last[:bgm] = [file, volume, pitch, pos, track]; [:bgm, file]; end
    def me_play(file, volume = 100, pitch = 100); [:me, file]; end
    def se_play(file, volume = 100, pitch = 100); [:se, file]; end
    def bgs_play(file, volume = 100, pitch = 100); [:bgs, file]; end
  end
end

class Bitmap
  attr_reader :path
  def initialize(*a); @path = a[0]; @w = 32; @h = 32; end
  def width; @w; end
  def height; @h; end
  def dispose; @d = true; end
  def disposed?; !!@d; end
  def blt(*a); end
  def stretch_blt(*a); end
  def hue_change(*a); end
  def draw_text(*a); end
  def blur; end
  def radial_blur(*a); end
  def get_pixel(x, y); 0; end
  def set_pixel(x, y, c); end
end
class Viewport
  def initialize(*a); @a = a; end
end
class Table
  def initialize(*d); @d = d; @h = {}; end
  def [](*i); @h[i]; end
  def []=(*a); v = a.pop; @h[a] = v; end
  def self._load(s); $stub_calls[:tload] += 1; new(1); end
end
module System
  def self.puts(*a); $stub_calls[:sys_puts] += 1; nil; end
end
module HTTPLite; end
module CFG; end

class Game_Map
  def initialize; @map = nil; @map_id = 1; end
  def bush?(x, y); false; end
  def deepBush?(x, y); false; end
  def counter?(x, y); false; end
  def terrain_tag(x, y, bridge = false); 0; end
end
class Spriteset_Map
  def initialize(*a); end
  def dispose; end
end
