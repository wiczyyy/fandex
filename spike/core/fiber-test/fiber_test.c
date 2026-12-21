/* Proof of the retro_run <-> Ruby Fiber hand-off, using stock MRI 3.3.x (host Linux, not Android).
 * "retro_run" = the loop in main(); "Graphics.update" = the C function game scripts call. */
#include <ruby.h>
#include <stdio.h>
#include <stdlib.h>
#include <pthread.h>

static int frames_drawn = 0;
static VALUE root_fiber, resume_target = Qnil;
static VALUE graphics_update(VALUE self) {
    frames_drawn++;                 /* the engine would draw here (GL, same thread as retro_run) */
    resume_target = rb_fiber_current();       /* the Fiber that must continue next frame (may be a Fiber the game made) */
    rb_fiber_transfer(root_fiber, 0, NULL);   /* hand the frame to the "frontend"; works from any Fiber the game made */
    return Qnil;
}
static VALUE top_self;
static VALUE eval_in_fiber(VALUE src) {
    /* rb_eval_string() refuses to run inside a Fiber ("Can't eval on top of Fiber or Thread"); Kernel#eval is fine */
    return rb_funcall(top_self, rb_intern("eval"), 1, src);
}
static VALUE body(VALUE self) {
    int st = 0;
    rb_protect(eval_in_fiber, rb_str_new_cstr(
      "$game_log = []\n"
      "def deep(n); n == 0 ? 0 : 1 + deep(n - 1); end\n"
      "begin\n"
      "  $game_log << deep(9000)\n"            /* deep recursion inside the Fiber stack */
      "rescue SystemStackError\n"
      "  $game_log << :stack_error\n"
      "end\n"
      "t = Thread.new { x = 0; 100000.times { x += 1 }; x }\n"   /* game-made thread */
      "$game_log << t.value\n"
      "e = [1,2,3].each\n"                    /* Enumerator#next uses a Fiber internally */
      "$game_log << e.next << e.next\n"
      "300.times do |i|\n"
      "  Graphics.update\n"
      "  GC.start if i == 100\n"             /* GC while the root fiber is suspended */
      "  $x = 'x' * 1000 if i % 10 == 0\n"
      "end\n"
      "f = Fiber.new { 5.times { Graphics.update }; :inner_done }\n"   /* Graphics.update inside a game-made Fiber */
      "$game_log << (f.resume rescue $!.class)\n"
      "$game_log << :after_inner\n"
      "10.times { Graphics.update }\n"
      "$game_log << :done\n"), &st);
    if (st) { VALUE e = rb_errinfo(); rb_p(e); rb_eval_string("$stdout.flush"); }
    return Qnil;
}
static VALUE resume(VALUE f) { return rb_fiber_transfer(NIL_P(resume_target) ? f : resume_target, 0, NULL); }
/* rb_fiber_new raises ("not running thread") unless Ruby has a tag on the stack, i.e. it must run under rb_protect */
/* The Fiber must be made from Ruby (Fiber.new { ... }): a Fiber started straight from a C function has no Ruby-level frame
 * and Kernel#eval then fails with "Can't eval on top of Fiber or Thread" */
static VALUE make_fiber(VALUE unused) { rb_define_global_function("__game_main__", body, 0); return rb_eval_string("Fiber.new { __game_main__ }"); }

int main(int argc, char **argv) {
    setenv("RUBY_FIBER_MACHINE_STACK_SIZE", "8388608", 1);
    setenv("RUBY_FIBER_VM_STACK_SIZE", "2097152", 1);
    ruby_sysinit(&argc, &argv);
    { RUBY_INIT_STACK; ruby_init();
      char *args[] = {"x", "-e ", NULL};
      void *node = ruby_options(2, args); int state; ruby_executable_node(node, &state); ruby_exec_node(node);
      VALUE g = rb_define_module("Graphics");
      rb_define_module_function(g, "update", graphics_update, 0);
      root_fiber = rb_fiber_current(); rb_gc_register_address(&root_fiber);
      top_self = rb_eval_string("self"); int frames = 0, st = 0;
      VALUE fiber = rb_protect(make_fiber, Qnil, &st);
      if (st) { rb_p(rb_errinfo()); return 1; }
      rb_gc_register_address(&fiber); rb_gc_register_address(&resume_target);
      while (RTEST(rb_fiber_alive_p(fiber))) {
          rb_protect(resume, fiber, &st);
          if (st) { rb_p(rb_errinfo()); rb_p(rb_funcall(rb_errinfo(), rb_intern("backtrace"), 0)); break; }
          frames++;           /* here retro_run would call video_refresh() */
      }
      printf("retro_run calls: %d, Graphics.update calls: %d\n", frames, frames_drawn);
      rb_p(rb_gv_get("$game_log")); rb_eval_string("$stdout.flush");
    }
    return 0;
}
