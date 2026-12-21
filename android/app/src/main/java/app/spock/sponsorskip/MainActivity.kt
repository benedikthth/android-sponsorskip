package app.spock.sponsorskip

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private val BG = Color(0xFF0B0D10)
private val CARD = Color(0xFF15191E)
private val INK = Color(0xFFECE8E1)
private val DIM = Color(0xFF8B8F96)
private val ACCENT = Color(0xFF7EE0A6)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { Screen() }
    }
}

private fun pretty(sec: Double): String {
    val s = sec.toLong()
    return when {
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min ${s % 60} s"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}

/** One setup step: why SponsorSkip cannot work yet, and the single button that fixes it. */
@Composable
private fun RequirementCard(title: String, body: String, cta: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(CARD).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(title, color = INK, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        Text(body, color = DIM, fontSize = 14.sp)
        Box(Modifier.clip(RoundedCornerShape(24.dp)).background(ACCENT).clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp)) {
            Text(cta, color = BG, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun Screen() {
    val ctx = LocalContext.current
    var allowed by remember { mutableStateOf(false) }
    var exempt by remember { mutableStateOf(true) }
    var saved by remember { mutableDoubleStateOf(0.0) }
    var count by remember { mutableIntStateOf(0) }
    var recent by remember { mutableStateOf(emptyList<String>()) }
    LifecycleResumeEffect(Unit) {
        val enabled = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: ""
        allowed = enabled.contains(ComponentName(ctx, Listener::class.java).flattenToString())
        exempt = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)
        saved = Stats.savedSeconds(ctx); count = Stats.count(ctx); recent = Stats.recent(ctx)
        onPauseOrDispose { }
    }

    Column(
        Modifier.fillMaxSize().background(BG).windowInsetsPadding(WindowInsets.systemBars)
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Spacer(Modifier.height(24.dp))
        Text("SponsorSkip", color = INK, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Text("Skips sponsor reads in YouTube. You do nothing.", color = DIM, fontSize = 15.sp)

        if (!allowed) {
            RequirementCard(
                title = "SponsorSkip is off.",
                body = "Android shows a video's position only to apps with notification access. SponsorSkip reads only the download notifications of YouTube.",
                cta = "Turn on",
                onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) },
            )
        } else if (!exempt) {
            // Without this, the phone kills SponsorSkip when memory is low and blocks the restart.
            RequirementCard(
                title = "SponsorSkip can stop without a warning.",
                body = "The phone stops apps in the background to save battery, and it does not start SponsorSkip again. Let SponsorSkip run in the background. SponsorSkip uses no battery while no video plays.",
                cta = "Keep SponsorSkip on",
                onClick = { ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) },
            )
        }

        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(CARD).padding(22.dp)) {
            Text("TIME NOT SPENT ON SPONSORS", color = DIM, fontSize = 11.sp, letterSpacing = 2.sp)
            Spacer(Modifier.height(8.dp))
            Text(pretty(saved), color = ACCENT, fontSize = 44.sp, fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
            Text("$count segments skipped", color = DIM, fontSize = 14.sp)
        }

        if (recent.isNotEmpty()) {
            Text("RECENT", color = DIM, fontSize = 11.sp, letterSpacing = 2.sp, modifier = Modifier.padding(top = 6.dp))
            val fmt = DateTimeFormatter.ofPattern("d MMM HH:mm")
            recent.forEach { line ->
                val f = line.split('\t', limit = 4)
                if (f.size == 4) Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(f[3], color = INK, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${label(f[1])} · ${Instant.ofEpochMilli(f[0].toLong()).atZone(ZoneId.systemDefault()).format(fmt)}", color = DIM, fontSize = 12.sp)
                    }
                    Text("${f[2]} s", color = ACCENT, fontSize = 14.sp, fontFamily = FontFamily.Monospace)
                }
            }
        } else if (allowed) {
            Text("Nothing skipped yet. Watch something with a sponsor read.", color = DIM, fontSize = 14.sp)
        }
        Spacer(Modifier.height(10.dp))
        Text("Segments come from SponsorBlock (sponsor, self-promo, \"like and subscribe\"). Rewind into a skipped part and it plays.", color = DIM, fontSize = 12.sp)
    }
}
