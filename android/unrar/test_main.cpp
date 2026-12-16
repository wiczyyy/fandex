// Test program: unpack a .rar with the same code the app uses.
#include <cstdint>
#include <cstdio>
extern "C" int fandex_unrar_extract(const char *, const char *, void (*)(void *, const char *, int64_t), int (*)(void *, int64_t), void *);
static long files = 0; static int64_t bytes = 0;
static void f(void *, const char *n, int64_t s) { if (files < 5 || files % 2000 == 0) printf("file %ld: %s (%lld)\n", files, n, (long long)s); files++; }
static int b(void *, int64_t n) { bytes += n; return 0; }
int main(int c, char **v) { int r = fandex_unrar_extract(v[1], v[2], f, b, nullptr); printf("result %d, %ld files, %lld bytes\n", r, files, (long long)bytes); return r; }
