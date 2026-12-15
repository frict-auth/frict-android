package app.frict.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Bundle
import android.os.CancellationSignal
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

const val LICENSE_URL = "https://www.gnu.org/licenses/gpl-3.0.html"
const val ISSUES_URL = "https://github.com/frict-auth/frict-android/issues"

/** One account on screen. */
private class AccountUi(val account: Account) {
    var challenge by mutableStateOf<Challenge?>(null)
    var status by mutableStateOf<String?>(null)
    var pollError by mutableStateOf<String?>(null)

    /** Set once Keystore lost one of this account's keys: the only way on is removing the account. */
    var keyLost by mutableStateOf<LostKey?>(null)

    /** This account's server answered a request with 426. */
    var updateRequired by mutableStateOf(false)
}

class MainActivity : ComponentActivity() {
    private val link = EnrollLink()
    private var unlockMode by mutableStateOf(UnlockMode.FINGERPRINT_OR_SCREEN_LOCK)
    private val accounts = mutableStateListOf<AccountUi>()

    /** Showing the enrollment form while there are accounts. */
    private var adding by mutableStateOf(false)
    private var status by mutableStateOf<String?>(null)
    private var busy by mutableStateOf(false)
    private var confirmingRemove by mutableStateOf<AccountUi?>(null)

    /** An account the server could not be told to remove, and why, while offering to remove it anyway. */
    private var serverNotTold by mutableStateOf<Pair<AccountUi, String>?>(null)
    private var scanning by mutableStateOf(false)

    /** An enrollment was answered with 426. */
    private var enrollUpdateRequired by mutableStateOf(false)

    /** The account just enrolled, saved with its default label, while the person enrolling names it. */
    private var naming by mutableStateOf<Account?>(null)
    private var labelDraft by mutableStateOf("")

    private var showingAbout by mutableStateOf(false)

    /** The last account was enrolled from an opened link, whose browser sign-up waits for the person. */
    private var backToSignUp by mutableStateOf(false)

    /** An account whose lost key is being explained. */
    private var explainingKeyLoss by mutableStateOf<AccountUi?>(null)

    /** Why sign-in notifications can't be shown, as of the last resume. */
    private var notificationsOff by mutableStateOf<NotificationsOff?>(null)

