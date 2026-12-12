package com.mobilitybelmonteapp.data.remote

import com.mobilitybelmonteapp.data.local.HistorialLocal
import com.mobilitybelmonteapp.data.local.ViajeLocal

fun ViajeResponse.toLocal() = ViajeLocal(
    id = id ?: 0L,
    pasajeroId = pasajeroId ?: 0L,
    pasajeroNombre = pasajeroNombre,
    conductorId = conductorId,
    conductorNombre = conductorNombre,
    fecha = fecha,
    hora = hora.take(5),                       // "08:30:00" -> "08:30"
    origenDireccion = origenDireccion,
    origenLat = origenLat,
    origenLng = origenLng,
    destinoDireccion = destinoDireccion,
    destinoLat = destinoLat,
    destinoLng = destinoLng,
    numeroVuelo = numeroVuelo,
    Estado = estado.name,
    codigoQr = codigoQr ?: "BELMONTE-V${id ?: 0L}"
)

fun HistorialResponse.toLocal() = HistorialLocal(
    viajeId = viajeId ?: 0L,
    estado = estado.name,
    fechaHora = fechaCambio.replace("T", " ")
        .take(16)   // "2026-11-20T10:30:15" -> "2026-11-20 10:30"
)