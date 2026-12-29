// Piezas que SPAKE2 necesita pero que viven en subsistemas grandes de BoringSSL
// (el RNG completo y el módulo FIPS). Se aportan aquí para no arrastrarlos:
//  - RAND_bytes: aleatoriedad del sistema vía /dev/urandom (portátil desde API 26).
//  - bn_add_words / bn_select_words: dos primitivas de palabras, reimplementadas con
//    su semántica exacta y en tiempo constante (ver fipsmodule/bn/internal.h).
//  - ERR_put_error: SPAKE2 no consulta la cola de errores; basta un no-op.
#include <openssl/bn.h>
#include "crypto/fipsmodule/bn/internal.h"
#include <cstdint>
#include <cstddef>
#include <fcntl.h>
#include <unistd.h>

namespace bssl {
BN_ULONG bn_add_words(BN_ULONG *rp, const BN_ULONG *ap, const BN_ULONG *bp, size_t num) {
  BN_ULONG carry = 0;
  for (size_t i = 0; i < num; i++) {
    BN_ULONG a = ap[i], b = bp[i];
    BN_ULONG t = a + carry; BN_ULONG c1 = (t < a);
    BN_ULONG r = t + b;     BN_ULONG c2 = (r < t);
    rp[i] = r; carry = c1 + c2;
  }
  return carry;
}
void bn_select_words(BN_ULONG *r, BN_ULONG mask, const BN_ULONG *a, const BN_ULONG *b, size_t num) {
  for (size_t i = 0; i < num; i++) r[i] = (mask & a[i]) | (~mask & b[i]);
}
}  // namespace bssl

extern "C" int RAND_bytes(uint8_t *buf, size_t len) {
  int fd = open("/dev/urandom", O_RDONLY | O_CLOEXEC);
  if (fd < 0) return 0;
  size_t off = 0; int ok = 1;
  while (off < len) {
    ssize_t n = read(fd, buf + off, len - off);
    if (n <= 0) { ok = 0; break; }
    off += (size_t) n;
  }
  close(fd);
  return ok;
}

extern "C" void ERR_put_error(int, int, int, const char *, unsigned) {}
