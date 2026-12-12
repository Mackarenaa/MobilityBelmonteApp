package com.mobilitybelmonteapp.data

import android.content.Context
import com.google.gson.Gson
import com.mobilitybelmonteapp.core.Config
import com.mobilitybelmonteapp.data.local.AppDatabase
import com.mobilitybelmonteapp.data.local.HistorialLocal
import com.mobilitybelmonteapp.data.local.UsuarioLocal
import com.mobilitybelmonteapp.data.local.ViajeLocal
import com.mobilitybelmonteapp.data.local.hashClave
import com.mobilitybelmonteapp.data.remote.AbordajeResquest
import com.mobilitybelmonteapp.data.remote.AsignarRequest
import com.mobilitybelmonteapp.data.remote.BelmonteApi
import com.mobilitybelmonteapp.data.remote.ErrorResponse
import com.mobilitybelmonteapp.data.remote.EstadoRequest
import com.mobilitybelmonteapp.data.remote.EstadoViaje
import com.mobilitybelmonteapp.data.remote.LoginRequest
import com.mobilitybelmonteapp.data.remote.RetrofitClient
import com.mobilitybelmonteapp.data.remote.Rol
import com.mobilitybelmonteapp.data.remote.ViajeRequest
import com.mobilitybelmonteapp.data.remote.ViajeResponse
import com.mobilitybelmonteapp.data.remote.toLocal
import com.mobilitybelmonteapp.util.Formato
import com.mobilitybelmonteapp.util.Lugar
import com.mobilitybelmonteapp.util.Lugares
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import retrofit2.HttpException


class BelmonteRepository private constructor(db: AppDatabase) {

    private val usuarioDao = db.usuarioDao()
    private val viajeDao = db.viajeDao()
    private val historialDao = db.historialDao()
    private val mutex = Mutex()

    private val api: BelmonteApi get() = RetrofitClient.api

    /** Con backend, los conductores salen del servidor (con el id que el backend les dio). */
    private val conductoresRemotos = MutableStateFlow<List<UsuarioLocal>>(emptyList())

    // ---------------- Sesión ----------------

    suspend fun asegurarDatos() {
        mutex.withLock {
            // Con backend no se cargan datos de prueba locales: todo viene del servidor
            if (!Config.USAR_BACKEND && usuarioDao.contar() == 0) sembrar()
        }
    }

    suspend fun login(correo: String, password: String): Result<UsuarioLocal> {
        asegurarDatos()
        val c = correo.trim().lowercase()

        if (Config.USAR_BACKEND) {
            val r = llamar { api.login(LoginRequest(c, password)) }.getOrElse { return Result.failure(it) }
            // Para pasajeros y conductores, el id que se usa en toda la app es el del perfil en el backend
            val perfil = r.perfilId ?: r.usuarioId ?: 0L
            sincronizarPara(r.rol, perfil).onFailure { return Result.failure(it) }
            return Result.success(
                UsuarioLocal(id = perfil, nombre = r.nombre, correo = c, passwordHash = "", rol = r.rol.name)
            )
        }

        val usuario = usuarioDao.buscarPorCorreo(c)
        return if (usuario != null && usuario.passwordHash == hashClave(password)) {
            Result.success(usuario)
        } else {
            Result.failure(Exception("Correo o contraseña incorrectos"))
        }
    }

    /** Vuelve a descargar los viajes del usuario que tiene la sesión iniciada. Sin backend no hace nada. */
    suspend fun sincronizar(): Result<Unit> {
        if (!Config.USAR_BACKEND) return Result.success(Unit)
        val s = SessionManager.sesion ?: return Result.failure(Exception("No hay una sesión iniciada"))
        return sincronizarPara(s.rol, s.usuarioId)
    }

    // ---------------- Consultas (siempre desde Room) ----------------

    fun conductores(): Flow<List<UsuarioLocal>> =
        if (Config.USAR_BACKEND) conductoresRemotos else usuarioDao.conductores()

