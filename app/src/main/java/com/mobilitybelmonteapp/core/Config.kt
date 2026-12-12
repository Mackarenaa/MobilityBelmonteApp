package com.mobilitybelmonteapp.core

object Config {
        /**
         * true  = la app se conecta al backend Spring Boot (Retrofit) y guarda una copia en Room.
         * false = la app trabaja SOLO con la base local (Room) y sus datos de prueba.
         */
        val USAR_BACKEND = true

        /**
         * Dirección del backend.
         * - Emulador de Android Studio: 10.0.2.2 es el "localhost" de tu PC.
         * - Teléfono físico: la IP de tu PC en la red Wi-Fi (por ejemplo http://192.168.1.15:8080/).
         */
        const val BASE_URL = "http://10.0.2.2:9090/"
    }
