package org.sleeptone.android.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface NightDao {

    @Query("SELECT * FROM nights ORDER BY startAt DESC")
    fun observeAll(): Flow<List<NightEntity>>

    @Query("SELECT * FROM nights ORDER BY startAt DESC LIMIT 1")
    fun observeLatest(): Flow<NightEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(night: NightEntity)

    @Query("DELETE FROM nights")
    suspend fun clear()
}
