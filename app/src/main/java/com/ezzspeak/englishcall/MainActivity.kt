package com.ezzspeak.englishcall

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Bg = Color(0xFF0B1120)
private val Bg2 = Color(0xFF0E1729)
private val Card = Color(0xFF151E32)
private val Card2 = Color(0xFF1C2740)
private val Accent = Color(0xFF3B82F6)
private val AccentDeep = Color(0xFF1D4ED8)
private val Mint = Color(0xFF34D399)
private val Amber = Color(0xFFF59E0B)
private val Ink = Color(0xFFE9EFFA)
private val Muted = Color(0xFF8FA0BA)
private val Danger = Color(0xFFEF4444)

class MainActivity : ComponentActivity() {

    private lateinit var call: CallController

    private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        call.onPermissionResult(granted)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        call = CallController(applicationContext)
        call.warmUp()
        call.onRequestPermission = { micPermission.launch(Manifest.permission.RECORD_AUDIO) }
        val demo = intent.getStringExtra("screen")
        val feed = intent.getStringExtra("feed")
        if (feed != null) {
            call.setFeed(feed)
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                call.startCall()
            }, 1500)
        }
        setContent {
            EnglishCallTheme {
                AppRoot(call, demo)
            }
        }
    }

    override fun onDestroy() {
        if (isFinishing) call.shutdown()
        super.onDestroy()
    }
}

@Composable
private fun EnglishCallTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent,
            onPrimary = Color.White,
            background = Bg,
            onBackground = Ink,
            surface = Card,
            onSurface = Ink,
            surfaceVariant = Card2,
            onSurfaceVariant = Muted,
            error = Danger
        ),
        content = content
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppRoot(c: CallController, demo: String?) {
    var showSettings by remember { mutableStateOf(demo == "settings") }
    var showIntro by remember { mutableStateOf(!c.introSeen() && demo == null) }
    val active = c.phase != CallPhase.IDLE && c.phase != CallPhase.ENDED

    LaunchedEffect(demo) {
        if (demo == "call") c.demoCall()
    }

    val view = LocalView.current
    LaunchedEffect(active) {
        view.keepScreenOn = active
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Bg, Bg2)))
    ) {
        if (active) {
            CallScreen(c, onSettings = { showSettings = true })
        } else {
            HomeScreen(c, showIntro, onSettings = { showSettings = true }, onDismissIntro = { showIntro = false; c.markIntroSeen() })
        }

        c.fatal?.let { message ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color(0xCC05080F))
                    .padding(28.dp),
                contentAlignment = Alignment.Center
            ) {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(22.dp))
                        .background(Card)
                        .padding(22.dp)
                ) {
                    Text("مشكلة في المكالمة", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(10.dp))
                    Text(message, color = Muted, fontSize = 14.sp, lineHeight = 22.sp)
                    Spacer(Modifier.height(18.dp))
                    PillButton("تمام", filled = true) { c.clearFatal() }
                }
            }
        }
    }

    if (showSettings) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            sheetState = sheetState,
            containerColor = Card
        ) {
            SettingsSheet(c, onClose = { showSettings = false })
        }
    }
}

