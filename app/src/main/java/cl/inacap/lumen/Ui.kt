package cl.inacap.lumen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val ink = Color(0xFF27352C)
private val paper = Color(0xFFF8F7F0)
private val green = Color(0xFF425E49)
private val gold = Color(0xFFF3CB77)

private val lightPalette = lightColorScheme(
    primary = green,
    onPrimary = Color.White,
    background = paper,
    surface = paper,
    onSurface = ink,
    onBackground = ink,
    secondaryContainer = Color(0xFFDDE9D9),
    onSecondaryContainer = ink,
    surfaceVariant = Color(0xFFEAEDE2),
    onSurfaceVariant = Color(0xFF47574A),
    outline = Color(0xFF778479),
    outlineVariant = Color(0xFFD6DACD),
    error = Color(0xFFC62828),
    errorContainer = Color(0xFFFCE8E6),
    onErrorContainer = Color(0xFF9E1F1F)
)

private val darkPalette = darkColorScheme(
    primary = Color(0xFFDCDCDC),
    onPrimary = Color(0xFF141414),
    primaryContainer = Color(0xFF2C2C2C),
    onPrimaryContainer = Color(0xFFEBEBEB),
    secondary = Color(0xFFB0B0B0),
    onSecondary = Color(0xFF141414),
    secondaryContainer = Color(0xFF2E2E2E),
    onSecondaryContainer = Color(0xFFF0F0F0),
    background = Color(0xFF121212),
    onBackground = Color(0xFFEAEAEA),
    surface = Color(0xFF121212),
    onSurface = Color(0xFFEAEAEA),
    surfaceVariant = Color(0xFF242424),
    onSurfaceVariant = Color(0xFFA0A0A0),
    outline = Color(0xFF525252),
    outlineVariant = Color(0xFF2B2B2B),
    error = Color(0xFFFF6B6B),
    errorContainer = Color(0xFF331919),
    onErrorContainer = Color(0xFFFF8A8A)
)

private data class LumenTokens(
    val dark: Boolean,
    val cardSurface: Color,
    val navBarSurface: Color,
    val ledTileSurface: Color,
    val logoTileSurface: Color,
    val connectedText: Color,
    val disconnectedText: Color,
    val successBannerBg: Color,
    val successBannerText: Color,
    val pathZone: Color,
    val pathStart: Color,
    val pathTick: Color
)

private val lightTokens = LumenTokens(
    dark = false,
    cardSurface = Color(0xFFF1F1E7),
    navBarSurface = Color(0xFFF0F0E7),
    ledTileSurface = Color(0xFFE6E8DC),
    logoTileSurface = Color(0xFFF4E2AB),
    connectedText = green,
    disconnectedText = Color(0xFF815035),
    successBannerBg = Color(0xFFE3F0E5),
    successBannerText = Color(0xFF2C5A34),
    pathZone = Color(0xFFDCE9D9),
    pathStart = Color(0xFF59685D),
    pathTick = green
)

private val darkTokens = LumenTokens(
    dark = true,
    cardSurface = Color(0xFF1C1C1C),
    navBarSurface = Color(0xFF181818),
    ledTileSurface = Color(0xFF242424),
    logoTileSurface = Color(0xFF262626),
    connectedText = Color(0xFF9AC99E),
    disconnectedText = Color(0xFFD99B66),
    successBannerBg = Color(0xFF1C291E),
    successBannerText = Color(0xFF9AD2A0),
    pathZone = Color(0xFF2B2B2B),
    pathStart = Color(0xFF4A4A4A),
    pathTick = Color(0xFFE0E0E0)
)

private val LocalLumenTokens = staticCompositionLocalOf { lightTokens }

