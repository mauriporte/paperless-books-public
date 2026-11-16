package me.mauri.books

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** A book that is open in a tab, with where it is. */
class OpenBook(val book: Book, val source: PageSource, val title: String) {
    var page by mutableIntStateOf(-1)
    var count by mutableIntStateOf(0)
    var pin by mutableStateOf<Int?>(null)
    var jump by mutableStateOf<Int?>(null)
    var last by mutableIntStateOf(-1) // right page of a spread, else = page
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val settings = Settings(this)
        val library = Library(this)
        val api = Paperless(settings, cacheDir)
        AccentStore.init(this)
        Lang.init(this)
        setContent { MaterialTheme(colorScheme = Dark) { Surface(color = Ink) { App(settings, library, api) } } }
    }
}

@Composable
fun App(settings: Settings, library: Library, api: Paperless) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var screen by rememberSaveable { mutableStateOf(if (settings.token.isBlank() && library.localBooks.isEmpty()) "login" else "shelf") }
    val open = remember { mutableStateListOf<OpenBook>() }
    var active by remember { mutableStateOf<OpenBook?>(null) }
    var busy by remember { mutableStateOf<String?>(null) }
    var locals by remember { mutableStateOf(library.localBooks) }
    var password by remember { mutableStateOf("") } // memory only, cleared once Paperless returns the token
    var afterWeb by remember { mutableStateOf("shelf") }
    var pendingSignIn by remember { mutableStateOf(false) }
    var cfDismissed by remember { mutableStateOf(false) } // backed out of the Cloudflare page: the library then offers a button instead of reopening it
    val opds = remember { Opds(ctx.cacheDir) }
    val downloads = remember { File(ctx.filesDir, "library") } // books from online libraries (EPUB etc. stay on the device)

    fun toast(s: String) = Toast.makeText(ctx, s, Toast.LENGTH_LONG).show()

    LaunchedEffect(Unit) { // the shared accent (master overlay), at start and every 5 minutes; offline keeps the last one
        while (true) { runCatching { withContext(Dispatchers.IO) { AccentStore.readShared() } }; delay(5 * 60_000L) }
    }

    fun needCloudflare(from: String) { afterWeb = from; screen = "web" }

    fun signIn(pastedToken: String = "") {
        scope.launch {
            busy = t("Signing in…", "Iniciando sesión…")
            try {
                withContext(Dispatchers.IO) {
                    if (pastedToken.isNotBlank()) { settings.token = pastedToken.trim(); api.recheck(); api.test() }
                    else api.signIn(settings.username, password)
                }
                password = ""; pendingSignIn = false; screen = "shelf"
            } catch (e: CloudflareLogin) {
                pendingSignIn = true; needCloudflare("login")
            } catch (e: Exception) {
                toast(e.message ?: e.toString())
            } finally { busy = null }
        }
    }

    fun displayName(uri: Uri) = ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { if (it.moveToFirst()) it.getString(0) else null } ?: uri.lastPathSegment ?: "book"

    fun openBook(book: Book) {
        open.find { it.book.key == book.key }?.let { active = it; screen = "reader"; return }
        scope.launch {
            busy = t("Opening ${book.title}…", "Abriendo ${book.title}…")
            try {
                val (src, title) = withContext(Dispatchers.IO) {
                    if (book.docId != null) openSource(api.file(book.docId), "${book.title}.pdf")
                    else {
                        val uri = Uri.parse(book.uri)
                        if (uri.scheme == "file") return@withContext File(uri.path!!).let { openSource(it, it.name) }
                        val name = displayName(uri)
                        // shortcut: local files are copied once to the cache; an edited original needs re-adding
                        val f = File(ctx.cacheDir, "local/${book.key.hashCode().toUInt()}_$name")
                        if (!f.exists()) {
                            f.parentFile?.mkdirs()
                            ctx.contentResolver.openInputStream(uri)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                        }
                        openSource(f, name)
                    }
                }
                val ob = OpenBook(book, src, title ?: book.title)
                open += ob
                active = ob
                screen = "reader"
            } catch (e: CloudflareLogin) {
                needCloudflare("shelf")
            } catch (e: Exception) {
                toast(e.message ?: e.toString())
            } finally { busy = null }
        }
    }

    fun close(ob: OpenBook) {
        open.remove(ob)
        scope.launch(pageWorker) { ob.source.close() }
        if (active == ob) { active = open.lastOrNull(); if (active == null) screen = "shelf" }
    }

    val pickFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val book = Book("file:$uri", displayName(uri).substringBeforeLast('.'), uri = uri.toString())
        if (locals.none { it.key == book.key }) { locals = locals + book; library.localBooks = locals }
        openBook(book)
    }

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        val src = active?.source as? TextSource
        if (uri == null || src == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = t("Converting to PDF…", "Convirtiendo a PDF…")
            try {
                withContext(pageWorker) { ctx.contentResolver.openOutputStream(uri)!!.use { src.writePdf(it) } }
                toast(t("Saved as PDF", "Guardado como PDF"))
            } catch (e: Exception) { toast(t("Conversion failed: ", "Falló la conversión: ") + e.message) } finally { busy = null }
        }
    }

    Box(Modifier.fillMaxSize().background(Ink).windowInsetsPadding(WindowInsets.safeDrawing)) {
        when (screen) {
            "login" -> Login(settings, password, { password = it }, onSignIn = { signIn(it) },
                onDone = { api.recheck(); screen = "shelf" }, onWeb = { api.recheck(); needCloudflare("login") })
            "web" -> WebSignIn(settings.server) { cookie ->
                settings.cfCookie = cookie
                cfDismissed = false
                api.recheck()
                if (pendingSignIn) { screen = "login"; signIn() } else screen = afterWeb
            }
            "reader" -> active?.let { ob ->
                Reader(ob, open, library,
                    onShelf = { screen = "shelf" }, onSwitch = { active = it }, onClose = ::close,
                    onConvert = { savePdf.launch("${ob.title}.pdf") })
            } ?: run { screen = "shelf" }
            else -> Shelf(api, library, open, locals,
                onOpen = ::openBook, onResume = { active = it; screen = "reader" },
                onAddFile = { pickFile.launch(arrayOf("*/*")) },
                onRemoveLocal = { b ->
                    locals = locals - b; library.localBooks = locals
                    Uri.parse(b.uri).takeIf { it.scheme == "file" }?.path?.let { File(it) }?.takeIf { it.parentFile == downloads }?.delete() // our own download
                },
                onSettings = { screen = "login" }, onNeedCloudflare = { auto -> if (!auto || !cfDismissed) needCloudflare("shelf") },
                online = {
                    OnlineScreen(settings, opds, downloads,
                        onRead = { f, title ->
                            val b = Book("file:${Uri.fromFile(f)}", title, uri = Uri.fromFile(f).toString())
                            if (locals.none { it.key == b.key }) { locals = locals + b; library.localBooks = locals }
                            openBook(b)
                        },
                        onToPaperless = { f, title ->
                            scope.launch {
                                busy = t("Sending to Paperless…", "Enviando a Paperless…")
                                try { withContext(Dispatchers.IO) { api.upload(f, title) }; toast(t("Sent to Paperless with the ${settings.tag} tag; it appears after processing.", "Enviado a Paperless con la etiqueta ${settings.tag}; aparece cuando termine de procesarlo.")) }
                                catch (e: CloudflareLogin) { needCloudflare("shelf") }
                                catch (e: Exception) { toast(t("Upload failed: ", "Falló el envío: ") + e.message) }
                                finally { busy = null }
                            }
                        },
                        toast = ::toast)
                })
        }
        busy?.let {
            Box(Modifier.fillMaxSize().background(Color(0xD9050505)).clickable(enabled = true) {}, contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(16.dp))
                    Text(it, color = Accent)
                }
            }
        }
    }
    BackHandler(screen != "shelf") {
        if (screen == "web") cfDismissed = true
        screen = if (screen == "web") afterWeb.also { pendingSignIn = false } else "shelf"
    }
}

