package com.claudeextractor

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.core.content.FileProvider
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.claudeextractor.worker.IntegrityWorker
import java.util.concurrent.TimeUnit
import com.claudeextractor.data.*
import com.claudeextractor.domain.Exporters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : ComponentActivity() {
    private lateinit var repo: ExtractorRepository
    private var sharedUris by mutableStateOf<List<Uri>>(emptyList())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Decrypted hand-off copies are temporary; remove stale cache files on next launch.
        java.io.File(cacheDir, "shared_attachments").listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24L * 60 * 60 * 1000 }?.forEach { it.delete() }
        val db = Room.databaseBuilder(applicationContext, ExtractorDatabase::class.java, "claude_extractor.db")
            .addMigrations(ExtractorDatabase.MIGRATION_1_2, ExtractorDatabase.MIGRATION_2_3, ExtractorDatabase.MIGRATION_3_4).build()
        repo = ExtractorRepository(db, contentResolver, java.io.File(filesDir, "attachments"))
        val periodic = PeriodicWorkRequestBuilder<IntegrityWorker>(24, TimeUnit.HOURS).build()
        WorkManager.getInstance(applicationContext).enqueueUniquePeriodicWork("database_health_check", ExistingPeriodicWorkPolicy.KEEP, periodic)
        sharedUris = collectSharedUris(intent)
        val preferences = getSharedPreferences("ui_preferences", MODE_PRIVATE)
        val initialEnglish = preferences.getBoolean("english", Locale.getDefault().language != "ar")
        val initialDark = preferences.getBoolean("dark", true)
        setContent { ExtractorApp(repo, sharedUris, initialEnglish, initialDark,
            { value -> preferences.edit().putBoolean("english", value).apply() },
            { value -> preferences.edit().putBoolean("dark", value).apply() }) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedUris = collectSharedUris(intent)
    }

    @Suppress("DEPRECATION")
    private fun collectSharedUris(intent: Intent?): List<Uri> {
        if (intent == null) return emptyList()
        val result = linkedSetOf<Uri>()
        intent.data?.let(result::add)
        (intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))?.let(result::add)
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) clip.getItemAt(i).uri?.let(result::add)
        }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)?.forEach(result::add)
        } else {
            @Suppress("UNCHECKED_CAST")
            (intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? ArrayList<Uri>)?.forEach(result::add)
        }
        return result.toList()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExtractorApp(repo: ExtractorRepository, sharedUris: List<Uri>, initialEnglish: Boolean, initialDark: Boolean, saveEnglish: (Boolean) -> Unit, saveDark: (Boolean) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val conversations by repo.conversations.collectAsState(initial = emptyList())
    val operations by repo.operations.collectAsState(initial = emptyList())
    val conversationCount by repo.conversationCount.collectAsState(initial = 0)
    val messageCount by repo.messageCount.collectAsState(initial = 0)
    var tab by remember { mutableStateOf("home") }
    var search by remember { mutableStateOf("") }
    var folderFilter by remember { mutableStateOf("All") }
    val filteredConversations by remember(search) { repo.search(search) }.collectAsState(initial = conversations)
    var selected by remember { mutableStateOf<ConversationEntity?>(null) }
    var detailMessages by remember { mutableStateOf<List<MessageEntity>>(emptyList()) }
    var detailAttachments by remember { mutableStateOf<List<AttachmentEntity>>(emptyList()) }
    var notice by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var dark by remember { mutableStateOf(initialDark) }
    var english by remember { mutableStateOf(initialEnglish) }
    var folderDialog by remember { mutableStateOf<ConversationEntity?>(null) }
    var folderName by remember { mutableStateOf("Inbox") }
    var passwordMode by remember { mutableStateOf("") }
    var passwordOne by remember { mutableStateOf("") }
    var passwordTwo by remember { mutableStateOf("") }
    var backupPassword by remember { mutableStateOf("") }
    var pendingRestoreUri by remember { mutableStateOf<Uri?>(null) }
    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) scope.launch { busy = true; runCatching { withContext(Dispatchers.IO) { uris.sumOf { repo.import(it) } } }.onSuccess { notice = "تم استيراد $it محادثة" }.onFailure { notice = it.message ?: "فشل الاستيراد" }; busy = false }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        val c = selected
        if (uri != null && c != null) scope.launch { runCatching { withContext(Dispatchers.IO) { val text = Exporters.render("md", c, repo.messages(c.id), repo.attachments(c.id)); context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()); it.flush() } ?: error("تعذرت كتابة الملف") } }.onSuccess { notice = "تم تصدير Markdown والتحقق من اكتمال الكتابة" }.onFailure { notice = it.message ?: "فشل التصدير" } }
    }
    val genericExportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val c = selected
        if (uri != null && c != null) scope.launch { runCatching { withContext(Dispatchers.IO) { val ext = uri.lastPathSegment?.substringAfterLast('.', "json") ?: "json"; val text = Exporters.render(ext, c, repo.messages(c.id), repo.attachments(c.id)); context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()); it.flush() } ?: error("تعذرت كتابة الملف") } }.onSuccess { notice = "اكتمل التصدير" }.onFailure { notice = it.message ?: "فشل التصدير" } }
    }
    val restoreLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { pendingRestoreUri = uri; passwordOne = ""; passwordTwo = ""; passwordMode = "restore" }
    }
    val backupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) scope.launch {
            val secret = backupPassword.toCharArray()
            runCatching { withContext(Dispatchers.IO) { val b = repo.backupZip(secret); context.contentResolver.openOutputStream(uri)?.use { it.write(b); it.flush() } ?: error("تعذرت كتابة النسخة الاحتياطية") } }
                .onSuccess { notice = "تم إنشاء نسخة احتياطية مشفرة؛ احتفظ بعبارة المرور" }
                .onFailure { notice = it.message ?: "فشل النسخ الاحتياطي" }
            secret.fill('\u0000'); backupPassword = ""; passwordOne = ""; passwordTwo = ""
        } else { backupPassword = ""; passwordOne = ""; passwordTwo = "" }
    }
    LaunchedEffect(sharedUris) {
        if (sharedUris.isNotEmpty()) {
            busy = true
            var imported = 0
            val failures = mutableListOf<String>()
            sharedUris.forEach { uri ->
                runCatching { withContext(Dispatchers.IO) { repo.import(uri) } }
                    .onSuccess { imported += it }
                    .onFailure { failures += (it.message ?: "تعذر استيراد ملف مشارك") }
            }
            notice = if (failures.isEmpty()) "تم استيراد $imported محادثة من المشاركة" else "استورد $imported محادثة؛ تعذر استيراد ${failures.size} ملف: ${failures.first()}"
            busy = false
        }
    }

    MaterialTheme(colorScheme = if (dark) darkColorScheme(primary = androidx.compose.ui.graphics.Color(0xFFB7A1FF), secondary = androidx.compose.ui.graphics.Color(0xFF7BD8B5), background = androidx.compose.ui.graphics.Color(0xFF101116), surface = androidx.compose.ui.graphics.Color(0xFF191B23)) else lightColorScheme()) {
      CompositionLocalProvider(LocalLayoutDirection provides if (english) LayoutDirection.Ltr else LayoutDirection.Rtl) {
        Scaffold(topBar = { TopAppBar(title = { Column { Text("Claude Extractor", fontWeight = FontWeight.Bold); Text(uiText(english, "إدارة محادثاتك محلياً", "Manage your conversations locally"), style = MaterialTheme.typography.labelSmall) } }, actions = { IconButton(onClick = { dark = !dark; saveDark(dark) }) { Icon(if (dark) Icons.Default.LightMode else Icons.Default.DarkMode, uiText(english, "تبديل المظهر", "Toggle theme")) } }) }, bottomBar = {
            NavigationBar { listOf("home" to Icons.Default.Dashboard, "chats" to Icons.Default.Forum, "logs" to Icons.Default.History, "settings" to Icons.Default.Settings).forEach { (key, icon) -> NavigationBarItem(selected = tab == key, onClick = { tab = key; selected = null }, icon = { Icon(icon, null) }, label = { Text(when(key){"home"->uiText(english,"الرئيسية","Home");"chats"->uiText(english,"المحادثات","Chats");"logs"->uiText(english,"السجل","Activity");else->uiText(english,"الإعدادات","Settings")}) }) } }
        }) { padding ->
            Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp)) {
                if (notice.isNotBlank()) { AssistChip(onClick = { notice = "" }, label = { Text(notice, maxLines = 2) }, leadingIcon = { Icon(Icons.Default.Info, null) }); Spacer(Modifier.height(8.dp)) }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                when (tab) {
                    "home" -> Dashboard(conversationCount, messageCount, conversations.size, english, onImport = { importLauncher.launch(arrayOf("application/json", "application/zip")) }, onChats = { tab = "chats" }, onBackup = { passwordOne = ""; passwordTwo = ""; passwordMode = "backup" })
                    "chats" -> {
                        if (selected == null) {
                            OutlinedTextField(search, { search = it }, Modifier.fillMaxWidth(), label = { Text(uiText(english, "ابحث في العناوين والرسائل", "Search titles and messages")) }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true)
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) { Text(uiText(english, "${conversations.size} محادثة", "${conversations.size} conversations"), Modifier.weight(1f)); IconButton(onClick = { importLauncher.launch(arrayOf("application/json", "application/zip")) }) { Icon(Icons.Default.Add, uiText(english, "استيراد", "Import")) } }
                            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), contentPadding = PaddingValues(vertical = 4.dp)) {
                                val folders = listOf("All") + conversations.map { it.folder }.distinct().sorted()
                                items(folders) { folder -> FilterChip(selected = folderFilter == folder, onClick = { folderFilter = folder }, label = { Text(if (folder == "All") uiText(english, "الكل", "All") else folder) }) }
                            }
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                items(filteredConversations.filter { folderFilter == "All" || it.folder == folderFilter }) { c ->
                                    Card(Modifier.fillMaxWidth().clickable { scope.launch { detailMessages = withContext(Dispatchers.IO) { repo.messages(c.id) }; detailAttachments = withContext(Dispatchers.IO) { repo.attachments(c.id) }; selected = c } }) {
                                        Column(Modifier.padding(14.dp)) { Text(c.title, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(4.dp)); Text("${c.messageCount} رسالة · ${c.folder} · ${c.completeness}", style = MaterialTheme.typography.bodySmall); Text("SHA-256 ${c.contentHash.take(16)}…", style = MaterialTheme.typography.labelSmall) }
                                    }
                                }
                            }
                        } else ConversationDetail(selected!!, detailMessages, detailAttachments, english, onBack = { selected = null }, onExport = { format ->
                            val ext = when(format){"markdown"->"md";else->format}
                            if (ext == "md") exportLauncher.launch("${selected!!.title.take(40)}.md") else genericExportLauncher.launch("${selected!!.title.take(40)}.$ext")
                        }, onOpenAttachment = { attachment ->
                            scope.launch {
                                runCatching {
                                    val file = withContext(Dispatchers.IO) {
                                        val bytes = repo.attachmentBytes(attachment.relativePath, attachment.sha256)
                                        java.io.File(context.cacheDir, "shared_attachments").apply { mkdirs() }
                                        java.io.File(context.cacheDir, "shared_attachments/${java.util.UUID.randomUUID()}_${attachment.displayName.replace(Regex("[^A-Za-z0-9._-]"), "_")}").apply { writeBytes(bytes) }
                                    }
                                    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                                    val view = Intent(Intent.ACTION_VIEW).setDataAndType(uri, attachment.mimeType).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    context.startActivity(Intent.createChooser(view, "فتح ${attachment.displayName}"))
                                }.onFailure { notice = it.message ?: "تعذر فتح المرفق؛ تحقق من وجود تطبيق يدعم نوع الملف" }
                            }
                        }, onFolder = { folderDialog = selected }, onDelete = { val id = selected!!.id; scope.launch { repo.delete(id); selected = null; notice = "تم حذف المحادثة" } })
                    }
                    "logs" -> LazyColumn { items(operations) { op -> ListItem(headlineContent = { Text(op.type) }, supportingContent = { Text(op.detail) }, overlineContent = { Text(SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault()).format(Date(op.timestamp))) }, trailingContent = { Icon(if (op.success) Icons.Default.CheckCircle else Icons.Default.Warning, null, tint = if (op.success) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error) }) } }
                    else -> SettingsScreen(dark, { dark = it; saveDark(it) }, english, { english = it; saveEnglish(it) }, { passwordOne = ""; passwordTwo = ""; passwordMode = "backup" }, { restoreLauncher.launch(arrayOf("application/zip", "application/octet-stream")) })
                }
            }
        }
        if (folderDialog != null) AlertDialog(onDismissRequest = { folderDialog = null }, title = { Text(uiText(english, "نقل إلى مجلد", "Move to folder")) }, text = { OutlinedTextField(folderName, { folderName = it }, label = { Text(uiText(english, "اسم المجلد", "Folder name")) }, singleLine = true) }, confirmButton = { TextButton(onClick = { val c = folderDialog!!; scope.launch { repo.move(c.id, folderName.trim().ifBlank { "Inbox" }); notice = uiText(english, "تم نقل المحادثة", "Conversation moved") }; folderDialog = null }) { Text(uiText(english, "نقل", "Move")) } }, dismissButton = { TextButton(onClick = { folderDialog = null }) { Text(uiText(english, "إلغاء", "Cancel")) } })
        if (passwordMode.isNotBlank()) AlertDialog(
            onDismissRequest = { passwordMode = ""; passwordOne = ""; passwordTwo = ""; pendingRestoreUri = null },
            title = { Text(if (passwordMode == "backup") uiText(english, "تشفير النسخة الاحتياطية", "Encrypt backup") else uiText(english, "فك تشفير النسخة الاحتياطية", "Decrypt backup")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (passwordMode == "backup") uiText(english, "ستُستخدم عبارة المرور لتشفير النسخة بخوارزمية AES-256-GCM. لا يمكن استعادة النسخة بدونها.", "This passphrase encrypts the backup with AES-256-GCM. The backup cannot be restored without it.") else uiText(english, "أدخل عبارة المرور المستخدمة عند إنشاء النسخة. النسخ القديمة غير المشفرة يمكن استعادتها أيضاً.", "Enter the passphrase used to create this backup. Legacy unencrypted backups can also be restored."))
                    OutlinedTextField(passwordOne, { passwordOne = it }, label = { Text(uiText(english, "عبارة المرور", "Passphrase")) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                    if (passwordMode == "backup") OutlinedTextField(passwordTwo, { passwordTwo = it }, label = { Text(uiText(english, "تأكيد عبارة المرور", "Confirm passphrase")) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true)
                }
            },
            confirmButton = { TextButton(onClick = {
                if (passwordMode == "backup") {
                    if (passwordOne.length < 10) notice = uiText(english, "عبارة المرور يجب ألا تقل عن 10 أحرف", "Passphrase must contain at least 10 characters")
                    else if (passwordOne != passwordTwo) notice = uiText(english, "عبارتا المرور غير متطابقتين", "Passphrases do not match")
                    else { backupPassword = passwordOne; passwordOne = ""; passwordTwo = ""; passwordMode = ""; backupLauncher.launch("ClaudeExtractor_Backup.ceb") }
                } else {
                    val uri = pendingRestoreUri
                    if (uri != null) {
                        val secret = passwordOne.toCharArray()
                        passwordOne = ""; passwordTwo = ""; passwordMode = ""; pendingRestoreUri = null
                        scope.launch { runCatching { withContext(Dispatchers.IO) { repo.restoreBackup(uri, secret) } }.onSuccess { notice = "تمت استعادة $it محادثة" }.onFailure { notice = it.message ?: "فشلت الاستعادة؛ تحقق من عبارة المرور" }; secret.fill('\u0000') }
                    }
                }
            }) { Text(if (passwordMode == "backup") uiText(english, "متابعة", "Continue") else uiText(english, "استعادة", "Restore")) } },
            dismissButton = { TextButton(onClick = { passwordMode = ""; passwordOne = ""; passwordTwo = ""; pendingRestoreUri = null }) { Text(uiText(english, "إلغاء", "Cancel")) } }
        )
      }
    }
}