@Composable fun LumenApp(m: LumenModel, dark: Boolean) {
    val tokens = if (dark) darkTokens else lightTokens
    CompositionLocalProvider(LocalLumenTokens provides tokens) {
        MaterialTheme(colorScheme = if (dark) darkPalette else lightPalette) {
            var page by rememberSaveable(m.owner) { mutableIntStateOf(0) }
            if (m.owner == null) {
                Surface(Modifier.fillMaxSize()) { Login(m) }
            } else {
                LaunchedEffect(page, m.owner) {
                    m.clearFeedback()
                    if (page == 1) m.refreshCloudHistory()
                }
                Scaffold(bottomBar = {
                    NavigationBar(containerColor = tokens.navBarSurface) {
                        listOf("Inicio", "Historial", "Ajustes").forEachIndexed { index, name ->
                            NavigationBarItem(
                                selected = page == index,
                                onClick = { page = index },
                                icon = { NavIcon(index) },
                                label = { Text(name) }
                            )
                        }
                    }
                }) { padding ->
                    Box(Modifier.fillMaxSize().padding(padding)) {
                        when (page) {
                            0 -> Home(m)
                            1 -> History(m)
                            else -> Settings(m)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun NavIcon(index: Int, tint: Color = MaterialTheme.colorScheme.primary) {
    Canvas(Modifier.size(22.dp)) {
        val u = size.width / 22f
        fun line(x: Int, y: Int, a: Int, b: Int) = drawLine(tint, Offset(x * u, y * u), Offset(a * u, b * u), 1.7f * u)
        when (index) {
            0 -> {
                drawCircle(tint, 4 * u, style = Stroke(1.7f * u))
                line(11, 1, 11, 4); line(11, 18, 11, 21); line(1, 11, 4, 11); line(18, 11, 21, 11)
                line(4, 4, 6, 6); line(16, 16, 18, 18); line(4, 18, 6, 16); line(16, 6, 18, 4)
            }
            1 -> {
                drawCircle(tint, 9 * u, style = Stroke(1.7f * u))
                line(11, 5, 11, 11); line(11, 11, 15, 13)
            }
            else -> {
                line(2, 5, 20, 5); line(2, 11, 20, 11); line(2, 17, 20, 17)
                drawCircle(tint, 2.5f * u, Offset(7 * u, 5 * u))
                drawCircle(tint, 2.5f * u, Offset(15 * u, 11 * u))
                drawCircle(tint, 2.5f * u, Offset(10 * u, 17 * u))
            }
        }
    }
}

@Composable private fun ThemeToggleButton(dark: Boolean, onToggle: () -> Unit) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    IconButton(
        onClick = onToggle,
        modifier = Modifier.semantics {
            contentDescription = if (dark) "Cambiar a modo claro" else "Cambiar a modo oscuro"
        }
    ) {
        Canvas(Modifier.size(22.dp)) {
            val u = size.width / 22f
            if (dark) {
                drawCircle(tint, 4.2f * u, style = Stroke(1.7f * u))
                fun ray(x: Float, y: Float, a: Float, b: Float) =
                    drawLine(tint, Offset(x * u, y * u), Offset(a * u, b * u), 1.7f * u, StrokeCap.Round)
                ray(11f, 2f, 11f, 4.5f); ray(11f, 17.5f, 11f, 20f)
                ray(2f, 11f, 4.5f, 11f); ray(17.5f, 11f, 20f, 11f)
                ray(4.6f, 4.6f, 6.4f, 6.4f); ray(15.6f, 15.6f, 17.4f, 17.4f)
                ray(4.6f, 17.4f, 6.4f, 15.6f); ray(15.6f, 6.4f, 17.4f, 4.6f)
            } else {
                drawArc(
                    color = tint,
                    startAngle = 35f,
                    sweepAngle = 250f,
                    useCenter = false,
                    topLeft = Offset(3.5f * u, 3.5f * u),
                    size = Size(15f * u, 15f * u),
                    style = Stroke(1.8f * u, cap = StrokeCap.Round)
                )
                drawArc(
                    color = tint,
                    startAngle = 60f,
                    sweepAngle = 195f,
                    useCenter = false,
                    topLeft = Offset(8.5f * u, 4.2f * u),
                    size = Size(10.5f * u, 10.5f * u),
                    style = Stroke(1.6f * u, cap = StrokeCap.Round)
                )
            }
        }
    }
}

@Composable private fun FeedbackBanner(feedback: Feedback?, scope: FeedbackScope) {
    val tokens = LocalLumenTokens.current
    val active = feedback?.takeIf { it.scope == scope }
    var last by remember { mutableStateOf<Feedback?>(null) }
    if (active != null) last = active
    AnimatedVisibility(
        visible = active != null,
        enter = fadeIn(tween(220)) + expandVertically(tween(220)),
        exit = fadeOut(tween(350)) + shrinkVertically(tween(300))
    ) {
        val shown = last ?: return@AnimatedVisibility
        val bg = if (shown.isError) MaterialTheme.colorScheme.errorContainer else tokens.successBannerBg
        val fg = if (shown.isError) MaterialTheme.colorScheme.error else tokens.successBannerText
        Surface(
            shape = RoundedCornerShape(10.dp),
            color = bg,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                text = shown.text,
                color = fg,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
            )
        }
    }
}

@Composable private fun LedBulb(on: Boolean) {
    val tokens = LocalLumenTokens.current
    val glow by animateFloatAsState(if (on) 1f else 0f, tween(320), label = "LedGlow")
    Canvas(
        Modifier
            .size(38.dp)
            .semantics { contentDescription = if (on) "LED encendido" else "LED apagado" }
    ) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerGlowRadius = size.minDimension / 2f
        val bezelRadius = 11.dp.toPx()
        val lensRadius = 8.8.dp.toPx()

        if (glow > 0.01f) {
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFFF7CA5A).copy(alpha = 0.58f * glow),
                        Color(0xFFF3B73F).copy(alpha = 0.22f * glow),
                        Color.Transparent
                    ),
                    center = center,
                    radius = outerGlowRadius
                ),
                radius = outerGlowRadius,
                center = center
            )
        }

        val bezelColor = if (tokens.dark) Color(0xFF3E3E3E) else Color(0xFF9EA299)
        drawCircle(color = bezelColor, radius = bezelRadius, center = center)

        val offCenter = if (tokens.dark) Color(0xFF3A3A3A) else Color(0xFFC9CCC2)
        val offEdge = if (tokens.dark) Color(0xFF262626) else Color(0xFFA6AAA0)
        val onCenter = Color(0xFFFFF8DC)
        val onMid = Color(0xFFFFD166)
        val onEdge = Color(0xFFD99526)

        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    lerp(offCenter, onCenter, glow),
                    lerp(offEdge, onMid, glow),
                    lerp(offEdge, onEdge, glow)
                ),
                center = Offset(center.x - lensRadius * 0.18f, center.y - lensRadius * 0.18f),
                radius = lensRadius * 1.15f
            ),
            radius = lensRadius,
            center = center
        )

        drawCircle(
            color = Color.White.copy(alpha = 0.18f + 0.48f * glow),
            radius = 2.2.dp.toPx(),
            center = Offset(center.x - lensRadius * 0.34f, center.y - lensRadius * 0.34f)
        )
    }
}