@Composable
fun Login(settings: Settings, password: String, onPassword: (String) -> Unit, onSignIn: (pastedToken: String) -> Unit, onDone: () -> Unit, onWeb: () -> Unit) {
    var pasted by remember { mutableStateOf("") }
    var lan by remember { mutableStateOf(settings.lan) }
    var server by remember { mutableStateOf(settings.server) }
    var user by remember { mutableStateOf(settings.username) }
    var tag by remember { mutableStateOf(settings.tag) }
    fun save() { settings.lan = lan; settings.server = server; settings.username = user; settings.tag = tag }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp).widthIn(max = 560.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Title("Paperless Books")
        Text(t("Sign in to Paperless-ngx. Only the token Paperless returns is kept (encrypted); the password is never stored.", "Inicia sesión en Paperless-ngx. Solo se guarda el token que devuelve Paperless (cifrado); la contraseña nunca se guarda."),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Field(t("Home address (tried first)", "Dirección en casa (se prueba primero)"), lan, KeyboardType.Uri) { lan = it }
        Field(t("Away address (Cloudflare sign-in)", "Dirección fuera de casa (acceso Cloudflare)"), server, KeyboardType.Uri) { server = it }
        Field(t("Paperless username", "Usuario de Paperless"), user) { user = it }
        Field(t("Paperless password", "Contraseña de Paperless"), password, secret = true, onChange = onPassword)
        Field(t("Or paste an API token (Paperless → My Profile)", "O pega un token de API (Paperless → Mi perfil)"), pasted, secret = true) { pasted = it }
        Field(t("Books tag", "Etiqueta de libros"), tag) { tag = it }
        val signedIn = settings.token.isNotBlank()
        if (signedIn) Text(if (settings.username.isNotBlank()) t("Signed in as ${settings.username}. Sign in again to change account.", "Sesión iniciada como ${settings.username}. Vuelve a iniciar sesión para cambiar de cuenta.")
            else t("Signed in. Sign in again to change account.", "Sesión iniciada. Vuelve a iniciar sesión para cambiar de cuenta."),
            fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { save(); onSignIn(pasted) }, enabled = pasted.isNotBlank() || (user.isNotBlank() && password.isNotBlank())) { Text(t("Sign in", "Iniciar sesión")) }
            OutlinedButton(onClick = { save(); onWeb() }) { Text(t("Cloudflare sign-in", "Acceso Cloudflare")) }
        }
        Spacer(Modifier.height(12.dp))
        AccentPicker()
        Spacer(Modifier.height(12.dp))
        LanguagePicker()
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = { save(); onDone() }) { Text(if (signedIn) t("Back to library", "Volver a la biblioteca") else t("Continue without signing in (local files only)", "Seguir sin iniciar sesión (solo archivos locales)")) }
    }
}

