# Same loop as FanDex.ruby_bench in site/src/fandex.rb (best of 3, ms)
best = nil
3.times do
  t0 = Process.clock_gettime(Process::CLOCK_MONOTONIC)
  sum = 0; i = 0
  while i < 150_000
    sum += (i * 3) % 7
    i += 1
  end
  arr = Array.new(20_000) { |k| (k * 7919) % 10_007 }
  arr.sort!; arr.map! { |v| v + 1 }
  h = {}; arr.each_with_index { |v, k| h[v] = k }
  str = +""
  3000.times { |k| str << "x#{k}," }
  str.split(",").size
  dt = (Process.clock_gettime(Process::CLOCK_MONOTONIC) - t0) * 1000.0
  best = dt if best.nil? || dt < best
end
puts "ruby_bench best: #{best.round(2)} ms (#{RUBY_VERSION} #{RUBY_PLATFORM})"
