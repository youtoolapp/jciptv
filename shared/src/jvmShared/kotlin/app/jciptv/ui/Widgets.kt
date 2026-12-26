package app.jciptv.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.launch
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.jciptv.core.*
import coil3.compose.AsyncImage
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Deep pine and cream, with marigold for "you are here" and tomato for anything live. */
object C {
    val bg = Color(0xFF0B1918); val panel = Color(0xFF122624); val raised = Color(0xFF1B3431); val line = Color(0xFF2B4844)
    val text = Color(0xFFF5EFDF); val soft = Color(0xFFA6B8B1); val gold = Color(0xFFFFB52E); val onGold = Color(0xFF221700)
    val live = Color(0xFFFF6A4D); val good = Color(0xFF78D8A6)
}
val round = RoundedCornerShape(10.dp)

val LocalApp = staticCompositionLocalOf<AppState> { error("no app") }
val LocalWide = compositionLocalOf { false }
val LocalFonts = staticCompositionLocalOf<Pair<FontFamily, FontFamily>> { FontFamily.Default to FontFamily.Default }

@Composable fun T(text: String, modifier: Modifier = Modifier, size: TextUnit = 15.sp, color: Color = C.text, bold: Boolean = false, lines: Int = 1, align: TextAlign? = null) =
    Text(text, modifier, color, fontSize = size, fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal, fontFamily = LocalFonts.current.second, maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.35f, textAlign = align)
@Composable fun Head(text: String, modifier: Modifier = Modifier, size: TextUnit = 24.sp, color: Color = C.text, lines: Int = 1) =
    Text(text, modifier, color, fontSize = size, fontWeight = FontWeight.ExtraBold, fontFamily = LocalFonts.current.first, maxLines = lines, overflow = TextOverflow.Ellipsis, lineHeight = size * 1.1f, letterSpacing = (-0.3).sp)

private val hm = SimpleDateFormat("HH:mm", Locale.getDefault())
private val dhm = SimpleDateFormat("EEE HH:mm", Locale.getDefault())
fun time(s: Long): String = synchronized(hm) { hm.format(Date(s * 1000)) }
fun dayTime(s: Long): String {
    val a = Calendar.getInstance(); val b = Calendar.getInstance().apply { timeInMillis = s * 1000 }
    return if (a[Calendar.DAY_OF_YEAR] == b[Calendar.DAY_OF_YEAR]) time(s) else synchronized(dhm) { dhm.format(Date(s * 1000)) }
}
fun date(s: Long): String = SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(Date(s * 1000))
fun length(ms: Long): String { val s = ms / 1000; val h = s / 3600; return if (h > 0) "%d:%02d:%02d".format(h, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60) }
fun count(n: Int): String = "%,d".format(n)

/** Anything you can press. Shows clearly when a remote or keyboard is on it; hold (or right-click) for more options. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Press(onClick: () -> Unit, modifier: Modifier = Modifier, onHold: (() -> Unit)? = null, color: Color = Color.Transparent, focusColor: Color = C.raised, grow: Boolean = false,
          pad: PaddingValues = PaddingValues(0.dp), onFocus: (() -> Unit)? = null, label: String? = null, content: @Composable BoxScope.(focused: Boolean) -> Unit) {
    val source = remember { MutableInteractionSource() }; val hold by rememberUpdatedState(onHold)
    val focused by source.collectIsFocusedAsState(); val hover by source.collectIsHoveredAsState()
    val scale by animateFloatAsState(if (grow && focused) 1.05f else 1f)
    Box(modifier.scale(scale).onFocusChanged { if (it.isFocused) onFocus?.invoke() }.clip(round).background(if (focused || hover) focusColor else color)
        .border(2.dp, if (focused) C.gold else Color.Transparent, round)
        .hoverable(source)
        .then(if (onHold == null) Modifier else Modifier.pointerInput(Unit) { awaitPointerEventScope { while (true) { val e = awaitPointerEvent(); if (e.type == PointerEventType.Press && e.buttons.isSecondaryPressed) hold?.invoke() } } })
        .combinedClickable(source, ripple(), role = Role.Button, onClickLabel = label, onLongClick = onHold, onClick = onClick).padding(pad), content = { content(focused) })
}
/** A row that scrolls sideways. A mouse has no easy way to do that, so there it can be dragged and has arrows at the ends. */
@Composable fun Strip(modifier: Modifier = Modifier, state: LazyListState = rememberLazyListState(), contentPadding: PaddingValues = PaddingValues(0.dp),
                      horizontalArrangement: Arrangement.Horizontal = Arrangement.Start, verticalAlignment: Alignment.Vertical = Alignment.Top, content: LazyListScope.() -> Unit) {
    if (!LocalApp.current.platform.mouse) { LazyRow(modifier, state, contentPadding, horizontalArrangement = horizontalArrangement, verticalAlignment = verticalAlignment, content = content); return }
    val scope = rememberCoroutineScope()
    Box(modifier) {
        LazyRow(Modifier.draggable(rememberDraggableState { state.dispatchRawDelta(-it) }, Orientation.Horizontal), state, contentPadding, horizontalArrangement = horizontalArrangement, verticalAlignment = verticalAlignment, content = content)
        for (dir in listOf(-1, 1)) if (if (dir < 0) state.canScrollBackward else state.canScrollForward)
            Box(Modifier.align(if (dir < 0) Alignment.CenterStart else Alignment.CenterEnd).padding(4.dp).size(36.dp).clip(RoundedCornerShape(18.dp)).background(C.bg.copy(alpha = .9f)).border(1.dp, C.line, RoundedCornerShape(18.dp))
                .pointerInput(dir) { detectTapGestures { scope.launch { state.animateScrollBy(dir * state.layoutInfo.viewportSize.width * .8f) } } }, Alignment.Center) { Icon(if (dir < 0) Icons.Rounded.ChevronLeft else Icons.Rounded.ChevronRight, if (dir < 0) "Scroll back" else "Scroll on", Modifier.size(24.dp), C.text) }
    }
}
@Composable private fun ripple() = androidx.compose.material3.ripple(color = C.gold)

