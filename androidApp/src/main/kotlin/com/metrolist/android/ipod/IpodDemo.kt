package com.metrolist.android.ipod

import com.metrolist.shared.model.AlbumTiny
import com.metrolist.shared.model.ArtistTiny
import com.metrolist.shared.model.SongItem

/**
 * A made-up library for README screenshots (debug builds only), so no personal library ends up in them.
 * Ids are the songs' public YouTube videos, so picking one really plays it.
 */
object IpodDemo {
    private fun song(
        id: String,
        title: String,
        artist: String,
        album: String,
        seconds: Long,
    ) = SongItem(
        id = id,
        title = title,
        thumbnail = null,
        artists = listOf(ArtistTiny(null, artist)),
        album = AlbumTiny(null, album),
        duration = seconds,
    )

    val songs =
        listOf(
            song("fJ9rUzIMcZQ", "Bohemian Rhapsody", "Queen", "A Night at the Opera", 354),
            song("09839DpTctU", "Hotel California", "Eagles", "Hotel California", 391),
            song("Zi_XLOBDo_Y", "Billie Jean", "Michael Jackson", "Thriller", 294),
            song("hTWKbfoikeg", "Smells Like Teen Spirit", "Nirvana", "Nevermind", 301),
            song("bx1Bh8ZvH84", "Wonderwall", "Oasis", "(What's the Story) Morning Glory?", 258),
            song("djV11Xbc914", "Take On Me", "a-ha", "Hunting High and Low", 225),
            song("1w7OgIMMRc4", "Sweet Child o' Mine", "Guns N' Roses", "Appetite for Destruction", 356),
            song("FTQbiNvZqaY", "Africa", "Toto", "Toto IV", 295),
            song("xwtdhWltSIg", "Losing My Religion", "R.E.M.", "Out of Time", 268),
            song("d020hcWA_Wg", "Clocks", "Coldplay", "A Rush of Blood to the Head", 307),
            song("gGdGFtwCNBE", "Mr. Brightside", "The Killers", "Hot Fuss", 222),
            song("0J2QdDbelmY", "Seven Nation Army", "The White Stripes", "Elephant", 232),
        ).sortedBy { it.title }

    val playlists =
        linkedMapOf(
            "Liked Music" to songs.take(9),
            "Road Trip" to songs.filter { it.artists[0].name in setOf("Toto", "Eagles", "Queen", "Oasis") },
            "90s Alternative" to songs.filter { it.artists[0].name in setOf("Nirvana", "R.E.M.", "Oasis") },
            "Classic Rock" to songs.filter { it.artists[0].name in setOf("Queen", "Eagles", "Guns N' Roses") },
            "2000s Indie" to songs.filter { it.artists[0].name in setOf("The Killers", "The White Stripes", "Coldplay") },
            "Workout" to songs.shuffled(java.util.Random(7)).take(6),
            "Late Night" to songs.takeLast(5),
        )

    val artists: List<String> = songs.map { it.artists[0].name }.distinct().sortedBy { it.lowercase() }
}
