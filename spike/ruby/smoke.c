#include <ruby.h>
#include <ruby/encoding.h>
#include <stdio.h>

/* bionic static executables need a 64-byte-aligned TLS segment */
__attribute__((used)) __thread char fandex_tls_pad[64] __attribute__((aligned(64)));

static const char *script =
  "$stdout.sync = true\n"
  "puts 1+1\n"
  "puts RUBY_VERSION + \" \" + RUBY_PLATFORM\n"
  "%w[zlib stringio strscan date json psych digest pathname etc monitor io/wait socket ripper objspace coverage cgi/escape fcntl continuation].each do |l|\n"
  "  begin; require l; rescue LoadError => e; puts \"MISSING #{l}: #{e.message}\"; end\n"
  "end\n"
  "puts Zlib.crc32('abc')\n"
  "puts StringScanner.new('ab').scan(/a/)\n"
  "puts Psych.load(%q(a: 1)).inspect\n"
  "puts Digest::SHA256.hexdigest('a')[0,8]\n"
  "puts Marshal.load(Marshal.dump([1,'a',{b: 2.5}])).inspect\n";

int main(int argc, char **argv) {
  /* Same startup sequence as mkxp-z's binding-mri.cpp: ruby_sysinit, ruby_init, ruby_options, ruby_run_node */
  *(volatile char *)&fandex_tls_pad[0] = 1;
  char *args[] = { (char *)"ruby", (char *)"-e", (char *)script, NULL };
  ruby_sysinit(&argc, &argv);
  RUBY_INIT_STACK;
  ruby_init();
  void *node = ruby_options(3, args);
  return ruby_run_node(node);
}