    fun viajesDePasajero(id: Long): Flow<List<ViajeLocal>> = viajeDao.delPasajero(id)
    fun viajesDeConductor(id: Long): Flow<List<ViajeLocal>> = viajeDao.delConductor(id)
    fun pendientes(): Flow<List<ViajeLocal>> = viajeDao.pendientes()
    fun observarViaje(id: Long): Flow<ViajeLocal?> = viajeDao.observarPorId(id)
    fun historial(viajeId: Long): Flow<List<HistorialLocal>> = historialDao.delViaje(viajeId)

    // ---------------- Casos de uso ----------------

    /** CU02: registrar solicitud de traslado (nace en estado PENDIENTE). */
    suspend fun crearViaje(
        pasajeroId: Long,
        pasajeroNombre: String,
        origen: Lugar,
        destino: Lugar,
        fecha: String,
        hora: String,
        vuelo: String?
    ): Result<Long> {
        if (Config.USAR_BACKEND) {
            return llamar {
                val v = api.crearViaje(
                    ViajeRequest(
                        pasajeroId, fecha, hora,
                        origen.nombre, origen.lat, origen.Ing,
                        destino.nombre, destino.lat, destino.Ing, vuelo
                    )
                )
                guardarDelServidor(v)
                v.id ?: 0L
            }
        }
        return Result.success(
            insertarViaje(
                nuevoViaje(pasajeroId, pasajeroNombre, null, null, EstadoViaje.PENDIENTE, fecha, hora, origen, destino, vuelo)
            )
        )
    }

    /** CU04: asignar conductor (solo viajes PENDIENTES). */
    suspend fun asignar(viajeId: Long, conductor: UsuarioLocal): Result<Unit> {
        if (Config.USAR_BACKEND) {
            return llamar { guardarDelServidor(api.asignar(viajeId, AsignarRequest(conductor.id))) }
        }
        val viaje = viajeDao.porId(viajeId)
            ?: return Result.failure(Exception("Viaje no encontrado"))
        if (viaje.Estado != EstadoViaje.PENDIENTE.name) {
            return Result.failure(Exception("Solo se puede asignar un viaje pendiente"))
        }
        viajeDao.actualizar(
            viaje.copy(
                conductorId = conductor.id,
                conductorNombre = conductor.nombre,
                Estado = EstadoViaje.ASIGNADO.name
            )
        )
        registrarHistorial(viajeId, EstadoViaje.ASIGNADO)
        return Result.success(Unit)
    }

    /** CU06: el estado solo avanza un paso (ASIGNADO -> EN_CURSO -> FINALIZADO). */
    suspend fun cambiarEstado(viajeId: Long, nuevo: EstadoViaje): Result<Unit> {
        if (Config.USAR_BACKEND) {
            return llamar { guardarDelServidor(api.cambiarEstado(viajeId, EstadoRequest(nuevo))) }
        }
        val viaje = viajeDao.porId(viajeId)
            ?: return Result.failure(Exception("Viaje no encontrado"))
        val actual = EstadoViaje.valueOf(viaje.Estado)
        if (nuevo == EstadoViaje.ASIGNADO || nuevo.ordinal != actual.ordinal + 1) {
            return Result.failure(Exception("Transición no permitida: $actual -> $nuevo"))
        }
        viajeDao.actualizar(viaje.copy(Estado = nuevo.name))
        registrarHistorial(viajeId, nuevo)
        return Result.success(Unit)
    }

    /** Eliminar: el pasajero puede cancelar una solicitud mientras siga PENDIENTE. */
    suspend fun cancelarSolicitud(viajeId: Long): Result<Unit> {
        if (Config.USAR_BACKEND) {
            return llamar { api.cancelarViaje(viajeId) }.fold(
                onSuccess = {
                    historialDao.eliminarDelViaje(viajeId)
                    viajeDao.eliminarPorId(viajeId)
                    Result.success(Unit)
                },
                onFailure = { Result.failure<Unit>(it) }
            )
        }
        val viaje = viajeDao.porId(viajeId)
            ?: return Result.failure(Exception("Viaje no encontrado"))
        if (viaje.Estado != EstadoViaje.PENDIENTE.name) {
            return Result.failure(Exception("Solo se puede cancelar una solicitud pendiente"))
        }
        historialDao.eliminarDelViaje(viajeId)
        viajeDao.eliminar(viaje)
        return Result.success(Unit)
    }

