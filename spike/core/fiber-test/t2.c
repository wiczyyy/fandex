#include <ruby.h>
#include <stdio.h>
static VALUE top_self;
static VALUE puts_in_fiber(VALUE a) { return rb_funcall(top_self, rb_intern("puts"), 1, rb_str_new_cstr("hi from fiber")); }
static VALUE eval_in_fiber(VALUE a) { return rb_funcall(top_self, rb_intern("eval"), 1, rb_str_new_cstr("1+1")); }
static VALUE body(VALUE self) {
    int st = 0; VALUE r;
    r = rb_protect(puts_in_fiber, Qnil, &st); printf("puts st=%d\n", st); if (st) { rb_p(rb_errinfo()); rb_set_errinfo(Qnil);} 
    st = 0; r = rb_protect(eval_in_fiber, Qnil, &st); printf("eval st=%d\n", st); if (st) { rb_p(rb_errinfo()); rb_set_errinfo(Qnil);} else rb_p(r);
    fflush(stdout);
    return Qnil;
}
static VALUE resume(VALUE f) { return rb_fiber_resume(f, 0, NULL); }
static VALUE make_fiber(VALUE u) { rb_define_global_function("__game_main__", body, 0); return rb_eval_string("Fiber.new { __game_main__ }"); }
int main(int argc, char **argv) {
    ruby_sysinit(&argc, &argv);
    { RUBY_INIT_STACK; ruby_init();
      char *args[] = {"x", "-e ", NULL};
      void *node = ruby_options(2, args); int state; ruby_executable_node(node, &state); ruby_exec_node(node);
      top_self = rb_eval_string("self");
      int st=0; VALUE f = rb_protect(make_fiber, Qnil, &st); rb_gc_register_address(&f);
      rb_protect(resume, f, &st); printf("resume st=%d\n", st); if (st) rb_p(rb_errinfo());
      rb_eval_string("$stdout.flush");
    }
    return 0;
}