@Composable fun Btn(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = false) =
    Press(onClick, modifier.heightIn(min = 44.dp), color = if (main) C.gold else C.raised, focusColor = if (main) Color(0xFFFFD27A) else C.line, pad = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
        Row(Modifier.align(Alignment.Center), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val c = if (main) C.onGold else C.text
            icon?.let { Icon(it, null, Modifier.size(20.dp), c) }
            T(label, color = c, bold = true)
        }
    }
@Composable fun IconBtn(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = C.text) =
    Press(onClick, modifier.size(48.dp), label = label) { Icon(icon, label, Modifier.align(Alignment.Center).size(24.dp), tint) }

@Composable fun Chip(label: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) =
    Press(onClick, modifier.heightIn(min = 40.dp), color = if (on) C.gold else C.panel, focusColor = if (on) Color(0xFFFFD27A) else C.line, pad = PaddingValues(horizontal = 14.dp, vertical = 9.dp)) {
        T(label, Modifier.align(Alignment.Center), 14.sp, if (on) C.onGold else C.text, bold = on)
    }

@Composable fun Toggle(on: Boolean) = Box(Modifier.size(42.dp, 24.dp).clip(RoundedCornerShape(12.dp)).background(if (on) C.good else C.line).padding(3.dp)) {
    Box(Modifier.align(if (on) Alignment.CenterEnd else Alignment.CenterStart).size(18.dp).clip(RoundedCornerShape(9.dp)).background(if (on) C.bg else C.soft))
}

@Composable fun Bar(fraction: Float, modifier: Modifier = Modifier, color: Color = C.gold) =
    Box(modifier.height(3.dp).clip(RoundedCornerShape(2.dp)).background(C.line)) { Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(color)) }

@Composable fun Logo(url: String, name: String, w: Dp = 64.dp, h: Dp = 40.dp) = Box(Modifier.size(w, h).clip(RoundedCornerShape(6.dp)).background(C.raised), Alignment.Center) {
    var ok by remember(url) { mutableStateOf(false) }
    if (!ok) T(name.split(' ').filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase(), size = 14.sp, color = C.soft, bold = true)
    if (url.isNotEmpty()) AsyncImage(url, null, Modifier.fillMaxSize().padding(2.dp), contentScale = ContentScale.Fit, onSuccess = { ok = true })
}

@Composable fun Poster(url: String, name: String, modifier: Modifier = Modifier) = Box(modifier.clip(round).background(C.raised), Alignment.Center) {
    var ok by remember(url) { mutableStateOf(false) }
    if (!ok) T(name, Modifier.padding(10.dp), 14.sp, C.soft, bold = true, lines = 4, align = TextAlign.Center)
    if (url.isNotEmpty()) AsyncImage(url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, onSuccess = { ok = true })
}

