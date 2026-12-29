package com.frtune.toolkit.priv;

interface IUserService {
    // Shizuku destruye el servicio con esta transacción reservada.
    void destroy() = 16777114;
    void exit() = 1;
    // Ejecuta una orden de shell con los privilegios del servidor (ADB o root) y devuelve
    // "código\nsalida" como una sola cadena.
    String exec(String cmd, int timeoutSec) = 2;
}