@Composable private fun Login(m: LumenModel) {
    val tokens = LocalLumenTokens.current
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var register by rememberSaveable { mutableStateOf(false) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState())
            .padding(horizontal = 26.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(58.dp).background(tokens.logoTileSurface, RoundedCornerShape(19.dp)),
                contentAlignment = Alignment.Center
            ) { NavIcon(0, tint = if (tokens.dark) gold else green) }
            ThemeToggleButton(tokens.dark) { m.setDarkMode(!tokens.dark) }
        }
        Text("Lumen", style = MaterialTheme.typography.displayLarge)
        Text(
            if (register) "Crea una cuenta con tu correo electrónico."
            else "Monitorea la luz y configura cuándo se enciende el LED."
        )
        when {
            !m.firebaseReady -> Text(
                "Falta conectar el proyecto de Firebase. Consulta la guía de configuración.",
                color = MaterialTheme.colorScheme.error
            )
            m.sessionLoading -> Text("Cargando sesión…")
            else -> {
                if (m.firebaseEmulators) Text("Firebase local · usa credenciales de prueba.")
                Input("Correo electrónico", email, { email = it }, type = KeyboardType.Email)
                Input("Contraseña", password, { password = it }, type = KeyboardType.Password)
                FeedbackBanner(m.feedback, FeedbackScope.LOGIN)
                Button(
                    enabled = !m.busy && email.isNotBlank() && password.isNotBlank(),
                    onClick = {
                        m.login(email, password, register)
                        password = ""
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(if (m.busy) "Validando…" else if (register) "Crear cuenta" else "Iniciar sesión")
                }
                TextButton(onClick = { register = !register }, enabled = !m.busy) {
                    Text(if (register) "Ya tengo una cuenta" else "Crear una cuenta")
                }
            }
        }
    }
}