@Composable fun PosterCard(title: String, sub: String, art: String, onClick: () -> Unit, onHold: (() -> Unit)?, modifier: Modifier = Modifier, progress: Float? = null) =
    Press(onClick, modifier, onHold, grow = true, pad = PaddingValues(4.dp)) {
        Column {
            Box(Modifier.fillMaxWidth().aspectRatio(2 / 3f)) {
                Poster(art, title, Modifier.fillMaxSize())
                progress?.let { Bar(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(8.dp)) }
            }
            T(title, Modifier.padding(top = 6.dp, start = 2.dp), 14.sp, bold = true); T(sub, Modifier.padding(start = 2.dp), 12.sp, C.soft)
        }
    }

/** What's on this channel now and next, kept current by the clock. */
@Composable fun rememberNow(c: Channel): List<Programme> {
    val app = LocalApp.current; val at by app.clock.collectAsState(); val rev by app.lib.rev.collectAsState()
    val acc = app.account ?: return emptyList()
    return produceState(emptyList<Programme>(), c.id, at / 60, rev) { value = app.io { app.lib.nowAndNext(acc.id, c.epg, at) } }.value
}

@Composable fun ChannelRow(c: Channel, onClick: () -> Unit, modifier: Modifier = Modifier, onHold: () -> Unit, onFocus: (() -> Unit)? = null, active: Boolean = false) {
    val on = rememberNow(c); val app = LocalApp.current; val at by app.clock.collectAsState()
    Press(onClick, modifier.fillMaxWidth(), onHold, color = if (active) C.panel else Color.Transparent, pad = PaddingValues(10.dp, 8.dp), onFocus = onFocus) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Logo(c.art, c.title)
            Column(Modifier.weight(1f)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    T(c.title, Modifier.weight(1f, false), 16.sp, bold = true)
                    if (c.fav) T("★", size = 13.sp, color = C.gold)
                    if (c.variants.size > 1 || c.quality != null) T(c.quality ?: "", size = 11.sp, color = C.soft)
                    if (c.archive > 0) T("↺", size = 13.sp, color = C.soft)
                }
                val now = on.firstOrNull()?.takeIf { it.start <= at }
                if (now != null) {
                    T(now.title, size = 14.sp)
                    Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Bar(now.progress(at), Modifier.weight(1f).widthIn(max = 160.dp))
                        on.getOrNull(1)?.let { T("${time(it.start)} ${it.title}", Modifier.weight(1.4f), 12.sp, C.soft) }
                    }
                } else T(on.firstOrNull()?.let { "${time(it.start)} ${it.title}" } ?: "No guide information", size = 13.sp, color = C.soft)
            }
        }
    }
}

@Composable fun Field(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier, secret: Boolean = false, hint: String = "", url: Boolean = false, last: Boolean = false, open: Boolean = false, digits: Boolean = false, done: () -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    // With a remote, a box is passed over like any button and only opens the keyboard when you press OK.
    val tv = LocalApp.current.platform.isTv
    var typing by remember { mutableStateOf(!tv || open) }; var left by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) typing = true }
    if (!typing) return Column(modifier) {
        if (label.isNotEmpty()) T(label, Modifier.padding(bottom = 6.dp), 13.sp, C.soft)
        Press({ typing = true }, (if (left) focusFirst("left") else Modifier).fillMaxWidth().heightIn(min = 48.dp), color = C.panel, pad = PaddingValues(14.dp, 12.dp)) { T(if (value.isEmpty()) hint else if (secret) "•".repeat(value.length) else value, color = if (value.isEmpty()) C.soft else C.text, size = 16.sp) }
    }
    // With the keyboard closed by Back, up and down would otherwise only move the cursor, and the highlight would be stuck here.
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    val box = if (tv) focusFirst("typing").onPreviewKeyEvent { k ->
        val way = when (k.key) { Key.DirectionDown -> androidx.compose.ui.focus.FocusDirection.Down; Key.DirectionUp -> androidx.compose.ui.focus.FocusDirection.Up; else -> null }
        if (way == null) false else { if (k.type == KeyEventType.KeyDown) focus.moveFocus(way); true }
    } else Modifier; val leave = { if (tv) { left = true; typing = false } }
    Column(modifier) {
        if (label.isNotEmpty()) T(label, Modifier.padding(bottom = 6.dp), 13.sp, C.soft)
        BasicTextField(value, onChange, box.fillMaxWidth().onFocusChanged { if (tv && focused && !it.isFocused) { left = false; typing = false }; focused = it.isFocused }, singleLine = true, cursorBrush = SolidColor(C.gold),
            textStyle = TextStyle(C.text, 16.sp, fontFamily = LocalFonts.current.second),
            visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else if (digits) KeyboardType.Number else if (url) KeyboardType.Uri else KeyboardType.Text, imeAction = if (last) ImeAction.Done else ImeAction.Next),
            keyboardActions = if (last) KeyboardActions(onDone = { defaultKeyboardAction(ImeAction.Done); leave(); done() }) else KeyboardActions.Default) { inner ->
            Box(Modifier.heightIn(min = 48.dp).clip(round).background(C.panel).border(2.dp, if (focused) C.gold else C.line, round).padding(14.dp, 12.dp), Alignment.CenterStart) {
                if (value.isEmpty()) T(hint, color = C.soft.copy(alpha = .8f)); inner()
            }
        }
    }
}

