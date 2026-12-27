package id.my.hopenoodles.hopepos

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

internal enum class Page { SALE, CART, PRODUCTS, HISTORY, OPNAME, REPORT, CLOSE, SETTINGS }

private val Red = Color(0xFFE32612)
private val Navy = Color(0xFF0E2544)
private val Ink = Color(0xFF10172B)
private val Yellow = Color(0xFFFFD229)
private val Paper = Color(0xFFFCF8F1)
private val Card = Color(0xFFFAF2E5)
private val Line = Color(0xFFDCD3C7)
private val Muted = Color(0xFF595968)
private val Indonesian = Locale.forLanguageTag("id-ID")
private val RupiahPrefix = Regex("^Rp\\s*")
private val WhiteLogo = ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
    0f, 0f, 0f, 0f, 255f,
    0f, 0f, 0f, 0f, 255f,
    0f, 0f, 0f, 0f, 255f,
    0f, 1.65f, 0f, 0f, -150f,
)))

internal fun paymentLabel(method: String): String = when (method) {
    "cash" -> "Tunai"
    "qris" -> "QRIS"
    "gofood" -> "GoFood"
    else -> method
}

internal enum class Mark(val strokes: String) {
    Home("M2 11L12 3L22 11M5 10V22H10V15H14V22H19V10"),
    Cart("M2 3H5L8 16H19L22 7H6M9 21H10M17 21H18"),
    Bag("M4 8H20L21 22H3ZM8 9V6A4 4 0 0 1 16 6V9"),
    Clock("M3 12A9 9 0 1 1 6 19M3 5V12H10M12 8V13L16 15"),
    Box("M12 2L22 7V17L12 22L2 17V7ZM2 7L12 12L22 7M12 12V22"),
    Stock("M2 7L12 2L22 7L12 12ZM2 12L12 17L22 12M2 17L12 22L22 17"),
    Chart("M3 13H7V22H3ZM10 8H14V22H10ZM17 3H21V22H17Z"),
    Till("M4 5H20V10L22 14V21H2V14L4 10ZM2 15H22M10 18H14M8 8H16"),
    Settings("M10 2H14L15 5L18 6L21 5L23 9L21 11V13L23 15L21 19L18 18L15 19L14 22H10L9 19L6 18L3 19L1 15L3 13V11L1 9L3 5L6 6L9 5ZM12 8A4 4 0 1 0 12 16A4 4 0 1 0 12 8"),
    Calendar("M4 5H20Q22 5 22 7V20Q22 22 20 22H4Q2 22 2 20V7Q2 5 4 5ZM7 2V8M17 2V8M2 11H22M8 16H16"),
    Coins("M4 7A8 4 0 1 0 20 7A8 4 0 1 0 4 7M4 7V17A8 4 0 0 0 20 17V7M4 12A8 4 0 0 0 20 12"),
    Search("M10 3A7 7 0 1 0 10 17A7 7 0 1 0 10 3M15 15L22 22"),
    Scan("M2 7V3H7M17 3H22V7M22 17V21H17M7 21H2V17M6 7V17M9 7V17M12 7V17M15 7V17M18 7V17"),
    Grid("M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H21V21H14Z"),
    List("M8 5H22M8 12H22M8 19H22M2 5H3M2 12H3M2 19H3"),
    Noodle("M2 12H22Q20 20 15 20L14 22H10L9 20Q4 20 2 12ZM6 10L21 3M10 10L22 6"),
    Drink("M5 7H19L17 22H7ZM4 4H20M13 4L15 1"),
    Snack("M3 13L7 4L15 2L21 8L20 17L13 22L5 19ZM3 13L12 8L21 8M12 8L13 22"),
    Left("M21 12H3M3 12L10 5M3 12L10 19"),
    Right("M9 4L17 12L9 20"),
    Trash("M3 6H21M7 6L8 22H16L17 6M9 6V3H15V6M11 10V18M14 10V18"),
    Tag("M3 12L12 3H21V12L12 21ZM17 7H18"),
    Percent("M4 20L20 4M6 3A3 3 0 1 0 6 9A3 3 0 1 0 6 3M18 15A3 3 0 1 0 18 21A3 3 0 1 0 18 15"),
    Person("M12 3A4 4 0 1 0 12 11A4 4 0 1 0 12 3M3 22V19A9 6 0 0 1 21 19V22Z"),
    Cash("M2 5H22V19H2ZM2 9Q6 9 6 5M18 5Q18 9 22 9M2 15Q6 15 6 19M18 19Q18 15 22 15M12 9A3 3 0 1 0 12 15A3 3 0 1 0 12 9"),
    Qr("M3 3H10V10H3ZM14 3H21V10H14ZM3 14H10V21H3ZM14 14H17V17H21V21M14 21V19"),
    More("M4 12H5M11 12H12M19 12H20"),
    Check("M7 4H17Q22 4 22 9V17Q22 22 17 22H7Q2 22 2 17V9Q2 4 7 4ZM7 13L11 17L17 9"),
    Plus("M5 12H19M12 5V19"),
    Minus("M5 12H19"),
}

