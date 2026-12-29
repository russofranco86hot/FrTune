package com.frtune.toolkit.adb

/**
 * SPAKE2 de BoringSSL (compilado en el dispositivo) para el emparejamiento ADB inalámbrico.
 * Rol alice = cliente que se empareja; bob = el adbd del dispositivo objetivo.
 */
class Spake2 private constructor(private var handle: Long) {
    /** Mensaje SPAKE2 propio a enviar al par. */
    val message: ByteArray get() = nativeMsg(handle)

    /** Procesa el mensaje del par y devuelve la clave compartida (64 B) o null si falla. Consume el contexto. */
    fun process(peerMsg: ByteArray): ByteArray? {
        val k = nativeProcess(handle, peerMsg); handle = 0; return k
    }

    fun close() { if (handle != 0L) { nativeFree(handle); handle = 0 } }

    companion object {
        const val ROLE_ALICE = 0
        const val ROLE_BOB = 1

        @Volatile private var loaded = false
        private fun ensure() { if (!loaded) { System.loadLibrary("frtune_spake"); loaded = true } }

        /** Crea un contexto SPAKE2 y genera el mensaje propio. */
        fun start(role: Int, myName: ByteArray, theirName: ByteArray, password: ByteArray): Spake2 {
            ensure()
            val h = nativeStart(role, myName, theirName, password)
            require(h != 0L) { "SPAKE2_CTX_new falló" }
            return Spake2(h)
        }

        @JvmStatic private external fun nativeStart(role: Int, myName: ByteArray, theirName: ByteArray, password: ByteArray): Long
        @JvmStatic private external fun nativeMsg(handle: Long): ByteArray
        @JvmStatic private external fun nativeProcess(handle: Long, peer: ByteArray): ByteArray?
        @JvmStatic private external fun nativeFree(handle: Long)
    }
}