@Composable private fun Home(m: LumenModel) {
    val tokens = LocalLumenTokens.current
    val current = m.reading
    val max = m.config.max
    val percent = current?.light?.let { (100f * it / max).roundToInt() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Lumen", style = MaterialTheme.typography.headlineLarge)
            ThemeToggleButton(tokens.dark) { m.setDarkMode(!tokens.dark) }
        }
        Text(
            if (m.config.simulated) "Modo simulado"
            else if (m.config.scheme == "http") "Arduino · HTTP sin cifrado"
            else "Arduino · HTTPS",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        ElevatedCard(colors = CardDefaults.elevatedCardColors(containerColor = tokens.cardSurface)) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    if (m.online) "Conectado"
                    else if (current != null) "Sin conexión · lectura desactualizada"
                    else "Esperando una lectura",
                    color = if (m.online) tokens.connectedText else tokens.disconnectedText
                )
                Text("Intensidad relativa", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(percent?.let { "$it %" } ?: "—", style = MaterialTheme.typography.displayMedium)
                LightPath(percent, m.editThreshold.toFloat() / max, m.editMode)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Oscuridad", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text("Máxima luz", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = tokens.ledTileSurface,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                "LED",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                when (current?.led) {
                                    true -> "Encendido"
                                    false -> "Apagado"
                                    null -> "Sin lectura"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                        }
                        LedBulb(on = current?.led == true)
                    }
                }
                if (m.lastAt > 0L) {
                    Text(
                        "Última lectura: ${date(m.lastAt)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        Text("Activación automática", style = MaterialTheme.typography.titleLarge)
        Text(current?.let { "Confirmado: ${it.threshold} · ${it.mode.label}" } ?: "Umbral confirmado pendiente")
        Text("Umbral en edición: ${m.editThreshold} / $max")
        Slider(
            value = m.editThreshold.toFloat(),
            valueRange = 0f..max.toFloat(),
            enabled = current != null && !m.applying,
            onValueChange = { m.edit(threshold = it.roundToInt()) },
            modifier = Modifier.semantics { contentDescription = "Umbral de activación" }
        )
        Mode.entries.forEach { mode ->
            Row(
                Modifier.fillMaxWidth().selectable(
                    m.editMode == mode,
                    enabled = current != null && !m.applying,
                    role = Role.RadioButton,
                    onClick = { m.edit(mode = mode) }
                ).padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                RadioButton(selected = m.editMode == mode, onClick = null)
                Text(mode.label)
            }
        }
        if (m.dirty) {
            Text(
                "La zona del gráfico muestra el umbral en edición.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (!m.config.simulated && m.config.host.isBlank()) {
            Text(
                "Configura la IP o nombre del Arduino en Ajustes para recibir lecturas.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else if (!m.config.simulated && m.config.scheme == "https" && !m.hasDeviceToken) {
            Text(
                "Guarda el token del Arduino en Ajustes para enviar cambios.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Button(onClick = m::apply, enabled = m.canApply, modifier = Modifier.fillMaxWidth()) {
            Text(if (m.applying) "Esperando confirmación…" else "Aplicar cambios")
        }
        FeedbackBanner(m.feedback, FeedbackScope.HOME)
        if (m.config.simulated) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Switch(checked = m.manual, onCheckedChange = m::enableManual)
                Text("Control manual del sensor simulado")
            }
            if (m.manual) {
                Text("Valor simulado: ${m.manualLight}")
                Slider(
                    value = m.manualLight.toFloat(),
                    valueRange = 0f..max.toFloat(),
                    onValueChange = { m.setLight(it.roundToInt()) },
                    modifier = Modifier.semantics { contentDescription = "Intensidad simulada" }
                )
            }
            OutlinedButton(onClick = m::toggleOffline) {
                Text(if (m.simulatedOffline) "Restaurar conexión" else "Simular desconexión")
            }
        }
    }
}

@Composable private fun LightPath(percent: Int?, threshold: Float, mode: Mode) {
    val tokens = LocalLumenTokens.current
    val value by animateFloatAsState((percent ?: 0) / 100f, tween(400), label = "Intensidad")
    Canvas(Modifier.fillMaxWidth().height(52.dp).semantics { contentDescription = "Escala de intensidad relativa" }) {
        val inset = 12.dp.toPx()
        val width = (size.width - 2 * inset).coerceAtLeast(0f)
        val y = size.height / 2
        val split = inset + width * threshold
        val left = if (mode == Mode.ABOVE) split else inset
        val right = if (mode == Mode.ABOVE) inset + width else split
        drawRoundRect(
            tokens.pathZone,
            Offset(left, y - 16.dp.toPx()),
            Size((right - left).coerceAtLeast(0f), 32.dp.toPx()),
            CornerRadius(8.dp.toPx())
        )
        drawLine(
            Brush.horizontalGradient(listOf(tokens.pathStart, gold)),
            Offset(inset, y),
            Offset(inset + width, y),
            4.dp.toPx(),
            cap = StrokeCap.Round
        )
        drawLine(tokens.pathTick, Offset(split, y - 11.dp.toPx()), Offset(split, y + 11.dp.toPx()), 1.5.dp.toPx())
        if (percent != null) {
            val point = Offset(inset + width * value, y)
            drawCircle(gold.copy(alpha = .35f), 13.dp.toPx(), point)
            drawCircle(gold, 8.dp.toPx(), point)
            drawCircle(Color(0xFFFFF6DB), 4.dp.toPx(), point)
        }
    }
}

private fun date(time: Long) =
    DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM, Locale.forLanguageTag("es-CL")).format(Date(time))

