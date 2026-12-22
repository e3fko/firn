package sk.firn.app.data

import android.content.Context
import androidx.room.AutoMigration
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import sk.firn.app.track.GpsPoint

@Entity(tableName = "rides")
data class Ride(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startedAt: Long,
    /** null = záznam beží alebo ho prerušil pád; vtedy ho pri štarte uzavrieme posledným bodom. */
    val endedAt: Long? = null,
    @ColumnInfo(defaultValue = "0") val interrupted: Boolean = false,
    @ColumnInfo(defaultValue = "0") val simulated: Boolean = false,
    /** Názov súboru, z ktorého jazda prišla; null = zaznamenaná v tejto aplikácii. */
    val imported: String? = null,
)

@Entity(
    tableName = "points",
    foreignKeys = [ForeignKey(Ride::class, ["id"], ["rideId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("rideId", "timeMs")],
)
data class PointRow(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val rideId: Long,
    val timeMs: Long,
    val lat: Double,
    val lon: Double,
    val altitude: Double?,
    val accuracy: Float?,
    val speed: Float?,
) {
    fun toPoint() = GpsPoint(timeMs, lat, lon, altitude, accuracy, speed)
}

/** Posledné údaje stredísk a predpovede, aby fungovali offline. */
@Entity(tableName = "responses")
data class SavedResponse(@PrimaryKey val path: String, val body: String, val savedAt: Long)

@Dao
interface FirnDao {
    @Insert suspend fun addRide(ride: Ride): Long
    @Insert suspend fun addPoint(point: PointRow)
    @Insert suspend fun addPoints(points: List<PointRow>)
    @Query("SELECT * FROM rides") suspend fun allRides(): List<Ride>

    /** Celá jazda alebo nič: prerušený import nenechá polovicu trasy. */
    @Transaction
    suspend fun addWithPoints(ride: Ride, points: List<GpsPoint>) {
        val id = addRide(ride)
        for (part in points.chunked(1000)) addPoints(part.map { PointRow(0, id, it.timeMs, it.lat, it.lon, it.altitude, it.accuracy, it.speed) })
    }

    @Query("SELECT * FROM rides WHERE endedAt IS NOT NULL ORDER BY startedAt DESC") fun rides(): Flow<List<Ride>>
    @Query("SELECT * FROM rides WHERE id = :id") suspend fun ride(id: Long): Ride?
    @Query("SELECT * FROM points WHERE rideId = :rideId ORDER BY timeMs, id") suspend fun points(rideId: Long): List<PointRow>
    @Query("UPDATE rides SET endedAt = :endedAt WHERE id = :id") suspend fun finish(id: Long, endedAt: Long)
    @Query("DELETE FROM rides WHERE id = :id") suspend fun delete(id: Long)

    @Query(
        "UPDATE rides SET interrupted = 1, endedAt = COALESCE(" +
            "(SELECT MAX(timeMs) FROM points WHERE rideId = rides.id), startedAt) WHERE endedAt IS NULL",
    )
    suspend fun closeInterrupted(): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE) suspend fun save(response: SavedResponse)
    /** Odpovede zo staršej verzie, ktorá čítala údaje cez server. */
    @Query("DELETE FROM responses WHERE path LIKE '/api/%'") suspend fun dropServerResponses()
    @Query("SELECT * FROM responses WHERE path = :path") suspend fun saved(path: String): SavedResponse?
}

@Database(entities = [Ride::class, PointRow::class, SavedResponse::class], version = 2, autoMigrations = [AutoMigration(1, 2)])
abstract class FirnDb : RoomDatabase() {
    abstract fun dao(): FirnDao

    companion object {
        fun open(context: Context) = Room.databaseBuilder(context, FirnDb::class.java, "firn.db").build()
    }
}
