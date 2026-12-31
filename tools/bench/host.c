// FanDex bench: runs the FanDex engine with no screen. Commands from a file/pipe:
//   run N | press BTN [frames] | hold BTN | release BTN | shot FILE.png | quit
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <stdarg.h>
#include <dlfcn.h>
#include <time.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES3/gl3.h>
#include "libretro.h"
#define STB_IMAGE_WRITE_IMPLEMENTATION
#include "stb_image_write.h"
static struct retro_hw_render_callback hw; static GLuint fbo, tex, rb; static int W=2048,H=2048, vw,vh, stop; static int16_t pad[16];
static char *sysd,*savd; static int bad_frames; static long frames;
static struct retro_frame_time_callback ftc; static struct retro_audio_callback acb;
static void logf_(enum retro_log_level l,const char*f,...){va_list a;va_start(a,f);fprintf(stderr,"%c ","DIWE"[l&3]);vfprintf(stderr,f,a);va_end(a);}
static uintptr_t getfb(void){return fbo;}
static retro_proc_address_t gpa(const char*s){return (retro_proc_address_t)eglGetProcAddress(s);}
static char*ok_[4000],*od[4000];static int no;
static const char* var(const char*k){ if(!strncmp(k,"mkxp-z_preload-",15))return "enabled"; if(!strcmp(k,"mkxp-z_frameSkip"))return "disabled"; if(!strcmp(k,"mkxp-z_subImageFix"))return "default"; if(!strcmp(k,"mkxp-z_syntaxTransform"))return getenv("OLDRUBY")?"2":"inherit"; for(int i=0;i<no;i++)if(!strcmp(ok_[i],k))return od[i];return NULL;}
static retro_keyboard_event_t kbcb;
static bool env(unsigned c,void*d){switch(c){
 case RETRO_ENVIRONMENT_SET_KEYBOARD_CALLBACK: kbcb=((const struct retro_keyboard_callback*)d)->callback;return true;
 case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:((struct retro_log_callback*)d)->log=logf_;return true;
 case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:*(const char**)d=sysd;return true;
 case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:*(const char**)d=savd;return true;
 case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:return true;
 case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:*(unsigned*)d=2;return true;
 case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:{struct retro_core_options_v2*o=d;for(struct retro_core_option_v2_definition*q=o->definitions;q&&q->key&&no<4000;q++){ok_[no]=strdup(q->key);od[no++]=strdup(q->default_value?q->default_value:"");}return true;}
 case RETRO_ENVIRONMENT_GET_CAN_DUPE:*(bool*)d=true;return true;
 case RETRO_ENVIRONMENT_GET_VARIABLE:{struct retro_variable*v=d;v->value=var(v->key);return v->value!=NULL;}
 case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:*(bool*)d=false;return true;
 case RETRO_ENVIRONMENT_SET_HW_RENDER:{struct retro_hw_render_callback*h=d;if(h->context_type!=RETRO_HW_CONTEXT_OPENGLES3)return false;h->get_current_framebuffer=getfb;h->get_proc_address=gpa;hw=*h;return true;}
 case RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK:ftc=*(struct retro_frame_time_callback*)d;return true;
 case RETRO_ENVIRONMENT_SHUTDOWN:fprintf(stderr,"BENCH: engine asked to stop at frame %ld\n",frames);stop=1;return true;
 case RETRO_ENVIRONMENT_SET_MESSAGE:fprintf(stderr,"BENCH MESSAGE: %s\n",((struct retro_message*)d)->msg);return true;
 case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:case RETRO_ENVIRONMENT_SET_GEOMETRY:return true;
 case RETRO_ENVIRONMENT_GET_MESSAGE_INTERFACE_VERSION:*(unsigned*)d=0;return true;
 default:return false;}}