@Composable fun Empty(title: String, text: String, button: String? = null, onClick: () -> Unit = {}) = Column(Modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
    Head(title, size = 22.sp, lines = 2); T(text, Modifier.padding(top = 8.dp, bottom = 16.dp).widthIn(max = 460.dp), color = C.soft, lines = 5, align = TextAlign.Center)
    button?.let { Btn(it, onClick, focusFirst(title), main = true) }
}

/** On a TV something must always be highlighted, so the remote has a starting point. */
@Composable fun focusFirst(key: Any? = Unit, enabled: Boolean = true): Modifier {
    val app = LocalApp.current; val f = remember { FocusRequester() }
    if (app.platform.isTv && enabled) LaunchedEffect(key) { for (i in 0..8) { delay(60L + i * 40); if (runCatching { f.requestFocus() }.getOrDefault(false)) break } }
    return Modifier.focusRequester(f)
}

/** Left alone, the first Back press would only drop the highlight. This makes it close the menu. */
private fun Modifier.closeOnBack(close: () -> Unit) = onPreviewKeyEvent { k -> if (k.key != Key.Back) false else { if (k.type == KeyEventType.KeyUp) close(); true } }

/** Takes taps without ever taking the highlight: a clickable backdrop could be landed on with a remote, and OK there would only close the menu. */
private fun Modifier.onTap(run: () -> Unit) = pointerInput(run) { detectTapGestures { run() } }
private val nothing = {}

@Composable fun MenuSheet(menu: Menu, close: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) { Box(Modifier.closeOnBack(close).fillMaxSize().background(Color(0xB3000000)).onTap(close), Alignment.Center) {
    Column(Modifier.padding(24.dp).widthIn(max = 460.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(C.panel).onTap(nothing).padding(16.dp)) {
        Head(menu.title, Modifier.padding(8.dp), 20.sp, lines = 2)
        if (menu.text.isNotEmpty()) T(menu.text, Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp), color = C.soft, lines = 10)
        val start = menu.items.indexOfFirst { it.on }.coerceAtLeast(0); val first = focusFirst(menu)
        // Opens at the one in use. Further down than fits, it wouldn't exist yet and couldn't be highlighted.
        LazyColumn(Modifier.heightIn(max = 420.dp), remember(menu) { LazyListState((start - 2).coerceAtLeast(0)) }) {
            itemsIndexed(menu.items) { i, m ->
                Press({ close(); m.run() }, (if (i == start) first else Modifier).fillMaxWidth(), pad = PaddingValues(12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        T(m.label, Modifier.weight(1f), 16.sp, if (m.on) C.gold else C.text, bold = m.on, lines = 2)
                        if (m.hint.isNotEmpty()) T(m.hint, Modifier.padding(start = 12.dp).widthIn(max = 200.dp), 13.sp, C.soft)
                        if (m.on) T("✓", Modifier.padding(start = 8.dp), color = C.gold)
                    }
                }
            }
        }
    }
} }

@Composable fun PromptSheet(p: Prompt, close: () -> Unit) = Dialog(close, DialogProperties(usePlatformDefaultWidth = false)) { Box(Modifier.closeOnBack(close).fillMaxSize().background(Color(0xB3000000)), Alignment.Center) {
    var v by remember(p) { mutableStateOf(p.value) }; val save = remember { FocusRequester() }
    Column(Modifier.padding(24.dp).widthIn(max = 460.dp).clip(RoundedCornerShape(16.dp)).background(C.panel).padding(20.dp), Arrangement.spacedBy(16.dp)) {
        Head(p.title, size = 20.sp)
        Field(v, { v = it }, "", (if (LocalApp.current.platform.isTv) Modifier else focusFirst(p)).focusProperties { down = save }, last = true, open = true, digits = p.digits) { close(); p.done(v) }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Btn(p.save, { close(); p.done(v) }, Modifier.focusRequester(save), main = true); Btn("Cancel", close) }
    }
} }

fun fade(color: Color = C.bg) = Brush.verticalGradient(listOf(Color.Transparent, color))
