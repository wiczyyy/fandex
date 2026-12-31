
# ---- BENCH ONLY (never shipped): once on a map, get a Pokemon and start a wild battle ----
module FanDex
  BENCH = { :n => 0, :st => 0 }
  def self.bench_tick
    b = BENCH
    return unless defined?(::Scene_Map) && $scene.is_a?(::Scene_Map) && defined?(::Spriteset_Map)
    if b[:st] == 0
      b[:st] = 1
      wrap_inplace(::Scene_Map, :update, tag: :bench) do |nxt, a, blk|
        r = nxt.call(*a, &blk)
        b[:n] += 1
        if b[:n] == 60 && b[:st] == 1
          b[:st] = 2
          FanDex.log("BENCH: map reached, map #{($game_map.map_id rescue '?')}")
        end
        if b[:n] == (ENV["BATTLE_AT"] || 200).to_i && b[:st] == 2 && ENV['DEEP']
          b[:st] = 5
          FanDex.bench_deep
        elsif b[:n] == (ENV["BATTLE_AT"] || 200).to_i && b[:st] == 2
          b[:st] = 3
          begin
            FanDex.log("BENCH: starting a wild battle")
            if defined?(::Player) && $player.nil? && $Trainer.nil?
              $player = ::Player.new("Test", (::GameData::TrainerType.keys.first rescue 0)) ; $Trainer = $player
            elsif $Trainer.nil? && $player.nil?
              $Trainer = ::PokeBattle_Trainer.new("Test", 0)
            end
            ($PokemonBag ||= ::PokemonBag.new) rescue nil
            ($PokemonStorage ||= ::PokemonStorage.new) rescue nil
            if defined?(::WildBattle)
              $player ||= $Trainer
              ($player.has_pokedex = true) rescue nil
              if $player.party.empty?
                $player.party << ::Pokemon.new(:PIKACHU, 20); $player.party << ::Pokemon.new(:SQUIRTLE, 18); $player.party << ::Pokemon.new(:BULBASAUR, 18)
              end
              w = ::WildBattle.start(:PIDGEY, 5)
            else
              tr = ($Trainer || $player)
              if tr.party.empty?
                %i[PIKACHU SQUIRTLE BULBASAUR].each { |s| sp = !defined?(::GameData) && defined?(::PBSpecies) && ::PBSpecies.const_defined?(s) ? ::PBSpecies.const_get(s) : s; tr.party << (defined?(::PokeBattle_Pokemon) && !defined?(::GameData) ? ::PokeBattle_Pokemon.new(sp, 20, tr) : ::Pokemon.new(sp, 20, tr)) }
              end
              foe = defined?(::PBSpecies) && !defined?(::GameData) ? ::PBSpecies::PIDGEY : :PIDGEY
              w = ::Object.send(:pbWildBattle, foe, 5)
            end
            FanDex.log("BENCH: battle finished, result #{w.inspect}")
          rescue ::StandardError, ::ScriptError, ::SystemStackError => e
            FanDex.log("BENCH FAIL: #{e.class}: #{e.message.to_s[0, 300]} at #{(e.backtrace || [])[0, 14].join(' < ')}")
          end
          b[:st] = 4
        end
        r
      end
    end
  end
  wrap_inplace(::Graphics.singleton_class, :update, tag: :bench) { |nxt, a, blk| r = nxt.call(*a, &blk); FanDex.bench_tick; r }
end

# DEEP=1: open every everyday screen, save, and read the save back.
module FanDex
  def self.deep(name)
    FanDex.log("BENCH DEEP start #{name}")
    t = Process.clock_gettime(1)
    r = yield
    FanDex.log("BENCH DEEP ok #{name} #{(Process.clock_gettime(1) - t).round(1)}s #{r.inspect.to_s[0, 60]}")
  rescue ::StandardError, ::ScriptError, ::SystemStackError, ::MKXPError => e
    FanDex.log("BENCH DEEP FAIL #{name}: #{e.class}: #{e.message.to_s[0, 300]} at #{(e.backtrace || [])[0, 12].join(' < ')}")
  end
  def self.bench_deep
    o = ::Object
    has = proc { |*n| n.all? { |c| o.const_defined?(c) } }
    tr = $player || $Trainer
    if tr && tr.party.empty?
      deep("party") do
        %i[PIKACHU SQUIRTLE BULBASAUR].each { |s| sp = !has[:GameData] && has[:PBSpecies] ? ::PBSpecies.const_get(s) : s
          tr.party << (has[:PokeBattle_Pokemon] && !has[:GameData] ? ::PokeBattle_Pokemon.new(sp, 20, tr) : ::Pokemon.new(sp, 20, tr)) }
        tr.party.size
      end
    end
    ($player.has_pokedex = true) rescue nil
    bag = $bag || $PokemonBag
    deep("items") { it = has[:GameData] ? :POTION : (has[:PBItems] ? ::PBItems::POTION : :POTION); bag.respond_to?(:add) ? bag.add(it, 3) : bag.pbStoreItem(it, 3) }
    deep("bag") { x = ::PokemonBag_Scene.new; ::PokemonBagScreen.new(x, bag).pbStartScreen } if has[:PokemonBag_Scene, :PokemonBagScreen]
    deep("party screen") { x = ::PokemonParty_Scene.new; ::PokemonPartyScreen.new(x, tr.party).pbPokemonScreen } if has[:PokemonParty_Scene, :PokemonPartyScreen]
    deep("summary") { x = ::PokemonSummary_Scene.new; ::PokemonSummaryScreen.new(x).pbStartScreen(tr.party, 0) } if has[:PokemonSummary_Scene, :PokemonSummaryScreen]
    deep("pokedex") { x = ::PokemonPokedex_Scene.new; ::PokemonPokedexScreen.new(x).pbStartScreen } if has[:PokemonPokedex_Scene, :PokemonPokedexScreen]
    deep("trainer card") { x = ::PokemonTrainerCard_Scene.new; ::PokemonTrainerCardScreen.new(x).pbStartScreen } if has[:PokemonTrainerCard_Scene, :PokemonTrainerCardScreen]
    deep("options") { x = ::PokemonOption_Scene.new; ::PokemonOptionScreen.new(x).pbStartScreen } if has[:PokemonOption_Scene, :PokemonOptionScreen]
    deep("storage") { x = ::PokemonStorageScene.new; ::PokemonStorageScreen.new(x, $PokemonStorage).pbStartScreen(0) } if has[:PokemonStorageScene, :PokemonStorageScreen]
    deep("pause menu") { $scene.call_menu } if $scene.respond_to?(:call_menu)
    deep("save") { has[:Game] && ::Game.respond_to?(:save) ? ::Game.save : o.send(:pbSave) }
    deep("read save") do
      if has[:SaveData] && ::SaveData.respond_to?(:read_from_file)
        f = ::SaveData.const_defined?(:FILE_PATH) ? ::SaveData::FILE_PATH : ::Dir[::System.data_directory + "*.rxdata"].first
        ::SaveData.read_from_file(f).size
      else
        ::Dir[::System.data_directory + "*.rxdata"].map { |f| [::File.basename(f), ::File.size(f)] }
      end
    end
    FanDex.log("BENCH DEEP finished")
  end
end
