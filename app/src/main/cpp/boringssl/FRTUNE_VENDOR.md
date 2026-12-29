Subconjunto mínimo de BoringSSL (solo lo que necesita SPAKE2) vendorizado para
compilar su criptografía en el dispositivo. Origen: https://github.com/google/boringssl
commit f24cd3cd5e22fcfda0080cfe2da127db5b26e8d3. Licencia: ver include/openssl (OpenSSL/ISC/Apache).
Se compila con OPENSSL_NO_ASM (C puro, idéntico en todas las ABIs). No se modifica
ningún fichero; la aleatoriedad y dos primitivas bn se aportan aparte en ../frtune_spake_shim.cc
