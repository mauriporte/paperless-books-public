package me.mauri.books

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File


/** Online libraries (OPDS): pick a catalog, browse or search it, download a book and read it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun OnlineScreen(
    settings: Settings, opds: Opds, downloads: File,
    onRead: (File, String) -> Unit, onToPaperless: (File, String) -> Unit, toast: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var catalogs by remember { mutableStateOf(settings.catalogs) }
    var catalog by remember { mutableStateOf<Catalog?>(null) }
    val stack = remember { mutableStateListOf<String>() }            // feed URLs, for Back
    var entries by remember { mutableStateOf<List<Entry>>(emptyList()) }
    var feed by remember { mutableStateOf<Feed?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var working by remember { mutableStateOf<String?>(null) }
    var query by remember { mutableStateOf("") }
    var adding by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<Entry?>(null) }

    LaunchedEffect(catalog, stack.lastOrNull()) {
        val cat = catalog ?: return@LaunchedEffect
        val url = stack.lastOrNull() ?: return@LaunchedEffect
        loading = true; error = null
        try {
            val f = withContext(Dispatchers.IO) { opds.feed(url, cat) }
            feed = f; entries = f.entries
            f.entries.singleOrNull()?.takeIf { it.downloads.isNotEmpty() }?.let { selected = it } // a book's own page: show it right away
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { feed = null; entries = emptyList(); error = e.message ?: e.toString() }
        loading = false
    }
    BackHandler(catalog != null) { if (stack.size > 1) stack.removeAt(stack.size - 1) else { catalog = null; stack.clear() } }

    fun get(e: Entry, d: Download, then: (File) -> Unit) {
        val cat = catalog ?: return
        scope.launch {
            working = t("Downloading ${e.title}…", "Descargando ${e.title}…")
            try { then(withContext(Dispatchers.IO) { opds.download(d, cat, e.title, downloads) }) }
            catch (x: Exception) { toast(t("Download failed: ", "Falló la descarga: ") + x.message) }
            finally { working = null }
        }
    }

    Box(Modifier.fillMaxSize()) {
        val cat = catalog
        if (cat == null) {
            LazyVerticalGrid(GridCells.Adaptive(280.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(catalogs, key = { it.url }) { c ->
                    Column(Modifier.tile()
                        .combinedClickable(onClick = { catalog = c; stack.clear(); stack += c.url; query = "" },
                            onLongClick = { if (!c.builtIn) { catalogs = catalogs - c; settings.catalogs = catalogs; toast(t("Removed ${c.name}", "Se quitó ${c.name}")) } })
                        .padding(16.dp)) {
                        Text(c.name, fontSize = 17.sp, fontWeight = FontWeight.Bold, color = Color.White)
                        Text(c.url, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (c.user.isNotBlank()) Text(t("Login: ", "Usuario: ") + c.user, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OutlinedButton(onClick = { adding = true }) { Text(t("Add library (OPDS link)", "Añadir biblioteca (enlace OPDS)")) }
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (stack.size > 1) stack.removeAt(stack.size - 1) else { catalog = null; stack.clear() } }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, t("Back", "Atrás"), tint = Accent)
                }
                Text(feed?.title?.ifBlank { null } ?: cat.name, fontSize = 18.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            feed?.search?.let { search ->
                OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(t("Search ${cat.name}", "Buscar en ${cat.name}")) }, singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        if (query.isNotBlank()) scope.launch {
                            try { stack += withContext(Dispatchers.IO) { opds.searchUrl(search, query, cat) } }
                            catch (e: Exception) { toast(e.message ?: e.toString()) }
                        }
                    }))
            }
            Spacer(Modifier.height(8.dp))
            when {
                loading && entries.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
                error != null -> Text(error!!, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                entries.isEmpty() -> Text(t("Nothing here.", "No hay nada aquí."), color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                else -> LazyVerticalGrid(GridCells.Adaptive(coverWidth()), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
                    items(entries) { e ->
                        Column(Modifier.clickable {
                            if (e.downloads.isEmpty() && e.nav != null) stack += e.nav else selected = e
                        }) {
                            OnlineCover(opds, cat, e)
                            Text(e.title, maxLines = 2, overflow = TextOverflow.Ellipsis, fontSize = 13.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp))
                            if (e.author.isNotBlank()) Text(e.author, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 11.sp, color = Accent)
                        }
                    }
                    feed?.next?.let { next ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            OutlinedButton(enabled = !loading, onClick = {
                                scope.launch {
                                    loading = true
                                    try { withContext(Dispatchers.IO) { opds.feed(next, cat) }.let { f -> feed = f; entries = entries + f.entries } }
                                    catch (e: Exception) { toast(e.message ?: e.toString()) }
                                    loading = false
                                }
                            }) { Text(t("More", "Más")) }
                        }
                    }
                }
            }
        }
        working?.let {
            Box(Modifier.fillMaxSize().background(Color(0xD9050505)).clickable {}, Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) { CircularProgressIndicator(); Spacer(Modifier.height(12.dp)); Text(it, color = Accent) }
            }
        }
    }

    selected?.let { e ->
        val best = opds.best(e)
        val isPdf = best?.type == "application/pdf"
        AlertDialog(
            onDismissRequest = { selected = null },
            title = { Text(e.title, fontWeight = FontWeight.Bold) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (e.author.isNotBlank()) Text(e.author, color = Accent)
                    if (e.summary.isNotBlank()) Text(e.summary, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                    if (best == null) Text(t("No format this reader can open", "Ningún formato que este lector pueda abrir") + " (${e.downloads.joinToString { it.type }.ifBlank { t("no downloads", "sin descargas") }}).",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
            },
            confirmButton = {
                if (best != null) TextButton(onClick = { selected = null; get(e, best) { onRead(it, e.title) } }) {
                    Text(t("Read", "Leer") + " (${best.type.substringAfter('/').substringBefore('+').uppercase()})")
                }
            },
            dismissButton = {
                Row {
                    if (isPdf) TextButton(onClick = { selected = null; get(e, best!!) { onToPaperless(it, e.title) } }) { Text(t("Send to Paperless", "Enviar a Paperless")) }
                    TextButton(onClick = { selected = null }) { Text(t("Close", "Cerrar")) }
                }
            },
        )
    }

    if (adding) AddLibrary(onDismiss = { adding = false }) { c ->
        adding = false
        catalogs = catalogs.filter { it.url != c.url } + c
        settings.catalogs = catalogs
        catalog = c; stack.clear(); stack += c.url
    }
}

@Composable
private fun OnlineCover(opds: Opds, cat: Catalog, e: Entry) {
    val img by produceState<ImageBitmap?>(null, e.cover) {
        e.cover?.let { u ->
            // tiny catalog icons (Gutenberg's 22 px) look worse than the title tile
            value = withContext(Dispatchers.IO) { runCatching { opds.cover(u, cat) }.getOrNull() }?.takeIf { it.width >= 60 }?.asImageBitmap()
        }
    }
    BookTile(if (e.downloads.isEmpty()) "${e.title} ›" else e.title, img)
}

@Composable
private fun AddLibrary(onDismiss: () -> Unit, onAdd: (Catalog) -> Unit) {
    var name by remember { mutableStateOf("") }
    var url by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("") }
    var pass by remember { mutableStateOf("") }
    val ok = url.startsWith("http://") || url.startsWith("https://")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Add library", "Añadir biblioteca")) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(t("Paste the library's OPDS link (its catalog feed).", "Pega el enlace OPDS de la biblioteca (su catálogo)."), fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(t("Name", "Nombre")) }, singleLine = true)
                OutlinedTextField(value = url, onValueChange = { url = it.trim() }, label = { Text(t("OPDS link", "Enlace OPDS")) }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(value = user, onValueChange = { user = it }, label = { Text(t("Username (optional)", "Usuario (opcional)")) }, singleLine = true)
                OutlinedTextField(value = pass, onValueChange = { pass = it }, label = { Text(t("Password (optional)", "Contraseña (opcional)")) }, singleLine = true,
                    visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
            }
        },
        confirmButton = { TextButton(enabled = ok, onClick = { onAdd(Catalog(name.ifBlank { java.net.URL(url).host }, url, user.trim(), pass)) }) { Text(t("Add", "Añadir")) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(t("Cancel", "Cancelar")) } },
    )
}
