package net.sigmabeta.chipbox.entities.joins

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import net.sigmabeta.chipbox.entities.ArtistEntity
import net.sigmabeta.chipbox.entities.TrackEntity

@Entity(
    tableName = "track_artist_join",
    primaryKeys = ["trackId", "artistId"],
    // The composite primary key covers trackId, but artistId needs its own index so deleting an
    // artist doesn't scan the whole join table (Room's foreign-key check).
    indices = [Index("artistId")],
    foreignKeys = [
        ForeignKey(
            entity = TrackEntity::class,
            parentColumns = arrayOf("id"),
            childColumns = arrayOf("trackId"),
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
data class TrackArtistJoin(val trackId: Long, val artistId: Long)