@Composable
private fun Field(label: String, value: String, type: KeyboardType = KeyboardType.Text, secret: Boolean = false, onChange: (String) -> Unit) =
    OutlinedTextField(value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else type))

@Composable
private fun Title(s: String) = Text(s, fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)

/** Cloudflare Access email sign-in in a WebView; hands back the CF_Authorization cookie for API calls. */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebSignIn(address: String, onCookie: (String) -> Unit) {
    val server = address.trim().trimEnd('/')
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { ctx ->
        WebView(ctx).apply {
            // old GPUs (OnePlus 2, Adreno 430, Android 16) leave the GPU-drawn page black ("tile memory limits exceeded")
            setLayerType(android.view.View.LAYER_TYPE_SOFTWARE, null)
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            var done = false
            webViewClient = object : WebViewClient() {
                override fun onPageFinished(view: WebView, url: String) {
                    val cookie = CookieManager.getInstance().getCookie(server)?.split(';')
                        ?.map { it.trim() }?.firstOrNull { it.startsWith("CF_Authorization=") }?.substringAfter('=')
                    if (!done && !cookie.isNullOrBlank() && url.startsWith(server)) { done = true; onCookie(cookie) }
                }
                // a dead page renderer must not take the whole app down; Back leaves the blank page
                override fun onRenderProcessGone(view: WebView, detail: android.webkit.RenderProcessGoneDetail): Boolean {
                    android.util.Log.w("PaperlessBooks", "Cloudflare page renderer gone (crash=${detail.didCrash()})"); return true
                }
            }
            // drop an old (expired or rejected) session first, so the email-code login always shows
            CookieManager.getInstance().setCookie(server, "CF_Authorization=; Max-Age=0") { loadUrl("$server/") }
        }
    })
}