@Composable
private fun HomeScreen(c: CallController, showIntro: Boolean, onSettings: () -> Unit, onDismissIntro: () -> Unit) {
    Column(
        Modifier
            .fillMaxSize()
            .padding(horizontal = 22.dp)
            .padding(top = 18.dp, bottom = 20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("English Call", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
                Text("مكالمة إنجليزي كل يوم", color = Muted, fontSize = 12.sp)
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "الإعدادات", tint = Muted)
            }
        }

        Spacer(Modifier.weight(1f))

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            StartButton(onClick = { c.startCall() })
            Spacer(Modifier.height(26.dp))
            Text("ابدأ المكالمة", color = Ink, fontSize = 25.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(10.dp))
            Text(
                "سام هيكلمك إنجليزي ويسألك أسئلة، وانت ترد عليه بصوتك",
                color = Muted,
                fontSize = 14.sp,
                lineHeight = 22.sp,
                textAlign = TextAlign.Center
            )
        }

        Spacer(Modifier.weight(1f))

        if (c.micDenied) {
            val ctx = LocalContext.current
            Column(
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(Card)
                    .padding(16.dp)
            ) {
                Text("محتاج إذن المايك", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(
                    "من غير المايك سام مش هيسمعك. لو مش ظاهرلك طلب الإذن، افتح إعدادات التطبيق واسمح بالمايك من هناك.",
                    color = Muted, fontSize = 12.5.sp, lineHeight = 19.sp
                )
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    PillButton("اسمح بالمايك", filled = true) { c.startCall() }
                    PillButton("افتح الإعدادات", filled = false) {
                        val i = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", ctx.packageName, null))
                        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        ctx.startActivity(i)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
        }

        if (showIntro) {
            NoticeCard(
                title = "أول مكالمة؟",
                body = "دوس الزرار الزرق ورد على سام بصوتك. لو مش فاهم كلمة قوله بالإنجليزي أو بالعربي وهو هيشرحها.",
                action = "فهمت"
            ) { onDismissIntro() }
            Spacer(Modifier.height(12.dp))
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            InfoChip("المستوى", levelLabel(c.level), Modifier.weight(1f)) { onSettings() }
            InfoChip("السرعة", rateLabel(c.rate), Modifier.weight(1f)) { onSettings() }
        }
        Spacer(Modifier.height(14.dp))
        Text(
            "مجاني · محتاج إنترنت · شغال في الخلفية",
            color = Muted.copy(alpha = 0.7f),
            fontSize = 11.5.sp,
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun CallScreen(c: CallController, onSettings: () -> Unit) {
    val listState = rememberLazyListState()
    LaunchedEffect(c.lines.size, c.partial) {
        val total = c.lines.size
        if (total > 0) listState.animateScrollToItem(total - 1)
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 8.dp, end = 12.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { c.endCall() }) {
                Icon(Icons.Filled.Close, contentDescription = "إنهاء", tint = Muted)
            }
            Column(Modifier.weight(1f)) {
                Text("سام", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "متصل · " + clock(c.seconds),
                    color = Muted,
                    fontSize = 12.sp
                )
            }
            IconButton(onClick = onSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "الإعدادات", tint = Muted)
            }
        }

        Spacer(Modifier.height(6.dp))

        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            AvatarOrb(c.phase)
            Spacer(Modifier.height(14.dp))
            Text(statusLine(c.phase, c.usingServerStt), color = statusColor(c.phase), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            c.notice?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, color = Amber, fontSize = 12.sp)
            }
        }

        Spacer(Modifier.height(16.dp))

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 18.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp, Alignment.Bottom)
        ) {
            items(c.lines) { line -> Bubble(line) }
            if (c.partial.isNotBlank()) {
                item { Bubble(Line(true, c.partial), dim = true) }
            }
        }

        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp, vertical = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                CircleControl(
                    size = 58.dp,
                    background = if (c.pushActive) Accent else Card2,
                    content = { MicGlyph(if (c.pushActive) Color.White else Muted, 24.dp) },
                    onClick = { c.interrupt() },
                    onHold = { c.beginPushToTalk() },
                    onRelease = { c.endPushToTalk() }
                )
                Spacer(Modifier.height(6.dp))
                Text("اضغط واتكلم", color = Muted.copy(alpha = 0.8f), fontSize = 10.5.sp)
            }
            CircleControl(
                size = 70.dp,
                background = Danger,
                content = { Icon(Icons.Filled.Phone, contentDescription = "إنهاء", tint = Color.White, modifier = Modifier.size(30.dp)) },
                onClick = { c.endCall() }
            )
        }
    }
}

@Composable
private fun StartButton(onClick: () -> Unit) {
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(178.dp)
                .background(
                    Brush.radialGradient(listOf(Accent.copy(alpha = 0.22f), Color.Transparent)),
                    CircleShape
                )
        )
        Box(
            Modifier
                .size(142.dp)
                .shadow(18.dp, CircleShape)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Accent, AccentDeep)))
                .clickable { onClick() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.Phone,
                contentDescription = "ابدأ المكالمة",
                tint = Color.White,
                modifier = Modifier.size(58.dp)
            )
        }
    }
}

