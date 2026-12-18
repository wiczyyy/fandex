#include <ruby.h>
#include <stdio.h>
#include <time.h>
static VALUE root_fiber, target = Qnil;
static VALUE upd(VALUE self) { target = rb_fiber_current(); rb_fiber_transfer(root_fiber, 0, NULL); return Qnil; }
static VALUE body(VALUE self) { rb_eval_string("1"); return Qnil; }
static VALUE resume(VALUE f) { return rb_fiber_transfer(NIL_P(target) ? f : target, 0, NULL); }
static VALUE mk(VALUE u) { rb_define_module_function(rb_define_module("Graphics"), "update", upd, 0); return rb_eval_string("Fiber.new { 200000.times { Graphics.update } }"); }
int main(int argc, char **argv) {
    ruby_sysinit(&argc, &argv);
    { RUBY_INIT_STACK; ruby_init(); char *a[] = {"x", "-e ", NULL}; void *n = ruby_options(2, a); int s; ruby_executable_node(n, &s); ruby_exec_node(n);
      root_fiber = rb_fiber_current(); rb_gc_register_address(&root_fiber); rb_gc_register_address(&target);
      int st = 0; VALUE f = rb_protect(mk, Qnil, &st); rb_gc_register_address(&f);
      struct timespec t0, t1; clock_gettime(CLOCK_MONOTONIC, &t0); int n2 = 0;
      while (RTEST(rb_fiber_alive_p(f))) { rb_protect(resume, f, &st); n2++; }
      clock_gettime(CLOCK_MONOTONIC, &t1);
      printf("%d hand-offs, %.2f us each (x86_64 host)\n", n2, ((t1.tv_sec - t0.tv_sec) * 1e9 + (t1.tv_nsec - t0.tv_nsec)) / n2 / 1000.0);
    } return 0; }