private const val CF_NEEDED = "cf" // the library's error while Paperless waits for the Cloudflare sign-in
private fun cfNeeded() = t("Away from home: Paperless needs the Cloudflare sign-in (email code). On this device and Online still work.",
    "Fuera de casa: Paperless necesita el acceso de Cloudflare (código por correo). En este dispositivo y En línea siguen funcionando.")

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun Shelf(
    api: Paperless, library: Library, open: List<OpenBook>, locals: List<Book>,
    onOpen: (Book) -> Unit, onResume: (OpenBook) -> Unit, onAddFile: () -> Unit, onRemoveLocal: (Book) -> Unit, onSettings: () -> Unit,
    onNeedCloudflare: (auto: Boolean) -> Unit,
    online: @Composable () -> Unit,
) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var query by rememberSaveable { mutableStateOf("") }
    var reload by remember { mutableIntStateOf(0) }
    var books by remember { mutableStateOf<List<Book>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }

    LaunchedEffect(tab, query, reload) {
        if (tab >= 2) return@LaunchedEffect
        if (tab == 1) delay(400) // search as you type
        loading = true; error = null
        try { books = withContext(Dispatchers.IO) { api.documents(books = tab == 0, query = if (tab == 1) query else "") } }
        catch (e: CloudflareLogin) { books = emptyList(); error = CF_NEEDED; onNeedCloudflare(true) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e } // a newer search replaced this one
        catch (e: Exception) { books = emptyList(); error = e.message ?: e.toString() }
        loading = false
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
            Title(t("Library", "Biblioteca"))
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onAddFile) { Icon(Icons.Default.Add, t("Open a file", "Abrir un archivo"), tint = Accent) }
            IconButton(onClick = { reload++ }) { Icon(Icons.Default.Refresh, t("Refresh", "Actualizar"), tint = Accent) }
            IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, t("Settings", "Ajustes"), tint = Accent) }
        }
        if (open.isNotEmpty()) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 8.dp)) {
                items(open) { ob -> AssistChip(onClick = { onResume(ob) }, label = { Text(ob.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 180.dp)) }) }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(t("Books", "Libros"), t("All documents", "Todos los documentos"), t("On this device", "En este dispositivo"), t("Online", "En línea")).forEachIndexed { i, s ->
                FilterChip(selected = tab == i, onClick = { tab = i }, label = { Text(s) }, border = chipRing(tab == i))
            }
        }
        if (tab == 1) OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(t("Search Paperless", "Buscar en Paperless")) }, singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        Spacer(Modifier.height(8.dp))
        val shown = if (tab == 2) locals else books
        when {
            tab == 3 -> online()
            tab != 2 && loading -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            tab != 2 && error != null -> Column(Modifier.padding(16.dp)) {
                Text(if (error == CF_NEEDED) cfNeeded() else error!!, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (error == CF_NEEDED) OutlinedButton(onClick = { onNeedCloudflare(false) }, modifier = Modifier.padding(top = 8.dp)) { Text(t("Cloudflare sign-in", "Acceso Cloudflare")) }
            }
            shown.isEmpty() -> Text(if (tab == 2) t("Tap + to open a PDF, EPUB, DOCX, ODT, FB2, HTML or TXT file.", "Toca + para abrir un archivo PDF, EPUB, DOCX, ODT, FB2, HTML o TXT.") else t("Nothing here yet.", "Aún no hay nada aquí."),
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
            else -> LazyVerticalGrid(GridCells.Adaptive(coverWidth()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                items(shown, key = { it.key }) { b ->
                    Column(Modifier.combinedClickable(onClick = { onOpen(b) }, onLongClick = { if (b.uri != null) onRemoveLocal(b) })) {
                        Cover(api, b)
                        Text(b.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                        library.label(b.key)?.let { Text(it, fontSize = 11.sp, color = Accent) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Cover(api: Paperless, b: Book) {
    val thumb by produceState<ImageBitmap?>(null, b.docId) {
        b.docId?.let { id -> value = withContext(Dispatchers.IO) { runCatching { api.thumb(id) }.getOrNull() }?.asImageBitmap() }
    }
    BookTile(b.title, thumb)
}

@Composable
fun Reader(ob: OpenBook, open: List<OpenBook>, library: Library, onShelf: () -> Unit, onSwitch: (OpenBook) -> Unit, onClose: (OpenBook) -> Unit, onConvert: () -> Unit) {
    var chrome by remember { mutableStateOf(true) }
    var night by remember { mutableStateOf(library.night) }
    // the top bar covers the top of the page: show it briefly, a tap in the middle brings it back
    LaunchedEffect(chrome, ob) { if (chrome) { delay(3500); chrome = false } }
    // full screen while reading; a swipe from the edge shows the system bars for a moment
    val view = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(view) {
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        val ctl = (view.context as? android.app.Activity)?.window?.let { androidx.core.view.WindowCompat.getInsetsController(it, view) }
        ctl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        ctl?.hide(bars)
        onDispose { ctl?.show(bars) }
    }
    Box(Modifier.fillMaxSize().background(Ink)) {
        key(ob.book.key) {
            BookView(
                ob.source,
                start = { n, current -> current ?: if (ob.page >= 0) scale(ob.page, ob.count, n) else library.start(ob.book.key, n) },
                jump = ob.jump, onJumped = { ob.jump = null },
                onPage = { p, n, lastPage -> ob.page = p; ob.last = lastPage; ob.count = n; library.setLast(ob.book.key, p, n); ob.pin = library.pin(ob.book.key, n) },
                onCenterTap = { chrome = !chrome },
                night = night,
            )
        }
        if (chrome) {
            Row(Modifier.fillMaxWidth().background(Color(0xE6050505)).padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onShelf) { Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Library", "Biblioteca"), tint = Accent) }
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(open) { o ->
                        FilterChip(selected = o == ob, onClick = { onSwitch(o) }, border = chipRing(o == ob),
                            label = { Text(o.title, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 160.dp)) },
                            trailingIcon = { Icon(Icons.Default.Close, t("Close", "Cerrar"), Modifier.size(16.dp).clickable { onClose(o) }) })
                    }
                }
                val pinnedHere = ob.pin?.let { it in ob.page..ob.last } == true
                IconButton(onClick = {
                    library.setPin(ob.book.key, if (pinnedHere) null else ob.page, ob.count)
                    ob.pin = library.pin(ob.book.key, ob.count)
                }) { Icon(if (pinnedHere) Icons.Filled.Star else Icons.Outlined.Star, if (pinnedHere) t("Unpin page", "Quitar marcador") else t("Pin this page", "Marcar esta página"), tint = Accent) }
                if (ob.pin != null && !pinnedHere) TextButton(onClick = { ob.jump = ob.pin }) { Text(t("Go to pin", "Ir al marcador"), color = Accent) }
                TextButton(onClick = { night = !night; library.night = night }) { Text(if (night) t("Day", "Día") else t("Night", "Noche"), color = Accent) }
                if (ob.source.reflowable) IconButton(onClick = onConvert) { Icon(Icons.Default.Share, t("Save as PDF", "Guardar como PDF"), tint = Accent) }
            }
            if (ob.count > 0) Text("${ob.page + 1} / ${ob.count}", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp).clip(RoundedCornerShape(50)).background(Color(0xD9050505))
                    .border(1.5.dp, Accent, RoundedCornerShape(50)).padding(horizontal = 12.dp, vertical = 4.dp))
        }
    }
}
