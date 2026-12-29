// Puente JNI hacia el SPAKE2 de BoringSSL para el emparejamiento ADB inalámbrico.
#include <jni.h>
#include <openssl/curve25519.h>
#include <cstring>
#include <vector>

namespace {
struct Session {
  SPAKE2_CTX *ctx = nullptr;
  std::vector<uint8_t> msg;  // mensaje SPAKE2 propio ya generado
};
}

extern "C" {

// Crea el contexto, genera el mensaje propio y devuelve un manejador (puntero).
JNIEXPORT jlong JNICALL
Java_com_frtune_toolkit_adb_Spake2_nativeStart(JNIEnv *env, jclass, jint role,
    jbyteArray myName, jbyteArray theirName, jbyteArray password) {
  auto bytes = [&](jbyteArray a, std::vector<uint8_t> &out) {
    jsize n = env->GetArrayLength(a); out.resize(n);
    if (n) env->GetByteArrayRegion(a, 0, n, reinterpret_cast<jbyte *>(out.data()));
  };
  std::vector<uint8_t> mine, theirs, pw;
  bytes(myName, mine); bytes(theirName, theirs); bytes(password, pw);
  spake2_role_t r = (role == 0) ? spake2_role_alice : spake2_role_bob;
  SPAKE2_CTX *ctx = SPAKE2_CTX_new(r, mine.data(), mine.size(), theirs.data(), theirs.size());
  if (!ctx) return 0;
  auto *s = new Session();
  s->ctx = ctx;
  s->msg.resize(SPAKE2_MAX_MSG_SIZE);
  size_t len = 0;
  if (!SPAKE2_generate_msg(ctx, s->msg.data(), &len, s->msg.size(), pw.data(), pw.size())) {
    SPAKE2_CTX_free(ctx); delete s; return 0;
  }
  s->msg.resize(len);
  return reinterpret_cast<jlong>(s);
}

// Devuelve el mensaje SPAKE2 propio.
JNIEXPORT jbyteArray JNICALL
Java_com_frtune_toolkit_adb_Spake2_nativeMsg(JNIEnv *env, jclass, jlong handle) {
  auto *s = reinterpret_cast<Session *>(handle);
  if (!s) return nullptr;
  jbyteArray out = env->NewByteArray((jsize) s->msg.size());
  env->SetByteArrayRegion(out, 0, (jsize) s->msg.size(), reinterpret_cast<const jbyte *>(s->msg.data()));
  return out;
}

// Procesa el mensaje del par y devuelve la clave compartida (o null si falla). Libera el contexto.
JNIEXPORT jbyteArray JNICALL
Java_com_frtune_toolkit_adb_Spake2_nativeProcess(JNIEnv *env, jclass, jlong handle, jbyteArray peer) {
  auto *s = reinterpret_cast<Session *>(handle);
  if (!s) return nullptr;
  jsize n = env->GetArrayLength(peer);
  std::vector<uint8_t> in(n);
  if (n) env->GetByteArrayRegion(peer, 0, n, reinterpret_cast<jbyte *>(in.data()));
  uint8_t key[64]; size_t klen = 0;
  int ok = SPAKE2_process_msg(s->ctx, key, &klen, sizeof key, in.data(), in.size());
  SPAKE2_CTX_free(s->ctx); s->ctx = nullptr;
  jbyteArray out = nullptr;
  if (ok) {
    out = env->NewByteArray((jsize) klen);
    env->SetByteArrayRegion(out, 0, (jsize) klen, reinterpret_cast<const jbyte *>(key));
  }
  delete s;
  return out;
}

JNIEXPORT void JNICALL
Java_com_frtune_toolkit_adb_Spake2_nativeFree(JNIEnv *, jclass, jlong handle) {
  auto *s = reinterpret_cast<Session *>(handle);
  if (!s) return;
  if (s->ctx) SPAKE2_CTX_free(s->ctx);
  delete s;
}

}  // extern "C"
