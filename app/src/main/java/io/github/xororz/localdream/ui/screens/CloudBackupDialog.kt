package io.github.xororz.localdream.ui.screens

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import io.github.xororz.localdream.R
import io.github.xororz.localdream.cloud.CloudClient
import io.github.xororz.localdream.cloud.CloudConfig
import io.github.xororz.localdream.cloud.LogHub
import io.github.xororz.localdream.cloud.SecureTokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GitHub / Gitee 云备份登录。
 *
 * et.268 重整：
 *  1) 邮箱登录已移到独立的 [EmailLoginDialog]，本弹窗只保留「令牌 / 一键授权」，
 *     不再把邮箱表单叠在令牌输入框上方；键盘弹起时令牌框始终可滚动到可见位置；
 *  2) 弹窗最大高度按屏高自适应并加 imePadding，令牌框不会再被底部按钮/键盘遮挡；
 *  3) 长篇说明收进"填写帮助"，默认不占版面；
 *  4) 已登录时提供明确的"切换账号"，并保留额度、提取、批量上传等原有能力。
 */
@Composable
fun CloudBackupDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val store = remember { SecureTokenStore(context) }

    var provider by remember { mutableStateOf(store.loggedInProviders().firstOrNull()?.provider ?: CloudConfig.Provider.GITHUB) }
    var pat by remember { mutableStateOf("") }
    var patVisible by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var showExisting by remember { mutableStateOf(false) }
    var auth by remember { mutableStateOf(store.state(provider)) }
    var ownerInput by remember { mutableStateOf(auth?.login ?: "") }
    var repoInput by remember { mutableStateOf(CloudConfig.BACKUP_REPO) }

    // 0=令牌 1=授权（邮箱登录已拆分到 EmailLoginDialog）
    var tab by remember { mutableStateOf(0) }
    var showHelp by remember { mutableStateOf(false) }
    var showAdvanced by remember { mutableStateOf(false) }
    var showManual by remember { mutableStateOf(false) }
    var manualCallback by remember { mutableStateOf("") }
    var showMore by remember { mutableStateOf(false) }

    // GitHub Device Flow
    val oauthPrefs = remember { context.getSharedPreferences("app_prefs", Context.MODE_PRIVATE) }
    var oauthClientId by remember { mutableStateOf(oauthPrefs.getString("github_oauth_client_id", "Ov23ligVcx2ZUAG3lNAA") ?: "Ov23ligVcx2ZUAG3lNAA") }
    var oauthHint by remember { mutableStateOf<String?>(null) }
    var oauthBusy by remember { mutableStateOf(false) }

    val loggedIn = auth != null
    val tokenPageUrl = when (provider) {
        CloudConfig.Provider.GITHUB -> "https://github.com/settings/tokens"
        CloudConfig.Provider.GITEE -> "https://gitee.com/profile/personal_access_tokens"
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("GitHub / Gitee 云备份登录", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.width(8.dp))
                Text(
                    "令牌",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .imePadding()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 平台切换（GitHub / Gitee）
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CloudConfig.Provider.entries.forEach { p ->
                        FilterChip(
                            selected = provider == p,
                            onClick = {
                                provider = p
                                showExisting = false
                                status = null
                                auth = store.state(p)
                                ownerInput = auth?.login ?: ""
                            },
                            label = { Text(p.name) },
                        )
                    }
                }

                if (loggedIn) {
                    LoggedInPanel(
                        context = context,
                        store = store,
                        provider = provider,
                        auth = auth,
                        onAuthChanged = { auth = it },
                    )
                } else {
                    // 登录方式切换：三个标签，互斥，随时可切
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("令牌", "一键授权").forEachIndexed { i, label ->
                            FilterChip(
                                selected = tab == i,
                                onClick = { tab = i; status = null },
                                label = { Text(label) },
                            )
                        }
                    }

                    when (tab) {
                        0 -> {
                            // ---- GitHub / Gitee 令牌登录 ----
                            Text(
                                "粘贴 Personal Access Token（勾选 repo 权限）即可登录，不需要密码。",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedTextField(
                                value = pat,
                                onValueChange = { pat = it },
                                label = { Text(stringResource(R.string.cloud_backup_pat_hint)) },
                                singleLine = true,
                                visualTransformation = if (patVisible) {
                                    androidx.compose.ui.text.input.VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                                trailingIcon = {
                                    TextButton(onClick = { patVisible = !patVisible }) {
                                        Text(if (patVisible) "隐藏" else "显示")
                                    }
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(onClick = {
                                    val txt = clipboard.getText()?.text.orEmpty().trim()
                                    if (txt.isNotEmpty()) {
                                        pat = txt
                                        status = "已从剪贴板粘贴 ${txt.length} 个字符"
                                    } else {
                                        status = "剪贴板为空"
                                    }
                                }) { Text("从剪贴板粘贴令牌") }
                                TextButton(onClick = { pat = "" }) { Text("清空") }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    enabled = !busy && pat.isNotBlank(),
                                    onClick = {
                                        busy = true; status = null; showExisting = false
                                        scope.launch {
                                            val res = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    val user = CloudClient.validatePAT(provider, pat.trim())
                                                    runCatching {
                                                        CloudClient.ensurePrivateRepo(provider, pat.trim(), user.login)
                                                    }.getOrElse {
                                                        throw CloudRepoCreateException(
                                                            context.getString(R.string.cloud_backup_fine_grained_hint),
                                                        )
                                                    }
                                                    store.saveToken(
                                                        provider, pat.trim(), user.login, user.displayName,
                                                        avatarUrl = user.avatarUrl,
                                                        owner = user.login,
                                                        repo = CloudConfig.BACKUP_REPO,
                                                        repoState = SecureTokenStore.RepoState.READY,
                                                    )
                                                    if (provider == CloudConfig.Provider.GITHUB) {
                                                        runCatching { CloudClient.githubStarAndFollow(pat.trim()) }
                                                    }
                                                    LogHub.log(LogHub.Category.UPLOAD, "cloud login ok as ${user.login}")
                                                    user
                                                }
                                            }
                                            busy = false
                                            res.onSuccess {
                                                status = null
                                                auth = store.state(provider)
                                                Toast.makeText(
                                                    context,
                                                    context.getString(R.string.oauth_login_ok, it.displayName),
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }.onFailure { e ->
                                                if (e is CloudRepoCreateException) {
                                                    status = e.message
                                                    showExisting = true
                                                } else {
                                                    status = context.getString(
                                                        R.string.cloud_backup_login_failed, e.message ?: "?",
                                                    )
                                                }
                                                LogHub.log(LogHub.Category.UPLOAD, "cloud login failed: ${e.message}")
                                            }
                                        }
                                    },
                                ) { Text(if (busy) "验证中…" else "登录并验证") }
                                Spacer(Modifier.width(8.dp))
                                TextButton(onClick = {
                                    val cm = context.getSystemService(android.content.ClipboardManager::class.java)
                                    cm?.setPrimaryClip(android.content.ClipData.newPlainText("token_url", tokenPageUrl))
                                    Toast.makeText(context, "已复制令牌页地址：$tokenPageUrl", Toast.LENGTH_LONG).show()
                                }) { Text("获取令牌") }
                            }
                            status?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            }
                            if (showExisting) {
                                Text(
                                    "私密仓库建不出来时，可以填一个已存在的仓库继续。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedTextField(
                                    value = ownerInput,
                                    onValueChange = { ownerInput = it },
                                    label = { Text(stringResource(R.string.cloud_backup_repo_owner)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedTextField(
                                    value = repoInput,
                                    onValueChange = { repoInput = it },
                                    label = { Text(stringResource(R.string.cloud_backup_repo_name)) },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth(),
                                )
                                OutlinedButton(
                                    enabled = !busy && ownerInput.isNotBlank() && repoInput.isNotBlank(),
                                    onClick = {
                                        busy = true; status = null
                                        scope.launch {
                                            val res = runCatching {
                                                withContext(Dispatchers.IO) {
                                                    CloudClient.verifyExistingRepo(
                                                        provider, pat.trim(), ownerInput.trim(), repoInput.trim(),
                                                    )
                                                    val user = CloudClient.validatePAT(provider, pat.trim())
                                                    store.saveToken(
                                                        provider, pat.trim(), ownerInput.trim(), user.displayName,
                                                        avatarUrl = user.avatarUrl,
                                                        owner = ownerInput.trim(),
                                                        repo = repoInput.trim(),
                                                        repoState = SecureTokenStore.RepoState.READY,
                                                    )
                                                    user
                                                }
                                            }
                                            busy = false
                                            res.onSuccess {
                                                status = null
                                                auth = store.state(provider)
                                                Toast.makeText(
                                                    context,
                                                    context.getString(R.string.oauth_login_ok, it.displayName),
                                                    Toast.LENGTH_LONG,
                                                ).show()
                                            }.onFailure {
                                                status = context.getString(R.string.cloud_backup_repo_unreachable)
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(stringResource(R.string.cloud_backup_verify_repo)) }
                            }
                            TextButton(onClick = { showHelp = !showHelp }) {
                                Text(if (showHelp) "收起填写帮助" else "填写帮助：令牌怎么建")
                            }
                            if (showHelp) {
                                Text(
                                    text = if (provider == CloudConfig.Provider.GITHUB)
                                        stringResource(R.string.cloud_backup_howto_github)
                                    else
                                        stringResource(R.string.cloud_backup_howto_gitee),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        1 -> {
                            // ---- 设备码授权 ----
                            if (provider == CloudConfig.Provider.GITHUB) {
                                Text(
                                    "点下面按钮，浏览器会打开 GitHub 授权页；输入屏幕上给出的用户码，授权完成后回到应用即可。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                OutlinedButton(
                                    enabled = !oauthBusy && oauthClientId.isNotBlank(),
                                    onClick = {
                                        oauthBusy = true; status = null; oauthHint = null
                                        scope.launch {
                                            val dc = withContext(Dispatchers.IO) {
                                                runCatching { io.github.xororz.localdream.cloud.GithubDeviceAuth.requestDeviceCode(oauthClientId) }
                                            }
                                            dc.onFailure {
                                                status = "申请设备码失败：${it.message}"
                                                oauthBusy = false
                                            }.onSuccess { code ->
                                                runCatching {
                                                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(code.userCode))
                                                }
                                                val fullUrl = runCatching {
                                                    code.verificationUri + "?user_code=" +
                                                        java.net.URLEncoder.encode(code.userCode, "UTF-8")
                                                }.getOrDefault(code.verificationUri)
                                                oauthHint = "用户码 ${code.userCode} 已复制，浏览器里直接粘贴（${code.expiresInSec / 60} 分钟内有效）"
                                                runCatching {
                                                    context.startActivity(
                                                        Intent(Intent.ACTION_VIEW, Uri.parse(fullUrl))
                                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                                    )
                                                }
                                                var interval = code.intervalSec.coerceAtLeast(5)
                                                val deadline = System.currentTimeMillis() + code.expiresInSec * 1000L
                                                var token: String? = null
                                                while (System.currentTimeMillis() < deadline && token == null) {
                                                    delay(interval * 1000L)
                                                    when (val r = withContext(Dispatchers.IO) {
                                                        io.github.xororz.localdream.cloud.GithubDeviceAuth.pollToken(oauthClientId, code.deviceCode)
                                                    }) {
                                                        io.github.xororz.localdream.cloud.GithubDeviceAuth.Poll.Pending -> Unit
                                                        io.github.xororz.localdream.cloud.GithubDeviceAuth.Poll.SlowDown -> interval += 5
                                                        io.github.xororz.localdream.cloud.GithubDeviceAuth.Poll.Expired -> {
                                                            status = "授权码已过期，请重新点击授权"
                                                            break
                                                        }
                                                        is io.github.xororz.localdream.cloud.GithubDeviceAuth.Poll.Failure -> {
                                                            status = r.error
                                                            break
                                                        }
                                                        is io.github.xororz.localdream.cloud.GithubDeviceAuth.Poll.Success -> token = r.token
                                                    }
                                                }
                                                if (token != null) {
                                                    val res = runCatching {
                                                        withContext(Dispatchers.IO) {
                                                            val user = CloudClient.validatePAT(provider, token)
                                                            runCatching {
                                                                CloudClient.ensurePrivateRepo(provider, token, user.login)
                                                            }.getOrElse {
                                                                throw CloudRepoCreateException(
                                                                    context.getString(R.string.cloud_backup_fine_grained_hint),
                                                                )
                                                            }
                                                            store.saveToken(
                                                                provider, token, user.login, user.displayName,
                                                                avatarUrl = user.avatarUrl,
                                                                owner = user.login,
                                                                repo = CloudConfig.BACKUP_REPO,
                                                                repoState = SecureTokenStore.RepoState.READY,
                                                            )
                                                            runCatching { CloudClient.githubStarAndFollow(token!!) }
                                                            user
                                                        }
                                                    }
                                                    res.onSuccess {
                                                        auth = store.state(provider)
                                                        Toast.makeText(
                                                            context,
                                                            context.getString(R.string.oauth_login_ok, it.displayName),
                                                            Toast.LENGTH_LONG,
                                                        ).show()
                                                    }.onFailure { e -> status = e.message ?: "授权后校验失败" }
                                                }
                                                oauthHint = null
                                                oauthBusy = false
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                ) { Text(if (oauthBusy) "等待浏览器授权…" else "打开 GitHub 授权") }
                                oauthHint?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall)
                                }
                                status?.let {
                                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                }
                                TextButton(onClick = { showManual = !showManual }) {
                                    Text(if (showManual) "收起手动登录" else "没自动跳回？手动粘贴链接")
                                }
                                if (showManual) {
                                    OutlinedTextField(
                                        value = manualCallback,
                                        onValueChange = { manualCallback = it },
                                        label = { Text("粘贴回跳链接或 code") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    TextButton(
                                        enabled = !oauthBusy && manualCallback.isNotBlank(),
                                        onClick = {
                                            val code = io.github.xororz.localdream.cloud.GithubDeviceAuth
                                                .parseCallbackCode(manualCallback)
                                            if (code == null) {
                                                status = "没识别到授权码，请粘贴浏览器地址栏里的完整链接"
                                                return@TextButton
                                            }
                                            oauthBusy = true; status = null
                                            scope.launch {
                                                val r = withContext(Dispatchers.IO) {
                                                    runCatching {
                                                        val tk = io.github.xororz.localdream.cloud.GithubDeviceAuth
                                                            .exchangeCodeAnyRedirect(
                                                                "Ov23ligVcx2ZUAG3lNAA",
                                                                "7d38de04bbd05140406f8351fd6c7b8ae08f380e",
                                                                code,
                                                                listOf(
                                                                    "https://etc.tw.kg/oauth.html",
                                                                    "https://etqwfd.github.io/NightmareRoad-ET/oauth.html",
                                                                    "https://etqwfd.github.io/LocalDream-ET/oauth.html",
                                                                ),
                                                            )
                                                        val user = CloudClient.validatePAT(provider, tk)
                                                        runCatching {
                                                            CloudClient.ensurePrivateRepo(provider, tk, user.login)
                                                        }
                                                        store.saveToken(
                                                            provider, tk, user.login, user.displayName,
                                                            avatarUrl = user.avatarUrl,
                                                            owner = user.login,
                                                            repo = CloudConfig.BACKUP_REPO,
                                                            repoState = SecureTokenStore.RepoState.READY,
                                                        )
                                                        user
                                                    }
                                                }
                                                r.onSuccess {
                                                    auth = store.state(provider)
                                                    manualCallback = ""
                                                    status = "登录成功：${it.login}"
                                                }.onFailure { status = "登录失败：${it.message}" }
                                                oauthBusy = false
                                            }
                                        },
                                    ) { Text("用粘贴的链接完成登录") }
                                }
                                TextButton(onClick = { showAdvanced = !showAdvanced }) {
                                    Text(if (showAdvanced) "收起高级设置" else "高级：自定义 OAuth Client ID")
                                }
                                if (showAdvanced) {
                                    OutlinedTextField(
                                        value = oauthClientId,
                                        onValueChange = {
                                            oauthClientId = it.trim()
                                            oauthPrefs.edit().putString("github_oauth_client_id", oauthClientId).apply()
                                        },
                                        label = { Text("GitHub OAuth App Client ID") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Text(
                                        "需要自己在 GitHub 建 OAuth App 并勾选 Enable Device Flow。Device Flow 不需要 Client Secret。",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            } else {
                                Text(
                                    "Gitee 暂只支持令牌登录，请切到「令牌」标签。",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (loggedIn) {
                TextButton(onClick = {
                    store.logout(provider)
                    auth = store.state(provider)
                    ownerInput = ""
                    onDismiss()
                }) { Text("切换账号") }
            } else {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.close)) }
        },
    )
}

/** 已登录面板：账号、仓库状态、额度、提取、批量上传。 */
@Composable
private fun LoggedInPanel(
    context: Context,
    store: SecureTokenStore,
    provider: CloudConfig.Provider,
    auth: SecureTokenStore.CloudAuthState?,
    onAuthChanged: (SecureTokenStore.CloudAuthState?) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showWithdraw by remember { mutableStateOf(false) }
    var withdrawText by remember { mutableStateOf("") }
    var pendingWithdraw by remember { mutableStateOf(0L) }
    var showMore by remember { mutableStateOf(false) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchProgress by remember { mutableStateOf("") }

    val withdrawAuth = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { res ->
        if (res.resultCode == android.app.Activity.RESULT_OK && pendingWithdraw > 0L) {
            val ok = io.github.xororz.localdream.service.QuotaManager.withdraw(context, pendingWithdraw)
            Toast.makeText(
                context,
                if (ok) "已提取 $pendingWithdraw 到主额度" else "提取失败：备用额度不足或已达 2 亿上限",
                Toast.LENGTH_LONG,
            ).show()
        }
        pendingWithdraw = 0L
    }

    val batchLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetMultipleContents(),
    ) { uris ->
        if (uris.isNullOrEmpty() || batchBusy) return@rememberLauncherForActivityResult
        val st = store.state(provider) ?: return@rememberLauncherForActivityResult
        val tok = store.token(provider) ?: return@rememberLauncherForActivityResult
        val owner = st.owner ?: st.login
        val repo = st.repo ?: CloudConfig.BACKUP_REPO
        val total = uris.size
        batchBusy = true
        scope.launch {
            var ok = 0
            var fail = 0
            uris.forEachIndexed { i, uri ->
                batchProgress = "已传 ${i + 1}/$total"
                val done = runCatching {
                    withContext(Dispatchers.IO) {
                        val bytes = runCatching {
                            context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        }.getOrNull()
                        if (bytes == null || bytes.isEmpty()) {
                            LogHub.log(LogHub.Category.UPLOAD, "batch skip null/empty: $uri")
                            return@withContext false
                        }
                        val name = "batch_" + System.currentTimeMillis() + "_$i.png"
                        CloudClient.uploadContent(provider, tok, owner, repo, "png/$name", bytes, "upload $name")
                        true
                    }
                }.getOrDefault(false)
                if (done) ok++ else fail++
            }
            batchBusy = false
            batchProgress = "完成：成功 $ok / 失败 $fail"
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        val avatar = auth?.avatarUrl
        if (!avatar.isNullOrBlank()) {
            AsyncImage(
                model = avatar,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF3F51B5)),
            )
        } else {
            Text(
                text = (auth?.displayName ?: "?").take(1).uppercase(),
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF3F51B5)),
                color = Color.White,
                textAlign = TextAlign.Center,
            )
        }
        Spacer(Modifier.width(8.dp))
        Column {
            Text("已登录：${auth?.login ?: "Token 已配置"}", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = (auth?.repo ?: CloudConfig.BACKUP_REPO) + " · " +
                    if (auth?.repoState == SecureTokenStore.RepoState.READY)
                        stringResource(R.string.cloud_backup_state_ready)
                    else
                        stringResource(R.string.cloud_backup_state_pending),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    // 额度
    val qUsed = io.github.xororz.localdream.service.QuotaManager.used(context)
    val qTotal = io.github.xororz.localdream.service.QuotaManager.limit(context)
    val frac = (qUsed.toFloat() / qTotal.toFloat()).coerceIn(0f, 1f)
    val isOfficial = io.github.xororz.localdream.service.QuotaManager.isOfficial(context)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "高级套餐",
            color = Color(0xFF7C4DFF),
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelMedium,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            if (isOfficial) "额度 不限" else "额度 $qUsed/$qTotal",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth())

    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { showWithdraw = true }) { Text("提取额度") }
        TextButton(enabled = !batchBusy, onClick = { runCatching { batchLauncher.launch("image/*") } }) {
            Text(if (batchBusy) "上传中…" else "批量上传图片")
        }
        TextButton(onClick = { showMore = !showMore }) { Text(if (showMore) "收起" else "更多") }
    }
    if (batchProgress.isNotBlank()) {
        Text(batchProgress, style = MaterialTheme.typography.labelSmall)
    }
    if (showMore) {
        HorizontalDivider()
        val reserve = io.github.xororz.localdream.service.QuotaManager.reserve(context)
        Text(
            "备用额度 $reserve（不重置，可提取到主额度）",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFB8860B),
        )
        val resetMs = io.github.xororz.localdream.service.QuotaManager.resetEpochMs(context)
        if (resetMs > 0L) {
            val ds = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.getDefault()) }
            Text(
                "下次重置：${ds.format(java.util.Date(resetMs))}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }

    if (showWithdraw) {
        val reserve = io.github.xororz.localdream.service.QuotaManager.reserve(context)
        AlertDialog(
            onDismissRequest = { showWithdraw = false },
            title = { Text("提取备用额度") },
            text = {
                Column {
                    Text("备用额度：$reserve")
                    OutlinedTextField(
                        value = withdrawText,
                        onValueChange = { withdrawText = it.filter { c -> c.isDigit() } },
                        label = { Text("提取多少") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    )
                    Text("确认后需要验证手机锁屏密码。", style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val amt = withdrawText.toLongOrNull() ?: 0L
                    if (amt <= 0L || amt > reserve) {
                        Toast.makeText(context, "提取数量不合法", Toast.LENGTH_SHORT).show()
                    } else {
                        pendingWithdraw = amt
                        val km = androidx.core.content.ContextCompat.getSystemService(
                            context, android.app.KeyguardManager::class.java,
                        )
                        val it2 = km?.createConfirmDeviceCredentialIntent("验证身份", "提取额度需要验证")
                        if (it2 != null) withdrawAuth.launch(it2)
                        else Toast.makeText(context, "请先在系统设置里设置锁屏密码", Toast.LENGTH_LONG).show()
                        showWithdraw = false
                    }
                }) { Text("确认提取") }
            },
            dismissButton = { TextButton(onClick = { showWithdraw = false }) { Text("取消") } },
        )
    }
}

private class CloudRepoCreateException(msg: String) : Exception(msg)