@Composable
internal fun PosIcon(mark: Mark, tint: Color, modifier: Modifier = Modifier.size(21.dp)) {
    val path = remember(mark) { PathParser().parsePathString(mark.strokes).toPath() }
    Canvas(modifier) {
        val unit = size.minDimension / 26f
        withTransform({
            translate((size.width - unit * 24f) / 2, (size.height - unit * 24f) / 2)
            scale(unit, unit, Offset.Zero)
        }) { drawPath(path, tint, style = Stroke(1.85f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

private data class Nav(val label: String, val icon: Mark, val page: Page?)
private val SideLinks = listOf(
    Nav("Kasir", Mark.Cart, Page.SALE), Nav("Pesanan Online", Mark.Bag, null),
    Nav("Riwayat Transaksi", Mark.Clock, Page.HISTORY), Nav("Produk", Mark.Box, Page.PRODUCTS),
    Nav("Stok Opname", Mark.Stock, Page.OPNAME), Nav("Laporan", Mark.Chart, Page.REPORT),
    Nav("Tutup Kasir", Mark.Till, Page.CLOSE), Nav("Pengaturan", Mark.Settings, Page.SETTINGS),
)
private val BottomLinks = listOf(
    Nav("Kasir", Mark.Home, Page.SALE), Nav("Produk", Mark.Grid, Page.PRODUCTS),
    Nav("Stok Opname", Mark.Box, Page.OPNAME), Nav("Laporan", Mark.Chart, Page.REPORT), Nav("Pengaturan", Mark.Settings, Page.SETTINGS),
)

@Composable
internal fun Sidebar(page: Page, operator: CheckoutScope?, logout: () -> Unit, navigate: (Page) -> Unit) {
    Column(Modifier.width(174.dp).fillMaxHeight()
        .background(Brush.verticalGradient(listOf(Color(0xFFD92814), Color(0xFFAF1B0C)))).padding(9.dp)) {
        Image(painterResource(R.drawable.hope_logo), "HOPe Noodles",
            Modifier.align(Alignment.CenterHorizontally).size(124.dp).clipToBounds()
                .graphicsLayer {
                    scaleX = 1.035f
                    scaleY = 1.035f
                }, colorFilter = WhiteLogo)
        Spacer(Modifier.height(8.dp))
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(SideLinks) { item ->
                if (item.page == Page.SETTINGS) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = Color.White.copy(alpha = .48f))
                val active = page == item.page || item.page == Page.SALE && page == Page.CART
                val tint = if (active) Color(0xFF510D08) else Color.White.copy(alpha = if (item.page == null) .58f else 1f)
                Surface(onClick = { item.page?.let(navigate) }, enabled = item.page != null,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 42.dp), shape = RoundedCornerShape(10.dp),
                    color = if (active) Color(0xFFFFE5DC) else Color.Transparent) {
                    Row(Modifier.padding(horizontal = 11.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        PosIcon(item.icon, tint, Modifier.size(23.dp))
                        Text(item.label, Modifier.weight(1f), color = tint, fontWeight = FontWeight.SemiBold,
                            fontSize = 12.sp, letterSpacing = 0.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        operator?.let {
            OperatorMenu(false, logout, {}) { open ->
            Row(Modifier.fillMaxWidth().background(Color.White.copy(alpha = .14f), RoundedCornerShape(13.dp)).clickable(onClick = open).padding(9.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PosIcon(Mark.Person, Color.White, Modifier.size(24.dp))
                Column {
                    Text(it.cashierName, color = Color.White, fontWeight = FontWeight.Bold, maxLines = 1)
                    Text(it.branchName, color = Color.White, fontSize = 11.sp, maxLines = 1)
                }
            }
            }
        }
    }
}

@Composable
private fun OperatorMenu(showClose: Boolean, logout: () -> Unit, close: () -> Unit,
                         content: @Composable (() -> Unit) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        content { expanded = true }
        DropdownMenu(expanded, { expanded = false }) {
            if (showClose) DropdownMenuItem(text = { Text("Tutup Kasir") }, onClick = { expanded = false; close() })
            DropdownMenuItem(text = { Text("Keluar") }, onClick = { expanded = false; logout() })
        }
    }
}

@Composable
internal fun PosBottomBar(page: Page, navigate: (Page) -> Unit) {
    NavigationBar(containerColor = Navy, windowInsets = WindowInsets(0, 0, 0, 0), modifier = Modifier.height(65.dp)) {
        BottomLinks.forEach { item ->
            val selected = page == item.page || item.page == Page.SALE && (page == Page.CART || page == Page.HISTORY)
            val tint = if (selected) Navy else Color.White.copy(alpha = if (item.page == null) .48f else 1f)
            NavigationBarItem(selected, { item.page?.let(navigate) }, enabled = item.page != null,
                icon = { PosIcon(item.icon, tint, Modifier.size(22.dp)) },
                label = { Text(item.label, fontSize = 10.sp, maxLines = 1, color = if (selected) Yellow else Color.White.copy(alpha = if (item.page == null) .48f else 1f)) },
                colors = NavigationBarItemDefaults.colors(indicatorColor = Yellow))
        }
    }
}

@Composable
internal fun Header(operator: CheckoutScope?, outbox: List<SaleOutbox>, tablet: Boolean, now: ZonedDateTime, online: Boolean, synced: Boolean, pendingChanges: Int,
                    logout: () -> Unit, close: () -> Unit) {
    val pending = outbox.count { it.state == "PENDING" } + pendingChanges
    val conflicts = outbox.count { it.state == "CONFLICT" }
    val auth = operator != null && operator.validUntilMillis <= now.toInstant().toEpochMilli()
    val badgeText = when {
        auth -> "Masuk ulang"
        pending > 0 -> "$pending tertunda"
        conflicts > 0 -> "$conflicts konflik"
        online && synced -> "Tersinkron"
        online -> "Menunggu sinkron"
        else -> "Offline"
    }
    val dot = if (online && !auth) Color(0xFF5BED6A) else Yellow
    Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(
        if (tablet) listOf(Color(0xFFC12712), Color(0xFF9F1F11)) else listOf(Navy, Color(0xFF15365D))))
        .padding(horizontal = if (tablet) 17.dp else 12.dp, vertical = if (tablet) 13.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (tablet) 17.dp else 9.dp)) {
        if (tablet) {
            Text("HOPe POS", fontSize = 29.sp, color = Color.White, fontWeight = FontWeight.Black, maxLines = 1)
            if (operator != null) {
                Box(Modifier.height(24.dp).width(1.dp).background(Color.White.copy(alpha = .45f)))
                Text(operator.branchName, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            }
            Spacer(Modifier.weight(1f))
        } else {
            Image(painterResource(R.drawable.hope_logo), "HOPe Noodles",
                Modifier.size(52.dp).clip(RoundedCornerShape(9.dp)).border(1.dp, Color.White, RoundedCornerShape(9.dp)))
            Column(Modifier.weight(1f)) {
                Text("HOPe POS", color = Color.White, fontSize = 22.sp, fontWeight = FontWeight.Black, maxLines = 1)
                operator?.let {
                    OperatorMenu(true, logout, close) { open ->
                    Text("${it.cashierName}  |  ${it.branchName}", Modifier.clickable(onClick = open), color = Color.White, fontSize = 11.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (operator != null) {
            Row(Modifier.border(1.dp, dot.copy(alpha = .78f), CircleShape)
                .background(if (online && !auth) Color(0xFF105C28) else Color.Black.copy(alpha = .13f), CircleShape)
                .padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                Box(Modifier.size(6.dp).background(dot, CircleShape))
                Text(badgeText, color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = if (tablet) 13.sp else 10.sp, maxLines = 1)
            }
        }
        if (tablet) {
            PosIcon(Mark.Calendar, Color.White, Modifier.size(21.dp))
            Text(now.format(DateTimeFormatter.ofPattern("EEE, d MMM yyyy", Indonesian)),
                color = Color.White, fontSize = 13.sp)
            Text(now.format(DateTimeFormatter.ofPattern("HH:mm")), fontWeight = FontWeight.Bold, color = Color.White, fontSize = 22.sp)
        }
    }
}

@Composable
internal fun ReportSummary(date: LocalDate, totals: DailyTotals) {
    val shortDate = date.format(DateTimeFormatter.ofPattern("d MMM yyyy", Indonesian))
    Surface(Modifier.fillMaxWidth().padding(horizontal = 9.dp, vertical = 7.dp),
        color = Card, shape = RoundedCornerShape(11.dp), border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Row(Modifier.heightIn(min = 49.dp).padding(horizontal = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
            Metric(Mark.Calendar, date.format(DateTimeFormatter.ofPattern("EEEE", Indonesian)), shortDate, Modifier.weight(1.04f))
            Box(Modifier.height(31.dp).width(1.dp).background(Line))
            Metric(Mark.Till, "Transaksi", totals.sales.toString(), Modifier.weight(.84f))
            Box(Modifier.height(31.dp).width(1.dp).background(Line))
            Metric(Mark.Coins, "Omset", money(totals.totalMinor), Modifier.weight(1.17f))
        }
    }
}

@Composable
private fun Metric(mark: Mark, name: String, value: String, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        PosIcon(mark, Ink, Modifier.size(19.dp))
        Column {
            Text(name, fontSize = 10.sp, color = Ink, maxLines = 1)
            Text(value, fontSize = 12.sp, color = Ink, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
internal fun Catalog(
    products: List<CatalogProduct>, search: String, onSearch: (String) -> Unit,
    category: String, onCategory: (String) -> Unit, tablet: Boolean, readOnly: Boolean,
    stock: Map<Long, String>, orders: () -> Unit, history: () -> Unit, add: (Long) -> Unit,
) {
    var grid by rememberSaveable { mutableStateOf(true) }
    val focusSearch = remember { FocusRequester() }
    val categories = listOf("") + products.map { it.category }.filter { it.isNotBlank() }.distinct()
    val filtered = remember(products, category, search) {
        val query = search.trim()
        products.filter {
            (category.isEmpty() || it.category == category) && (it.name.contains(query, true) || it.code.contains(query, true))
        }
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(Paper).padding(horizontal = if (tablet) 13.dp else 9.dp)) {
        val columns = if (maxWidth >= 294.dp) 3 else 2
        Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            if (readOnly) Text("Produk", Modifier.padding(top = 9.dp), color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = 21.sp)
            else Row(Modifier.fillMaxWidth().padding(top = if (tablet) 12.dp else 2.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                SaleTab("Penjualan", Mark.Cart, Modifier.weight(.97f), active = true)
                SaleTab("Pesanan Online", Mark.Bag, Modifier.weight(1.22f), click = orders)
                SaleTab("Riwayat", Mark.Clock, Modifier.weight(.85f), click = history)
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 2.dp)) {
                items(categories) { current ->
                    val selected = current == category
                    val accent = if (tablet) Red else Navy
                    val icon = when (current.lowercase()) {
                        "mie" -> Mark.Noodle
                        "minuman" -> Mark.Drink
                        "camilan" -> Mark.Snack
                        else -> Mark.Box
                    }
                    Surface(onClick = { onCategory(current) }, shape = CircleShape, color = if (selected) accent else Paper,
                        border = androidx.compose.foundation.BorderStroke(1.dp, if (selected) accent else Line)) {
                        Row(Modifier.padding(horizontal = 9.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (current.isNotEmpty()) PosIcon(icon, if (selected) Color.White else Color(0xFF734B19), Modifier.size(17.dp))
                            Text(current.ifEmpty { "Semua" }, color = if (selected) Color.White else Ink,
                                fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth().height(43.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                BasicTextField(search, onSearch, singleLine = true, cursorBrush = SolidColor(Navy),
                    textStyle = TextStyle(color = Ink, fontSize = 14.sp),
                    modifier = Modifier.weight(1f).fillMaxHeight().focusRequester(focusSearch),
                    decorationBox = { field ->
                        Row(Modifier.fillMaxSize().border(1.dp, Line, CircleShape).padding(horizontal = 9.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                            PosIcon(Mark.Search, Muted, Modifier.size(19.dp))
                            Box(Modifier.weight(1f)) {
                                if (search.isEmpty()) Text("Cari produk (nama / kode)", color = Muted, fontSize = 12.sp, maxLines = 1,
                                    overflow = TextOverflow.Ellipsis)
                                field()
                            }
                        }
                    })
                CatalogTool(Mark.Scan, "Fokus pencarian kode produk", false) { focusSearch.requestFocus() }
                if (tablet) {
                    CatalogTool(Mark.Grid, "Tampilan grid", grid) { grid = true }
                    CatalogTool(Mark.List, "Tampilan daftar", !grid) { grid = false }
                } else CatalogTool(if (grid) Mark.Grid else Mark.List, "Ganti tampilan katalog", true) { grid = !grid }
            }
            if (filtered.isEmpty()) Text("Tidak ada produk.", Modifier.padding(8.dp), color = Muted)
            if (grid) {
                LazyVerticalGrid(GridCells.Fixed(columns), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(7.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                    items(filtered, key = { it.id }) { item -> ProductTile(item, stock[item.id], tablet, readOnly) { add(item.id) } }
                }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    items(filtered, key = { it.id }) { item ->
                        Surface(shape = RoundedCornerShape(11.dp), color = Card, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
                            Row(Modifier.fillMaxWidth().padding(7.dp), verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                ProductPhoto(item.cachedImage, Modifier.size(45.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, color = Ink, fontWeight = FontWeight.Bold, maxLines = 2)
                                    stock[item.id]?.let { Text("Est. stok $it", fontSize = 10.sp, color = Muted) }
                                }
                                Text(money(item.unitMinor), color = Ink, fontWeight = FontWeight.Bold)
                                if (!readOnly && item.offlineEligible) AddProduct(item.name) { add(item.id) }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SaleTab(label: String, icon: Mark, modifier: Modifier, active: Boolean = false, enabled: Boolean = true, click: () -> Unit = {}) {
    val tint = if (enabled) Ink else Muted
    Surface(onClick = click, enabled = enabled && !active, modifier = modifier.height(43.dp), shape = RoundedCornerShape(11.dp),
        color = if (active) Yellow else Paper, border = androidx.compose.foundation.BorderStroke(1.dp, if (active) Color(0xFFE1AD18) else Line)) {
        Row(Modifier.padding(horizontal = 3.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
            PosIcon(icon, tint, Modifier.size(17.dp))
            Text(label, color = tint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun CatalogTool(mark: Mark, name: String, active: Boolean, click: () -> Unit) {
    Surface(onClick = click, color = if (active) Yellow else Paper, modifier = Modifier.size(40.dp, 43.dp),
        shape = RoundedCornerShape(9.dp), border = androidx.compose.foundation.BorderStroke(1.dp, if (active) Yellow else Line)) {
        Box(Modifier.fillMaxSize().semantics { contentDescription = name }, contentAlignment = Alignment.Center) {
            PosIcon(mark, Ink)
        }
    }
}

@Composable
private fun ProductTile(item: CatalogProduct, stock: String?, tablet: Boolean, readOnly: Boolean, add: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Surface(color = Card, shape = shape, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxWidth().padding(5.dp)) {
            ProductPhoto(item.cachedImage, Modifier.fillMaxWidth().aspectRatio(if (tablet) 2.2f else 1.18f))
            Text(item.name, Modifier.padding(start = 3.dp, top = 4.dp), maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontSize = if (tablet) 16.sp else 12.sp, fontWeight = FontWeight.ExtraBold, color = Ink)
            stock?.let { Text("Est. stok $it", Modifier.padding(start = 3.dp), fontSize = 10.sp, color = Muted) }
            Row(Modifier.fillMaxWidth().padding(start = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(money(item.unitMinor), Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    fontSize = if (tablet) 16.sp else 11.sp, letterSpacing = 0.sp,
                    fontWeight = FontWeight.Bold, color = Ink)
                if (!readOnly && item.offlineEligible) AddProduct(item.name, compact = !tablet, add = add)
                else Spacer(Modifier.height(31.dp))
            }
        }
    }
}

@Composable
private fun AddProduct(name: String, compact: Boolean = false, add: () -> Unit) {
    Surface(onClick = add, shape = CircleShape, color = Color(0xFFFFC80C),
        modifier = Modifier.size(if (compact) 27.dp else 32.dp)) {
        Box(Modifier.fillMaxSize().semantics { contentDescription = "Tambah $name" }, contentAlignment = Alignment.Center) {
            PosIcon(Mark.Plus, Ink, Modifier.size(20.dp))
        }
    }
}

@Composable
private fun ProductPhoto(path: String, modifier: Modifier) {
    Box(modifier.clip(RoundedCornerShape(9.dp)).background(Color(0xFFFAF0E4)), contentAlignment = Alignment.Center) {
        if (path.isNotBlank()) {
            AsyncImage(java.io.File(path), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            PosIcon(Mark.Box, Color(0xFFB49A80), Modifier.size(27.dp))
        }
    }
}

@Composable
internal fun Cart(lines: List<DraftLine>, modifier: Modifier, tablet: Boolean, clear: () -> Unit,
                  change: (Long, Int) -> Unit, order: DraftOrder?, rewards: List<DraftReward>,
                  selectRewards: () -> Unit, method: String, selectMethod: (String) -> Unit, pay: () -> Unit,
                  back: (() -> Unit)? = null) {
    val total = lines.sumOf { it.lineTotal }
    Surface(modifier, color = Paper) {
        Column(Modifier.fillMaxSize().padding(horizontal = if (tablet) 14.dp else 10.dp, vertical = 7.dp),
            verticalArrangement = Arrangement.spacedBy(if (tablet) 8.dp else 6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                if (back != null) IconButton(onClick = back, modifier = Modifier.size(37.dp).semantics { contentDescription = "Kembali" }) {
                    PosIcon(Mark.Left, Ink)
                } else PosIcon(Mark.Cart, Red, Modifier.size(25.dp))
                Text("Keranjang Penjualan", Modifier.weight(1f), color = Ink, fontSize = if (tablet) 22.sp else 17.sp,
                    fontWeight = FontWeight.Black, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextButton(onClick = clear, enabled = lines.isNotEmpty(), contentPadding = PaddingValues(horizontal = 4.dp)) {
                    PosIcon(Mark.Trash, if (lines.isEmpty()) Muted else Red, Modifier.size(17.dp))
                    Spacer(Modifier.width(3.dp))
                    Text("Kosongkan", fontSize = 11.sp)
                }
            }
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                if (lines.isEmpty()) item {
                    Box(Modifier.fillMaxWidth().heightIn(min = 92.dp).border(1.dp, Line, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center) { Text("Keranjang masih kosong.", color = Muted) }
                }
                items(lines, key = { it.productId }) { line ->
                    val tile = RoundedCornerShape(11.dp)
                    Row(Modifier.fillMaxWidth().background(Color(0xFFFFFBF6), tile).border(1.dp, Line, tile).padding(5.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(if (tablet) 9.dp else 4.dp)) {
                        ProductPhoto(line.imageUrl, Modifier.size(if (tablet) 51.dp else 43.dp))
                        Column(Modifier.weight(1f)) {
                            Text(line.name, color = Ink, fontWeight = FontWeight.ExtraBold, fontSize = if (tablet) 16.sp else 12.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(money(line.unitMinor), color = Ink, fontSize = if (tablet) 13.sp else 10.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis)
                        }
                        Row(Modifier.border(1.dp, Line, CircleShape).padding(2.dp), verticalAlignment = Alignment.CenterVertically) {
                            QuantityButton(false, line.name) { change(line.productId, -1) }
                            Text(line.quantity.toString(), Modifier.padding(horizontal = if (tablet) 9.dp else 4.dp), color = Ink,
                                fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            QuantityButton(true, line.name) { change(line.productId, 1) }
                        }
                        Text(money(line.lineTotal), color = Ink, fontWeight = FontWeight.ExtraBold,
                            fontSize = if (tablet) 16.sp else 11.sp, maxLines = 1)
                    }
                }
            }
            Column(Modifier.fillMaxWidth().border(1.dp, Line, RoundedCornerShape(12.dp)).padding(4.dp)) {
                Row(Modifier.fillMaxWidth().background(Yellow, RoundedCornerShape(8.dp)).padding(horizontal = 10.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Total Bayar", fontWeight = FontWeight.Black, color = Ink, fontSize = if (tablet) 19.sp else 16.sp)
                    Text(money(total), fontWeight = FontWeight.Black, color = Ink, fontSize = if (tablet) 21.sp else 17.sp, maxLines = 1)
                }
            }
            if (order != null) {
                TextButton(onClick = selectRewards) {
                    Text("${order.label} • ${order.points} poin • Reward ${rewards.sumOf { it.quantity }}")
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Method("Tunai", Mark.Cash, Modifier.weight(1f), method == "cash") { selectMethod("cash") }
                Method("QRIS", Mark.Qr, Modifier.weight(1f), method == "qris") { selectMethod("qris") }
                Method("GoFood", Mark.Bag, Modifier.weight(1f), method == "gofood") { selectMethod("gofood") }
            }
            Button(onClick = pay, enabled = lines.isNotEmpty(), modifier = Modifier.fillMaxWidth().heightIn(min = if (tablet) 59.dp else 52.dp),
                shape = RoundedCornerShape(13.dp),
                colors = ButtonDefaults.buttonColors(containerColor = if (tablet) Red else Yellow,
                    contentColor = if (tablet) Color.White else Ink)) {
                val tint = LocalContentColor.current
                PosIcon(Mark.Check, tint, Modifier.size(27.dp))
                Spacer(Modifier.width(10.dp))
                Column {
                    Text("Proses Pembayaran", fontWeight = FontWeight.ExtraBold, fontSize = if (tablet) 17.sp else 14.sp)
                    Text(money(total), fontWeight = FontWeight.Black, fontSize = if (tablet) 19.sp else 15.sp)
                }
            }
        }
    }
}

@Composable
private fun QuantityButton(plus: Boolean, name: String, click: () -> Unit) {
    Surface(onClick = click, shape = CircleShape, modifier = Modifier.size(26.dp),
        color = if (plus) Color(0xFFFFDF73) else Color(0xFFF1EBE3)) {
        Box(Modifier.fillMaxSize().semantics { contentDescription = if (plus) "Tambah $name" else "Kurangi $name" },
            contentAlignment = Alignment.Center) {
            PosIcon(if (plus) Mark.Plus else Mark.Minus, Ink, Modifier.size(15.dp))
        }
    }
}

@Composable
private fun Method(label: String, mark: Mark, modifier: Modifier, selected: Boolean, select: () -> Unit) {
    val tint = if (selected) Ink else Muted
    Column(modifier.clickable(onClick = select).heightIn(min = 51.dp).background(if (selected) Yellow else Paper, RoundedCornerShape(10.dp))
        .border(1.dp, if (selected) Color(0xFFE5A911) else Line, RoundedCornerShape(10.dp)).padding(vertical = 5.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically), horizontalAlignment = Alignment.CenterHorizontally) {
        PosIcon(mark, tint, Modifier.size(21.dp))
        Text(label, color = tint, fontWeight = FontWeight.Bold, fontSize = 11.sp)
    }
}

internal fun money(minor: Long): String = rupiah(minor).replace(RupiahPrefix, "Rp ")
