// FanDex: unpacks .rar games with RARLAB's UnRAR library (any RAR4 or RAR5
// archive), for archives the app's general unpacker (libarchive) can't read,
// such as Pokemon Decay's, whose oversized quick-open header it rejects.
//
// UnRAR source code may be used in any software to handle RAR archives
// without limitations free of charge, but cannot be used to develop RAR
// (WinRAR) compatible archiver and to re-create RAR compression algorithm,
// which is proprietary. Distribution of modified UnRAR source code in separate
// form or as a part of other software is permitted, provided that full text of
// this paragraph, starting from "UnRAR source code" words, is included in
// license, or in documentation if license is not available, and in source
// code comments of resulting package.
// (From UnRAR's license.txt; FanDex uses the UnRAR source unchanged.)

#include <clocale>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <string>

#ifndef _UNIX
#define _UNIX  // dll.hpp: the plain (non-Windows) types
#endif
#include "dll.hpp"

namespace {

struct Ctx {
  void (*on_file)(void *, const char *, int64_t);
  int (*on_bytes)(void *, int64_t);  // returns nonzero to stop
  void *user;
};

int CALLBACK callback(UINT msg, LPARAM user, LPARAM p1, LPARAM p2) {
  Ctx *c = reinterpret_cast<Ctx *>(user);
  switch (msg) {
    case UCM_PROCESSDATA:
      if (c && c->on_bytes && c->on_bytes(c->user, (int64_t)p2)) return -1;
      return 1;
    case UCM_NEEDPASSWORD:
    case UCM_NEEDPASSWORDW:
    case UCM_CHANGEVOLUME:
    case UCM_CHANGEVOLUMEW:
      return -1;  // no passwords; one-part archives only
    default:
      return 1;
  }
}

std::string utf8(const wchar_t *w) {
  std::string out;
  for (; w && *w; ++w) {
    uint32_t c = (uint32_t)*w;
    if (c < 0x80) out += (char)c;
    else if (c < 0x800) { out += (char)(0xC0 | (c >> 6)); out += (char)(0x80 | (c & 0x3F)); }
    else if (c < 0x10000) { out += (char)(0xE0 | (c >> 12)); out += (char)(0x80 | ((c >> 6) & 0x3F)); out += (char)(0x80 | (c & 0x3F)); }
    else { out += (char)(0xF0 | (c >> 18)); out += (char)(0x80 | ((c >> 12) & 0x3F)); out += (char)(0x80 | ((c >> 6) & 0x3F)); out += (char)(0x80 | (c & 0x3F)); }
  }
  return out;
}

}  // namespace

// Unpacks archive into dest. Returns 0, or an UnRAR error number (ERAR_*),
// or -1 when stopped.
extern "C" int fandex_unrar_extract(const char *archive, const char *dest,
                                    void (*on_file)(void *, const char *, int64_t),
                                    int (*on_bytes)(void *, int64_t), void *user) {
  // File names in the archive are Unicode; write them as UTF-8.
  if (!setlocale(LC_CTYPE, "C.UTF-8")) setlocale(LC_CTYPE, "en_US.UTF-8");
  Ctx ctx{on_file, on_bytes, user};
  RAROpenArchiveDataEx od;
  memset(&od, 0, sizeof(od));
  std::string arc(archive);
  od.ArcName = &arc[0];
  od.OpenMode = RAR_OM_EXTRACT;
  od.Callback = callback;
  od.UserData = (LPARAM)&ctx;
  HANDLE h = RAROpenArchiveEx(&od);
  if (!h || od.OpenResult != ERAR_SUCCESS) {
    int r = od.OpenResult ? (int)od.OpenResult : ERAR_UNKNOWN;
    if (h) RARCloseArchive(h);
    return r;
  }
  std::string d(dest);
  int result = 0;
  RARHeaderDataEx hd;
  for (;;) {
    memset(&hd, 0, sizeof(hd));
    int r = RARReadHeaderEx(h, &hd);
    if (r == ERAR_END_ARCHIVE) break;
    if (r != ERAR_SUCCESS) { result = r; break; }
    if (on_file) {
      int64_t size = ((int64_t)hd.UnpSizeHigh << 32) | hd.UnpSize;
      std::string name = hd.FileNameW[0] ? utf8(hd.FileNameW) : std::string(hd.FileName);
      on_file(user, name.c_str(), size);
    }
    r = RARProcessFile(h, RAR_EXTRACT, &d[0], nullptr);
    if (r != ERAR_SUCCESS) { result = r == ERAR_UNKNOWN ? -1 : r; break; }
  }
  RARCloseArchive(h);
  return result;
}

#ifdef __ANDROID__
#include <jni.h>

namespace {
struct JniCtx {
  JNIEnv *env;
  jobject listener;
  jmethodID file;
  jmethodID bytes;
};
void jni_file(void *u, const char *name, int64_t size) {
  JniCtx *c = static_cast<JniCtx *>(u);
  jstring s = c->env->NewStringUTF(name);
  c->env->CallVoidMethod(c->listener, c->file, s, (jlong)size);
  c->env->DeleteLocalRef(s);
  if (c->env->ExceptionCheck()) c->env->ExceptionClear();
}
int jni_bytes(void *u, int64_t n) {
  JniCtx *c = static_cast<JniCtx *>(u);
  jboolean stop = c->env->CallBooleanMethod(c->listener, c->bytes, (jlong)n);
  if (c->env->ExceptionCheck()) { c->env->ExceptionClear(); return 1; }
  return stop ? 1 : 0;
}
}  // namespace

extern "C" JNIEXPORT jint JNICALL
Java_app_fandex_Unrar_extract(JNIEnv *env, jclass, jstring archive, jstring dest, jobject listener) {
  const char *a = env->GetStringUTFChars(archive, nullptr);
  const char *d = env->GetStringUTFChars(dest, nullptr);
  jclass cls = env->GetObjectClass(listener);
  JniCtx ctx{env, listener, env->GetMethodID(cls, "onFile", "(Ljava/lang/String;J)V"),
             env->GetMethodID(cls, "onBytes", "(J)Z")};
  int r = fandex_unrar_extract(a, d, jni_file, jni_bytes, &ctx);
  env->ReleaseStringUTFChars(archive, a);
  env->ReleaseStringUTFChars(dest, d);
  return r;
}
#endif