    /** Lectura de QR: el conductor confirma el abordaje y el viaje pasa a EN_CURSO. */
    suspend fun confirmarAbordajePorQr(codigo: String, conductorId: Long): Result<ViajeLocal> {
        if (Config.USAR_BACKEND) {
            return llamar {
                val v = api.abordaje(AbordajeResquest(codigo.trim(), conductorId))
                guardarDelServidor(v)
                v.toLocal()
            }
        }
        val viaje = viajeDao.porCodigoQr(codigo.trim())
            ?: return Result.failure(Exception("Código QR no reconocido"))
        if (viaje.conductorId != conductorId) {
            return Result.failure(Exception("Este viaje está asignado a otro conductor"))
        }
        if (viaje.Estado != EstadoViaje.ASIGNADO.name) {
            return Result.failure(Exception("El viaje no está listo para iniciar (estado: ${viaje.Estado})"))
        }
        val actualizado = viaje.copy(Estado = EstadoViaje.EN_CURSO.name)
        viajeDao.actualizar(actualizado)
        registrarHistorial(viaje.id, EstadoViaje.EN_CURSO)
        return Result.success(actualizado)
    }

    // ---------------- Conexión con el backend ----------------

    /**
     * Descarga los viajes que le corresponden a cada rol y los guarda en Room:
     * el pasajero, los suyos; el conductor, los que tiene asignados; el administrador, los pendientes.
     */
    private suspend fun sincronizarPara(rol: Rol, perfilId: Long): Result<Unit> = llamar {
        val viajes: List<ViajeResponse> = when (rol) {
            Rol.PASAJERO -> api.viajeDePasajero(perfilId)
            Rol.CONDUCTOR -> api.viajesDeConductor(perfilId)
            Rol.ADMIN -> api.pendientes()
        }

        if (rol == Rol.ADMIN) {
            conductoresRemotos.value = api.conductoresDisponibles().map { c ->
                UsuarioLocal(
                    id = c.id ?: 0L, nombre = c.nombre, correo = "", passwordHash = "",
                    rol = Rol.CONDUCTOR.name, patenteVehiculo = c.patenteVehiculo
                )
            }
        }

        // El seguimiento de todos los viajes se pide en una sola consulta: /api/viajes/historial?ids=1,2,3
        val ids = viajes.mapNotNull { it.id }
        val historial = if (ids.isEmpty()) emptyList() else api.historial(ids.joinToString(","))

        viajeDao.borrarTodos()
        historialDao.borrarTodos()
        viajeDao.insertarTodos(viajes.map { it.toLocal() })
        historialDao.insertarTodos(historial.map { it.toLocal() })
    }

    /** Guarda en Room un viaje que acaba de responder el backend, junto con su seguimiento. */
    private suspend fun guardarDelServidor(v: ViajeResponse) {
        viajeDao.insertarTodos(listOf(v.toLocal()))
        val id = v.id ?: return
        historialDao.eliminarDelViaje(id)
        historialDao.insertarTodos(api.historial(id.toString()).map { it.toLocal() })
    }

    /** Convierte los errores del backend (400, 404, 409...) en mensajes legibles para la pantalla. */
    private suspend fun <T> llamar(bloque: suspend () -> T): Result<T> = try {
        Result.success(bloque())
    } catch (e: HttpException) {
        val mensaje = try {
            Gson().fromJson(e.response()?.errorBody()?.string(), ErrorResponse::class.java).mensaje
        } catch (ex: Exception) {
            "Error ${e.code()}"
        }
        Result.failure(Exception(mensaje))
    } catch (e: IOException) {
        Result.failure(Exception("No hay conexión con el servidor"))
    }

    // ---------------- Internos (modo local) ----------------

