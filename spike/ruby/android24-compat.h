/* Force-included (-include) when building Ruby for Android API 24/25.
   bionic only declares these in API 26+. Stubs are fine: games never enumerate users. */
#ifndef FANDEX_ANDROID24_COMPAT_H
#define FANDEX_ANDROID24_COMPAT_H
#ifndef _GNU_SOURCE
#define _GNU_SOURCE 1
#endif
#include <sys/types.h>
#include <pwd.h>
#include <grp.h>
#if defined(__ANDROID__) && __ANDROID_API__ < 26
static inline void setpwent(void) {}
static inline void endpwent(void) {}
static inline struct passwd *getpwent(void) { return 0; }
static inline void setgrent(void) {}
static inline void endgrent(void) {}
static inline struct group *getgrent(void) { return 0; }
#endif
#endif
