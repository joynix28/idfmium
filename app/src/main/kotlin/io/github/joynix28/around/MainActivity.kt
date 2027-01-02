// SPDX-License-Identifier: MIT
package io.github.joynix28.around

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.lifecycleScope
import io.github.joynix28.around.guide.Guide
import io.github.joynix28.around.guide.Small
import io.github.joynix28.around.notify.Notices
import io.github.joynix28.around.notify.Planner
import io.github.joynix28.around.ui.screen.LivePage
import io.github.joynix28.around.ui.screen.MovePage
import io.github.joynix28.around.ui.screen.Nav
import io.github.joynix28.around.ui.screen.Phone
import io.github.joynix28.around.ui.screen.Root
import io.github.joynix28.around.ui.screen.WelcomePage
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(s: Bundle?) {
        super.onCreate(s); Graph.start(this)
        // Le moteur de la carte est lourd : il se lit à côté, pendant que l'accueil se dessine.
        if (!opened) Graph.scope.launch(kotlinx.coroutines.Dispatchers.Default) { runCatching { org.maplibre.android.LibraryLoader.load() } }
        enableEdgeToEdge(); Phone.attach(this); Notices.channels(this)
        if (!Graph.store.prefs.value.welcomed && Nav.stack.isEmpty()) Nav.stack += (if (io.github.joynix28.around.system.Move.here(this)) MovePage() else WelcomePage()) else if (s == null) Nav.follow(intent)
        if (Graph.store.ongoing() != null) Guide.resume()
        // Ouverte par son icône, une seule fois : un widget, une notification ou un guidage en cours vont droit au but.
        if (s == null && !opened && intent.action == Intent.ACTION_MAIN && Graph.store.ongoing() == null) Nav.opening = io.github.joynix28.around.ui.view.passerby((System.currentTimeMillis() / 1_000).toInt()); opened = true
        setContent { Root() }; Planner.set(this); if (Nav.opening != null) hold()
        // Le téléphone sait à chaque étape ce que doit faire la petite fenêtre si l'on part maintenant.
        lifecycleScope.launch { combine(Guide.state.map { it?.cue?.phase }.distinctUntilChanged(), Graph.store.prefs.map { it.small to it.voice }.distinctUntilChanged()) { a, b -> a to b }.collect { Small.set(this@MainActivity) } }
    }
    private companion object { var opened = false }
    /** L'écran de démarrage du téléphone reste tant que l'accueil se prépare, une seconde et demie au plus : l'animation part ensuite d'un trait. */
    private fun hold() { val v = findViewById<android.view.View>(android.R.id.content); val end = android.os.SystemClock.uptimeMillis() + 1_500
        v.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener { override fun onPreDraw(): Boolean { val go = Nav.ready || android.os.SystemClock.uptimeMillis() > end; if (go) v.viewTreeObserver.removeOnPreDrawListener(this); return go } }) }
    override fun onNewIntent(i: Intent) { super.onNewIntent(i); setIntent(i); Nav.follow(i) }
    override fun onResume() { super.onResume(); Phone.turn++ }
    override fun onUserLeaveHint() { super.onUserLeaveHint(); Small.leaving(this) }
    /** Dans la petite fenêtre, seul le guidage reste ; agrandie, elle rouvre sa page. */
    override fun onPictureInPictureModeChanged(on: Boolean, c: Configuration) { super.onPictureInPictureModeChanged(on, c); Small.on = on; if (on) Nav.sheet = null else if (Guide.on && Nav.top !is LivePage) Nav.open(LivePage()) }
    override fun onDestroy() { Phone.detach(this); super.onDestroy() }
}