    // The check is for FragmentActivity, whose versions before fragment 1.3.0 lose results;
    // this is a ComponentActivity, and fragment 1.1.0 is on the classpath only through Firebase.
    @SuppressLint("InvalidFragmentVersionForActivityResult")
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) scanning = true else status = getString(R.string.camera_refused)
    }

    /** The ID of the challenge on screen for each account, for the poll threads. */
    private val shownIds = ConcurrentHashMap<Account, String>()
    private var resumed = false

    private val store get() = PrefsAccountStore(applicationContext)

    private val poller = Poller(networkThreads, { store.load() }, ::approvals, { shownIds[it] }) { account, poll ->
        runOnUiThread { apply(account, poll.update) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) takeLink(intent) else restore(savedInstanceState)
        takeChallenge(intent)
        accountThread.execute {
            val saved = store.load()
            runOnUiThread { loaded(saved) }
        }
        networkThreads.execute { retryRemovals(applicationContext, store.pendingRemovals()) }
        deleteRetiredChannels(applicationContext)
        createLoginChannel(applicationContext)
        enableEdgeToEdge()
        setContent {
            FrictTheme {
                Surface(Modifier.fillMaxSize()) {
                    val scroll = rememberScrollState()
                    val form = accounts.isEmpty() || adding || naming != null
                    Column(
                        Modifier.windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(scroll).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (enrollUpdateRequired || accounts.any { it.updateRequired }) UpdatePrompt()
                        val named = naming
                        when {
                            named != null -> NameForm(named)
                            form -> EnrollForm()
                            else -> AccountList()
                        }
                        Row {
                            TextButton(onClick = { openInBrowser(BuildConfig.PRIVACY_POLICY_URL) }) { Text(stringResource(R.string.privacy_policy)) }
                            TextButton(onClick = { showingAbout = true }) { Text(stringResource(R.string.about)) }
                        }
                        Text(
                            versionLine(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (showingAbout) AboutDialog()
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        notificationsOff = notificationsOff(applicationContext)
        accountThread.execute { checkApprovalKeys() }
        poller.start()
    }

    /** On accountThread, after the accounts load: whether Keystore still holds a usable approval_key for each account. */
    private fun checkApprovalKeys() {
        for (account in store.load()) {
            val lost = try {
                lostApprovalKey(account.keys.approval)
            } catch (e: Exception) {
                Log.w(TAG, "could not check the approval key of ${account.userId}", e)
                null
            }
            lost?.let { runOnUiThread { lose(account, it) } }
        }
    }

    private fun ui(account: Account) = accounts.find { it.account == account }

    private fun lose(account: Account, key: LostKey) {
        val ui = ui(account) ?: return
        ui.keyLost = maxOf(key, ui.keyLost ?: key)
        show(ui, null)
    }

    @Composable
    private fun UpdatePrompt() = Banner(stringResource(R.string.update_required), stringResource(R.string.update_frict), ::openPlayListing)

    private fun openPlayListing() {
        val listing = "https://play.google.com/store/apps/details?id=$packageName".toUri()
        try {
            startActivity(Intent(Intent.ACTION_VIEW, listing))
        } catch (_: ActivityNotFoundException) {
            status = getString(R.string.no_play_store)
        }
    }

    @Composable
    private fun versionLine() = stringResource(R.string.app_version, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)

    @Composable
    private fun AboutDialog() {
        AlertDialog(
            onDismissRequest = { showingAbout = false },
            title = { Text(stringResource(R.string.about_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(versionLine())
                    Text(stringResource(R.string.copyright))
                    Text(stringResource(R.string.about_notice))
                    TextButton(onClick = { leaveAboutFor(LICENSE_URL) }) { Text(stringResource(R.string.license_link)) }
                    TextButton(onClick = { leaveAboutFor(ISSUES_URL) }) { Text(stringResource(R.string.issues_link)) }
                }
            },
            confirmButton = { TextButton(onClick = { showingAbout = false }) { Text(stringResource(R.string.close)) } },
        )
    }

    /** Closes the dialog first, so the no-browser status isn't hidden behind it. */
    private fun leaveAboutFor(url: String) {
        showingAbout = false
        openInBrowser(url)
    }

    private fun openInBrowser(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
        } catch (_: ActivityNotFoundException) {
            status = getString(R.string.no_browser, url)
        }
    }

    override fun onPause() {
        resumed = false
        poller.stop()
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_LINK, link.text)
        outState.putBoolean(STATE_LINK_OPENED, link.opened)
        outState.putBoolean(STATE_ADDING, adding)
        outState.putBoolean(STATE_BACK_TO_SIGN_UP, backToSignUp)
    }

    private fun restore(state: Bundle) {
        val text = state.getString(STATE_LINK).orEmpty()
        if (state.getBoolean(STATE_LINK_OPENED)) link.open(text) else link.enter(text)
        adding = state.getBoolean(STATE_ADDING)
        backToSignUp = state.getBoolean(STATE_BACK_TO_SIGN_UP)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        takeLink(intent)
        takeChallenge(intent)
    }

    private fun takeLink(intent: Intent?) {
        if (intent?.action != Intent.ACTION_VIEW) return
        intent.dataString?.let {
            link.open(it)
            adding = true
        }
    }

    /** A login notification's challenge: shown on the account it names. */
    private fun takeChallenge(intent: Intent?) {
        val id = intent?.getStringExtra(EXTRA_CHALLENGE_ID) ?: return
        val userId = intent.getStringExtra(EXTRA_USER_ID)
        intent.removeExtra(EXTRA_CHALLENGE_ID)
        intent.removeExtra(EXTRA_USER_ID)
        userId ?: return
        requestThreads.execute {
            val owned = pushedChallenge(LoginPush(id, userId), store.load(), ::approvals) ?: return@execute
            runOnUiThread { apply(owned.account, PollUpdate.Show(owned.challenge)) }
        }
    }

    private fun loaded(saved: List<Account>) {
        accounts.clear()
        accounts.addAll(saved.map(::AccountUi))
        if (saved.isNotEmpty()) pushToAccounts()
    }

    /** Pushes are shown as notifications, so ask for them once there is an account to push to. */
    private fun pushToAccounts() {
        startPush(applicationContext)
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)
        }
    }

    @Composable
    private fun EnrollForm() {
        Text(stringResource(if (accounts.isEmpty()) R.string.not_enrolled else R.string.add_account))
        if (scanning) {
            Scanner()
            return
        }
        OutlinedButton(onClick = ::scan, enabled = !busy) { Text(stringResource(R.string.scan_qr_code)) }
        OutlinedTextField(
            value = link.text,
            onValueChange = link::enter,
            label = { Text(stringResource(R.string.activation_link)) },
            modifier = Modifier.fillMaxWidth(),
        )
        Column(Modifier.selectableGroup().fillMaxWidth()) {
            Text(stringResource(R.string.unlock_with_title), style = MaterialTheme.typography.titleMedium)
            UnlockMode.entries.forEach { UnlockChoice(it) }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            if (accounts.isNotEmpty()) OutlinedButton(onClick = ::stopAdding, enabled = !busy) { Text(stringResource(R.string.cancel)) }
            Button(onClick = ::enroll, enabled = !busy && link.text.isNotBlank()) { Text(stringResource(R.string.enroll)) }
        }
        status?.let { Text(it) }
    }

    @Composable
    private fun NameForm(account: Account) {
        Text(stringResource(R.string.name_account_title), style = MaterialTheme.typography.titleLarge)
        Text(stringResource(R.string.name_account_explanation))
        OutlinedTextField(
            value = labelDraft,
            onValueChange = { labelDraft = capLabel(it) },
            label = { Text(stringResource(R.string.account_label)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        Button(onClick = { name(account) }, enabled = !busy) { Text(stringResource(R.string.save)) }
    }

    private fun name(account: Account) {
        busy = true
        val edited = labelDraft
        accountThread.execute {
            val named = nameAccount(account, edited, store)
            runOnUiThread {
                busy = false
                naming = null
                enrolled(named ?: account)
                if (named == null) status = getString(R.string.label_not_saved, account.name)
            }
        }
    }

    private fun stopAdding() {
        adding = false
        link.clear()
        status = null
    }

    @Composable
    private fun Scanner() {
        QrScanner(
            activity = this,
            onLink = {
                scanning = false
                link.enter(it)
                status = getString(R.string.scanned)
            },
            onNotAnActivationLink = { status = getString(R.string.scanned_not_an_activation_link) },
            onCameraError = {
                scanning = false
                status = getString(R.string.camera_unavailable, it)
            },
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        OutlinedButton(onClick = { scanning = false }) { Text(stringResource(R.string.stop_scanning)) }
        status?.let { Text(it) }
    }

    /** The camera permission is asked for here, when the user first wants to scan. */
    private fun scan() {
        status = null
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            scanning = true
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    @Composable
    private fun UnlockChoice(mode: UnlockMode) {
        Row(
            Modifier
                .fillMaxWidth()
                .selectable(selected = unlockMode == mode, enabled = !busy, role = Role.RadioButton) { unlockMode = mode }
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected = unlockMode == mode, onClick = null, enabled = !busy)
            Column(Modifier.padding(start = 16.dp)) {
                Text(stringResource(mode.label))
                Text(stringResource(mode.explanation), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    @Composable
    private fun BackToSignUp() {
        Card(
            Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            ),
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.back_to_signup_message), style = MaterialTheme.typography.bodyLarge)
                Button(onClick = ::finish, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.back_to_signup)) }
            }
        }
    }

    @Composable
    private fun NotificationsOffWarning(off: NotificationsOff) {
        val text = when (off) {
            NotificationsOff.APP -> R.string.notifications_off
            NotificationsOff.CHANNEL -> R.string.login_channel_off
        }
        Banner(stringResource(text), stringResource(R.string.notification_settings), ::openNotificationSettings)
    }

    private fun openNotificationSettings() =
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))

    @Composable
    private fun AccountList() {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium, modifier = Modifier.semantics { heading() })
            if (backToSignUp) BackToSignUp()
            notificationsOff?.let { NotificationsOffWarning(it) }
            val pending = accounts.filter { it.challenge != null && it.keyLost == null }
            for (ui in pending) ChallengeCard(ui, ui.challenge ?: continue)
            if (pending.isEmpty()) {
                Text(stringResource(R.string.no_requests), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(
                stringResource(R.string.accounts),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(top = 8.dp).semantics { heading() },
            )
            OutlinedCard(Modifier.fillMaxWidth()) {
                accounts.forEachIndexed { i, ui ->
                    if (i > 0) HorizontalDivider()
                    key(ui) { AccountRow(ui) }
                }
            }
            Text(stringResource(R.string.accounts_explanation), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            status?.let { Text(it) }
            FilledTonalButton(onClick = { adding = true }, enabled = !busy, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Icon(painterResource(R.drawable.ic_add), null, Modifier.size(18.dp))
                Spacer(Modifier.size(8.dp))
                Text(stringResource(R.string.add_account))
            }
        }
        confirmingRemove?.let { RemoveDialog(it) }
        serverNotTold?.let { (ui, reason) -> RemoveAnywayDialog(ui, reason) }
        explainingKeyLoss?.let { KeyLostDialog(it) }
    }

    /**
     * Label, host and any state, all in the headline slot: ListItem pads its supporting slot to three lines once it is over 30sp.
     * At large font sizes the unlock icons move under the text to leave it the width.
     */
    @Composable
    private fun AccountRow(ui: AccountUi) {
        val account = ui.account
        val lost = ui.keyLost
        val largeFont = LocalDensity.current.fontScale > 1.5f
        ListItem(
            modifier = if (lost != null) Modifier.clickable { explainingKeyLoss = ui } else Modifier,
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            headlineContent = {
                Column {
                    DottedText(account.name)
                    DottedText(account.host, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (lost != null) {
                        Text(stringResource(R.string.key_lost_title), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                    } else {
                        ui.pollError?.let {
                            Text(stringResource(R.string.poll_failed, it), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
                        }
                    }
                    ui.status?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                    if (largeFont && lost == null) UnlockIcons(account.unlockMode)
                }
            },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (lost != null) {
                        Icon(painterResource(R.drawable.ic_warning), null, tint = MaterialTheme.colorScheme.error)
                    } else if (!largeFont) {
                        UnlockIcons(account.unlockMode)
                    }
                    AccountMenu(ui)
                }
            },
        )
    }

    @Composable
    private fun AccountMenu(ui: AccountUi) {
        var open by remember { mutableStateOf(false) }
        Box {
            IconButton(onClick = { open = true }, enabled = !busy) {
                Icon(painterResource(R.drawable.ic_more_vert), stringResource(R.string.more_for, ui.account.name))
            }
            DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.remove_ellipsis)) },
                    onClick = {
                        open = false
                        confirmingRemove = ui
                    },
                )
            }
        }
    }

    @Composable
    private fun KeyLostDialog(ui: AccountUi) {
        val lost = ui.keyLost ?: return
        AlertDialog(
            onDismissRequest = { explainingKeyLoss = null },
            icon = { Icon(painterResource(R.drawable.ic_warning), null) },
            title = { Text(stringResource(R.string.key_lost_title)) },
            text = { Text(stringResource(lost.explanation(ui.account.unlockMode))) },
            confirmButton = {
                TextButton(
                    onClick = {
                        explainingKeyLoss = null
                        confirmingRemove = ui
                    },
                ) { Text(stringResource(R.string.remove_account)) }
            },
            dismissButton = { TextButton(onClick = { explainingKeyLoss = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    @Composable
    private fun RemoveDialog(ui: AccountUi) {
        AlertDialog(
            onDismissRequest = { confirmingRemove = null },
            title = { Text(stringResource(R.string.remove_account_title, ui.account.name)) },
            text = { Text(stringResource(R.string.remove_account_explanation)) },
            confirmButton = { TextButton(onClick = { remove(ui) }) { Text(stringResource(R.string.remove)) } },
            dismissButton = { TextButton(onClick = { confirmingRemove = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    @Composable
    private fun RemoveAnywayDialog(ui: AccountUi, reason: String) {
        AlertDialog(
            onDismissRequest = { serverNotTold = null },
            title = { Text(stringResource(R.string.server_not_told_title)) },
            text = { Text(stringResource(R.string.server_not_told, reason)) },
            confirmButton = { TextButton(onClick = { removeAnyway(ui) }) { Text(stringResource(R.string.remove_anyway)) } },
            dismissButton = { TextButton(onClick = { serverNotTold = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }

    private fun remove(ui: AccountUi) {
        confirmingRemove = null
        busy = true
        status = null
        val account = ui.account
        accountThread.execute {
            val result = removeAccount(account, { approvals(account).remove() }, store, ::deleteKeys) { deleteInstallation(applicationContext) }
            runOnUiThread {
                busy = false
                when (result) {
                    RemoveResult.Removed -> removed(ui)
                    RemoveResult.NotRemovedHere -> ui.status = getString(R.string.not_removed_here)
                    is RemoveResult.ServerNotTold -> serverNotTold = ui to result.reason
                    UpdateRequired -> ui.updateRequired = true
                }
            }
        }
    }

    private fun removeAnyway(ui: AccountUi) {
        serverNotTold = null
        busy = true
        accountThread.execute {
            val removed = removeAnyway(ui.account, store, ::deleteKey) { deleteInstallation(applicationContext) }
            runOnUiThread {
                busy = false
                if (removed) removed(ui) else ui.status = getString(R.string.not_removed)
            }
        }
    }

    private fun removed(ui: AccountUi) {
        accounts.remove(ui)
        shownIds.remove(ui.account)
        link.clear()
        status = getString(R.string.removed, ui.account.name)
    }

    @Composable
    private fun ChallengeCard(ui: AccountUi, c: Challenge) {
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.sign_in_request), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                DottedText(
                    stringResource(R.string.request_account, ui.account.name),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )
                val detail = MaterialTheme.typography.bodyMedium
                val muted = MaterialTheme.colorScheme.onSurfaceVariant
                if (c.ipaddr.isNotEmpty()) Text(stringResource(R.string.request_from, c.ipaddr), style = detail, color = muted)
                c.pushinfo.forEach { (key, value) -> Text(stringResource(R.string.request_field, key, value), style = detail, color = muted) }
                if (c.type.isNotEmpty()) Text(c.type, style = detail, color = muted)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { confirm(ui, c, Answer.APPROVE) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.approve))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirm(ui, c, Answer.DENY) }, enabled = !busy, modifier = Modifier.weight(1f)) {
                        Text(stringResource(R.string.deny))
                    }
                    OutlinedButton(
                        onClick = { confirm(ui, c, Answer.NOT_ME) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(R.string.not_me)) }
                }
            }
        }
    }

    private fun show(ui: AccountUi, c: Challenge?) {
        ui.challenge = c
        if (c == null) shownIds.remove(ui.account) else shownIds[ui.account] = c.id
    }

    private fun apply(account: Account, update: PollUpdate) {
        val ui = ui(account) ?: return
        if (update !is PollUpdate.Failed) ui.pollError = null
        if (update != UpdateRequired && update !is PollUpdate.Failed) ui.updateRequired = false
        when (update) {
            is PollUpdate.Show -> if (ui.challenge == null && ui.keyLost == null) {
                show(ui, update.challenge)
                ui.status = null
            }
            is PollUpdate.Withdrawn -> if (ui.challenge?.id == update.id && !busy) {
                show(ui, null)
                ui.status = getString(R.string.request_withdrawn)
            }
            PollUpdate.NoChange -> Unit
            is PollUpdate.Failed -> ui.pollError = update.message
            is PollUpdate.KeyLost -> lose(account, update.key)
            UpdateRequired -> ui.updateRequired = true
        }
    }

    /** Asks for the account's unlock, bound to its approval_key, then sends [answer] signed with it. */
    private fun confirm(ui: AccountUi, c: Challenge, answer: Answer) {
        val account = ui.account
        val mode = account.unlockMode
        val signature = try {
            approvalSignature(account.keys.approval)
        } catch (e: KeyLostException) {
            lose(account, e.key)
            return
        } catch (e: Exception) {
            ui.status = getString(R.string.approval_key_unavailable, e.message ?: e.javaClass.simpleName)
            return
        }
        busy = true
        ui.status = null
        val title = when (answer) {
            Answer.APPROVE -> R.string.confirm_approve
            Answer.DENY -> R.string.confirm_deny
            Answer.NOT_ME -> R.string.confirm_not_me
        }
        val prompt = BiometricPrompt.Builder(this)
            .setTitle(getString(title))
            .setSubtitle(getString(R.string.request_account, account.name))
            .setAllowedAuthenticators(mode.promptAuthenticators)
        if (mode.promptHasBackButton) prompt.setNegativeButton(getString(R.string.back), mainExecutor) { _, _ -> busy = false }
        prompt.build()
            .authenticate(
                BiometricPrompt.CryptoObject(signature),
                CancellationSignal(),
                mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        val authenticated = result.cryptoObject?.signature
                        if (authenticated == null) {
                            busy = false
                            ui.status = getString(R.string.approval_key_unavailable, "no signature in the prompt's result")
                            return
                        }
                        send(ui, c, answer, authenticated.asSigner())
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        busy = false
                        ui.status = errString.toString()
                    }
                },
            )
    }

    private fun send(ui: AccountUi, c: Challenge, answer: Answer, approvalSigner: Signer) {
        requestThreads.execute {
            val result = approvals(ui.account).answer(c.id, answer, approvalSigner)
            runOnUiThread {
                busy = false
                if (result == UpdateRequired) {
                    ui.updateRequired = true
                    return@runOnUiThread
                }
                if (ui.challenge?.id == c.id) show(ui, null)
                ui.status = describe(result)
            }
        }
    }

    private fun describe(result: AnswerResult): String = when (result) {
        is AnswerResult.Answered -> getString(
            when (result.answer) {
                Answer.APPROVE -> R.string.approved
                Answer.DENY -> R.string.denied
                Answer.NOT_ME -> R.string.reported
            },
        )
        AnswerResult.NotPending -> getString(R.string.not_pending)
        AnswerResult.NotFound -> getString(R.string.not_found)
        UpdateRequired -> getString(R.string.update_required)
        is AnswerResult.Rejected -> getString(R.string.answer_rejected, result.status, result.error)
        is AnswerResult.NetworkError -> getString(R.string.network_error, result.message)
    }

    private fun enroll() {
        val mode = unlockMode
        enrollBlocker(mode, isDeviceSecure(this), hasStrongBiometric(this))?.let {
            status = getString(it)
            return
        }
        busy = true
        status = null
        val target = link.text
        val enroller = Enroller(
            keys = KeystoreKeyMaker(packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)),
            deleteKeys = ::deleteKeys,
            store = store,
            api = { host -> DeviceApi("https://$host") },
            fid = { registeredFid(applicationContext) ?: NO_FID },
            unixSeconds = { System.currentTimeMillis() / 1000 },
        )
        accountThread.execute {
            val result = enroller.enroll(target, mode)
            runOnUiThread {
                busy = false
                if (result != UpdateRequired) enrollUpdateRequired = false
                when (result) {
                    is EnrollResult.Enrolled -> {
                        naming = result.account
                        labelDraft = result.account.name
                    }
                    UpdateRequired -> enrollUpdateRequired = true
                    else -> status = describe(result)
                }
            }
        }
    }

    private fun enrolled(account: Account) {
        adding = false
        backToSignUp = link.opened
        link.clear()
        status = null
        accounts.add(AccountUi(account))
        pushToAccounts()
        if (resumed) poller.start()
    }

    private fun describe(result: EnrollResult): String = when (result) {
        is EnrollResult.Enrolled -> result.account.name
        EnrollResult.AlreadyEnrolled -> getString(R.string.already_enrolled)
        EnrollResult.TooManyAccounts -> resources.getQuantityString(R.plurals.too_many_accounts, MAX_ACCOUNTS, MAX_ACCOUNTS)
        EnrollResult.NotAnActivationLink -> getString(R.string.not_an_activation_link)
        is EnrollResult.KeysUnavailable -> getString(R.string.keys_unavailable, result.message)
        is EnrollResult.Rejected -> getString(result.message(), result.status)
        is EnrollResult.NetworkError -> getString(R.string.network_error, result.message)
        EnrollResult.NotSaved -> getString(R.string.not_saved)
        UpdateRequired -> getString(R.string.update_required)
    }
}

private const val TAG = "Frict"
private const val STATE_LINK = "link"
private const val STATE_LINK_OPENED = "link_opened"
private const val STATE_ADDING = "adding"
private const val STATE_BACK_TO_SIGN_UP = "back_to_sign_up"

/** The server answers 401 to every refusal (code, attestation, signature, clock), so its text names them all. */
fun EnrollResult.Rejected.message(): Int =
    if (status == HttpURLConnection.HTTP_UNAUTHORIZED) R.string.enroll_refused else R.string.enroll_rejected

/** What happened to this key, for an account whose approval_key [mode] unlocks. */
fun LostKey.explanation(mode: UnlockMode): Int = when (this) {
    LostKey.DEVICE_KEY -> R.string.device_key_lost
    LostKey.APPROVAL_KEY -> when (mode) {
        UnlockMode.FINGERPRINT_ONLY -> R.string.approval_key_lost_fingerprint_only
        UnlockMode.FINGERPRINT_OR_SCREEN_LOCK -> R.string.approval_key_lost_fingerprint_or_screen_lock
    }
}

private val UnlockMode.label
    get() = when (this) {
        UnlockMode.FINGERPRINT_OR_SCREEN_LOCK -> R.string.unlock_fingerprint_or_screen_lock
        UnlockMode.FINGERPRINT_ONLY -> R.string.unlock_fingerprint_only
    }

private val UnlockMode.explanation
    get() = when (this) {
        UnlockMode.FINGERPRINT_OR_SCREEN_LOCK -> R.string.unlock_fingerprint_or_screen_lock_explanation
        UnlockMode.FINGERPRINT_ONLY -> R.string.unlock_fingerprint_only_explanation
    }

private fun isDeviceSecure(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java).isDeviceSecure

private fun hasStrongBiometric(context: Context): Boolean =
    context.getSystemService(BiometricManager::class.java)
        .canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS

@Composable
private fun UnlockIcons(mode: UnlockMode) {
    val description = stringResource(
        when (mode) {
            UnlockMode.FINGERPRINT_OR_SCREEN_LOCK -> R.string.approves_with_fingerprint_or_screen_lock
            UnlockMode.FINGERPRINT_ONLY -> R.string.approves_with_fingerprint_only
        },
    )
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    Row(Modifier.clearAndSetSemantics { contentDescription = description }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        Icon(painterResource(R.drawable.ic_fingerprint), null, Modifier.size(20.dp), tint)
        if (mode == UnlockMode.FINGERPRINT_OR_SCREEN_LOCK) Icon(painterResource(R.drawable.ic_lock), null, Modifier.size(20.dp), tint)
    }
}

/** A tonal card with an action, as Material 3 has no banner component. */
@Composable
private fun Banner(text: String, action: String, onAction: () -> Unit) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, end = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(painterResource(R.drawable.ic_warning), null)
            Text(text, style = MaterialTheme.typography.bodyMedium)
        }
        TextButton(onClick = onAction, modifier = Modifier.align(Alignment.End).padding(end = 8.dp)) { Text(action) }
    }
}

/**
 * [text], wrapping only at its dots and spaces, or on one line ellipsized in the middle if a part between them is wider
 * than the line; screen readers and tests get [text] unchanged.
 */
@Composable
private fun DottedText(text: String, modifier: Modifier = Modifier, style: TextStyle = LocalTextStyle.current, color: Color = Color.Unspecified) {
    val measurer = rememberTextMeasurer()
    Layout(
        content = {
            Text(text.replace(".", ".\u200B"), color = color, style = style)
            Text(text, color = color, style = style, maxLines = 1, overflow = TextOverflow.MiddleEllipsis)
        },
        modifier = modifier.clearAndSetSemantics { this.text = AnnotatedString(text) },
    ) { measurables, constraints ->
        val wraps = text.split('.', ' ').all { measurer.measure(it, style, softWrap = false, density = this).size.width <= constraints.maxWidth }
        val shown = measurables[if (wraps) 0 else 1].measure(constraints)
        layout(shown.width, shown.height) { shown.place(0, 0) }
    }
}
