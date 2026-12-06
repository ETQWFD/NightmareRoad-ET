package io.github.xororz.localdream.ui.screens

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import io.github.xororz.localdream.account.EmailAccount
import io.github.xororz.localdream.account.Profile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * et.268: one dedicated email sign-in dialog. It owns *only* email account
 * concerns; GitHub/Gitee tokens live in the separate cloud-backup dialog so a
 * keyboard opening over the token field can never hide it behind this form.
 */
@Composable
fun EmailLoginDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("邮箱登录", style = MaterialTheme.typography.titleMedium)
                Text(
                    "注册、登录、头像与昵称都在这里管理",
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
            ) {
                EmailAccountSection()
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        },
    )
}

/**
 * Email account form. Signed-out users see only the login/register controls;
 * nickname and avatar are shown after sign-in, not stacked on top of the
 * password form (the old layout made the login page look like an edit-profile
 * page and pushed the actual fields off a small screen).
 */
@Composable
fun EmailAccountSection(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var email by remember { mutableStateOf(EmailAccount.signedInEmail(context)) }
    var pwd by remember { mutableStateOf("") }
    var pwd2 by remember { mutableStateOf("") }
    var agreed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    var signedIn by remember { mutableStateOf(EmailAccount.isSignedIn(context)) }
    var dupOpen by remember { mutableStateOf(false) }
    var dupName by remember { mutableStateOf("") }
    var registerMode by remember { mutableStateOf(false) }
    var showTerms by remember { mutableStateOf(false) }

    var nick by remember { mutableStateOf(Profile.name(context)) }
    var avatarTick by remember { mutableStateOf(0) }
    val avatar = remember(avatarTick) { Profile.avatarBitmap(context) }
    val avatarPicker = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent(),
    ) { uri ->
        if (uri != null) {
            val bytes = runCatching {
                context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            }.getOrNull()
            if (bytes != null && Profile.saveAvatar(context, bytes)) {
                avatarTick++
                Toast.makeText(context, "头像已更新", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(context, "读取图片失败", Toast.LENGTH_SHORT).show()
            }
        }
    }

    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (signedIn) {
            Text(
                "已登录：${EmailAccount.signedInEmail(context)}",
                style = MaterialTheme.typography.titleSmall,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (avatar != null) {
                    androidx.compose.foundation.Image(
                        bitmap = avatar.asImageBitmap(),
                        contentDescription = "头像",
                        modifier = Modifier
                            .size(44.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape),
                    )
                } else {
                    Box(
                        Modifier
                            .size(44.dp)
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(MaterialTheme.colorScheme.primaryContainer),
                        contentAlignment = Alignment.Center,
                    ) { Text("头像", style = MaterialTheme.typography.labelSmall) }
                }
                OutlinedButton(onClick = { avatarPicker.launch("image/*") }) { Text("选本地头像") }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = nick,
                    onValueChange = { nick = it },
                    label = { Text("昵称（发布作品/聊天时显示）") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                )
                Button(onClick = {
                    if (Profile.taken(context, nick.trim())) {
                        dupName = nick.trim()
                        dupOpen = true
                    } else {
                        Profile.setName(context, nick)
                        nick = Profile.name(context)
                        status = "昵称已保存：${Profile.displayName(context)}"
                    }
                }) { Text("保存") }
            }
            Text(
                "账号与图片存放在私密仓库 NightmareRoad-ET-Private 的 users/<邮箱>/ 目录，" +
                    "云盘 App 用同一个账号登录。密码只保存 PBKDF2 哈希，不保存明文。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
            status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            OutlinedButton(
                onClick = {
                    EmailAccount.signOut(context)
                    signedIn = false
                    email = ""
                    pwd = ""
                    pwd2 = ""
                    status = "已退出邮箱账号"
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("退出登录") }
        } else {
            Text(
                if (registerMode) "邮箱注册（注册后自动登录）" else "邮箱登录",
                style = MaterialTheme.typography.titleSmall,
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (registerMode) {
                    OutlinedButton(onClick = { registerMode = false; status = null }) { Text("登录") }
                    Button(onClick = { registerMode = true }) { Text("注册") }
                } else {
                    Button(onClick = { registerMode = false }) { Text("登录") }
                    OutlinedButton(onClick = { registerMode = true; status = null }) { Text("注册") }
                }
            }
            OutlinedTextField(
                value = email,
                onValueChange = { email = it },
                label = { Text("邮箱") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = pwd,
                onValueChange = { pwd = it },
                label = { Text("密码（至少 6 位）") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            if (registerMode) {
                OutlinedTextField(
                    value = pwd2,
                    onValueChange = { pwd2 = it },
                    label = { Text("再次输入密码确认") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = agreed, onCheckedChange = { agreed = it })
                    Text(
                        "我已阅读并同意《用户协议与隐私政策》",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                    )
                }
                TextButton(
                    onClick = { showTerms = true },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    modifier = Modifier.align(Alignment.Start),
                ) { Text("查看《用户协议与隐私政策》") }
            }
            status?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (it.contains("成功")) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error
                    },
                )
            }
            if (registerMode) {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        status = null
                        scope.launch {
                            val err = withContext(Dispatchers.IO) {
                                EmailAccount.register(context, email, pwd, pwd2, agreed)
                            }
                            busy = false
                            if (err == null) {
                                signedIn = true
                                pwd = ""
                                pwd2 = ""
                                status = "注册成功，已登录"
                                Toast.makeText(context, "注册成功", Toast.LENGTH_SHORT).show()
                            } else {
                                status = err
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "处理中…" else "确认注册") }
                TextButton(onClick = { registerMode = false; status = null }) {
                    Text("已有账号？返回登录")
                }
            } else {
                Button(
                    enabled = !busy,
                    onClick = {
                        busy = true
                        status = null
                        scope.launch {
                            val err = withContext(Dispatchers.IO) {
                                EmailAccount.login(context, email, pwd)
                            }
                            busy = false
                            if (err == null) {
                                signedIn = true
                                pwd = ""
                                pwd2 = ""
                                status = "登录成功"
                            } else {
                                status = err
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(if (busy) "处理中…" else "登录") }
                TextButton(onClick = { registerMode = true; status = null }) {
                    Text("还没有账号？用邮箱注册")
                }
            }
            Text(
                "账号数据保存在私密仓库 NightmareRoad-ET-Private；密码只保存 PBKDF2 哈希，不保存明文。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
    }

    if (showTerms) {
        AlertDialog(
            onDismissRequest = { showTerms = false },
            title = { Text("用户协议与隐私政策") },
            text = {
                Column(Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        """Nightmare Road-ET · 用户协议与隐私政策

1. 账号与数据：邮箱账号与图片保存在作者的私密仓库 NightmareRoad-ET-Private 中，目录以你的邮箱命名，只有该目录的持有者可见；仓库本身不公开。
2. 出图在本机完成：模型推理全部在手机本地运行，不会把你的提示词或相册内容上传到任何服务器。
3. 上传范围：只有你在发布框里手动选中并确认发布的图片会被上传到图片社区，以及（登录后）同时镜像一份到你自己的图片文件夹。应用不会自动扫描相册。
4. 密码：本地只保存邮箱，不保存明文密码；服务端仅保存 PBKDF2-HMAC-SHA256（120000 轮）派生的校验值与随机盐。
5. 内容责任：请勿发布违法、侵权或他人隐私内容，由此造成的后果由发布者承担，作者有权下架违规内容。
6. 协议更新：继续使用该应用即视为接受最新版本的协议。""".trimIndent(),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            },
            confirmButton = {
                Button(onClick = { agreed = true; showTerms = false }) { Text("同意并勾选") }
            },
            dismissButton = {
                TextButton(onClick = { showTerms = false }) { Text("关闭") }
            },
        )
    }

    if (dupOpen) {
        AlertDialog(
            onDismissRequest = { dupOpen = false },
            title = { Text("昵称已被使用") },
            text = { Text("“$dupName”已经有人用了，请换一个。") },
            confirmButton = {
                TextButton(onClick = { dupOpen = false }) { Text("好") }
            },
        )
    }
}
