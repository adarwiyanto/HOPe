package id.my.hopenoodles.launcher

import android.content.pm.ResolveInfo
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

private val Red = Color(0xFFE60810)
private val DeepRed = Color(0xFFB9000C)
private val Paper = Color(0xFFFAF6F1)
private val Pink = Color(0xFFFDE4DF)
private val Ink = Color(0xFF1D1719)
private val WhiteLogo = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    0f, 0f, 0f, 0f, 255f,
    0f, 0f, 0f, 0f, 255f,
    0f, 0f, 0f, 0f, 255f,
    0f, 1.65f, 0f, 0f, -150f,
)))

@Composable
internal fun LauncherDashboard(
    now: ZonedDateTime,
    apps: List<ResolveInfo>,
    notice: String?,
    openPos: () -> Unit,
    openApp: (ResolveInfo) -> Unit,
    otherApps: () -> Unit,
    settings: () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Paper)) {
        val large = maxWidth >= 950.dp && maxHeight >= 570.dp
        val gap = if (large) 22.dp else 12.dp
        val bannerHeight = (maxHeight * 0.245f).coerceIn(82.dp, 212.dp)
        val footerHeight = (maxHeight * 0.132f).coerceIn(56.dp, 106.dp)
        Column(Modifier.fillMaxSize()) {
            LauncherBanner(now, bannerHeight)
            Column(Modifier.weight(1f).fillMaxWidth().padding(horizontal = gap)) {
                Row(Modifier.weight(1f).fillMaxWidth().padding(top = gap, bottom = gap),
                    horizontalArrangement = Arrangement.spacedBy(gap)) {
                    PrimaryTile(Modifier.weight(0.44f).fillMaxHeight(), large, openPos)
                    Column(Modifier.weight(0.56f).fillMaxHeight()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            DashboardIcon(Shape.Grid, Red, Modifier.size(if (large) 34.dp else 24.dp))
                            Text("Aplikasi Operasional", fontSize = if (large) 29.sp else 19.sp,
                                color = Ink, fontWeight = FontWeight.ExtraBold, maxLines = 1)
                        }
                        Spacer(Modifier.height(if (large) 16.dp else 8.dp))
                        if (apps.isEmpty()) {
                            Surface(onClick = settings, modifier = Modifier.fillMaxSize(),
                                color = Color.White, shape = RoundedCornerShape(22.dp), border = StrokeBorder) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    DashboardIcon(Shape.Grid, Red, Modifier.size(34.dp))
                                    Spacer(Modifier.height(8.dp))
                                    Text("Belum ada aplikasi yang diizinkan", fontWeight = FontWeight.SemiBold, color = Ink)
                                    Text("Atur shortcut melalui Pengaturan Launcher", color = Red, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                        } else {
                            BoxWithConstraints(Modifier.fillMaxSize()) {
                                val spacing = if (large) 16.dp else 8.dp
                                val tileHeight = ((maxHeight - spacing) / 2).coerceAtLeast(72.dp)
                                LazyVerticalGrid(GridCells.Fixed(if (maxWidth >= 330.dp) 3 else 2),
                                    contentPadding = PaddingValues(2.dp),
                                    verticalArrangement = Arrangement.spacedBy(spacing),
                                    horizontalArrangement = Arrangement.spacedBy(spacing)) {
                                    items(apps, key = { it.activityInfo.packageName }) { app ->
                                        ShortcutTile(app, tileHeight - 3.dp, large) { openApp(app) }
                                    }
                                }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().height(footerHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    DashboardTile("Daftar Aplikasi", Shape.Grid, Modifier.weight(1f), large, requiresPin = false, click = otherApps)
                    DashboardTile("Pengaturan Launcher", Shape.Settings, Modifier.weight(1f), large, requiresPin = true, click = settings)
                }
                notice?.let {
                    Text(it, color = DeepRed, fontWeight = FontWeight.Medium, fontSize = 12.sp,
                        modifier = Modifier.align(Alignment.End).padding(top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(if (notice == null) gap else 4.dp))
            }
        }
    }
}

private val StrokeBorder = androidx.compose.foundation.BorderStroke(1.dp, Color(0xFFF0EAE5))

@Composable
internal fun LauncherBanner(now: ZonedDateTime, height: Dp) {
    val formatter = remember { DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy", Locale.forLanguageTag("id-ID")) }
    BoxWithConstraints(Modifier.fillMaxWidth().height(height).background(Brush.horizontalGradient(listOf(Red, DeepRed)))) {
        val wide = maxWidth >= 900.dp
        val wave = (height * 0.26f).coerceAtLeast(16.dp)
        Row(Modifier.fillMaxSize().statusBarsPadding().padding(start = maxWidth * 0.07f, end = maxWidth * 0.025f, bottom = wave * .28f),
            verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.hope_logo), "HOPe Noodles",
                Modifier.size((height * .79f).coerceAtMost(170.dp)).clipToBounds()
                    .graphicsLayer {
                        scaleX = 1.035f
                        scaleY = 1.035f
                    }, colorFilter = WhiteLogo)
            Spacer(Modifier.width(if (wide) 22.dp else 10.dp))
            Box(Modifier.height(height * .48f).width(2.dp).background(Color.White.copy(alpha = .90f)))
            Spacer(Modifier.weight(1f))
            DashboardIcon(Shape.Calendar, Color.White, Modifier.size(if (wide) 29.dp else 21.dp))
            Spacer(Modifier.width(10.dp))
            Text(now.format(formatter), color = Color.White, fontWeight = FontWeight.SemiBold,
                fontSize = if (wide) 20.sp else 15.sp, maxLines = 1)
            Spacer(Modifier.width(if (wide) 54.dp else 14.dp))
            DashboardIcon(Shape.Noodles, Color(0xFFFFA298), Modifier.size((height * .65f).coerceAtMost(154.dp)))
        }
        Waves(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(wave), Color(0xFFFF443F), Paper)
    }
}

@Composable
private fun PrimaryTile(modifier: Modifier, large: Boolean, open: () -> Unit) {
    BoxWithConstraints(modifier.clip(RoundedCornerShape(if (large) 39.dp else 24.dp))
        .background(Brush.linearGradient(listOf(Color(0xFFF51519), Color(0xFFAB0009))))) {
        Waves(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(maxHeight * .24f),
            Color(0xFFF61519), Color(0xFFC6000B), reverse = true)
        val iconSize = (maxHeight * .39f).coerceIn(44.dp, 160.dp)
        Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            DashboardIcon(Shape.Register, Color.White, Modifier.size(iconSize))
            Spacer(Modifier.height(if (large) 10.dp else 2.dp))
            Text("HOPe POS", color = Color.White, fontWeight = FontWeight.Black,
                fontSize = if (large) 57.sp else 33.sp, maxLines = 1)
            Spacer(Modifier.height(if (large) 4.dp else 1.dp))
            Text("Aplikasi Kasir & Transaksi", color = Color.White, fontSize = if (large) 26.sp else 15.sp, maxLines = 1)
            Spacer(Modifier.height(if (large) 19.dp else 8.dp))
            Button(onClick = open, modifier = Modifier.fillMaxWidth(.63f).height(if (large) 58.dp else 42.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Red),
                contentPadding = PaddingValues(horizontal = 10.dp)) {
                Text("Buka POS", fontWeight = FontWeight.Black, fontSize = if (large) 27.sp else 17.sp)
                Spacer(Modifier.width(10.dp))
                DashboardIcon(Shape.Arrow, Red, Modifier.size(if (large) 22.dp else 15.dp))
            }
        }
    }
}

@Composable
private fun DashboardTile(label: String, icon: Shape, modifier: Modifier, large: Boolean,
                          requiresPin: Boolean, click: () -> Unit) {
    Surface(onClick = click, modifier = modifier.fillMaxHeight(), color = Pink,
        shape = RoundedCornerShape(if (large) 27.dp else 17.dp)) {
        Row(Modifier.padding(horizontal = if (large) 26.dp else 12.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (large) 21.dp else 9.dp)) {
            Box(Modifier.size(if (large) 76.dp else 39.dp)) {
                DashboardIcon(icon, Red, Modifier.align(Alignment.TopStart).fillMaxSize(.81f))
                if (requiresPin) {
                    Box(Modifier.align(Alignment.BottomEnd).size(if (large) 35.dp else 20.dp)
                        .background(Pink, RoundedCornerShape(7.dp)).padding(2.dp)) {
                        DashboardIcon(Shape.Lock, Red, Modifier.fillMaxSize())
                    }
                }
            }
            Box(Modifier.height(if (large) 61.dp else 30.dp).width(2.dp).background(Red))
            Column(Modifier.weight(1f)) {
                Text(label, fontWeight = FontWeight.ExtraBold, color = Ink, fontSize = if (large) 27.sp else 17.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (requiresPin) Text("PIN admin", color = Color(0xFF5A5050), fontSize = if (large) 19.sp else 13.sp)
            }
            DashboardIcon(Shape.Arrow, Red, Modifier.size(if (large) 28.dp else 15.dp))
        }
    }
}

@Composable
private fun ShortcutTile(app: ResolveInfo, height: Dp, large: Boolean, click: () -> Unit) {
    val pm = LocalContext.current.packageManager
    val icon = remember(app, pm) { app.loadIcon(pm).toBitmap(144, 144).asImageBitmap() }
    val label = remember(app, pm) { app.loadLabel(pm).toString() }
    ElevatedCard(onClick = click, modifier = Modifier.height(height).border(1.dp, Color(0xFFF5F0EC), RoundedCornerShape(23.dp)),
        shape = RoundedCornerShape(23.dp), colors = CardDefaults.elevatedCardColors(containerColor = Color.White),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp)) {
        Column(Modifier.fillMaxSize().padding(7.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically)) {
            Image(icon, null, Modifier.size(if (large) 77.dp else 47.dp))
            Text(label, color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = if (large) 22.sp else 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun Waves(modifier: Modifier, accent: Color, base: Color, reverse: Boolean = false) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val wave = Path().apply {
            moveTo(0f, h * if (reverse) .27f else .37f)
            cubicTo(w * .19f, h * 1.08f, w * .27f, h * if (reverse) 1.22f else -.21f, w * .49f, h * .34f)
            cubicTo(w * .68f, h * if (reverse) .14f else .70f, w * .79f, h * 1.22f, w, h * .12f)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(wave, accent)
        withTransform({ translate(top = h * .19f) }) { drawPath(wave, base) }
        if (!reverse) drawRect(base, topLeft = Offset(0f, h * .92f),
            size = androidx.compose.ui.geometry.Size(w, h * .08f))
    }
}

private enum class Shape(val data: String, val filled: Boolean = false) {
    Register("M12 2Q11 2 11 3V7Q11 8 12 8H16V10H6Q5 10 4.5 11L2 17Q1.6 18 3 18H21Q22.4 18 22 17L19.5 11Q19 10 18 10V8H21Q22 8 22 7V3Q22 2 21 2ZM13 4H20V6H13ZM6 12H8L7.6 14H5.2ZM9 12H11V14H8.5ZM12 12H14V14H12ZM15 12H17L17.7 14H15ZM4.7 15H7.3L6.9 17H3.9ZM8.4 15H11V17H8ZM12 15H14V17H12ZM15 15H18L18.7 17H15ZM1 19H23Q24 19 24 20V23Q24 24 23 24H1Q0 24 0 23V20Q0 19 1 19Z", true),
    Grid("M2 1H9Q11 1 11 3V9Q11 11 9 11H3Q1 11 1 9V3Q1 1 2 1ZM15 1H21Q23 1 23 3V9Q23 11 21 11H15Q13 11 13 9V3Q13 1 15 1ZM3 13H9Q11 13 11 15V21Q11 23 9 23H3Q1 23 1 21V15Q1 13 3 13ZM15 13H21Q23 13 23 15V21Q23 23 21 23H15Q13 23 13 21V15Q13 13 15 13Z", true),
    Settings("M10 1H14L15 4L18 5L21 4L23 8L21 10V14L23 16L21 20L18 19L15 20L14 23H10L9 20L6 19L3 20L1 16L3 14V10L1 8L3 4L6 5L9 4ZM12 7A5 5 0 1 0 12 17A5 5 0 1 0 12 7Z", true),
    Lock("M5 11V7A7 7 0 0 1 19 7V11H21Q23 11 23 13V22Q23 24 21 24H3Q1 24 1 22V13Q1 11 3 11ZM8 11H16V7A4 4 0 0 0 8 7ZM12 14A2 2 0 0 0 11 17.7V21H13V17.7A2 2 0 0 0 12 14Z", true),
    Arrow("M8 5L15 12L8 19"),
    Calendar("M4 5H20Q22 5 22 7V20Q22 22 20 22H4Q2 22 2 20V7Q2 5 4 5ZM7 2V8M17 2V8M2 11H22M8 16L11 19L16 14"),
    Noodles("M2 14Q4 22 9 22L10 23H16L17 22Q21 21 23 14ZM2 14Q12.5 12 23 14M6 10L23 4M9 11L24 6M9 14C11 12 7 10 10 9M12 14C14 12 10 10 13 8M13 7C16 4 10 3 13 1M17 6C19 4 15 2 17 0"),
}

@Composable
private fun DashboardIcon(icon: Shape, color: Color, modifier: Modifier) {
    val path = remember(icon) { PathParser().parsePathString(icon.data).toPath().apply {
        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
    } }
    Canvas(modifier) {
        val unit = size.minDimension / 26f
        withTransform({
            translate((size.width - unit * 24f) / 2f, (size.height - unit * 24f) / 2f)
            scale(unit, unit, Offset.Zero)
        }) {
            if (icon.filled) drawPath(path, color)
            else drawPath(path, color, style = Stroke(if (icon == Shape.Noodles) .95f else 2f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}
