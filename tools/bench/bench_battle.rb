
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
        if b[:n] == (ENV["BATTLE_AT"] || 200).to_i && b[:st] == 2
          b[:st] = 3
          begin
            FanDex.log("BENCH: starting a wild battle")
            if defined?(::Player) && $player.nil? && $Trainer.nil?
              $player = ::Player.new("Test", (::GameData::TrainerType.keys.first rescue 0)) ; $Trainer = $player
            elsif $Trainer.nil? && $player.nil?
              $Trainer = ::PokeBattle_Trainer.new("Test", 0)
            end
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
                %i[PIKACHU SQUIRTLE BULBASAUR].each { |s| sp = defined?(::PBSpecies) && ::PBSpecies.const_defined?(s) ? ::PBSpecies.const_get(s) : s; tr.party << (defined?(::PokeBattle_Pokemon) ? ::PokeBattle_Pokemon.new(sp, 20, tr) : ::Pokemon.new(sp, 20, tr)) }
              end
              foe = defined?(::PBSpecies) ? ::PBSpecies::PIDGEY : :PIDGEY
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