@Composable private fun History(m: LumenModel) {
    LazyColumn(contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item { Text("Historial", style = MaterialTheme.typography.headlineLarge) }
        if (m.syncState.isNotBlank()) {
            item {
                Text(
                    m.syncState,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (m.events.isEmpty()) item { Text("Todavía no hay lecturas ni eventos guardados.") }
        items(m.events, key = { it.id }) { event ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(event.type, style = MaterialTheme.typography.titleMedium)
                Text(event.details)
                Text(
                    "${date(event.at)} · ${event.source}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
        }
    }
}

@Composable private fun Settings(m: LumenModel) {
    val tokens = LocalLumenTokens.current
    val c = m.config
    val formKey = m.configVersion
    var host by rememberSaveable(formKey) { mutableStateOf(c.host) }
    var port by rememberSaveable(formKey) { mutableStateOf(c.port.toString()) }
    var scheme by rememberSaveable(formKey) { mutableStateOf(c.scheme) }
    var period by rememberSaveable(formKey) { mutableStateOf(c.period.toString()) }
    var max by rememberSaveable(formKey) { mutableStateOf(c.max.toString()) }
    var token by remember { mutableStateOf("") }
    var clearToken by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Ajustes", style = MaterialTheme.typography.headlineLarge)
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Modo oscuro")
            Switch(checked = tokens.dark, onCheckedChange = m::setDarkMode)
        }
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text("Modo de simulación")
            Switch(
                checked = c.simulated,
                enabled = !m.busy && !m.applying,
                onCheckedChange = m::toggleSimulation
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text("Conexión al Arduino", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            listOf("https", "http").forEach { value ->
                FilterChip(
                    selected = scheme == value,
                    onClick = {
                        if (scheme != value && port in listOf("80", "443")) port = if (value == "https") "443" else "80"
                        scheme = value
                    },
                    label = { Text(value.uppercase()) }
                )
            }
        }
        if (scheme == "http") {
            Text(
                "HTTP sin cifrado. Úsalo en una red aislada de laboratorio.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Input("IP o nombre del Arduino", host, { host = it }, type = KeyboardType.Uri)
        Input("Puerto", port, { port = it }, type = KeyboardType.Number)
        Input("Intervalo de actualización (segundos)", period, { period = it }, type = KeyboardType.Number)
        Input("Máximo de la escala del sensor", max, { max = it }, type = KeyboardType.Number)
        if (scheme == "https") {
            Input(
                if (m.hasDeviceToken) "Nuevo token del Arduino" else "Token del Arduino",
                token,
                { token = it },
                type = KeyboardType.Password
            )
            if (m.hasDeviceToken) Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(clearToken, { clearToken = it })
                Text("Eliminar token guardado")
            }
        }
        FeedbackBanner(m.feedback, FeedbackScope.SETTINGS)
        Button(
            enabled = !m.busy && !m.applying,
            onClick = {
                m.save(
                    ConnectionConfig(
                        host = host.trim(),
                        port = port.toIntOrNull() ?: 0,
                        scheme = scheme,
                        period = period.toIntOrNull() ?: 0,
                        max = max.toIntOrNull() ?: 0,
                        simulated = c.simulated
                    ),
                    if (scheme == "https") token else "",
                    clearToken
                )
                token = ""
                clearToken = false
            }
        ) { Text("Guardar ajustes") }
        OutlinedButton(enabled = !m.busy && !m.applying, onClick = m::probe) { Text("Probar conexión guardada") }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Text(m.email.orEmpty())
        Text(
            if (m.firebaseEmulators) "Firebase local" else "Firebase",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        TextButton(enabled = !m.busy && !m.applying, onClick = m::logout) { Text("Cerrar sesión") }
    }
}

@Composable private fun Input(
    label: String,
    value: String,
    update: (String) -> Unit,
    type: KeyboardType = KeyboardType.Text
) {
    OutlinedTextField(
        value = value,
        onValueChange = update,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = type),
        modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (type == KeyboardType.Password) PasswordVisualTransformation()
        else VisualTransformation.None
    )
}
