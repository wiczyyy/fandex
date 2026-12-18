#include <ruby.h>
#include <ruby/encoding.h>
#include <stdio.h>

/* bionic static executables need a 64-byte-aligned TLS segment */
__attribute__((used)) __thread char fandex_tls_pad[64] __attribute__((aligned(64)));

void Init_ext(void);
void Init_enc(void);
static const char *script =
  "$stdout.sync = true\n"
  "puts 1+1\n"
  "puts RUBY_VERSION + \" \" + RUBY_PLATFORM\n"
  "%w[zlib stringio strscan date json psych digest pathname etc monitor io/wait socket ripper objspace coverage cgi/escape fcntl continuation].each do |l|\n"
  "  begin; require l; rescue LoadError => e; puts \"MISSING #{l}: #{e.message}\"; end\n"
  "end\n"
  "puts Zlib.crc32('abc')\n"
  "puts StringScanner.new('ab').scan(/a/)\n"
  "puts YAML.load('a: 1').inspect rescue puts Psych.load('a: 1').inspect\n"
  "puts Digest::SHA256.hexdigest('a')[0,8]\n"
  "puts Marshal.load(Marshal.dump([1,'a',{b: 2.5}])).inspect\n";

int main(int argc, char **argv) {
  int state = 0;
  *(volatile char *)&fandex_tls_pad[0] = 1;
  ruby_sysinit(&argc, &argv);
  RUBY_INIT_STACK;
  ruby_init();
  ruby_init_loadpath();
  Init_enc(); /* statically linked encodings + transcoders (normally done by ruby_options) */
  Init_ext(); /* statically linked extensions, must come after the load path is set up */
  rb_enc_set_default_external(rb_enc_from_encoding(rb_utf8_encoding()));
  rb_eval_string_protect(script, &state);
  if (state) {
    VALUE msg = rb_obj_as_string(rb_errinfo());
    fprintf(stderr, "ruby error: %s\n", StringValueCStr(msg));
    return 1;
  }
  return ruby_cleanup(0);
}