@Composable
private fun AvatarOrb(phase: CallPhase) {
    val transition = rememberInfiniteTransition(label = "orb")
    val pulse by transition.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(1400, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "pulse"
    )
    val active = phase == CallPhase.SPEAKING || phase == CallPhase.LISTENING
    val tint = when (phase) {
        CallPhase.SPEAKING -> Accent
        CallPhase.LISTENING -> Mint
        CallPhase.THINKING -> Amber
        else -> Muted
    }
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size((128 * (if (active) pulse else 1f)).dp)
                .background(
                    Brush.radialGradient(listOf(tint.copy(alpha = 0.18f), Color.Transparent)),
                    CircleShape
                )
        )
        Box(
            Modifier
                .size(104.dp)
                .clip(CircleShape)
                .background(Brush.linearGradient(listOf(Card2, Card))),
            contentAlignment = Alignment.Center
        ) {
            Text("S", color = Ink, fontSize = 38.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun Bubble(line: Line, dim: Boolean = false) {
    val fromUser = line.fromUser
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = if (fromUser) Arrangement.End else Arrangement.Start
    ) {
        Box(
            Modifier
                .fillMaxWidth(0.86f)
                .clip(
                    RoundedCornerShape(
                        topStart = 18.dp,
                        topEnd = 18.dp,
                        bottomStart = if (fromUser) 18.dp else 6.dp,
                        bottomEnd = if (fromUser) 6.dp else 18.dp
                    )
                )
                .background(if (fromUser) AccentDeep.copy(alpha = if (dim) 0.35f else 0.55f) else Card)
                .padding(horizontal = 15.dp, vertical = 11.dp)
        ) {
            Text(
                line.text,
                color = if (dim) Ink.copy(alpha = 0.55f) else Ink,
                fontSize = 14.5.sp,
                lineHeight = 21.sp
            )
        }
    }
}

@Composable
private fun CircleControl(
    size: androidx.compose.ui.unit.Dp,
    background: Color,
    content: @Composable () -> Unit,
    onClick: () -> Unit,
    onHold: (() -> Unit)? = null,
    onRelease: (() -> Unit)? = null
) {
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(background)
            .pointerInput(Unit) {
                detectTapGestures(
                    onPress = {
                        if (onHold != null) {
                            onHold()
                            tryAwaitRelease()
                            onRelease?.invoke()
                        } else {
                            onClick()
                        }
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) { content() }
}

@Composable
private fun MicGlyph(color: Color, size: androidx.compose.ui.unit.Dp) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val stroke = w * 0.09f
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.35f, h * 0.08f),
            size = Size(w * 0.30f, h * 0.50f),
            cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.15f, w * 0.15f)
        )
        drawArc(
            color = color,
            startAngle = 0f,
            sweepAngle = 180f,
            useCenter = false,
            topLeft = Offset(w * 0.22f, h * 0.28f),
            size = Size(w * 0.56f, h * 0.42f),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        drawLine(
            color = color,
            start = Offset(w * 0.5f, h * 0.70f),
            end = Offset(w * 0.5f, h * 0.90f),
            strokeWidth = stroke,
            cap = StrokeCap.Round
        )
    }
}