    private fun nuevoViaje(
        pasajeroId: Long, pasajeroNombre: String,
        conductorId: Long?, conductorNombre: String?,
        estado: EstadoViaje, fecha: String, hora: String,
        origen: Lugar, destino: Lugar, vuelo: String?
    ) = ViajeLocal(
        pasajeroId = pasajeroId,
        pasajeroNombre = pasajeroNombre,
        conductorId = conductorId,
        conductorNombre = conductorNombre,
        fecha = fecha,
        hora = hora,
        origenDireccion = origen.nombre,
        origenLat = origen.lat,
        origenLng = origen.Ing,
        destinoDireccion = destino.nombre,
        destinoLat = destino.lat,
        destinoLng = destino.Ing,
        numeroVuelo = vuelo,
        Estado = estado.name
    )

    private suspend fun insertarViaje(viaje: ViajeLocal): Long {
        val id = viajeDao.insertar(viaje)
        viajeDao.actualizarQr(id, "BELMONTE-V$id")
        historialDao.insertar(HistorialLocal(viajeId = id, estado = viaje.Estado, fechaHora = Formato.ahoraIso()))
        return id
    }

    private suspend fun registrarHistorial(viajeId: Long, estado: EstadoViaje) {
        historialDao.insertar(HistorialLocal(viajeId = viajeId, estado = estado.name, fechaHora = Formato.ahoraIso()))
    }

    /** Datos 100% ficticios (solo modo local). Clave de todos los usuarios: Demo1234 */
    private suspend fun sembrar() {
        val clave = hashClave("Demo1234")
        usuarioDao.insertar(UsuarioLocal(nombre = "Admin Demo", correo = "admin@belmonte.test", passwordHash = clave, rol = Rol.ADMIN.name))
        val p1 = usuarioDao.insertar(UsuarioLocal(nombre = "Pasajero Uno", correo = "pasajero1@belmonte.test", passwordHash = clave, rol = Rol.PASAJERO.name))
        val p2 = usuarioDao.insertar(UsuarioLocal(nombre = "Pasajero Dos", correo = "pasajero2@belmonte.test", passwordHash = clave, rol = Rol.PASAJERO.name))
        val c1 = usuarioDao.insertar(UsuarioLocal(nombre = "Conductor Uno", correo = "conductor1@belmonte.test", passwordHash = clave, rol = Rol.CONDUCTOR.name, patenteVehiculo = "AAAA-11"))
        val c2 = usuarioDao.insertar(UsuarioLocal(nombre = "Conductor Dos", correo = "conductor2@belmonte.test", passwordHash = clave, rol = Rol.CONDUCTOR.name, patenteVehiculo = "BBBB-22"))

        val hoy = Formato.hoyIso()
        insertarViaje(nuevoViaje(p1, "Pasajero Uno", c1, "Conductor Uno", EstadoViaje.ASIGNADO, hoy, "08:30", Lugares.aeropuerto, Lugares.lasCondes, "LA502"))
        insertarViaje(nuevoViaje(p2, "Pasajero Dos", null, null, EstadoViaje.PENDIENTE, hoy, "11:00", Lugares.providencia, Lugares.vitacura, null))
        insertarViaje(nuevoViaje(p1, "Pasajero Uno", c1, "Conductor Uno", EstadoViaje.EN_CURSO, hoy, "16:15", Lugares.centro, Lugares.aeropuerto, "LA801"))
        insertarViaje(nuevoViaje(p2, "Pasajero Dos", c2, "Conductor Dos", EstadoViaje.FINALIZADO, hoy, "07:00", Lugares.nunoa, Lugares.costanera, null))
        insertarViaje(nuevoViaje(p1, "Pasajero Uno", null, null, EstadoViaje.PENDIENTE, hoy, "19:30", Lugares.huechuraba, Lugares.aeropuerto, "LA603"))
        insertarViaje(nuevoViaje(p2, "Pasajero Dos", c1, "Conductor Uno", EstadoViaje.ASIGNADO, hoy, "18:00", Lugares.elGolf, Lugares.estacionCentral, null))
    }

    companion object {
        @Volatile
        private var instancia: BelmonteRepository? = null

        fun get(context: Context): BelmonteRepository =
            instancia ?: synchronized(this) {
                instancia ?: BelmonteRepository(AppDatabase.get(context)).also { instancia = it }
            }
    }
}