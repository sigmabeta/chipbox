package net.sigmabeta.chipbox.entities.joins

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.GameEntity

@Entity(
    tableName = "game_artist_join",
    primaryKeys = ["gameId", "artistId"],
    // The composite primary key covers gameId, but artistId needs its own index so deleting an
    // artist doesn't scan the whole join table (Room's foreign-key check).
    indices = [Index("artistId")],
    foreignKeys = [
        ForeignKey(
            entity = GameEntity::class,
            parentColumns = arrayOf("id"),
            childColumns = arrayOf("gameId"),
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = ArtistEntity::class,
            parentColumns = arrayOf("id"),
            childColumns = arrayOf("artistId"),
            onDelete = ForeignKey.CASCADE
        )
    ]
)
data class GameArtistJoin(val gameId: Long, val artistId: Long)