static void vid(const void*p,unsigned w,unsigned h,size_t pi){if(p){vw=w;vh=h;}}
static void as(int16_t a,int16_t b){} static size_t ab(const int16_t*d,size_t f){return f;}
static void ip(void){} static unsigned char kb[512];
static int16_t is(unsigned p,unsigned dev,unsigned i,unsigned id){if(!p&&(dev&255)==RETRO_DEVICE_KEYBOARD)return id<512?kb[id]:0;if(p||dev!=RETRO_DEVICE_JOYPAD)return 0;if(id==RETRO_DEVICE_ID_JOYPAD_MASK){int m=0;for(int k=0;k<16;k++)if(pad[k])m|=1<<k;return m;}return id<16?pad[id]:0;}
static const char*bn[16]={"b","y","select","start","up","down","left","right","a","x","l","r","l2","r2","l3","r3"};
static int btn(const char*s){for(int i=0;i<16;i++)if(!strcmp(s,bn[i]))return i;fprintf(stderr,"BENCH: no button %s\n",s);return 15;}
static void (*rrun)(void);
static double now(void){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
static void step(int n){static double next;for(int i=0;i<n&&!stop;i++){double t=now();if(next<t-0.1)next=t;while(now()<next){struct timespec s={0,500000};nanosleep(&s,0);}next+=1/60.0;if(ftc.callback)ftc.callback(ftc.reference?ftc.reference:16667);rrun();frames++;}}
static void shot(const char*f){if(!vw)return;unsigned char*b=malloc(vw*vh*4);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glReadPixels(0,0,vw,vh,GL_RGBA,GL_UNSIGNED_BYTE,b);for(int i=0;i<vw*vh;i++)b[i*4+3]=255;stbi_flip_vertically_on_write(hw.bottom_left_origin);stbi_write_png(f,vw,vh,4,b,vw*4);free(b);}
#define S(n) typeof(n)*p_##n=(void*)dlsym(L,#n)
int main(int c,char**v){ // core game.ini system saves cmds
 sysd=v[3];savd=v[4];FILE*cf=fopen(v[5],"r");
 EGLDisplay d=((PFNEGLGETPLATFORMDISPLAYEXTPROC)eglGetProcAddress("eglGetPlatformDisplayEXT"))(EGL_PLATFORM_SURFACELESS_MESA,EGL_DEFAULT_DISPLAY,NULL);
 eglInitialize(d,0,0);eglBindAPI(EGL_OPENGL_ES_API);EGLint ca[]={EGL_RENDERABLE_TYPE,EGL_OPENGL_ES3_BIT,EGL_SURFACE_TYPE,0,EGL_NONE},n=0;EGLConfig cfg=0;eglChooseConfig(d,ca,&cfg,1,&n);
 EGLint xa[]={EGL_CONTEXT_CLIENT_VERSION,3,EGL_NONE};EGLContext x=eglCreateContext(d,n?cfg:0,0,xa);if(!eglMakeCurrent(d,0,0,x)){fprintf(stderr,"BENCH: no GL %x\n",eglGetError());return 2;}
 fprintf(stderr,"BENCH: %s\n",glGetString(GL_RENDERER));
 glGenTextures(1,&tex);glBindTexture(GL_TEXTURE_2D,tex);glTexImage2D(GL_TEXTURE_2D,0,GL_RGBA8,W,H,0,GL_RGBA,GL_UNSIGNED_BYTE,0);glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_NEAREST);
 glGenRenderbuffers(1,&rb);glBindRenderbuffer(GL_RENDERBUFFER,rb);glRenderbufferStorage(GL_RENDERBUFFER,GL_DEPTH24_STENCIL8,W,H);
 glGenFramebuffers(1,&fbo);glBindFramebuffer(GL_FRAMEBUFFER,fbo);glFramebufferTexture2D(GL_FRAMEBUFFER,GL_COLOR_ATTACHMENT0,GL_TEXTURE_2D,tex,0);glFramebufferRenderbuffer(GL_FRAMEBUFFER,GL_DEPTH_STENCIL_ATTACHMENT,GL_RENDERBUFFER,rb);
 void*L=dlopen(v[1],RTLD_NOW|RTLD_LOCAL);if(!L){fprintf(stderr,"%s\n",dlerror());return 2;}
 S(retro_set_environment);S(retro_set_video_refresh);S(retro_set_audio_sample);S(retro_set_audio_sample_batch);S(retro_set_input_poll);S(retro_set_input_state);S(retro_init);S(retro_load_game);S(retro_run);S(retro_get_system_av_info);
 p_retro_set_environment(env);p_retro_set_video_refresh(vid);p_retro_set_audio_sample(as);p_retro_set_audio_sample_batch(ab);p_retro_set_input_poll(ip);p_retro_set_input_state(is);rrun=p_retro_run;p_retro_init();
 struct retro_game_info g={v[2]};if(!p_retro_load_game(&g)){fprintf(stderr,"BENCH: load failed\n");return 3;}
 struct retro_system_av_info av;p_retro_get_system_av_info(&av);if(hw.context_reset)hw.context_reset();
 char l[512],a[64],b[400];while(!stop&&fgets(l,512,cf)){int k=sscanf(l,"%63s %399s",a,b),nn=4;if(k<1||*a=='#')continue;
  if(!strcmp(a,"quit"))break;else if(!strcmp(a,"run"))step(atoi(b));else if(!strcmp(a,"shot")){shot(b);}
  else if(!strcmp(a,"touch")){int c=atoi(b);kb[294]=kb[c]=1;if(kbcb){kbcb(1,294,0,0);kbcb(1,c,0,0);}step(6);kb[294]=kb[c]=0;if(kbcb){kbcb(0,c,0,0);kbcb(0,294,0,0);}step(60);} /* the second screen: F13 + a key */
  else if(!strcmp(a,"press")){sscanf(l,"%*s %*s %d",&nn);int z=btn(b);pad[z]=1;step(nn);pad[z]=0;step(8);}else if(!strcmp(a,"hold"))pad[btn(b)]=1;else if(!strcmp(a,"release"))pad[btn(b)]=0;
  fprintf(stderr,"BENCH: frame %ld after: %s",frames,l);}
 fprintf(stderr,"BENCH: finished, frames %ld, stopped=%d\n",frames,stop);fflush(0);_exit(stop?1:0);}
