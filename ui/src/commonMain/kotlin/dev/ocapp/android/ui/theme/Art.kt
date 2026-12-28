package dev.ocapp.android.ui.theme

import dev.ocapp.ui.res.Res
import dev.ocapp.ui.res.art_concert
import org.jetbrains.compose.resources.DrawableResource

/**
 * The painting on the home screen: a public-domain work whose image the
 * National Gallery of Art, Washington, releases as Open Access (CC0): nga.gov/artworks/free-images-and-open-access.
 */
data class Artwork(val res: DrawableResource, val title: String, val artist: String, val year: String)

object Art {
    /** The home screen's painting. */
    val concert = Artwork(Res.drawable.art_concert, "The Concert", "Gerrit van Honthorst", "1623")

    const val CREDIT = "National Gallery of Art, Washington · Open Access"
}