private fun uiText(english: Boolean, arabic: String, englishText: String): String = if (english) englishText else arabic

@Composable private fun Dashboard(conversations: Int, messages: Int, total: Int, english: Boolean, onImport: () -> Unit, onChats: () -> Unit, onBackup: () -> Unit) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(vertical = 12.dp)) {
        item { Text(uiText(english, "لوحة التحكم", "Dashboard"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { StatCard(uiText(english, "المحادثات", "Conversations"), conversations.toString(), Modifier.weight(1f)); StatCard(uiText(english, "الرسائل", "Messages"), messages.toString(), Modifier.weight(1f)) } }
        item { Card(Modifier.fillMaxWidth()) { Column(Modifier.padding(18.dp)) { Text(uiText(english, "استيراد آمن", "Safe import"), style = MaterialTheme.typography.titleLarge); Text(uiText(english, "اختر ملفات JSON أو أرشيف ZIP من جهازك. لا يتصل التطبيق بحساب Claude ولا يتجاوز وسائل الحماية.", "Select JSON files or ZIP archives from your device. The app does not connect to your Claude account or bypass service protections."), style = MaterialTheme.typography.bodyMedium); Spacer(Modifier.height(12.dp)); Button(onClick = onImport, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(8.dp)); Text(uiText(english, "استيراد محادثات", "Import conversations")) } } } }
        item { OutlinedButton(onClick = onChats, Modifier.fillMaxWidth()) { Icon(Icons.Default.Forum, null); Spacer(Modifier.width(8.dp)); Text(uiText(english, "عرض المحادثات ($total)", "View conversations ($total)")) } }
        item { OutlinedButton(onClick = onBackup, Modifier.fillMaxWidth()) { Icon(Icons.Default.Backup, null); Spacer(Modifier.width(8.dp)); Text(uiText(english, "إنشاء نسخة احتياطية مشفرة", "Create encrypted backup")) } }
        item { Text(uiText(english, "ملاحظة: اكتمال المحادثة لا يمكن إثباته من ملف لا يحتوي بيانات موثوقة عن سجل المصدر. لذلك تُوسم الاستيرادات غير المثبتة بأنها غير مؤكدة.", "Note: a local file cannot prove that the remote conversation history is complete. Imports without verifiable source evidence remain unconfirmed."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary) }
    }
}
@Composable private fun StatCard(label: String, value: String, modifier: Modifier) { Card(modifier) { Column(Modifier.padding(16.dp)) { Text(value, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold); Text(label, style = MaterialTheme.typography.bodySmall) } } }
@Composable private fun ConversationDetail(c: ConversationEntity, messages: List<MessageEntity>, attachments: List<AttachmentEntity>, english: Boolean, onBack: () -> Unit, onExport: (String) -> Unit, onOpenAttachment: (AttachmentEntity) -> Unit, onFolder: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(verticalAlignment = Alignment.CenterVertically) { IconButton(onClick = onBack) { Icon(Icons.Default.ArrowBack, uiText(english, "رجوع", "Back")) }; Text(c.title, Modifier.weight(1f), fontWeight = FontWeight.Bold, maxLines = 2); IconButton(onClick = onFolder) { Icon(Icons.Default.Folder, uiText(english, "مجلد", "Folder")) }; IconButton(onClick = onDelete) { Icon(Icons.Default.Delete, uiText(english, "حذف", "Delete")) } }
        Text(uiText(english, "${messages.size} رسالة · ${c.completeness}", "${messages.size} messages · ${c.completeness}"), style = MaterialTheme.typography.labelMedium)
        if (attachments.isNotEmpty()) {
            Text(uiText(english, "المرفقات: ${attachments.count { it.contentSaved }} محفوظة من ${attachments.size}", "Attachments: ${attachments.count { it.contentSaved }} of ${attachments.size} saved"), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
            attachments.forEach { a -> ListItem(
                modifier = if (a.contentSaved) Modifier.clickable { onOpenAttachment(a) } else Modifier,
                headlineContent = { Text(a.displayName, maxLines = 1) },
                supportingContent = { Text(uiText(english, "${a.kind} · ${if (a.contentSaved) "تم حفظ المحتوى · اضغط للفتح" else "الاسم فقط؛ المحتوى غير متاح في الملف المستورد"}", "${a.kind} · ${if (a.contentSaved) "Content saved · tap to open" else "Name only; content was not included in the import"}")) },
                leadingContent = { Icon(if (a.kind == "image") Icons.Default.Image else Icons.Default.AttachFile, null) },
                trailingContent = { if (a.contentSaved) Icon(Icons.Default.OpenInNew, null, tint = MaterialTheme.colorScheme.secondary) else Icon(Icons.Default.Warning, null, tint = MaterialTheme.colorScheme.error) }
            ) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(vertical = 8.dp)) { listOf("markdown", "html", "json", "txt").forEach { f -> AssistChip(onClick = { onExport(f) }, label = { Text(f.uppercase()) }) } }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) { items(messages) { m -> Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) { Column(Modifier.padding(12.dp)) { Text(if (m.role == "user") uiText(english, "أنت", "You") else if (m.role == "assistant") "Claude" else m.role, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold); Spacer(Modifier.height(6.dp)); Text(m.markdown.ifBlank { m.text }) } } } }
    }
}
@Composable private fun SettingsScreen(dark: Boolean, setDark: (Boolean) -> Unit, english: Boolean, setEnglish: (Boolean) -> Unit, backup: () -> Unit, restore: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(uiText(english, "الإعدادات", "Settings"), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        ListItem(headlineContent = { Text(uiText(english, "الوضع الداكن", "Dark mode")) }, supportingContent = { Text(uiText(english, "تبديل مظهر التطبيق", "Change app appearance")) }, trailingContent = { Switch(dark, setDark) })
        ListItem(headlineContent = { Text(uiText(english, "اللغة", "Language")) }, supportingContent = { Text(if (english) "English · Left to right" else "العربية · من اليمين إلى اليسار") }, trailingContent = { Switch(english, setEnglish) })
        ListItem(headlineContent = { Text(uiText(english, "التخزين", "Storage")) }, supportingContent = { Text(uiText(english, "قاعدة البيانات داخل مساحة التطبيق الخاصة", "Database stored in the app's private storage")) }, leadingContent = { Icon(Icons.Default.Storage, null) })
        ListItem(headlineContent = { Text(uiText(english, "الخصوصية", "Privacy")) }, supportingContent = { Text(uiText(english, "تشفير محلي لمحتوى الرسائل والمرفقات باستخدام Android Keystore؛ لا تُرسل البيانات إلى خادم خارجي ولا تُخزَّن بيانات دخول Claude.", "Message content and attachments are encrypted locally with Android Keystore. No data is sent to external servers and Claude credentials are not stored.")) }, leadingContent = { Icon(Icons.Default.Security, null) })
        OutlinedButton(onClick = backup, Modifier.fillMaxWidth()) { Icon(Icons.Default.Backup, null); Spacer(Modifier.width(8.dp)); Text(uiText(english, "إنشاء نسخة احتياطية مشفرة", "Create encrypted backup")) }
        OutlinedButton(onClick = restore, Modifier.fillMaxWidth()) { Icon(Icons.Default.Restore, null); Spacer(Modifier.width(8.dp)); Text(uiText(english, "استعادة نسخة احتياطية", "Restore backup")) }
        Text("الإصدار 1.0.0-alpha02 · Android 10+", style = MaterialTheme.typography.bodySmall)
        Text(uiText(english, "تُشفّر بيانات المحادثات والمرفقات محلياً بمفتاح Android Keystore. النسخ الاحتياطية مشفرة بعبارة مرور AES-256-GCM؛ فقدان العبارة يعني تعذر الاستعادة.", "Conversation data and attachments are encrypted at rest using Android Keystore. Backups use AES-256-GCM with your passphrase; losing it makes the backup unrecoverable."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.secondary)
    }
}
