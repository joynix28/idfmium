// SPDX-License-Identifier: MIT
package io.github.joynix28.around.system

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.service.quicksettings.TileService
import io.github.joynix28.around.Graph
import io.github.joynix28.around.MainActivity
import io.github.joynix28.around.R
import io.github.joynix28.around.core.Place
import io.github.joynix28.around.core.tr
import io.github.joynix28.around.data.Watch
import io.github.joynix28.around.net.Jx

/** Ce que l'extérieur peut demander : un widget, une notification, un raccourci, une autre application. */
object Links {
    const val ACTION = "io.github.joynix28.around.OUVRIR"
    enum class Go { HOME, WORK, SEARCH, NEW, MIC, ASK, TRAFFIC, TRIP, TO, STOP, SCREEN, LINE, LIVE, PLANS, KEYS, WIDGETS, UPDATE, MOVE, FLEET, WORLD, PLACE_HOME, PLACE_WORK }

    fun intent(c: Context, go: Go, arg: String? = null): Intent = Intent(c, MainActivity::class.java).setAction(ACTION).putExtra("go", go.name).putExtra("arg", arg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        // Deux demandes différentes ne doivent jamais se confondre.
        .setData(Uri.parse("around://" + go.name.lowercase() + "/" + (arg?.hashCode() ?: 0)))
    fun pending(c: Context, go: Go, arg: String? = null): PendingIntent = PendingIntent.getActivity(c, 0, intent(c, go, arg), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun of(p: Place): String = Jx.encodeToString(Place.serializer(), p)
    fun of(w: Watch): String = Jx.encodeToString(Watch.serializer(), w)
    fun watch(s: String?): Watch? = s?.let { runCatching { Jx.decodeFromString(Watch.serializer(), it) }.getOrNull() }
    fun place(s: String?): Place? = s?.let { runCatching { Jx.decodeFromString(Place.serializer(), it) }.getOrNull() }?.takeIf { it.lat in -90.0..90.0 && it.lon in -180.0..180.0 }

    fun web(c: Context, url: String): Boolean = runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    /** Une adresse pour tout le monde. La version y est écrite, pour ne pas avoir à la demander. */
    fun mail(c: Context) { val to = io.github.joynix28.around.ui.screen.MAIL; val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$to?subject=" + Uri.encode("Around " + io.github.joynix28.around.BuildConfig.VERSION_NAME))).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK); if (runCatching { c.startActivity(i) }.isFailure) share(c, to) }
    fun share(c: Context, text: String) { runCatching { c.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
}

object Shortcuts {
    fun set(c: Context) { runCatching {
        val m = c.getSystemService(ShortcutManager::class.java); fun s(id: String, name: Int, icon: Int, go: Links.Go) = ShortcutInfo.Builder(c, id).setShortLabel(c.getString(name)).setIcon(Icon.createWithResource(c, icon).apply { setTint(0xFF12429B.toInt()) }).setIntent(Links.intent(c, go)).build()
        m.dynamicShortcuts = listOf(s("maison", R.string.s_home, R.drawable.ic_home, Links.Go.HOME), s("travail", R.string.s_work, R.drawable.ic_work, Links.Go.WORK), s("recherche", R.string.s_search, R.drawable.ic_search, Links.Go.NEW), s("trafic", R.string.s_traffic, R.drawable.ic_pulse_fill, Links.Go.TRAFFIC))
    } }
}

/** « Rentrer », dans les réglages rapides du téléphone. */
class HomeTile : TileService() {
    override fun onClick() { val i = Links.intent(this, Links.Go.HOME); if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) else @Suppress("DEPRECATION") @android.annotation.SuppressLint("StartActivityAndCollapseDeprecated") startActivityAndCollapse(i) }
    override fun onStartListening() { qsTile?.apply { label = tr("Rentrer", "Go home"); state = android.service.quicksettings.Tile.STATE_INACTIVE; updateTile() } }
}