@Composable
private fun InfoChip(label: String, value: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(16.dp))
            .background(Card)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp)
    ) {
        Text(label, color = Muted, fontSize = 11.sp)
        Spacer(Modifier.height(3.dp))
        Text(value, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun NoticeCard(title: String, body: String, action: String, onAction: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(Card)
            .padding(16.dp)
    ) {
        Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(body, color = Muted, fontSize = 12.5.sp, lineHeight = 19.sp)
        Spacer(Modifier.height(12.dp))
        PillButton(action, filled = true, onClick = onAction)
    }
}

@Composable
private fun PillButton(text: String, filled: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(if (filled) Accent else Card2)
            .clickable { onClick() }
            .padding(horizontal = 18.dp, vertical = 10.dp)
    ) {
        Text(text, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SettingsSheet(c: CallController, onClose: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 22.dp)
            .padding(bottom = 26.dp)
    ) {
        Text("الإعدادات", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(18.dp))

        SectionLabel("مستوى إنجليزيك")
        Segmented(
            options = listOf("auto" to "تلقائي", "beginner" to "مبتدئ", "intermediate" to "متوسط"),
            selected = c.level,
            onSelect = { c.chooseLevel(it) }
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "تلقائي يعني سام بيظبط كلامه على حسب اللي بيسمعه منك.",
            color = Muted.copy(alpha = 0.8f),
            fontSize = 11.5.sp
        )

        Spacer(Modifier.height(20.dp))
        SectionLabel("سرعة كلام سام")
        Segmented(
            options = listOf("1.0" to "عادي", "0.85" to "أبطأ", "0.7" to "أبطأ كتير"),
            selected = when {
                c.rate >= 0.95f -> "1.0"
                c.rate >= 0.8f -> "0.85"
                else -> "0.7"
            },
            onSelect = { c.chooseRate(it.toFloat()) }
        )

        Spacer(Modifier.height(20.dp))
        SectionLabel("صوت سام")
        Segmented(
            options = listOf("best" to "الأفضل", "alt" to "صوت تاني"),
            selected = c.voiceChoice,
            onSelect = { c.chooseVoiceSlot(it) }
        )

        Spacer(Modifier.height(20.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("محرك الموبايل للتعرف على الصوت", color = Ink, fontSize = 13.5.sp)
                Text(
                    "شغال. لو محرك الموبايل مالوش خدمة أو فشل مرتين، سام بيحوّل الكلام على السيرفر لوحده من غير ما يسألك.",
                    color = Muted.copy(alpha = 0.8f), fontSize = 11.sp, lineHeight = 16.sp
                )
            }
            Switch(checked = c.useDeviceStt, onCheckedChange = { c.toggleDeviceStt(it) })
        }

        Spacer(Modifier.height(16.dp))
        Text(
            "التصحيح بيجي جوه الكلام بشكل طبيعي، مش درس قواعد.",
            color = Muted.copy(alpha = 0.8f),
            fontSize = 11.5.sp
        )
        Spacer(Modifier.height(18.dp))
        PillButton("تمام", filled = true, onClick = onClose)
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun Segmented(options: List<Pair<String, String>>, selected: String, onSelect: (String) -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Card2)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        options.forEach { (value, label) ->
            val active = value == selected
            Box(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(11.dp))
                    .background(if (active) Accent else Color.Transparent)
                    .clickable { onSelect(value) }
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    label,
                    color = if (active) Color.White else Muted,
                    fontSize = 13.sp,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                )
            }
        }
    }
    }
}

private fun statusLine(phase: CallPhase, server: Boolean): String = when (phase) {
    CallPhase.CONNECTING -> "بيتصل…"
    CallPhase.SPEAKING -> "سام بيتكلم…"
    CallPhase.LISTENING -> if (server) "بيسمعك · احتياطي" else "بيسمعك · اتكلم براحتك"
    CallPhase.THINKING -> "بيفكر…"
    CallPhase.ENDED -> "انتهت المكالمة"
    CallPhase.IDLE -> ""
}

private fun statusColor(phase: CallPhase): Color = when (phase) {
    CallPhase.SPEAKING -> Accent
    CallPhase.LISTENING -> Mint
    CallPhase.THINKING -> Amber
    else -> Muted
}

private fun clock(seconds: Int): String {
    val m = seconds / 60
    val s = seconds % 60
    return (if (m < 10) "0$m" else "$m") + ":" + (if (s < 10) "0$s" else "$s")
}

private fun levelLabel(level: String): String = when (level) {
    "beginner" -> "مبتدئ"
    "intermediate" -> "متوسط"
    else -> "تلقائي"
}

private fun rateLabel(rate: Float): String = when {
    rate >= 0.95f -> "عادي"
    rate >= 0.8f -> "أبطأ"
    else -> "أبطأ كتير"
}
