package com.mobilitybelmonteapp.data.local

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow


@Dao
interface UsuarioDao {
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertar(usuario: UsuarioLocal): Long

    @Query("SELECT * FROM usuarios WHERE correo = :correo LIMIT 1")
    suspend fun buscarPorCorreo(correo: String): UsuarioLocal?

    @Query("SELECT COUNT(*) FROM usuarios")
    suspend fun contar(): Int

    @Query("SELECT * FROM usuarios WHERE rol = 'CONDUCTOR' ORDER BY nombre")
    fun conductores(): Flow<List<UsuarioLocal>>
}

@Dao
interface ViajeDao {
    @Insert
    suspend fun insertar(viaje: ViajeLocal): Long

    /** Inserta o reemplaza: se usa al sincronizar con el backend, que entrega los ids ya definidos. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertarTodos(lista: List<ViajeLocal>)

    @Update
    suspend fun actualizar(viaje: ViajeLocal)

    @Delete
    suspend fun eliminar(viaje: ViajeLocal)

    @Query("DELETE FROM viajes WHERE id = :id")
    suspend fun eliminarPorId(id: Long)

    @Query("DELETE FROM viajes")
    suspend fun borrarTodos()

    @Query("UPDATE viajes SET codigoQr = :codigo WHERE id = :id")
    suspend fun actualizarQr(id: Long, codigo: String)

    @Query("SELECT * FROM viajes WHERE id = :id")
    suspend fun porId(id: Long): ViajeLocal?

    @Query("SELECT * FROM viajes WHERE id = :id")
    fun observarPorId(id: Long): Flow<ViajeLocal?>

    @Query("SELECT * FROM viajes WHERE codigoQr = :codigo LIMIT 1")
    suspend fun porCodigoQr(codigo: String): ViajeLocal?

    @Query("SELECT * FROM viajes WHERE pasajeroId = :pasajeroId ORDER BY fecha DESC, hora DESC")
    fun delPasajero(pasajeroId: Long): Flow<List<ViajeLocal>>

    @Query("SELECT * FROM viajes WHERE conductorId = :conductorId ORDER BY fecha, hora")
    fun delConductor(conductorId: Long): Flow<List<ViajeLocal>>

    @Query("SELECT * FROM viajes WHERE estado = 'PENDIENTE' ORDER BY fecha, hora")
    fun pendientes(): Flow<List<ViajeLocal>>
}

@Dao
interface HistorialDao {
    @Insert
    suspend fun insertar(historial: HistorialLocal)

    @Insert
    suspend fun insertarTodos(lista: List<HistorialLocal>)

    @Query("DELETE FROM historial WHERE viajeId = :viajeId")
    suspend fun eliminarDelViaje(viajeId: Long)

    @Query("DELETE FROM historial")
    suspend fun borrarTodos()

    @Query("SELECT * FROM historial WHERE viajeId = :viajeId ORDER BY id")
    fun delViaje(viajeId: Long): Flow<List<HistorialLocal>>
}