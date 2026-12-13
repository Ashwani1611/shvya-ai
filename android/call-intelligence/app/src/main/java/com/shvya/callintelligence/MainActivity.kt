package com.shvya.callintelligence

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.text.InputType
import android.text.method.HideReturnsTransformationMethod
import android.text.method.PasswordTransformationMethod
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.Switch
import android.app.DatePickerDialog
import android.app.AlertDialog
import android.app.TimePickerDialog
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.work.WorkManager
import org.json.JSONObject
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.net.URLEncoder
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.shvya.callintelligence.calls.CallTrackingService
import com.shvya.callintelligence.calls.TrackingScheduler
import com.shvya.callintelligence.calls.RecordingFolder
import com.shvya.callintelligence.calls.WhatsAppCallListener
import com.shvya.callintelligence.net.ApiClient
import com.shvya.callintelligence.net.AuthStore
import com.shvya.callintelligence.net.ServerTimestamp
import com.shvya.callintelligence.data.AppDatabase
import com.shvya.callintelligence.data.AccountStoragePolicy
import com.shvya.callintelligence.data.PendingAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {
    private val ink = Color.rgb(23, 32, 49)
    private val muted = Color.rgb(100, 112, 131)
    private val blue = Color.rgb(29, 92, 224)
    private val canvas = Color.rgb(245, 247, 251)
    private val line = Color.rgb(229, 234, 242)
    private val blueWash = Color.rgb(234, 241, 255)
    private val green = Color.rgb(26, 128, 91)
    private val red = Color.rgb(192, 66, 61)
    private val regularFont = Typeface.create("sans-serif", Typeface.NORMAL)
    private val mediumFont = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private lateinit var auth: AuthStore
    private var selectedTab = "today"
    private var query = ""
    private var callFilter = "all"
    private var reminderSegment = "today"
    private var leadQuery = ""
    private var pendingSyncCount = 0
    private var leadPrefillName = ""
    private var leadPrefillPhone = ""
    private var pendingOpenCallId = ""
    private var pendingCallAction = ""
    private var pendingOpenLeadId = ""
    private var pendingReminderId = ""
    private var pendingReminderAction = ""
    private var dateFrom = ""
    private var dateTo = ""
    private var pageNumber = 1
    private var renderVersion = 0
    private var leadFormOpen = false
    private var leadDetailId = ""
    private var reauthenticate = false
    private var resumeInitialized = false
    private var permissionState = false
    private var pausedSessionState = false
    private var syncRequested = false
    private val apiPath = "api/v1/call-intelligence/"
    private var recordingCallId = ""
    private var folderSession = ""
    private val recordingFolderPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        val account = auth.accountId()
        if (uri != null && account != null && folderSession == auth.readSession().generation) {
            try {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val saved = RecordingFolder.preferences(this, account).edit()
                    .putString("folder", uri.toString())
                    .putString("status", "Waiting to check recording folder").commit()
                if (saved) {
                    RecordingFolder.schedule(this, account)
                    toast("Recording folder connected")
                } else toast("Could not save recording folder. Please try again.")
            } catch (_: SecurityException) {
                toast("Folder access was not granted. Select the recording folder again.")
            }
        }
    }
    private var recordingSessionGeneration = ""
    private val recordingPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val callId = recordingCallId
        val generation = recordingSessionGeneration
        recordingCallId = ""
        if (uri != null && callId.isNotBlank() && auth.readSession().generation == generation) {
            val session = auth.readSession()
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    try {
                        val audio = contentResolver.openInputStream(uri)?.use { input ->
                            val output = java.io.ByteArrayOutputStream()
                            val buffer = ByteArray(8192)
                            while (true) {
                                val count = input.read(buffer)
                                if (count < 0) break
                                if (output.size() + count > 16 * 1024 * 1024) {
                                    throw java.io.IOException("Recording exceeds 16 MB")
                                }
                                output.write(buffer, 0, count)
                            }
                            output.toByteArray()
                        } ?: throw java.io.IOException("Cannot read recording")
                        if (auth.readSession().generation != generation) return@withContext null
                        ApiClient(this@MainActivity, session).authorizedPost(
                            apiPath + "calls/" + callId + "/media/",
                            JSONObject().put("audio_base64", android.util.Base64.encodeToString(audio, android.util.Base64.NO_WRAP)),
                        )
                    } catch (exc: kotlinx.coroutines.CancellationException) {
                        throw exc
                    } catch (_: Exception) {
                        null
                    }
                }
                if (auth.readSession().generation == generation && !isFinishing) {
                    toast(if (result?.successful == true) "Recording uploaded" else
                        "Upload failed. Check the connection and select an audio recording under 16 MB to retry.")
                }
            }
        }
    }

    private fun showWhatsAppNotificationAccess() {
        val component = android.content.ComponentName(this, WhatsAppCallListener::class.java)
        val openAccess = {
            val detail = if (Build.VERSION.SDK_INT >= 30) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                    .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component.flattenToString())
            } else Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            if (runCatching { startActivity(detail) }.isFailure &&
                runCatching { startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }.isFailure) {
                toast("Open Android Settings and search for Notification access, then select Shvya Call Intelligence.")
            }
        }
        if (Build.VERSION.SDK_INT >= 33 && !WhatsAppCallListener.hasAccess(this)) {
            AlertDialog.Builder(this)
                .setTitle("Allow WhatsApp call logging")
                .setMessage("In Notification access, select this Shvya Call Intelligence app and enable access. " +
                    "If Android shows Restricted setting or blocks the switch for this downloaded APK, " +
                    "open App info → ⋮ → Allow restricted settings, if available, then return here. " +
                    "Android requires you to approve access yourself.")
                .setPositiveButton("Notification access") { _, _ -> openAccess() }
                .setNeutralButton("App info") { _, _ ->
                    runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:$packageName"))) }
                        .onFailure { toast("Open Android Settings → Apps → Shvya Call Intelligence.") }
                }
                .setNegativeButton("Cancel", null).show()
        } else openAccess()
    }

    private fun showWirelessConnectionDialog(host: String) {
        val port = field("Connection port from Wireless debugging")
            .apply { inputType = InputType.TYPE_CLASS_NUMBER }
        val form = dialogContent()
        form.addView(body("Pairing succeeded. Open the main Wireless debugging screen and enter the port " +
            "from IP address & port. This is different from the pairing-code port. No new pairing code is needed."))
        form.addView(port)
        val dialog = AlertDialog.Builder(this).setTitle("Connect paired phone")
            .setView(form).setNegativeButton("Later", null).setPositiveButton("Connect", null).create()
        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                val number = port.text.toString().toIntOrNull()
                if (number == null || number !in 1..65535) {
                    port.error = "Enter a port from 1 to 65535"
                    return@setOnClickListener
                }
                button.isEnabled = false
                lifecycleScope.launch {
                    try {
                        if (com.shvya.callintelligence.calls.WirelessPairing
                                .connectPairedPhone(this@MainActivity, host, number)) {
                            toast("Phone paired and connection verified")
                            dialog.dismiss()
                        } else port.error = "Could not connect. Check the current connection port."
                    } catch (exc: kotlinx.coroutines.CancellationException) { throw exc }
                    catch (exc: Exception) { port.error = exc.message ?: "Could not connect" }
                    finally { button.isEnabled = true }
                }
            }
        }
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        if (::auth.isInitialized && auth.hasSession()) {
            WhatsAppCallListener.recover(this)
            refreshLocalSyncHealth()
            // Returning from the dialer or a permission dialog must not discard a
            // note, lead form, keyboard focus, or the current scroll position.
            val permissions = essentialPermissionsGranted()
            val paused = !auth.canTrack()
            if (resumeInitialized && !leadFormOpen && !reauthenticate &&
                (permissions != permissionState || paused != pausedSessionState)) render()
            permissionState = permissions
            pausedSessionState = paused
            resumeInitialized = true
        }
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            render()
            if (essentialPermissionsGranted() && auth.canTrack()) {
                TrackingScheduler.activate(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = AuthStore(this)
        leadFormOpen = savedInstanceState?.getBoolean("lead_form_open") ?: false
        selectedTab = savedInstanceState?.getString("selected_tab") ?: "today"
        query = savedInstanceState?.getString("call_query").orEmpty()
        leadQuery = savedInstanceState?.getString("lead_query").orEmpty()
        callFilter = savedInstanceState?.getString("call_filter") ?: "all"
        reminderSegment = savedInstanceState?.getString("reminder_segment") ?: "today"
        leadDetailId = savedInstanceState?.getString("lead_detail_id").orEmpty()
        dateFrom = savedInstanceState?.getString("date_from").orEmpty()
        dateTo = savedInstanceState?.getString("date_to").orEmpty()
        pageNumber = savedInstanceState?.getInt("page_number") ?: 1
        permissionState = essentialPermissionsGranted()
        pausedSessionState = !auth.canTrack()
        handleLaunchIntent(intent)
        render()
        openPendingCallAfterRender()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleLaunchIntent(intent)
        render()
        openPendingCallAfterRender()
    }

    private fun handleLaunchIntent(intent: Intent?) {
        pendingOpenCallId = intent?.getStringExtra("open_call_id").orEmpty()
        pendingCallAction = intent?.getStringExtra("call_action").orEmpty()
        pendingOpenLeadId = intent?.getStringExtra("open_lead_id").orEmpty()
        pendingReminderId = intent?.getStringExtra("reminder_id").orEmpty()
        pendingReminderAction = intent?.getStringExtra("reminder_action").orEmpty()
        if (intent?.getBooleanExtra("post_call_review", false) == true) {
            selectedTab = "calls"
        }
        if (intent?.getBooleanExtra("open_followups", false) == true) {
            selectedTab = "followups"
            reminderSegment = "today"
        }
    }

    private fun openPendingCallAfterRender() {
        val callId = pendingOpenCallId
        val callAction = pendingCallAction
        if (callId.isNotBlank() && auth.hasSession()) {
            pendingOpenCallId = ""
            pendingCallAction = ""
            window.decorView.post {
                when (callAction) {
                    "note" -> openCallNoteAction(callId)
                    "remind_tomorrow" -> scheduleCallFollowUp(callId, tomorrowAtTen())
                    else -> showCallDetail(callId)
                }
            }
        }
        val leadId = pendingOpenLeadId
        if (leadId.isNotBlank() && auth.hasSession()) {
            pendingOpenLeadId = ""
            window.decorView.post { showLeadDetail(leadId) }
        }
        val reminderId = pendingReminderId
        val reminderAction = pendingReminderAction
        if (reminderId.isNotBlank() && reminderAction.isNotBlank() && auth.hasSession()) {
            pendingReminderId = ""
            pendingReminderAction = ""
            window.decorView.post { performReminderAction(reminderId, reminderAction) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("lead_form_open", leadFormOpen)
        outState.putString("selected_tab", selectedTab)
        outState.putString("call_query", query)
        outState.putString("lead_query", leadQuery)
        outState.putString("call_filter", callFilter)
        outState.putString("reminder_segment", reminderSegment)
        outState.putString("lead_detail_id", leadDetailId)
        outState.putString("date_from", dateFrom)
        outState.putString("date_to", dateTo)
        outState.putInt("page_number", pageNumber)
        super.onSaveInstanceState(outState)
    }

    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        when {
            reauthenticate && auth.hasSession() -> {
                reauthenticate = false
                render()
            }
            leadFormOpen -> {
                leadFormOpen = false
                render()
            }
            leadDetailId.isNotBlank() -> {
                leadDetailId = ""
                render()
            }
            else -> super.onBackPressed()
        }
    }

    private fun render() {
        when {
            !auth.hasSession() || reauthenticate -> showLogin()
            leadFormOpen -> showLeadForm()
            leadDetailId.isNotBlank() -> showLeadDetailPage(leadDetailId)
            else -> showDashboard()
        }
    }

    private fun showLogin() {
        ++renderVersion
        val root = page().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(28))
        }
        root.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_shvya)
            contentDescription = "SHVYA"
            layoutParams = LinearLayout.LayoutParams(dp(62), dp(62)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
        })
        root.addView(space(16))
        root.addView(title("Sign in to SHVYA").apply {
            gravity = Gravity.CENTER
            textSize = 30f
            setPadding(0, 0, 0, 0)
        })
        root.addView(body("Use your SHVYA work account.").apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setPadding(0, dp(7), 0, 0)
        })
        root.addView(space(24))

        val card = card().apply {
            setPadding(dp(22), dp(22), dp(22), dp(22))
            val screenWidth = resources.displayMetrics.widthPixels
            layoutParams = LinearLayout.LayoutParams(
                minOf(screenWidth - dp(48), dp(420)),
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { gravity = Gravity.CENTER_HORIZONTAL }
        }
        val (emailShell, email) = loginTextField(
            hintText = "name@company.com",
            inputTypeValue = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
            autofillHint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) View.AUTOFILL_HINT_EMAIL_ADDRESS else null,
        )
        email.setText(auth.email)
        val (passwordShell, password) = passwordField()
        val message = body("").apply {
            setPadding(0, dp(12), 0, 0)
            gravity = Gravity.CENTER
        }
        val login = primaryButton("Continue").apply { minimumHeight = dp(54) }
        if (!AppDatabase.accountStorageReady) {
            login.isEnabled = false
            root.addView(connectionNotice())
            root.addView(space(16))
        }

        login.setOnClickListener {
            val emailValue = email.text.toString().trim()
            val passwordValue = password.text.toString()
            if (emailValue.isBlank() || passwordValue.isBlank()) {
                message.text = "Enter your email and password."
                message.setTextColor(Color.rgb(196, 58, 54))
                return@setOnClickListener
            }
            login.isEnabled = false
            login.alpha = .72f
            login.text = "Signing in…"
            message.text = ""
            lifecycleScope.launch {
                val result = withContext(Dispatchers.IO) {
                    runCatching { ApiClient(this@MainActivity).login(emailValue, passwordValue) }
                        .getOrElse {
                            com.shvya.callintelligence.net.LoginResult(
                                false,
                                "Could not reach SHVYA. Check your internet connection and try again."
                            )
                        }
                }
                if (result.successful) {
                    reauthenticate = false
                    render()
                } else {
                    login.isEnabled = true
                    login.alpha = 1f
                    login.text = "Continue"
                    message.text = result.message
                    message.setTextColor(Color.rgb(196, 58, 54))
                }
            }
        }

        card.addView(fieldLabel("Work email"))
        card.addView(space(8))
        card.addView(emailShell, LinearLayout.LayoutParams(-1, dp(56)))
        card.addView(space(16))
        card.addView(fieldLabel("Password"))
        card.addView(space(8))
        card.addView(passwordShell, LinearLayout.LayoutParams(-1, dp(56)))
        card.addView(space(20))
        card.addView(login, LinearLayout.LayoutParams(-1, dp(54)))
        card.addView(message)
        root.addView(card)
        if (auth.hasSession()) {
            root.addView(space(8))
            root.addView(quietButton("Back to workspace").apply {
                setOnClickListener { reauthenticate = false; render() }
            })
        }
        setPage(root)
    }

    private fun showDashboard() {
        offerWhatsAppAccess()
        val version = ++renderVersion
        val root = page()
        if (!auth.canTrack()) {
            root.addView(connectionNotice())
            root.addView(space(18))
        }
        if (!essentialPermissionsGranted()) {
            root.addView(card().apply {
                val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
                row.addView(iconBadge(R.drawable.ic_phone_outline, blue, blueWash))
                row.addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(sectionTitle("Connect your call activity"))
                    addView(body("Allow phone access to capture and sync your calls."))
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12) })
                addView(row)
                addView(space(14))
                addView(secondaryButton("Allow call access").apply {
                    setOnClickListener { permissionLauncher.launch(requiredPermissions()) }
                })
            })
            root.addView(space(20))
        }
        when (selectedTab) {
            "today" -> showToday(root, version)
            "followups" -> showReminders(root, version)
            "leads" -> showLeads(root, version)
            else -> showCalls(root, version)
        }
        setDashboardPage(root)
        if (essentialPermissionsGranted() && auth.canTrack()) {
            TrackingScheduler.ensureBaseline(this)
            TrackingScheduler.scheduleRecurring(this)
        }
    }

    private fun offerWhatsAppAccess() {
        val account = auth.accountId() ?: return
        val prefs = mobilePreferences()
        if (!auth.canTrack() || prefs.getBoolean("notification_access_offered", false) ||
            !WhatsAppCallListener.enabled(this, account) ||
            WhatsAppCallListener.status(this) != "permission_required") return
        prefs.edit().putBoolean("notification_access_offered", true).apply()
        AlertDialog.Builder(this)
            .setTitle("Enable WhatsApp call logging?")
            .setMessage("Allow Shvya notification access in Android Settings to log identifiable missed calls from WhatsApp and WhatsApp Business.")
            .setNegativeButton("Later", null)
            .setPositiveButton("Open settings") { _, _ ->
                showWhatsAppNotificationAccess()
            }.show()
    }

    private fun connectionNotice(): LinearLayout = card().apply {
        background = roundedStroke(Color.rgb(255, 249, 235), 20f, Color.rgb(241, 224, 185))
        if (!AppDatabase.accountStorageReady) {
            addView(sectionTitle("Device storage needs attention"))
            addView(body("SHVYA couldn't prepare storage on this phone. Free some space, then fully close and reopen the app. Call capture and offline saving are paused.").apply {
                setTextColor(Color.rgb(118, 83, 24))
            })
            addView(space(12))
            addView(secondaryButton("Open storage settings").apply {
                setOnClickListener {
                    runCatching { startActivity(Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS)) }
                        .onFailure { toast("Open your phone's Settings, then Storage. Free some space and restart SHVYA.") }
                }
            })
            return@apply
        }
        addView(sectionTitle(if (auth.deviceBlocked) "Device connection paused" else "Reconnect your account"))
        addView(body(auth.sessionMessage.ifBlank { "Sign in again to reconnect to SHVYA." }).apply {
            setTextColor(Color.rgb(118, 83, 24))
        })
        addView(space(12))
        addView(secondaryButton(if (auth.sessionRequiresSignIn) "Sign in again" else "Check connection").apply {
            setOnClickListener {
                if (auth.sessionRequiresSignIn) { reauthenticate = true; render() }
                else {
                    isEnabled = false
                    text = "Checking…"
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { ApiClient(this@MainActivity).registerDevice() }.getOrNull()
                        }
                        if (result?.successful == true) toast("Device connection restored")
                        else toast(auth.sessionMessage.ifBlank { "Could not reconnect. Please try again." })
                        render()
                    }
                }
            }
        })
    }

    private fun requestSync(button: View? = null) {
        if (!auth.canTrack()) { render(); return }
        if (syncRequested) { toast("Sync is already requested"); return }
        syncRequested = true
        button?.isEnabled = false
        TrackingScheduler.enqueueReconcile(this)
        TrackingScheduler.enqueueSync(this)
        com.shvya.callintelligence.calls.RecorderEvents.collect(this, true)
        toast("Sync requested. Your activity will update when it reaches SHVYA.")
        refreshLocalSyncHealth()
        window.decorView.postDelayed({ syncRequested = false; button?.isEnabled = true }, 2500)
    }

    private fun showToday(root: LinearLayout, version: Int) {
        root.addView(kicker(SimpleDateFormat("EEEE, d MMMM", Locale.getDefault()).format(Date()).uppercase(Locale.getDefault())))
        root.addView(title("Today").apply { textSize = 34f })
        root.addView(body("Every conversation. One clear next step."))
        root.addView(space(20))
        if (pendingSyncCount > 0) {
            root.addView(syncHealthCard())
            root.addView(space(16))
        }

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)
        loadInto(content, version, { ApiClient(this).authorizedGet(apiPath + "today/?mine=1" + callStatsQuery()) }) { data ->
            val stats = data.getJSONObject("stats")
            val summary = card()
            summary.addView(sectionTitle(
                if (stats.optInt("overdue") > 0 || stats.optInt("missed_needing_action") > 0) {
                    "Needs your attention"
                } else {
                    "You're on track"
                }
            ))
            summary.addView(body(
                if (stats.optInt("overdue") > 0 || stats.optInt("missed_needing_action") > 0) {
                    "Clear the important items first, then continue with today's calls."
                } else {
                    "No urgent call or follow-up issues are waiting right now."
                }
            ))
            summary.addView(space(18))
            summary.addView(metricRow(listOf(
                "Calls" to stats.optInt("total"),
                "Missed" to stats.optInt("missed_needing_action"),
                "Due" to stats.optInt("followups_due"),
                "Overdue" to stats.optInt("overdue"),
            )))
            content.addView(summary)
            content.addView(space(16))

            val actions = LinearLayout(this@MainActivity)
            actions.addView(secondaryButton("Missed calls").apply {
                setOnClickListener {
                    selectedTab = "calls"
                    callFilter = "missed"
                    pageNumber = 1
                    render()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            actions.addView(primaryButton("Follow-ups").apply {
                setOnClickListener {
                    selectedTab = "followups"
                    reminderSegment = "today"
                    pageNumber = 1
                    render()
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(actions)
            content.addView(space(26))

            content.addView(sectionHeader("Recent calls", "See all").apply {
                setOnClickListener { selectedTab = "calls"; callFilter = "all"; render() }
            })
            content.addView(space(12))
            val calls = data.optJSONArray("recent_calls") ?: org.json.JSONArray()
            if (calls.length() == 0) {
                content.addView(emptyCard("No calls today", "Your calls will appear here as they are captured."))
            } else {
                for (i in 0 until calls.length()) {
                    content.addView(compactCallCard(calls.getJSONObject(i)))
                    content.addView(space(10))
                }
            }

            content.addView(space(18))
            content.addView(sectionHeader("Next follow-ups", "Open").apply {
                setOnClickListener { selectedTab = "followups"; render() }
            })
            content.addView(space(12))
            val reminders = data.optJSONArray("reminders") ?: org.json.JSONArray()
            if (reminders.length() == 0) {
                content.addView(emptyCard("Nothing due", "You are clear for now. New follow-ups will appear here."))
            } else {
                for (i in 0 until reminders.length()) {
                    content.addView(compactReminderCard(reminders.getJSONObject(i)))
                    content.addView(space(10))
                }
            }
            loadTeamPerformance(content, version)
        }
    }

    private fun showLeads(root: LinearLayout, version: Int) {
        root.addView(kicker("CRM"))
        root.addView(title("Leads").apply { textSize = 34f })
        root.addView(body("Your relationships, ready for the next conversation."))
        root.addView(space(22))

        val search = field("Search name, phone or email").apply {
            setText(leadQuery)
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search_outline, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            setOnEditorActionListener { _, _, _ ->
                leadQuery = text.toString().trim()
                rememberLeadSearch(leadQuery)
                pageNumber = 1
                render()
                true
            }
        }
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        row.addView(search, LinearLayout.LayoutParams(0, dp(54), 1f))
        row.addView(iconAction(R.drawable.ic_plus_outline, "Add lead").apply {
            setOnClickListener { addLead() }
        }, LinearLayout.LayoutParams(dp(54), dp(54)).apply { leftMargin = dp(10) })
        root.addView(row)

        val recent = recentLeadSearches()
        if (leadQuery.isBlank() && recent.isNotEmpty()) {
            root.addView(space(10))
            val recentRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
            recent.take(3).forEach { value ->
                recentRow.addView(quietButton(value).apply {
                    setOnClickListener { leadQuery = value; render() }
                }, LinearLayout.LayoutParams(0, -2, 1f))
            }
            root.addView(recentRow)
        }
        if (leadQuery.isNotBlank()) {
            root.addView(quietButton("Clear search").apply {
                setOnClickListener { leadQuery = ""; render() }
            })
        }
        root.addView(space(18))

        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)
        val path = apiPath + "leads/list/?q=" + URLEncoder.encode(leadQuery, "UTF-8")
        loadInto(content, version, { ApiClient(this).authorizedGet(path) }) { data ->
            val rows = data.optJSONArray("results") ?: org.json.JSONArray()
            if (rows.length() == 0) {
                content.addView(emptyCard("No leads found", "Try another search or create a new CRM lead."))
                return@loadInto
            }
            val leads = mutableListOf<JSONObject>()
            for (i in 0 until rows.length()) leads.add(rows.getJSONObject(i))
            val favorites = favoriteLeadIds()
            leads.sortWith(compareByDescending<JSONObject> { favorites.contains(it.optString("id")) }
                .thenBy { it.optString("name").lowercase(Locale.getDefault()) })
            leads.forEach { lead ->
                val leadRow = leadCard(lead, favorites.contains(lead.optString("id")))
                leadRow.setOnClickListener { showLeadDetail(lead.optString("id")) }
                content.addView(leadRow)
                content.addView(space(10))
            }
        }
    }

    private fun compactCallCard(call: JSONObject): LinearLayout = card().apply {
        setPadding(dp(16), dp(16), dp(12), dp(14))
        val lead = call.optJSONObject("lead")
        val name = call.optString("contact_name").ifBlank { lead?.optString("name").orEmpty() }
            .ifBlank { call.optString("phone_number").ifBlank { "Unknown caller" } }
        val missed = call.optString("status") == "missed"
        val phone = call.optString("phone_number")
        val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(contactAvatar(name, missed))
        top.addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle(name).apply {
                setPadding(0, 0, 0, 0)
                setTextColor(if (missed) red else ink)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(body(callStatus(call)).apply {
                textSize = 12f
                setTextColor(if (missed) red else muted)
                setPadding(0, dp(5), 0, 0)
            })
            addView(body(formatDate(call.optString("ended_at"))).apply {
                textSize = 12f
                setPadding(0, dp(4), 0, 0)
            })
            val syncLabel = if (lead == null) "Synced · Not a lead" else "Synced"
            val recordingLabel = if (call.optString("recording_url").isNotBlank() &&
                call.optString("status") == "answered") " · Recording uploaded" else ""
            addView(body(syncLabel + recordingLabel).apply { textSize = 12f })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12); rightMargin = dp(4) })
        top.addView(iconAction(R.drawable.ic_phone_outline, "Call $name").apply {
            background = RippleDrawable(ColorStateList.valueOf(Color.rgb(215, 227, 252)), rounded(blueWash, 24f), null)
            isEnabled = phone.isNotBlank()
            setOnClickListener { dial(phone) }
        })
        addView(top)
        val stage = lead?.optString("stage").orEmpty()
        if (stage.isNotBlank()) {
            addView(space(12))
            addView(statusChip(stage, blue, blueWash))
        }
        val notesText = call.optString("notes").trim()
        if (notesText.isNotBlank()) {
            addView(space(10))
            addView(body(notesText).apply {
                setPadding(0, 0, 0, 0)
                textSize = 13f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        contentDescription = "$name. ${callStatus(call)}. ${formatDate(call.optString("ended_at"))}. Open call details"
        setOnClickListener { showCallDetail(call.optString("id")) }
    }

    private fun callStatus(call: JSONObject): String {
        val direction = call.optString("direction")
        val status = call.optString("status").replace('_', ' ')
        val arrow = when (direction) { "outgoing" -> "↗"; "incoming" -> "↙"; else -> "•" }
        val duration = call.optString("talk_duration").takeIf { it.isNotBlank() && it != "0s" }.orEmpty()
        return listOf("$arrow ${direction.replaceFirstChar { it.uppercase() }}", status.replaceFirstChar { it.uppercase() }, duration)
            .filter { it.isNotBlank() }.joinToString(" · ")
    }

    private fun contactAvatar(name: String, missed: Boolean = false, size: Int = 48): TextView = TextView(this).apply {
        val words = name.trim().split(Regex("\\s+")).filter { it.any(Char::isLetter) }
        text = if (words.isEmpty()) "#" else words.take(2).joinToString("") { it.take(1).uppercase(Locale.getDefault()) }
        textSize = if (size > 60) 26f else 16f
        typeface = mediumFont
        includeFontPadding = false
        gravity = Gravity.CENTER
        val index = (name.hashCode().toLong().let { if (it < 0) -it else it } % 3).toInt()
        val fills = listOf(blueWash, Color.rgb(234, 241, 239), Color.rgb(240, 235, 250))
        val colors = listOf(blue, green, Color.rgb(115, 82, 172))
        setTextColor(if (missed) red else colors[index])
        background = rounded(if (missed) Color.rgb(253, 235, 234) else fills[index], (size / 2).toFloat())
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(dp(size), dp(size))
    }

    private fun statusChip(label: String, color: Int, fill: Int): TextView = body(label).apply {
        textSize = 12f
        typeface = mediumFont
        setTextColor(color)
        setPadding(dp(10), dp(6), dp(10), dp(6))
        background = rounded(fill, 9f)
        layoutParams = LinearLayout.LayoutParams(-2, -2)
    }

    private fun compactReminderCard(item: JSONObject): LinearLayout = card().apply {
        val overdue = item.optBoolean("overdue")
        val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconBadge(
            R.drawable.ic_bell_outline,
            if (overdue) Color.rgb(204, 79, 65) else blue,
            if (overdue) Color.rgb(255, 238, 235) else Color.rgb(236, 244, 255),
        ))
        top.addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle(item.optString("lead_name")).apply { setPadding(0, 0, 0, 0) })
            addView(body(
                (if (overdue) "Overdue · " else "") + formatDate(item.optString("due_at"))
            ).apply {
                setTextColor(if (overdue) Color.rgb(204, 79, 65) else Color.rgb(35, 139, 100))
                setPadding(0, dp(3), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(13) })
        addView(top)
        addView(space(12))
        addView(body(item.optString("title")).apply { setTextColor(ink); setPadding(0, 0, 0, 0) })
        val leadId = item.optString("lead_id")
        if (leadId.isNotBlank()) setOnClickListener { showLeadDetail(leadId) }
    }

    private fun leadCard(lead: JSONObject, favorite: Boolean): LinearLayout = card().apply {
        setPadding(dp(16), dp(16), dp(16), dp(16))
        val name = lead.optString("name").ifBlank { "Unnamed lead" }
        val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(contactAvatar(name))
        top.addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle(name).apply {
                setPadding(0, 0, 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            addView(body(lead.optString("phone").ifBlank { lead.optString("email") }).apply {
                textSize = 13f
                setPadding(0, dp(5), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(12); rightMargin = dp(8) })
        if (favorite) top.addView(TextView(this@MainActivity).apply {
            text = "★"
            textSize = 26f
            setTextColor(Color.rgb(202, 137, 18))
            contentDescription = "Priority lead"
        })
        top.addView(ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.ic_chevron_right)
            imageTintList = ColorStateList.valueOf(muted)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(20), dp(20)))
        addView(top)
        addView(space(12))
        val pipeline = lead.optString("pipeline")
        val stage = lead.optString("stage")
        addView(body(listOf(pipeline, stage).filter { it.isNotBlank() }.joinToString("  ›  ")).apply {
            textSize = 12f
            setPadding(0, 0, 0, 0)
        })
        val reminder = lead.optJSONObject("reminder")
        if (reminder != null) {
            addView(space(10))
            val overdue = reminder.optBoolean("overdue")
            addView(statusChip(
                (if (overdue) "Overdue · " else "Follow-up · ") + formatDate(reminder.optString("due_at")),
                if (overdue) red else green,
                if (overdue) Color.rgb(253, 237, 235) else Color.rgb(232, 245, 237),
            ))
        }
    }

    private fun syncHealthCard(): LinearLayout = card().apply {
        val pending = pendingSyncCount
        addView(sectionTitle(
            if (pending == 0) "Sync healthy"
            else pending.toString() + " item" + (if (pending == 1) "" else "s") + " waiting to sync"
        ))
        addView(body(
            if (pending == 0) "Calls are synced with SHVYA CRM."
            else "Activity saved on this device is waiting to sync. SHVYA will retry when your connection is available."
        ))
        addView(space(12))
        addView(secondaryButton("Sync now").apply {
            setOnClickListener {
                requestSync(this)
            }
        })
    }

    private fun refreshLocalSyncHealth() {
        if (!::auth.isInitialized || !auth.hasSession()) return
        val session = auth.readSession()
        val accountId = auth.accountId(session) ?: return
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                runCatching { AppDatabase.get(this@MainActivity, accountId).callDao().pendingCount() }.getOrDefault(0)
            }
            if (auth.readSession().generation != session.generation) return@launch
            pendingSyncCount = count
        }
    }

    private fun loadTeamPerformance(content: LinearLayout, version: Int) {
        lifecycleScope.launch {
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
            val personalResponse = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient(this@MainActivity).authorizedGet(
                        apiPath + "analytics/?mine=1&date_from=" + today + "&date_to=" + today + callStatsQuery()
                    )
                }.getOrNull()
            }
            if (version != renderVersion || personalResponse?.successful != true) return@launch
            val personal = runCatching { JSONObject(personalResponse.body) }.getOrNull() ?: return@launch
            val stats = personal.optJSONObject("stats")
            if (stats != null) {
                content.addView(space(24))
                val performance = card()
                performance.addView(sectionTitle("Performance today").apply { textSize = 20f })
                performance.addView(body("Your daily calling rhythm and sales follow-through."))
                performance.addView(space(16))
                performance.addView(metricRow(listOf(
                    "Calls" to stats.optInt("total"),
                    "Answered" to stats.optInt("answered"),
                    "Follow-ups" to stats.optInt("followups"),
                    "Overdue" to stats.optInt("overdue"),
                )))
                performance.addView(space(14))
                performance.addView(body(
                    "Answer rate " + stats.optDouble("answer_rate").toInt() + "% · Talk time " +
                        formatDurationSeconds(stats.optInt("total_talk")) + " · Conversion " +
                        stats.optDouble("conversion_rate").toInt() + "%"
                ).apply { setPadding(0, 0, 0, 0) })
                content.addView(performance)
            }

            val teamResponse = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient(this@MainActivity).authorizedGet(
                        apiPath + "analytics/?date_from=" + today + "&date_to=" + today + callStatsQuery()
                    )
                }.getOrNull()
            }
            if (version != renderVersion || teamResponse?.successful != true) return@launch
            val teamData = runCatching { JSONObject(teamResponse.body) }.getOrNull() ?: return@launch
            val agents = teamData.optJSONArray("agents") ?: return@launch
            if (agents.length() <= 1) return@launch
            content.addView(space(24))
            content.addView(sectionTitle("Team today").apply { textSize = 20f })
            content.addView(body("Calls and follow-up activity across your team."))
            content.addView(space(10))
            for (i in 0 until minOf(agents.length(), 8)) {
                val agent = agents.getJSONObject(i)
                val row = card()
                row.addView(sectionTitle(agent.optString("user__name").ifBlank { agent.optString("user__email") }).apply {
                    setPadding(0, 0, 0, 0)
                })
                row.addView(body(
                    agent.optInt("calls").toString() + " calls · " +
                        agent.optDouble("answer_rate").toInt() + "% answered · " +
                        agent.optInt("followups") + " due"
                ))
                content.addView(row)
                content.addView(space(8))
            }
        }
    }

    private fun showCalls(root: LinearLayout, version: Int) {
        root.addView(kicker("CALL ACTIVITY"))
        root.addView(title("Calls").apply { textSize = 34f })
        root.addView(body("Your conversations, connected to your CRM."))
        root.addView(space(22))

        val search = field("Search leads or numbers").apply {
            setText(query)
            isSingleLine = true
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_search_outline, 0, 0, 0)
            compoundDrawablePadding = dp(10)
            setOnEditorActionListener { _, _, _ ->
                query = text.toString().trim(); pageNumber = 1; render(); true
            }
        }
        val searchRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        searchRow.addView(search, LinearLayout.LayoutParams(0, dp(54), 1f))
        searchRow.addView(iconAction(R.drawable.ic_plus_outline, "Add lead").apply {
            setOnClickListener { addLead() }
        }, LinearLayout.LayoutParams(dp(54), dp(54)).apply { leftMargin = dp(10) })
        root.addView(searchRow)
        root.addView(space(12))
        val filterRow = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        filterRow.addView(secondaryButton(callFilterLabel() + "  ⌄").apply {
            setOnClickListener { showCallFilterPicker() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
        filterRow.addView(secondaryButton(callDateLabel() + "  ⌄").apply {
            setOnClickListener { showCallDatePicker() }
        }, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(filterRow)
        if (query.isNotBlank() || callFilter != "all" || dateFrom.isNotBlank()) {
            root.addView(space(4))
            root.addView(quietButton("Reset search & filters").apply {
                setOnClickListener {
                    query = ""
                    callFilter = "all"
                    dateFrom = ""
                    dateTo = ""
                    pageNumber = 1
                    render()
                }
            })
        }
        root.addView(space(20))

        val localCalls = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(localCalls)
        showUnsyncedCalls(localCalls, version)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)
        var path = apiPath + "calls/?mine=1&page=" + pageNumber + "&q=" + URLEncoder.encode(query, "UTF-8") +
            "&date_from=" + dateFrom + "&date_to=" + dateTo + callStatsQuery()
        path += when (callFilter) {
            "answered" -> "&status=answered"
            "missed" -> "&status=missed"
            "followup" -> "&needs_follow_up=1"
            "incoming" -> "&direction=incoming"
            "outgoing" -> "&direction=outgoing"
            "linked" -> "&linked=1"
            "unknown" -> "&unlinked=1"
            else -> ""
        }
        loadInto(content, version, { ApiClient(this).authorizedGet(path) }) { data ->
            val stats = data.getJSONObject("stats")
            val summary = card()
            summary.addView(sectionTitle("Call activity"))
            summary.addView(space(16))
            summary.addView(metricRow(listOf(
                "Total" to stats.optInt("total"), "Incoming" to stats.optInt("incoming"),
                "Missed" to stats.optInt("missed"), "Outgoing" to stats.optInt("outgoing"),
            )))
            summary.addView(space(18))
            summary.addView(divider())
            summary.addView(space(14))
            val outcomes = LinearLayout(this@MainActivity)
            outcomes.addView(outcome("●  Picked", stats.optInt("picked"), Color.rgb(34, 145, 101)),
                LinearLayout.LayoutParams(0, -2, 1f))
            outcomes.addView(outcome("●  Not picked", stats.optInt("not_picked"), Color.rgb(209, 84, 70)),
                LinearLayout.LayoutParams(0, -2, 1f))
            summary.addView(outcomes)
            content.addView(summary)
            content.addView(space(24))
            content.addView(sectionHeader("Recent calls", "Refresh").apply {
                setOnClickListener { render() }
            })
            content.addView(space(14))
            val calls = data.getJSONArray("calls")
            if (calls.length() == 0) content.addView(emptyCard("No calls yet", "Your synced calls will appear here. Try clearing your filters or syncing your phone."))
            for (i in 0 until calls.length()) {
                content.addView(compactCallCard(calls.getJSONObject(i)))
                content.addView(space(10))
            }
            if (calls.length() > 0) content.addView(pagination(data.optBoolean("has_next")))
        }
        root.addView(space(20))
        root.addView(quietButton("Sync calls now").apply { setOnClickListener {
            requestSync(this)
        } })
    }

    private fun showReminders(root: LinearLayout, version: Int) {
        root.addView(kicker("STAY ONE STEP AHEAD"))
        root.addView(title("Follow-ups").apply { textSize = 34f })
        root.addView(body("Keep your promises. Make the next call count."))
        root.addView(space(16))
        val segments = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(4))
            background = rounded(Color.rgb(229, 234, 242), 16f)
        }
        listOf(
            "overdue" to "Overdue", "today" to "Today",
            "upcoming" to "Next", "completed" to "Done",
        ).forEach { (key, label) ->
            val active = reminderSegment == key
            segments.addView(quietButton(label).apply {
                isSelected = active
                textSize = 12f
                setPadding(dp(3), 0, dp(3), 0)
                setTextColor(if (active) ink else muted)
                background = RippleDrawable(ColorStateList.valueOf(blueWash),
                    rounded(if (active) Color.WHITE else Color.TRANSPARENT, 12f), null)
                if (active) elevation = dp(1).toFloat()
                contentDescription = if (key == "upcoming") "Upcoming follow-ups" else "$label follow-ups"
                setOnClickListener { reminderSegment = key; pageNumber = 1; render() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
        }
        root.addView(segments)
        root.addView(space(18))
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(content)
        val reminderPath = if (reminderSegment == "completed") {
            apiPath + "reminders/?status=completed&page=" + pageNumber
        } else {
            apiPath + "reminders/?segment=" + reminderSegment + "&page=" + pageNumber
        }
        loadInto(content, version, { ApiClient(this).authorizedGet(reminderPath) }) { data ->
            val stats = data.getJSONObject("stats")
            val summary = card()
            summary.addView(sectionTitle("Call reminders"))
            summary.addView(body("Synced from your SHVYA CRM pipelines."))
            summary.addView(space(20))
            summary.addView(metricRow(listOf(
                "Total" to stats.optInt("total"), "Upcoming" to stats.optInt("upcoming"),
                "Overdue" to stats.optInt("overdue"), "Today" to stats.optInt("today"),
            )))
            content.addView(summary)
            content.addView(space(24))
            content.addView(sectionHeader(
                if (reminderSegment == "completed") "Completed follow-ups" else "Reminder list",
                "Refresh"
            ).apply { setOnClickListener { render() } })
            content.addView(space(14))
            val rows = data.getJSONArray("reminders")
            if (rows.length() == 0) content.addView(emptyCard("All caught up", "Reminders for leads in your CRM pipelines will appear here."))
            for (i in 0 until rows.length()) {
                val item = rows.getJSONObject(i)
                val overdue = item.optBoolean("overdue")
                val row = card()
                if (overdue) row.background = rounded(Color.rgb(255, 248, 247), 23f)
                val heading = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
                heading.addView(iconBadge(R.drawable.ic_bell_outline,
                    if (overdue) Color.rgb(204, 79, 65) else blue,
                    if (overdue) Color.rgb(255, 238, 235) else Color.rgb(236, 244, 255)))
                heading.addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(sectionTitle(item.optString("lead_name")).apply {
                        setPadding(0, 0, 0, 0); maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
                    })
                    addView(body(if (overdue) "Overdue · ${formatDate(item.optString("due_at"))}" else formatDate(item.optString("due_at"))).apply {
                        setTextColor(if (overdue) Color.rgb(204, 79, 65) else Color.rgb(35, 139, 100))
                        setPadding(0, dp(4), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })
                if (item.optString("status") != "completed") {
                    val deleteControl = iconAction(R.drawable.ic_trash_outline, "Delete reminder").apply {
                        imageTintList = ColorStateList.valueOf(Color.rgb(204, 79, 65))
                        background = RippleDrawable(ColorStateList.valueOf(Color.rgb(255, 220, 216)),
                            rounded(Color.rgb(255, 238, 235), 17f), null)
                    }
                    deleteControl.setOnClickListener {
                        AlertDialog.Builder(this@MainActivity).setTitle("Delete reminder?")
                            .setMessage(item.optString("lead_name")).setNegativeButton("Cancel", null)
                            .setPositiveButton("Delete") { _, _ -> reminderAction(item, "delete", deleteControl) }.show()
                    }
                    heading.addView(deleteControl)
                }
                row.addView(heading)
                row.addView(space(20))
                row.addView(sectionTitle(item.optString("title")).apply { setPadding(0, 0, 0, 0) })
                if (item.optString("description").isNotBlank()) row.addView(body(item.optString("description")).apply {
                    setPadding(0, dp(8), 0, 0)
                })
                row.addView(space(22))
                row.addView(divider())
                row.addView(space(18))
                if (item.optString("status") != "completed") {
                    val actions = LinearLayout(this@MainActivity)
                    actions.addView(secondaryButton("Snooze 30 min").apply { setOnClickListener { reminderAction(item, "snooze", this) } },
                        LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(10) })
                    actions.addView(primaryButton("Mark done").apply { setOnClickListener { reminderAction(item, "complete", this) } },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(actions)
                } else {
                    row.addView(body("Completed").apply { setTextColor(Color.rgb(35, 139, 100)); setPadding(0, 0, 0, 0) })
                }
                if (item.optString("phone").isNotBlank()) {
                    row.addView(space(8))
                    val contactActions = LinearLayout(this@MainActivity)
                    contactActions.addView(quietButton("Call").apply { setOnClickListener { dial(item.optString("phone")) } },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    contactActions.addView(quietButton("WhatsApp").apply { setOnClickListener { openWhatsApp(item.optString("phone")) } },
                        LinearLayout.LayoutParams(0, -2, 1f))
                    row.addView(contactActions)
                }
                val leadId = item.optString("lead_id")
                if (leadId.isNotBlank()) row.setOnClickListener { showLeadDetail(leadId) }
                content.addView(row)
                content.addView(space(14))
            }
            if (rows.length() > 0) content.addView(pagination(data.optBoolean("has_next")))
        }
    }

    private fun openCallNoteAction(callId: String) {
        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient(this@MainActivity).authorizedGet(apiPath + "calls/" + callId + "/")
                }.getOrNull()
            }
            val data = if (response?.successful == true) {
                runCatching { JSONObject(response.body) }.getOrNull()
            } else null
            val call = data?.optJSONObject("call")
            if (call != null) {
                editCallNotes(call)
            } else {
                toast("Could not open this call note.")
                showCallDetail(callId)
            }
        }
    }

    private fun showCallDetail(callId: String) {
        if (callId.isBlank()) return
        val content = dialogContent()
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Call detail")
            .setView(scroll)
            .setNegativeButton("Close", null)
            .create()
        content.addView(loadingCard("Opening call…"))
        dialog.show()
        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity).authorizedGet(apiPath + "calls/" + callId + "/") }.getOrNull()
            }
            content.removeAllViews()
            if (response?.successful != true) {
                content.addView(body("Could not load this call. Check your connection and retry."))
                return@launch
            }
            val data = runCatching { JSONObject(response.body) }.getOrNull()
            if (data == null) {
                content.addView(body("SHVYA returned an invalid call response."))
                return@launch
            }
            val call = data.optJSONObject("call")
            if (call == null) {
                content.addView(emptyCard("Call unavailable", "This call could not be opened. Please try again."))
                return@launch
            }
            val lead = call.optJSONObject("lead")
            val name = call.optString("contact_name").ifBlank { lead?.optString("name").orEmpty() }
                .ifBlank { call.optString("phone_number") }

            content.addView(kicker("CALL"))
            content.addView(title(name).apply { textSize = 28f })
            content.addView(body(call.optString("phone_number")))
            content.addView(space(14))
            val meta = card()
            meta.addView(sectionTitle(
                call.optString("direction").replaceFirstChar { it.uppercase() } + " · " +
                    call.optString("status").replace('_', ' ').replaceFirstChar { it.uppercase() }
            ))
            meta.addView(body(
                formatDate(call.optString("ended_at")) + " · Talk " +
                    call.optString("talk_duration").ifBlank { call.optInt("talk_duration_seconds").toString() + " sec" }
            ))
            meta.addView(space(10))
            meta.addView(body("Ring " + call.optString("ring_duration").ifBlank { "—" }))
            if (call.optString("timing_source") == "notification_observed") {
                meta.addView(body("Timing observed from WhatsApp notifications. Call end time may be approximate."))
            }
            if (call.optString("status") == "answered" && call.optString("recording_url").isBlank()) {
                meta.addView(secondaryButton("Attach recording").apply {
                    setOnClickListener {
                        AlertDialog.Builder(this@MainActivity)
                            .setTitle("Attach recording to this call?")
                            .setMessage("Select the recording for " + name + " on " +
                                formatDate(call.optString("ended_at")) + ". Audio uploads to your Shvya workspace.")
                            .setNegativeButton("Cancel", null)
                            .setPositiveButton("Select audio") { _, _ ->
                                recordingCallId = callId
                                recordingSessionGeneration = auth.readSession().generation
                                recordingPicker.launch(arrayOf("audio/*"))
                            }.show()
                    }
                })
            }
            val recording = Uri.parse(call.optString("recording_url"))
            if (call.optString("status") == "answered" && recording.scheme == "https" &&
                !recording.host.isNullOrBlank() && recording.userInfo == null) {
                meta.addView(secondaryButton("Open recording").apply {
                    setOnClickListener {
                        runCatching { startActivity(Intent(Intent.ACTION_VIEW, recording)) }
                            .onFailure { toast("Could not open this recording.") }
                    }
                })
            }
            content.addView(meta)
            content.addView(space(12))

            val contactActions = LinearLayout(this@MainActivity)
            contactActions.addView(secondaryButton("Call back").apply {
                setOnClickListener { dial(call.optString("phone_number")) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            contactActions.addView(primaryButton("WhatsApp").apply {
                setOnClickListener { openWhatsApp(call.optString("phone_number")) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(contactActions)

            content.addView(space(22))
            content.addView(sectionTitle("CRM lead").apply { textSize = 20f })
            if (lead != null) {
                val leadBox = card()
                leadBox.addView(sectionTitle(lead.optString("name")).apply { setPadding(0, 0, 0, 0) })
                leadBox.addView(body(lead.optString("pipeline") + "  ›  " + lead.optString("stage")))
                if (lead.optString("source").isNotBlank()) {
                    leadBox.addView(body("Source · " + lead.optString("source").replace('_', ' ')))
                }
                leadBox.setOnClickListener {
                    dialog.dismiss()
                    showLeadDetail(lead.optString("id"))
                }
                content.addView(leadBox)
                content.addView(space(8))
                content.addView(secondaryButton("Move stage").apply {
                    setOnClickListener {
                        dialog.dismiss()
                        showLeadDetail(lead.optString("id"))
                    }
                })
            } else {
                content.addView(body("This number is not linked to a SHVYA CRM lead yet."))
                content.addView(space(10))
                content.addView(primaryButton("Create CRM lead").apply {
                    setOnClickListener {
                        leadPrefillName = call.optString("contact_name")
                        leadPrefillPhone = call.optString("phone_number")
                        dialog.dismiss()
                        addLead()
                    }
                })
            }

            content.addView(space(22))
            content.addView(sectionTitle("Outcome").apply { textSize = 20f })
            content.addView(body("Classify what happened so missed calls and follow-ups stay actionable."))
            content.addView(space(10))
            val dispositions = data.optJSONArray("dispositions") ?: org.json.JSONArray()
            val outcomeButton = secondaryButton(
                dispositionLabel(dispositions, call.optString("disposition")).ifBlank { "Choose outcome  ⌄" }
            )
            outcomeButton.setOnClickListener {
                if (dispositions.length() == 0) {
                    toast("No call outcomes are configured for this organization.")
                    return@setOnClickListener
                }
                val labels = Array(dispositions.length()) { index -> dispositions.getJSONObject(index).optString("name") }
                AlertDialog.Builder(this@MainActivity).setTitle("Call outcome").setItems(labels) { _, which ->
                    val selected = dispositions.getJSONObject(which)
                    saveCallOutcome(call, selected.optString("code"), outcomeButton, selected.optString("name"))
                }.show()
            }
            content.addView(outcomeButton)

            content.addView(space(22))
            content.addView(sectionTitle("Quick notes").apply { textSize = 20f })
            content.addView(body("Tap a common note or write your own."))
            val quickNotes = listOf(
                "Interested", "Send pricing", "Call tomorrow",
                "Requested demo", "Not interested", "No answer",
            )
            quickNotes.chunked(2).forEach { pair ->
                val noteRow = LinearLayout(this@MainActivity)
                pair.forEach { text ->
                    noteRow.addView(quietButton(text).apply {
                        setOnClickListener { saveQuickNote(call, text) }
                    }, LinearLayout.LayoutParams(0, -2, 1f))
                }
                content.addView(noteRow)
            }
            if (call.optString("notes").isNotBlank()) {
                content.addView(space(10))
                content.addView(card().apply {
                    addView(body(call.optString("notes")).apply { setTextColor(ink); setPadding(0, 0, 0, 0) })
                })
            }
            content.addView(space(10))
            content.addView(secondaryButton(if (call.optString("notes").isBlank()) "Add detailed note" else "Edit detailed note").apply {
                setOnClickListener { editCallNotes(call) }
            })

            content.addView(space(22))
            content.addView(sectionTitle("Next follow-up").apply { textSize = 20f })
            if (lead == null) {
                content.addView(body("Create or link a CRM lead before setting a follow-up."))
            } else {
                if (call.optBoolean("follow_up_required") && call.optString("follow_up_at").isNotBlank()) {
                    content.addView(body("Scheduled · " + formatDate(call.optString("follow_up_at"))).apply {
                        setTextColor(Color.rgb(35, 139, 100))
                    })
                    content.addView(space(8))
                }
                val followRow = LinearLayout(this@MainActivity)
                followRow.addView(quietButton("1 hour").apply {
                    setOnClickListener { scheduleCallFollowUp(callId, System.currentTimeMillis() + 60L * 60L * 1000L) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                followRow.addView(quietButton("Tomorrow").apply {
                    setOnClickListener { scheduleCallFollowUp(callId, tomorrowAtTen()) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                followRow.addView(quietButton("3 days").apply {
                    setOnClickListener { scheduleCallFollowUp(callId, daysFromNowAtTen(3)) }
                }, LinearLayout.LayoutParams(0, -2, 1f))
                content.addView(followRow)
                content.addView(quietButton("Custom date & time").apply {
                    setOnClickListener { pickFollowUpDate { value -> scheduleCallFollowUp(callId, value) } }
                })
            }

            val history = data.optJSONArray("history") ?: org.json.JSONArray()
            if (history.length() > 0) {
                content.addView(space(22))
                content.addView(sectionTitle("Previous calls").apply { textSize = 20f })
                content.addView(body("Recent call history for this contact."))
                content.addView(space(10))
                for (i in 0 until history.length()) {
                    content.addView(compactCallCard(history.getJSONObject(i)))
                    content.addView(space(8))
                }
            }
        }
    }

    private fun showLeadDetail(leadId: String) {
        if (leadId.isBlank()) return
        leadDetailId = leadId
        render()
    }

    private fun showLeadDetailPage(leadId: String) {
        val version = ++renderVersion
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(canvas)
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(58)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(quietButton("‹  Back").apply {
            setOnClickListener {
                leadDetailId = ""
                render()
            }
        }, LinearLayout.LayoutParams(dp(82), dp(44)))
        header.addView(sectionTitle("Lead details").apply {
            gravity = Gravity.CENTER
            textSize = 17f
            setPadding(0, 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(View(this), LinearLayout.LayoutParams(dp(82), dp(1)))
        shell.addView(header)
        shell.addView(divider())

        val content = page().apply {
            setPadding(dp(20), dp(22), dp(20), dp(34))
        }
        content.addView(loadingCard("Opening lead…"))
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(content)
        }
        shell.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = safeInsets(insets)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(shell)

        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient(this@MainActivity).authorizedGet(apiPath + "leads/" + leadId + "/")
                }.getOrNull()
            }
            if (version != renderVersion || leadDetailId != leadId || isFinishing) return@launch
            content.removeAllViews()

            if (response?.successful != true) {
                content.addView(emptyCard(
                    "Could not load lead",
                    "Check your connection and try again."
                ))
                content.addView(space(12))
                content.addView(secondaryButton("Retry").apply {
                    setOnClickListener { showLeadDetailPage(leadId) }
                })
                return@launch
            }

            val payload = runCatching { JSONObject(response.body) }.getOrNull()
            val lead = payload?.optJSONObject("lead")
            if (lead == null) {
                content.addView(emptyCard("Lead unavailable", "SHVYA returned an invalid lead response."))
                return@launch
            }

            val isFavorite = favoriteLeadIds().contains(leadId)
            val phone = lead.optString("phone")
            val email = lead.optString("email")
            val pipeline = lead.optString("pipeline")
            val stage = lead.optString("stage")

            val identity = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(8), 0, dp(8))
                addView(contactAvatar(lead.optString("name"), size = 76))
                addView(space(14))
                addView(title(lead.optString("name").ifBlank { "Unnamed lead" }).apply {
                    textSize = 28f
                    gravity = Gravity.CENTER
                    setPadding(0, 0, 0, 0)
                })
                if (phone.isNotBlank()) addView(body(phone).apply {
                    gravity = Gravity.CENTER
                    setTextIsSelectable(true)
                    setPadding(0, dp(8), 0, 0)
                })
                if (email.isNotBlank()) addView(body(email).apply {
                    gravity = Gravity.CENTER
                    textSize = 13f
                    setTextIsSelectable(true)
                    setPadding(0, dp(5), 0, 0)
                })
            }
            content.addView(identity)
            content.addView(space(18))

            val statusCard = card()
            statusCard.addView(body("PIPELINE").apply {
                textSize = 11f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(muted)
                setPadding(0, 0, 0, dp(5))
            })
            statusCard.addView(sectionTitle(pipeline.ifBlank { "No pipeline" }).apply {
                textSize = 18f
                setPadding(0, 0, 0, 0)
            })
            statusCard.addView(body(stage.ifBlank { "No stage" }).apply {
                setTextColor(blue)
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, dp(4), 0, 0)
            })
            val source = lead.optString("source").replace('_', ' ').trim()
            if (source.isNotBlank()) {
                statusCard.addView(space(10))
                statusCard.addView(body("Source · " + source.replaceFirstChar { it.uppercase() }).apply {
                    setPadding(0, 0, 0, 0)
                })
            }
            content.addView(statusCard)
            content.addView(space(12))

            val contactActions = LinearLayout(this@MainActivity)
            contactActions.addView(primaryButton("Call").apply {
                isEnabled = phone.isNotBlank()
                setOnClickListener { dial(phone) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            contactActions.addView(secondaryButton("WhatsApp").apply {
                isEnabled = phone.isNotBlank()
                setOnClickListener { openWhatsApp(phone) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(contactActions)
            content.addView(space(8))

            val manageActions = LinearLayout(this@MainActivity)
            manageActions.addView(secondaryButton("Move stage").apply {
                setOnClickListener {
                    chooseLeadStage(lead) {
                        showLeadDetailPage(leadId)
                    }
                }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            manageActions.addView(priorityButton(isFavorite).apply {
                setOnClickListener {
                    val active = toggleFavoriteLead(leadId)
                    toast(if (active) "Added to priority leads" else "Removed from priority leads")
                    showLeadDetailPage(leadId)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(manageActions)

            content.addView(space(26))
            content.addView(sectionTitle("Follow-up").apply { textSize = 19f })
            val reminder = lead.optJSONObject("reminder")
            val followCard = card()
            if (reminder != null) {
                val overdue = reminder.optBoolean("overdue")
                followCard.addView(sectionTitle(
                    if (overdue) "Follow-up overdue" else "Follow-up scheduled"
                ).apply {
                    setTextColor(if (overdue) Color.rgb(196, 58, 54) else Color.rgb(35, 139, 100))
                    setPadding(0, 0, 0, 0)
                })
                followCard.addView(body(formatDate(reminder.optString("due_at"))))
                if (reminder.optString("title").isNotBlank()) {
                    followCard.addView(body(reminder.optString("title")).apply { setTextColor(ink) })
                }
                followCard.addView(space(14))
            } else {
                followCard.addView(body("No follow-up is scheduled.").apply {
                    setPadding(0, 0, 0, dp(12))
                })
            }
            val followRow = LinearLayout(this@MainActivity)
            followRow.addView(quietButton("1 hour").apply {
                setOnClickListener {
                    scheduleLeadFollowUp(leadId, System.currentTimeMillis() + 60L * 60L * 1000L)
                }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            followRow.addView(quietButton("Tomorrow").apply {
                setOnClickListener { scheduleLeadFollowUp(leadId, tomorrowAtTen()) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            followRow.addView(quietButton("3 days").apply {
                setOnClickListener { scheduleLeadFollowUp(leadId, daysFromNowAtTen(3)) }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            followCard.addView(followRow)
            followCard.addView(quietButton("Choose date & time").apply {
                setOnClickListener {
                    pickFollowUpDate { value -> scheduleLeadFollowUp(leadId, value) }
                }
            })
            content.addView(followCard)

            val visibleAttributes = humanLeadAttributes(lead)
            if (visibleAttributes.isNotEmpty()) {
                content.addView(space(26))
                content.addView(sectionTitle("Lead information").apply { textSize = 19f })
                content.addView(space(10))
                val detailsCard = card()
                visibleAttributes.forEachIndexed { index, row ->
                    detailsCard.addView(detailRow(row.first, row.second))
                    if (index != visibleAttributes.lastIndex) detailsCard.addView(divider())
                }
                content.addView(detailsCard)
            }

            val notes = lead.optString("notes").trim()
            if (notes.isNotBlank()) {
                content.addView(space(26))
                content.addView(sectionTitle("Notes").apply { textSize = 19f })
                content.addView(card().apply {
                    addView(body(notes).apply {
                        setTextColor(ink)
                        setPadding(0, 0, 0, 0)
                    })
                })
            }

            val calls = lead.optJSONArray("recent_calls") ?: org.json.JSONArray()
            content.addView(space(26))
            content.addView(sectionTitle("Call history").apply { textSize = 19f })
            if (calls.length() == 0) {
                content.addView(emptyCard("No calls yet", "Calls linked to this lead will appear here."))
            } else {
                content.addView(space(10))
                for (i in 0 until calls.length()) {
                    content.addView(compactCallCard(calls.getJSONObject(i)))
                    if (i < calls.length() - 1) content.addView(space(8))
                }
            }

            content.addView(space(24))
            content.addView(quietButton("Open in web CRM").apply {
                setOnClickListener {
                    startActivity(Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse(BuildConfig.SHVYA_BASE_URL.trimEnd('/') + "/dashboard/")
                    ))
                }
            })
        }
    }

    private fun dispositionLabel(rows: org.json.JSONArray, code: String): String {
        if (code.isBlank()) return ""
        for (i in 0 until rows.length()) {
            val row = rows.optJSONObject(i) ?: continue
            if (row.optString("code") == code) return row.optString("name")
        }
        return code.replace('_', ' ').replaceFirstChar { it.uppercase() }
    }

    private fun saveCallOutcome(call: JSONObject, code: String, button: Button, label: String) {
        button.isEnabled = false
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "calls/" + call.getString("id") + "/notes/"
            val payload = JSONObject()
                .put("notes", call.optString("notes"))
                .put("disposition", code)
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity, actionSession).authorizedPatch(path, payload) }.getOrNull()
            }
            button.isEnabled = true
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (result?.successful == true) {
                call.put("disposition", code)
                button.text = label
                toast("Call outcome saved")
                render()
            } else if (shouldQueueOffline(result)) {
                if (!queueOfflineAction(path, "PATCH", payload, "Call outcome", actionAccountId)) return@launch
                call.put("disposition", code)
                button.text = label
                toast("Saved offline · will sync automatically")
            } else toast(apiError(result?.body, "Could not save call outcome."))
        }
    }

    private fun saveQuickNote(call: JSONObject, value: String) {
        val existing = call.optString("notes").trim()
        val notes = if (existing.isBlank()) value else existing + "\n" + value
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "calls/" + call.getString("id") + "/notes/"
            val payload = JSONObject()
                .put("notes", notes)
                .put("disposition", call.optString("disposition"))
            val result = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity, actionSession).authorizedPatch(path, payload) }.getOrNull()
            }
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (result?.successful == true) {
                call.put("notes", notes)
                toast("Quick note saved")
                render()
            } else if (shouldQueueOffline(result)) {
                if (!queueOfflineAction(path, "PATCH", payload, "Call note", actionAccountId)) return@launch
                call.put("notes", notes)
                toast("Saved offline · will sync automatically")
            } else toast(apiError(result?.body, "Could not save note."))
        }
    }

    private fun scheduleCallFollowUp(callId: String, dueAtMillis: Long) {
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "calls/" + callId + "/follow-up/"
            val payload = JSONObject()
                .put("due_at", isoUtc(dueAtMillis))
                .put("title", "Call follow-up")
            val response = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity, actionSession).authorizedPost(path, payload) }.getOrNull()
            }
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (response?.successful == true) {
                toast("Follow-up scheduled")
                selectedTab = "followups"
                reminderSegment = "today"
                render()
            } else if (shouldQueueOffline(response)) {
                if (!queueOfflineAction(path, "POST", payload, "Call follow-up", actionAccountId)) return@launch
                toast("Follow-up saved offline · will sync automatically")
            } else toast(apiError(response?.body, "Could not create follow-up."))
        }
    }

    private fun scheduleLeadFollowUp(leadId: String, dueAtMillis: Long) {
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "leads/" + leadId + "/"
            val payload = JSONObject()
                .put("due_at", isoUtc(dueAtMillis))
                .put("title", "Lead follow-up")
            val response = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity, actionSession).authorizedPost(path, payload) }.getOrNull()
            }
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (response?.successful == true) {
                toast("Follow-up scheduled")
                render()
            } else if (shouldQueueOffline(response)) {
                if (!queueOfflineAction(path, "POST", payload, "Lead follow-up", actionAccountId)) return@launch
                toast("Follow-up saved offline · will sync automatically")
            } else toast(apiError(response?.body, "Could not create follow-up."))
        }
    }

    private fun chooseLeadStage(lead: JSONObject, onMoved: () -> Unit = { render() }) {
        val pipelines = lead.optJSONArray("pipelines") ?: return
        val labels = mutableListOf<String>()
        val pipelineIds = mutableListOf<String>()
        val stageIds = mutableListOf<String>()
        for (i in 0 until pipelines.length()) {
            val pipeline = pipelines.getJSONObject(i)
            val stages = pipeline.optJSONArray("stages") ?: continue
            for (j in 0 until stages.length()) {
                val stage = stages.getJSONObject(j)
                labels.add(pipeline.optString("name") + "  ›  " + stage.optString("name"))
                pipelineIds.add(pipeline.optString("id"))
                stageIds.add(stage.optString("id"))
            }
        }
        if (labels.isEmpty()) {
            toast("No stages are available.")
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Move lead")
            .setItems(labels.toTypedArray()) { _, which ->
                lifecycleScope.launch {
                    val actionSession = auth.readSession()
                    val actionAccountId = auth.accountId(actionSession) ?: return@launch
                    val path = apiPath + "leads/" + lead.getString("id") + "/"
                    val payload = JSONObject()
                        .put("pipeline_id", pipelineIds[which])
                        .put("stage_id", stageIds[which])
                    val response = withContext(Dispatchers.IO) {
                        runCatching { ApiClient(this@MainActivity, actionSession).authorizedPatch(path, payload) }.getOrNull()
                    }
                    if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
                    if (response?.successful == true) {
                        toast("Lead moved")
                        onMoved()
                    } else if (shouldQueueOffline(response)) {
                        if (!queueOfflineAction(path, "PATCH", payload, "Move lead", actionAccountId)) return@launch
                        toast("Stage change saved offline · will sync automatically")
                        onMoved()
                    } else toast(apiError(response?.body, "Could not move this lead."))
                }
            }
            .show()
    }

    private fun pickFollowUpDate(chosen: (Long) -> Unit) {
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, year, month, day ->
            TimePickerDialog(this, { _, hour, minute ->
                val value = Calendar.getInstance().apply {
                    set(Calendar.YEAR, year)
                    set(Calendar.MONTH, month)
                    set(Calendar.DAY_OF_MONTH, day)
                    set(Calendar.HOUR_OF_DAY, hour)
                    set(Calendar.MINUTE, minute)
                    set(Calendar.SECOND, 0)
                    set(Calendar.MILLISECOND, 0)
                }
                if (value.timeInMillis <= System.currentTimeMillis()) {
                    toast("Choose a future time.")
                } else chosen(value.timeInMillis)
            }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
        }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
    }

    private fun tomorrowAtTen(): Long = daysFromNowAtTen(1)

    private fun daysFromNowAtTen(days: Int): Long = Calendar.getInstance().apply {
        add(Calendar.DAY_OF_YEAR, days)
        set(Calendar.HOUR_OF_DAY, 10)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun isoUtc(value: Long): String = SimpleDateFormat(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        Locale.US,
    ).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(value))

    private fun openWhatsApp(phone: String) {
        val digits = phone.filter { it.isDigit() }
        if (digits.isBlank()) {
            toast("No phone number is available.")
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://wa.me/" + digits)))
        }.onFailure { toast("WhatsApp could not be opened.") }
    }

    private fun mobilePreferences(): android.content.SharedPreferences {
        val accountId = auth.accountId()
        val suffix = accountId?.let { AccountStoragePolicy.accountKey(it) } ?: "signed_out"
        return getSharedPreferences("shvya_mobile_ui_" + suffix, MODE_PRIVATE)
    }

    private fun showUnsyncedCalls(content: LinearLayout, version: Int) {
        val session = auth.readSession()
        val accountId = auth.accountId(session) ?: return
        lifecycleScope.launch {
            val calls = withContext(Dispatchers.IO) {
                runCatching { AppDatabase.get(this@MainActivity, accountId).callDao().unsyncedCalls() }
                    .getOrDefault(emptyList())
            }
            if (calls.isEmpty() || version != renderVersion ||
                auth.readSession().generation != session.generation) return@launch
            content.addView(sectionTitle("Calls waiting for CRM sync"))
            val dateFormat = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            for (call in calls) {
                val name = call.contactName.ifBlank { call.phoneNumber.ifBlank { "Unknown caller" } }
                val status = if (call.syncStatus == "failed") "Failed · Not in CRM" else "Pending"
                val time = dateFormat.format(Date(call.startedAt))
                content.addView(card().apply {
                    addView(sectionTitle(name))
                    addView(body("$status · $time · ${formatDurationSeconds(call.talkDurationSeconds)}"))
                    val recordingStatus = RecordingFolder.preferences(this@MainActivity, accountId)
                        .getString("call_" + call.id, "").orEmpty()
                    if (recordingStatus.isNotBlank()) addView(body(recordingStatus))
                })
                content.addView(space(10))
            }
        }
    }

    private fun callStatsQuery(): String =
        if (mobilePreferences().getBoolean("call_stats_leads_only", true)) "&stats_leads_only=1" else ""

    private fun favoriteLeadIds(): Set<String> {
        val prefs = mobilePreferences()
        return prefs.getStringSet("favorite_leads", emptySet())?.toSet() ?: emptySet()
    }

    private fun toggleFavoriteLead(leadId: String): Boolean {
        val prefs = mobilePreferences()
        val values = favoriteLeadIds().toMutableSet()
        val nowFavorite = if (values.contains(leadId)) {
            values.remove(leadId)
            false
        } else {
            values.add(leadId)
            true
        }
        prefs.edit().putStringSet("favorite_leads", values).apply()
        return nowFavorite
    }

    private fun recentLeadSearches(): List<String> {
        val prefs = mobilePreferences()
        return prefs.getString("recent_lead_searches", "").orEmpty()
            .split("|||")
            .filter { it.isNotBlank() }
            .take(5)
    }

    private fun rememberLeadSearch(value: String) {
        if (value.isBlank()) return
        val items = recentLeadSearches().toMutableList()
        items.remove(value)
        items.add(0, value)
        mobilePreferences()
            .edit()
            .putString("recent_lead_searches", items.take(5).joinToString("|||"))
            .apply()
    }

    private fun apiError(bodyText: String?, fallback: String): String {
        if (bodyText.isNullOrBlank()) return fallback
        return runCatching { JSONObject(bodyText).optString("detail") }.getOrNull()
            .orEmpty()
            .ifBlank { fallback }
    }

    private fun shouldQueueOffline(response: com.shvya.callintelligence.net.ApiResponse?): Boolean =
        response == null || response.code == 408 || response.code == 429 || response.code in 500..599

    private suspend fun queueOfflineAction(
        path: String,
        method: String,
        payload: JSONObject,
        label: String,
        accountId: String,
    ): Boolean {
        if (!AppDatabase.accountStorageReady) {
            toast("This change wasn't saved. Free some device storage, then close and reopen SHVYA before trying again.")
            return false
        }
        val saved = withContext(Dispatchers.IO) {
            runCatching {
                AppDatabase.get(this@MainActivity, accountId).callDao().insertPendingAction(
                    PendingAction(
                        path = path,
                        method = method,
                        payload = payload.toString(),
                        label = label,
                    )
                )
            }.isSuccess
        }
        if (!saved) {
            toast("This change couldn't be saved on your phone. Check available storage and try again.")
            return false
        }
        if (auth.accountId() == accountId) {
            pendingSyncCount += 1
            if (auth.canTrack()) TrackingScheduler.enqueueSync(this)
        }
        return true
    }

    private fun performReminderAction(reminderId: String, action: String) {
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "reminders/" + reminderId + "/action/"
            val payload = JSONObject().put("action", action)
            val response = withContext(Dispatchers.IO) {
                runCatching {
                    ApiClient(this@MainActivity, actionSession).authorizedPost(path, payload)
                }.getOrNull()
            }
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (response?.successful == true) {
                toast(if (action == "complete") "Follow-up completed" else "Follow-up snoozed 30 minutes")
                render()
            } else if (shouldQueueOffline(response)) {
                if (!queueOfflineAction(path, "POST", payload, "Follow-up " + action, actionAccountId)) return@launch
                toast("Follow-up action saved offline · will sync automatically")
            } else toast(apiError(response?.body, "Could not update the follow-up."))
        }
    }

    private fun reminderAction(item: JSONObject, action: String, button: View) {
        button.isEnabled = false
        lifecycleScope.launch {
            val actionSession = auth.readSession()
            val actionAccountId = auth.accountId(actionSession) ?: return@launch
            val path = apiPath + "reminders/" + item.getString("id") + "/action/"
            val payload = JSONObject().put("action", action)
            val response = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity, actionSession).authorizedPost(path, payload) }.getOrNull()
            }
            if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
            if (response?.successful == true) {
                render()
            } else if (shouldQueueOffline(response)) {
                if (!queueOfflineAction(path, "POST", payload, "Follow-up " + action, actionAccountId)) {
                    button.isEnabled = true
                    return@launch
                }
                toast("Saved offline · will sync automatically")
                render()
            } else {
                button.isEnabled = true
                toast(apiError(response?.body, "Could not update the reminder. Please retry."))
            }
        }
    }

    private fun editCallNotes(call: JSONObject) {
        val content = dialogContent()
        val notes = field("What happened on the call?").apply {
            setText(call.optString("notes"))
            isSingleLine = false
            minLines = 5
            gravity = Gravity.TOP
            setPadding(dp(16), dp(14), dp(16), dp(14))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        }
        val message = body("Notes are saved to this call and its CRM activity.")
        content.addView(notes); content.addView(space(8)); content.addView(message)
        val dialog = AlertDialog.Builder(this).setTitle("Call notes").setView(content)
            .setNegativeButton("Cancel", null).setPositiveButton("Save notes", null).create()
        dialog.setOnShowListener {
            val button = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            button.setOnClickListener {
                button.isEnabled = false
                lifecycleScope.launch {
                    val actionSession = auth.readSession()
                    val actionAccountId = auth.accountId(actionSession) ?: return@launch
                    val path = apiPath + "calls/" + call.getString("id") + "/notes/"
                    val payload = JSONObject()
                        .put("notes", notes.text.toString().trim())
                        .put("disposition", call.optString("disposition"))
                    val result = withContext(Dispatchers.IO) {
                        runCatching { ApiClient(this@MainActivity, actionSession).authorizedPatch(path, payload) }.getOrNull()
                    }
                    if (auth.readSession().generation != actionSession.generation || isFinishing) return@launch
                    if (result?.successful == true) {
                        dialog.dismiss()
                        toast("Call notes saved to CRM")
                        render()
                    } else if (shouldQueueOffline(result)) {
                        if (!queueOfflineAction(path, "PATCH", payload, "Call notes", actionAccountId)) {
                            button.isEnabled = true
                            message.text = "Your note wasn't saved. Check device storage and try again."
                            return@launch
                        }
                        dialog.dismiss()
                        toast("Note saved offline · will sync automatically")
                    } else {
                        button.isEnabled = true
                        message.text = apiError(result?.body, "Could not save notes. Please retry.")
                    }
                }
            }
        }
        dialog.show()
    }

    private fun sendDeviceDiagnostics() {
        val session = auth.readSession()
        val accountId = auth.accountId(session) ?: return
        val snapshot = JSONObject()
            .put("call_access", essentialPermissionsGranted())
            .put("notification_access", WhatsAppCallListener.hasAccess(this))
            .put("whatsapp_status", WhatsAppCallListener.status(this))
            .put("pairing_status", com.shvya.callintelligence.calls.WirelessPairing.status(this))
            .put("whatsapp_tracking_status", com.shvya.callintelligence.calls.RecorderController.preferences(this, accountId)
                .getString("whatsapp_tracking_status", "off"))
            .put("recorder_status", com.shvya.callintelligence.calls.RecorderController.preferences(this, accountId)
                .getString("status", "disabled"))
            .put("storage_ready", AppDatabase.accountStorageReady)
            .put("battery_exempt", (getSystemService(POWER_SERVICE) as PowerManager)
                .isIgnoringBatteryOptimizations(packageName))
        lifecycleScope.launch {
            val reportId = withContext(Dispatchers.IO) {
                try {
                    val api = ApiClient(this@MainActivity, session)
                    snapshot.put("device_id", api.deviceId())
                    if (AppDatabase.accountStorageReady) {
                        val dao = AppDatabase.get(this@MainActivity, accountId).callDao()
                        snapshot.put("pending_calls", dao.pendingCallCount())
                        snapshot.put("failed_calls", dao.failedCallCount())
                    }
                    val response = api.authorizedPost(apiPath + "devices/diagnostics/", snapshot)
                    if (response.successful) JSONObject(response.body).optString("diagnostic_id") else ""
                } catch (exc: kotlinx.coroutines.CancellationException) {
                    throw exc
                } catch (_: Exception) {
                    ""
                }
            }
            if (auth.readSession().generation != session.generation || isFinishing || isDestroyed) return@launch
            if (reportId.isBlank()) {
                toast("Could not send diagnostics. Check your connection and try again.")
                return@launch
            }
            AlertDialog.Builder(this@MainActivity).setTitle("Diagnostics sent")
                .setMessage("Share this report ID with Shvya support:\n$reportId")
                .setNeutralButton("Copy ID") { _, _ ->
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Shvya diagnostics ID", reportId))
                }
                .setPositiveButton("Done", null)
                .show()
        }
    }

    private fun reviewRecorderAudio() {
        val session = auth.readSession()
        val account = auth.accountId(session) ?: return
        lifecycleScope.launch {
            val data = withContext(Dispatchers.IO) {
                runCatching {
                    val files = com.shvya.callintelligence.calls.RecorderController.exchange(
                        this@MainActivity, account, "list",
                    ) { org.json.JSONArray(it.readUTF()) }
                    files to AppDatabase.get(this@MainActivity, account).callDao().recordedCallChoices()
                }.getOrNull()
            }
            if (auth.readSession().generation != session.generation || isFinishing) return@launch
            if (data == null) { toast("Recorder unavailable. Enable Wireless debugging and reconnect."); return@launch }
            val files = data.first
            if (files.length() == 0) { toast("No saved recordings waiting for upload."); return@launch }
            val names = Array(files.length()) { index ->
                val file = files.getJSONObject(index)
                DateFormat.getDateTimeInstance().format(Date(file.getLong("started_at"))) +
                    " · " + formatDurationSeconds(((file.getLong("ended_at") - file.getLong("started_at")) / 1000).toInt())
            }
            AlertDialog.Builder(this@MainActivity).setTitle("Saved recordings")
                .setItems(names) { _, index ->
                    val id = java.util.UUID.fromString(files.getJSONObject(index).getString("id")).toString()
                    AlertDialog.Builder(this@MainActivity).setTitle(names[index])
                        .setItems(arrayOf("Attach to an answered call", "Delete this saved recording")) action@{ _, action ->
                            if (action == 0) {
                                val calls = data.second
                                if (calls.isEmpty()) { toast("Sync an answered call first."); return@action }
                                val labels = calls.map { call ->
                                    call.contactName.ifBlank { call.phoneNumber } + " · " +
                                        DateFormat.getDateTimeInstance().format(Date(call.startedAt))
                                }.toTypedArray()
                                AlertDialog.Builder(this@MainActivity).setTitle("Choose the matching call")
                                    .setItems(labels) { _, choice ->
                                        AlertDialog.Builder(this@MainActivity).setTitle("Attach this recording?")
                                            .setMessage(names[index] + "\n" + labels[choice])
                                            .setNegativeButton("Cancel", null)
                                            .setPositiveButton("Attach") { _, _ ->
                                                if (auth.readSession().generation == session.generation) {
                                                    com.shvya.callintelligence.calls.RecorderController.preferences(
                                                        this@MainActivity, account,
                                                    ).edit().putString("manual_$id", calls[choice].remoteCallId)
                                                        .putString("owner_$id", session.generation).commit()
                                                    com.shvya.callintelligence.calls.RecorderEvents.collect(this@MainActivity, true)
                                                    toast("Recording queued for upload")
                                                }
                                            }.show()
                                    }.show()
                            } else {
                                AlertDialog.Builder(this@MainActivity).setTitle("Delete saved recording?")
                                    .setMessage("This removes the phone's queued copy. Uploaded CRM audio is retained.")
                                    .setNegativeButton("Cancel", null)
                                    .setPositiveButton("Delete") { _, _ ->
                                        if (auth.readSession().generation == session.generation) lifecycleScope.launch {
                                            val deleted = withContext(Dispatchers.IO) {
                                                runCatching {
                                                    com.shvya.callintelligence.calls.RecorderController.exchange(
                                                        this@MainActivity, account, "ack", id,
                                                    ) { it.readUTF() }
                                                }.isSuccess
                                            }
                                            toast(if (deleted) "Saved copy removed" else "Could not delete the saved copy")
                                        }
                                    }.show()
                            }
                        }.show()
                }.setNegativeButton("Close", null).show()
        }
    }

    private fun showSettings() {
        val settingsSession = auth.readSession()
        val content = dialogContent()
        val scroll = ScrollView(this).apply { addView(content) }
        val dialog = AlertDialog.Builder(this).setTitle("Settings").setView(scroll).setNegativeButton("Close", null).create()
        content.addView(loadingCard("Loading your preferences…"))
        dialog.show()
        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) { runCatching { ApiClient(this@MainActivity, settingsSession).authorizedGet(apiPath + "settings/") }.getOrNull() }
            if (auth.readSession().generation != settingsSession.generation) { dialog.dismiss(); return@launch }
            content.removeAllViews()
            if (!dialog.isShowing || isFinishing || isDestroyed) return@launch
            val data = response?.takeIf { it.successful }?.let { runCatching { JSONObject(it.body) }.getOrNull() }
            val preferences = mobilePreferences()
            content.addView(Switch(this@MainActivity).apply {
                text = "Call Stats: Track Leads Only"
                isChecked = preferences.getBoolean("call_stats_leads_only", true)
                minHeight = dp(64)
                setOnCheckedChangeListener { _, checked ->
                    preferences.edit().putBoolean("call_stats_leads_only", checked).apply()
                    render()
                }
            })
            if (data != null) {
                val canEdit = data.optBoolean("can_edit")
                val incoming = data.optBoolean("auto_create_answered_incoming")
                val outgoing = data.optBoolean("auto_create_answered_outgoing")
                val answered = Switch(this@MainActivity).apply {
                    text = "Leads from answered calls"
                    isChecked = incoming && outgoing
                    isEnabled = canEdit
                    minHeight = dp(64)
                    switchPadding = dp(14)
                    typeface = regularFont
                    textSize = 14f
                    setTextColor(ink)
                    thumbTintList = ColorStateList.valueOf(Color.WHITE)
                    trackTintList = ColorStateList.valueOf(if (isChecked) blue else Color.rgb(196, 203, 214))
                }
                val missed = Switch(this@MainActivity).apply {
                    text = "Leads from missed calls"
                    isChecked = data.optBoolean("auto_create_missed")
                    isEnabled = canEdit
                    minHeight = dp(64)
                    switchPadding = dp(14)
                    typeface = regularFont
                    textSize = 14f
                    setTextColor(ink)
                    thumbTintList = ColorStateList.valueOf(Color.WHITE)
                    trackTintList = ColorStateList.valueOf(if (isChecked) blue else Color.rgb(196, 203, 214))
                }
                content.addView(sectionTitle("Lead creation"))
                content.addView(answered)
                content.addView(divider())
                if (incoming != outgoing) content.addView(body("Incoming and outgoing rules differ. Changing this switch updates both."))
                content.addView(missed)
                content.addView(divider())
                content.addView(space(14))
                content.addView(body(if (canEdit) "These settings apply to your organization." else "Your administrator manages lead creation settings."))
                var answeredChanged = false
                var missedChanged = false
                answered.setOnCheckedChangeListener { _, checked ->
                    answeredChanged = true
                    answered.trackTintList = ColorStateList.valueOf(if (checked) blue else Color.rgb(196, 203, 214))
                }
                missed.setOnCheckedChangeListener { _, checked ->
                    missedChanged = true
                    missed.trackTintList = ColorStateList.valueOf(if (checked) blue else Color.rgb(196, 203, 214))
                }
                if (canEdit) content.addView(primaryButton("Save settings").apply { setOnClickListener {
                    val changes = JSONObject()
                    if (answeredChanged) changes.put("auto_create_answered_incoming", answered.isChecked).put("auto_create_answered_outgoing", answered.isChecked)
                    if (missedChanged) changes.put("auto_create_missed", missed.isChecked)
                    if (changes.length() == 0) { dialog.dismiss(); return@setOnClickListener }
                    isEnabled = false
                    lifecycleScope.launch {
                        val result = withContext(Dispatchers.IO) { runCatching { ApiClient(this@MainActivity, settingsSession).authorizedPatch(apiPath + "settings/", changes) }.getOrNull() }
                        if (auth.readSession().generation != settingsSession.generation) { dialog.dismiss(); return@launch }
                        if (result?.successful == true) { toast("Settings saved"); dialog.dismiss() }
                        else { isEnabled = true; toast("Could not save settings. Please retry.") }
                    }
                } })
            } else content.addView(body("Could not load organization settings. You can still manage this device below."))

            content.addView(space(24))
            content.addView(sectionTitle("Device & sync"))
            val accountId = auth.accountId(settingsSession)
            if (accountId != null) {
                val whatsappSetting = Switch(this@MainActivity).apply {
                    text = "WhatsApp and WhatsApp Business call logging"
                    minHeight = dp(64)
                    isChecked = WhatsAppCallListener.enabled(this@MainActivity, accountId)
                }
                val accessButton = secondaryButton(
                    if (WhatsAppCallListener.hasAccess(this@MainActivity)) "Paused by your phone. Tap to fix"
                    else "Allow WhatsApp notification access"
                ).apply {
                    visibility = if (WhatsAppCallListener.status(this@MainActivity) in
                        setOf("paused", "permission_required")) View.VISIBLE else View.GONE
                    setOnClickListener {
                        WhatsAppCallListener.recover(this@MainActivity)
                        showWhatsAppNotificationAccess()
                        dialog.dismiss()
                    }
                }
                whatsappSetting.setOnCheckedChangeListener { _, enabled ->
                    if (auth.readSession().generation == settingsSession.generation) {
                        WhatsAppCallListener.setEnabled(this@MainActivity, accountId, enabled)
                        accessButton.visibility = if (WhatsAppCallListener.status(this@MainActivity) in
                            setOf("paused", "permission_required")) View.VISIBLE else View.GONE
                    }
                }
                content.addView(whatsappSetting)
                content.addView(body("Logs call events when WhatsApp shares a caller number. Missing direction and timing stay marked as unavailable."))
                val tracking = com.shvya.callintelligence.calls.RecorderController
                    .preferences(this@MainActivity, accountId).getString("whatsapp_tracking_status", "off")
                content.addView(body(when (tracking) {
                    "caller_number_unavailable" -> "Some calls could not be linked because WhatsApp did not share a caller number."
                    "direction_unavailable" -> "A call was detected without incoming or outgoing details."
                    "call_end_unavailable" -> "A call notification disappeared without a confirmed call end."
                    "save_failed" -> "Some call events are waiting to be saved. Send diagnostics if this continues."
                    "tracking" -> "WhatsApp call activity detected."
                    else -> "Waiting for WhatsApp call activity."
                }))
                val whatsappStatus = WhatsAppCallListener.status(this@MainActivity)
                content.addView(body(when (whatsappStatus) {
                    "unsupported" -> "Android disables notification access on this low-memory device."
                    "work_profile" -> "Android blocks notification listeners inside work profiles."
                    "active" -> "Notification listener connected."
                    "off" -> "WhatsApp logging is off."
                    "paused" -> "Paused by your phone. Tap to fix."
                    else -> "Allow notification access to start logging."
                }))
                content.addView(accessButton)
            }
            val deviceCard = card()
            deviceCard.addView(body(Build.MANUFACTURER + " " + Build.MODEL +
                " · Android " + Build.VERSION.RELEASE))
            deviceCard.addView(body(
                if (packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY))
                    "SIM call tracking requires phone and call-log access."
                else "This device does not report telephony support. CRM access remains available."
            ))
            deviceCard.addView(sectionTitle("Recording import"))
            if (accountId != null && Build.VERSION.SDK_INT >= 30) {
                val recorderPrefs = com.shvya.callintelligence.calls.RecorderController
                    .preferences(this@MainActivity, accountId)
                val capture = Switch(this@MainActivity).apply {
                    text = "Record calls with paired recorder"
                    isChecked = recorderPrefs.getBoolean("enabled", false)
                    minHeight = dp(64)
                }
                deviceCard.addView(capture)
                deviceCard.addView(secondaryButton("Review saved recordings").apply {
                    setOnClickListener { reviewRecorderAudio() }
                })
                deviceCard.addView(body("Recording status: " +
                    recorderPrefs.getString("status", "disabled").orEmpty().replace('_', ' ')))
                capture.setOnCheckedChangeListener { _, enabled ->
                    if (auth.readSession().generation != settingsSession.generation) return@setOnCheckedChangeListener
                    if (enabled) {
                        AlertDialog.Builder(this@MainActivity).setTitle("Enable call recording?")
                            .setMessage("Shvya will request both sides of SIM calls and identifiable WhatsApp calls through the paired recorder. " +
                                "Recordings upload to your organisation. Inform call participants and follow applicable consent requirements. " +
                                "Your phone may block call audio. Pair this phone below before recording.")
                            .setNegativeButton("Cancel") { _, _ -> capture.isChecked = false }
                            .setOnCancelListener { capture.isChecked = false }
                            .setPositiveButton("Enable") { _, _ ->
                                com.shvya.callintelligence.calls.RecorderController.initialize(this@MainActivity, accountId)
                                recorderPrefs.edit().putBoolean("enabled", true).commit()
                                TrackingScheduler.activate(this@MainActivity)
                                lifecycleScope.launch(Dispatchers.IO) {
                                    runCatching {
                                        com.shvya.callintelligence.calls.RecorderController
                                            .recover(this@MainActivity, accountId)
                                    }
                                }
                            }.show()
                    } else {
                        recorderPrefs.edit().putBoolean("enabled", false).commit()
                        lifecycleScope.launch(Dispatchers.IO) {
                            runCatching {
                                com.shvya.callintelligence.calls.RecorderController.exchange(
                                    this@MainActivity, accountId, "shutdown",
                                ) { it.readUTF() }
                            }
                        }
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= 30) {
                deviceCard.addView(secondaryButton("Pair this phone").apply {
                    setOnClickListener {
                        val pairingState = getSharedPreferences("shvya_pairing_status", MODE_PRIVATE)
                        val pairedHost = pairingState.getString("paired_host", "").orEmpty()
                        if (pairingState.getString("status", "") == "paired_connection_required" && pairedHost.isNotBlank()) {
                            showWirelessConnectionDialog(pairedHost)
                            return@setOnClickListener
                        }
                        val form = dialogContent()
                        val endpoint = field("IP address & port (for example 192.168.1.5:37001)")
                        val code = field("Six-digit Wi-Fi pairing code").apply {
                            inputType = InputType.TYPE_CLASS_NUMBER
                            filters = arrayOf(android.text.InputFilter.LengthFilter(6))
                        }
                        form.addView(body("Open Developer options → Wireless debugging → Pair device with pairing code. " +
                            "Keep that Android dialog open using split screen, then enter its IP address & port and Wi-Fi pairing code. " +
                            "Shvya finds the separate connection port automatically."))
                        listOf(endpoint, code).forEach { form.addView(it) }
                        val setup = AlertDialog.Builder(this@MainActivity)
                            .setTitle("Pair Shvya with this phone")
                            .setView(form).setNegativeButton("Cancel", null)
                            .setPositiveButton("Pair", null).create()
                        setup.setOnShowListener {
                            setup.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                                val address = try {
                                    com.shvya.callintelligence.calls.PairingEndpoint.parse(endpoint.text.toString())
                                } catch (exc: IllegalArgumentException) {
                                    endpoint.error = exc.message
                                    return@setOnClickListener
                                }
                                val pin = code.text.toString().trim()
                                if (!pin.matches(Regex("[0-9]{6}"))) {
                                    code.error = "Enter the six-digit Wi-Fi pairing code"
                                    return@setOnClickListener
                                }
                                val button = setup.getButton(AlertDialog.BUTTON_POSITIVE)
                                button.isEnabled = false
                                lifecycleScope.launch {
                                    try {
                                        val connected = com.shvya.callintelligence.calls.WirelessPairing
                                            .pairPhone(this@MainActivity, address.host, address.port, pin)
                                        setup.dismiss()
                                        if (connected) toast("Phone paired and connection verified")
                                        else showWirelessConnectionDialog(address.host)
                                    } catch (exc: kotlinx.coroutines.CancellationException) {
                                        throw exc
                                    } catch (exc: Exception) {
                                        toast(exc.message ?: "Pairing failed. Check the address and current pairing code.")
                                    } finally {
                                        code.text.clear()
                                        button.isEnabled = true
                                    }
                                }
                            }
                        }
                        setup.show()
                    }
                })
            }
            deviceCard.addView(body("Enable recording in your phone's recorder, then select its audio folder. " +
                "Shvya uploads recordings when the filename contains the caller number and the time and duration match one answered call. " +
                "Files must be under 16 MB. Other recordings can be attached from call details."))
            if (accountId != null) {
                val recordingPrefs = RecordingFolder.preferences(this@MainActivity, accountId)
                deviceCard.addView(body(recordingPrefs.getString("status", "No recording folder selected").orEmpty()))
                deviceCard.addView(secondaryButton("Select recording folder").apply {
                    setOnClickListener {
                        folderSession = auth.readSession().generation
                        recordingFolderPicker.launch(null)
                        dialog.dismiss()
                    }
                })
                if (!recordingPrefs.getString("folder", "").isNullOrBlank()) {
                    deviceCard.addView(secondaryButton("Check recordings now").apply {
                        setOnClickListener {
                            RecordingFolder.schedule(this@MainActivity, accountId)
                            toast("Recording check requested")
                        }
                    })
                    deviceCard.addView(quietButton("Disconnect recording folder").apply {
                        setOnClickListener {
                            recordingPrefs.edit().remove("folder").putString("status", "Recording import disabled").commit()
                            toast("Recording import disabled")
                            dialog.dismiss()
                        }
                    })
                }
            }
            deviceCard.addView(statusLine("Call access", essentialPermissionsGranted()))
            deviceCard.addView(statusLine(
                if (pendingSyncCount == 0) "All activity synced" else pendingSyncCount.toString() + " items waiting to sync",
                pendingSyncCount == 0,
            ))
            deviceCard.addView(space(10))
            deviceCard.addView(secondaryButton("Sync now").apply {
                setOnClickListener {
                    requestSync(this)
                }
            })
            deviceCard.addView(secondaryButton("Send diagnostics").apply {
                setOnClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Send diagnostics to Shvya?")
                        .setMessage("Share app version, call access, device status and sync counts with Shvya support.")
                        .setNegativeButton("Cancel", null)
                        .setPositiveButton("Send") { _, _ -> sendDeviceDiagnostics() }
                        .show()
                }
            })
            content.addView(deviceCard)
            content.addView(space(10))
            val deviceActions = LinearLayout(this@MainActivity)
            deviceActions.addView(quietButton("Permissions").apply {
                setOnClickListener { permissionLauncher.launch(requiredPermissions()) }
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(8) })
            deviceActions.addView(quietButton("Background access").apply {
                setOnClickListener { requestBatteryOptimizationExemption() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            content.addView(deviceActions)

            content.addView(space(24))
            content.addView(sectionTitle("Account"))
            val account = data?.optJSONObject("account")
            val accountDetails = listOf(
                account?.optString("name").orEmpty(),
                account?.optString("email").orEmpty().ifBlank { auth.email },
                account?.optString("organization").orEmpty(),
            ).filter { it.isNotBlank() }.joinToString("\n")
            content.addView(body(accountDetails.ifBlank { "Signed in to SHVYA" }).apply {
                setTextColor(ink)
                setPadding(0, dp(6), 0, dp(10))
            })
            content.addView(secondaryButton("Open web dashboard").apply {
                setOnClickListener {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(
                        BuildConfig.SHVYA_BASE_URL.trimEnd('/') + "/dashboard/call-intelligence/?section=analytics"
                    )))
                }
            })
            content.addView(body("App version " + BuildConfig.VERSION_NAME).apply {
                textSize = 12f
                setPadding(0, dp(10), 0, dp(6))
            })
            val release = data?.optJSONObject("release")
            if (release != null && release.optInt("version_code") > BuildConfig.VERSION_CODE) {
                val download = Uri.parse(release.optString("download_url"))
                val origin = Uri.parse(BuildConfig.SHVYA_BASE_URL)
                if (download.scheme == "https" && download.host == origin.host &&
                    download.port == origin.port && download.userInfo == null) {
                    content.addView(secondaryButton("Download SHVYA update").apply {
                        setOnClickListener {
                            runCatching { startActivity(Intent(Intent.ACTION_VIEW, download)) }
                                .onFailure { toast("Could not open the SHVYA download.") }
                        }
                    })
                }
            }
            content.addView(quietButton("Sign out").apply { setOnClickListener {
                AlertDialog.Builder(this@MainActivity).setTitle("Sign out?")
                    .setMessage("Call tracking will stop on this device until you sign in again.")
                    .setNegativeButton("Cancel", null).setPositiveButton("Sign out") { _, _ ->
                        stopService(Intent(this@MainActivity, CallTrackingService::class.java))
                        WorkManager.getInstance(this@MainActivity).cancelAllWork()
                        auth.clear(); reauthenticate = false; dialog.dismiss(); render()
                    }.show()
            } })
        }
    }

    private fun addLead() {
        leadFormOpen = true
        showLeadForm()
    }

    private fun showLeadForm() {
        val version = ++renderVersion
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(canvas)
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(22), dp(10), dp(22), dp(10))
            setBackgroundColor(Color.WHITE)
        }
        header.addView(quietButton("‹  Back").apply {
            setOnClickListener {
                leadFormOpen = false
                leadPrefillName = ""
                leadPrefillPhone = ""
                render()
            }
        })
        header.addView(sectionTitle("Add lead").apply {
            textSize = 18f; gravity = Gravity.CENTER; setPadding(0, 0, 0, 0)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        header.addView(View(this), LinearLayout.LayoutParams(dp(66), dp(1)))
        shell.addView(header)
        shell.addView(divider())

        val content = page()
        content.addView(loadingCard("Preparing your lead form…"))
        shell.addView(ScrollView(this).apply { addView(content) }, LinearLayout.LayoutParams(-1, 0, 1f))
        shell.addView(divider())
        val footer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(12), dp(22), dp(12))
            setBackgroundColor(Color.WHITE)
        }
        val submit = primaryButton("Create lead").apply { isEnabled = false }
        footer.addView(submit)
        shell.addView(footer)
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = safeInsets(insets)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(shell)
        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) {
                runCatching { ApiClient(this@MainActivity).authorizedGet(apiPath + "leads/") }.getOrNull()
            }
            if (version != renderVersion || !leadFormOpen || isFinishing) return@launch
            content.removeAllViews()
            val data = if (response?.successful == true) runCatching { JSONObject(response.body) }.getOrNull() else null
            if (data == null) {
                content.addView(emptyCard("Form unavailable", "Check your connection and try again."))
                content.addView(space(12))
                content.addView(secondaryButton("Retry").apply { setOnClickListener { showLeadForm() } })
            } else {
                buildLeadForm(content, data, submit)
            }
        }
    }

    private fun leadField(container: LinearLayout, label: String, input: EditText) {
        container.addView(fieldLabel(label))
        container.addView(space(8))
        container.addView(input)
        container.addView(space(20))
    }

    private fun buildLeadForm(content: LinearLayout, data: JSONObject, submit: Button) {
        val formSession = auth.readSession()
        val pipelines = data.optJSONArray("pipelines") ?: org.json.JSONArray()
        content.addView(kicker(data.optString("organization_name").uppercase(Locale.getDefault())))
        content.addView(title("New lead").apply { textSize = 34f })
        content.addView(body("Add the details your team needs to follow up."))
        content.addView(space(25))
        if (pipelines.length() == 0) {
            content.addView(emptyCard("No pipeline available", "Ask your organization admin to assign an active pipeline before creating leads."))
            return
        }

        val details = card()
        details.addView(sectionTitle("Contact details").apply { textSize = 20f })
        details.addView(space(18))
        val name = field("Lead name").apply { setText(leadPrefillName) }
        val phone = field("+91 98765 43210").apply {
            inputType = InputType.TYPE_CLASS_PHONE
            setText(leadPrefillPhone)
        }
        val email = field("Email address").apply { inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS }
        leadField(details, "Name *", name)
        leadField(details, "Phone number *", phone)
        leadField(details, "Email", email)
        content.addView(details)
        content.addView(space(16))

        val routing = card()
        routing.addView(sectionTitle("Pipeline & stage").apply { textSize = 20f })
        routing.addView(space(18))
        var pipelineIndex = (0 until pipelines.length()).firstOrNull {
            pipelines.getJSONObject(it).optString("id") == data.optString("default_pipeline_id")
        } ?: 0
        var stageIndex = 0
        val pipelineButton = secondaryButton("")
        val stageButton = secondaryButton("")
        fun refreshSelection() {
            val pipeline = pipelines.getJSONObject(pipelineIndex)
            pipelineButton.text = pipeline.optString("name") + "  ⌄"
            val stages = pipeline.optJSONArray("stages") ?: org.json.JSONArray()
            stageButton.isEnabled = stages.length() > 0
            stageButton.text = if (stages.length() > 0) stages.getJSONObject(stageIndex).optString("name") + "  ⌄" else "No active stages"
        }
        refreshSelection()
        pipelineButton.setOnClickListener {
            val names = Array(pipelines.length()) { pipelines.getJSONObject(it).optString("name") }
            AlertDialog.Builder(this).setTitle("Choose pipeline").setItems(names) { _, index ->
                pipelineIndex = index; stageIndex = 0; refreshSelection()
            }.show()
        }
        stageButton.setOnClickListener {
            val stages = pipelines.getJSONObject(pipelineIndex).getJSONArray("stages")
            val names = Array(stages.length()) { stages.getJSONObject(it).optString("name") }
            AlertDialog.Builder(this).setTitle("Choose stage").setItems(names) { _, index ->
                stageIndex = index; refreshSelection()
            }.show()
        }
        routing.addView(fieldLabel("Pipeline *")); routing.addView(space(8)); routing.addView(pipelineButton)
        routing.addView(space(20))
        routing.addView(fieldLabel("Stage *")); routing.addView(space(8)); routing.addView(stageButton)
        content.addView(routing)
        content.addView(space(16))

        val attributeInputs = mutableMapOf<String, () -> String>()
        val definitions = data.optJSONArray("attributes") ?: org.json.JSONArray()
        if (definitions.length() > 0) {
            val attributesCard = card()
            attributesCard.addView(sectionTitle("Additional attributes").apply { textSize = 20f })
            attributesCard.addView(space(18))
            for (i in 0 until definitions.length()) {
                val definition = definitions.getJSONObject(i)
                val key = definition.getString("key")
                val label = definition.getString("name")
                when (definition.optString("field_type")) {
                    "option" -> {
                        var selected = ""
                        val options = definition.optJSONArray("options") ?: org.json.JSONArray()
                        val button = secondaryButton("Select $label  ⌄")
                        button.setOnClickListener {
                            val names = Array(options.length()) { options.getString(it) }
                            AlertDialog.Builder(this).setTitle(label).setItems(names) { _, index ->
                                selected = names[index]; button.text = selected + "  ⌄"
                            }.show()
                        }
                        attributeInputs[key] = { selected }
                        attributesCard.addView(fieldLabel(label)); attributesCard.addView(space(8)); attributesCard.addView(button)
                        attributesCard.addView(space(20))
                    }
                    "date", "datetime" -> {
                        var selected = ""
                        val button = secondaryButton("Select $label  ⌄")
                        button.setOnClickListener {
                            val now = Calendar.getInstance()
                            DatePickerDialog(this, { _, year, month, day ->
                                val date = String.format(Locale.US, "%04d-%02d-%02d", year, month + 1, day)
                                if (definition.optString("field_type") == "datetime") {
                                    TimePickerDialog(this, { _, hour, minute ->
                                        selected = String.format(Locale.US, "%sT%02d:%02d", date, hour, minute)
                                        button.text = "$date  " + String.format(Locale.US, "%02d:%02d", hour, minute)
                                    }, now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE), false).show()
                                } else { selected = date; button.text = date }
                            }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).show()
                        }
                        attributeInputs[key] = { selected }
                        attributesCard.addView(fieldLabel(label)); attributesCard.addView(space(8)); attributesCard.addView(button)
                        attributesCard.addView(space(20))
                    }
                    else -> {
                        val input = field(label)
                        if (definition.optString("field_type") == "numeric") {
                            input.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
                        }
                        attributeInputs[key] = { input.text.toString().trim() }
                        leadField(attributesCard, label, input)
                    }
                }
            }
            content.addView(attributesCard)
            content.addView(space(16))
        }
        val notesCard = card()
        notesCard.addView(sectionTitle("Notes").apply { textSize = 20f })
        notesCard.addView(space(12))
        val notes = field("What should your team know?").apply {
            minLines = 4; gravity = Gravity.TOP
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        notesCard.addView(notes)
        content.addView(notesCard)
        content.addView(space(24))
        val message = body("").apply { setTextColor(Color.rgb(204, 79, 65)) }
        content.addView(message)
        submit.isEnabled = true
        submit.setOnClickListener {
            val pipeline = pipelines.getJSONObject(pipelineIndex)
            val stages = pipeline.optJSONArray("stages") ?: org.json.JSONArray()
            if (name.text.isBlank() || phone.text.isBlank() || stages.length() == 0) {
                message.text = "Enter a name and phone number, then choose an active stage."
                return@setOnClickListener
            }
            submit.isEnabled = false
            message.text = ""
            val attributes = JSONObject()
            attributeInputs.forEach { (key, value) -> attributes.put(key, value()) }
            val payload = JSONObject()
                .put("name", name.text.toString().trim())
                .put("phone", phone.text.toString().trim())
                .put("email", email.text.toString().trim())
                .put("notes", notes.text.toString().trim())
                .put("pipeline_id", pipeline.getString("id"))
                .put("stage_id", stages.getJSONObject(stageIndex).getString("id"))
                .put("attributes", attributes)
            lifecycleScope.launch {
                val response = withContext(Dispatchers.IO) {
                    runCatching { ApiClient(this@MainActivity, formSession).authorizedPost(apiPath + "leads/", payload) }.getOrNull()
                }
                if (!leadFormOpen || isFinishing || auth.readSession().generation != formSession.generation) return@launch
                if (response?.successful == true) {
                    toast("Lead added to CRM")
                    leadFormOpen = false
                    leadPrefillName = ""
                    leadPrefillPhone = ""
                    selectedTab = "leads"
                    render()
                } else {
                    submit.isEnabled = true
                    message.text = if (response?.code == 409) "This number is already in your CRM."
                    else runCatching { JSONObject(response?.body ?: "").optString("detail") }.getOrNull()
                        .orEmpty().ifBlank { "Could not create lead. Check the details and retry." }
                }
            }
        }
    }

    private fun loadInto(content: LinearLayout, version: Int, request: () -> com.shvya.callintelligence.net.ApiResponse, loaded: (JSONObject) -> Unit) {
        content.addView(loadingCard("Updating your workspace…"))
        val requestGeneration = auth.readSession().generation
        lifecycleScope.launch {
            val response = withContext(Dispatchers.IO) { runCatching { request() }.getOrNull() }
            if (version != renderVersion || auth.readSession().generation != requestGeneration || isFinishing || isDestroyed) return@launch
            content.removeAllViews()
            val data = if (response?.successful == true) runCatching { JSONObject(response.body) }.getOrNull() else null
            if (data != null && runCatching { loaded(data) }.isSuccess) return@launch
            content.removeAllViews()
            if (!auth.canTrack()) {
                content.addView(connectionNotice())
            } else {
                val message = when (response?.code) {
                    403 -> "Your account does not have access to this view. Contact your administrator."
                    429 -> "SHVYA is receiving a lot of requests. Please try again shortly."
                    else -> "We couldn't update this view. Check your connection and try again. Activity saved on this device remains available for sync."
                }
                content.addView(emptyCard("Let's try that again", message))
                content.addView(space(12))
                content.addView(secondaryButton("Retry").apply { setOnClickListener { render() } })
            }
        }
    }

    private fun loadingCard(label: String): LinearLayout = card().apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(88)
        addView(ProgressBar(this@MainActivity).apply {
            indeterminateTintList = ColorStateList.valueOf(blue)
            contentDescription = "Loading"
        }, LinearLayout.LayoutParams(dp(22), dp(22)))
        addView(body(label).apply { setPadding(0, 0, 0, 0) },
            LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(14) })
    }

    private fun metricRow(values: List<Pair<String, Int>>): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val columns = if (resources.configuration.screenWidthDp < 360 || resources.configuration.fontScale > 1.15f) 2 else 4
        values.chunked(columns).forEachIndexed { rowIndex, group ->
            if (rowIndex > 0) addView(space(14))
            val row = LinearLayout(this@MainActivity).apply { gravity = Gravity.TOP }
            group.forEachIndexed { index, (label, value) ->
                row.addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(dp(2), dp(3), dp(2), dp(3))
                    addView(TextView(this@MainActivity).apply {
                        text = value.toString()
                        textSize = 28f
                        gravity = Gravity.CENTER
                        typeface = mediumFont
                        letterSpacing = -.04f
                        setTextColor(when (label) {
                            "Missed", "Overdue" -> if (value > 0) red else ink
                            "Upcoming", "Answered" -> green
                            else -> ink
                        })
                        includeFontPadding = false
                    })
                    addView(body(label).apply {
                        textSize = 11f
                        gravity = Gravity.CENTER
                        setPadding(0, dp(7), 0, 0)
                    })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                if (index < group.lastIndex) row.addView(View(this@MainActivity).apply {
                    setBackgroundColor(line)
                }, LinearLayout.LayoutParams(dp(1), dp(42)).apply { topMargin = dp(4) })
            }
            addView(row)
        }
    }

    private fun outcome(label: String, count: Int, tint: Int): TextView = TextView(this).apply {
        text = "$label  $count"
        textSize = 13f
        setTextColor(tint)
        setTypeface(typeface, Typeface.BOLD)
        gravity = Gravity.CENTER
    }

    private fun divider(): View = View(this).apply {
        setBackgroundColor(line)
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    private fun sectionHeader(heading: String, action: String): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(48)
        addView(sectionTitle(heading).apply { textSize = 19f; setPadding(0, 0, dp(8), 0) },
            LinearLayout.LayoutParams(0, -2, 1f))
        addView(TextView(this@MainActivity).apply {
            text = action
            textSize = 13f
            typeface = mediumFont
            includeFontPadding = false
            setTextColor(blue)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(4), 0, dp(4), 0)
        })
    }

    private fun iconBadge(drawable: Int, tint: Int, backgroundColor: Int): ImageView = ImageView(this).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(tint)
        setPadding(dp(12), dp(12), dp(12), dp(12))
        background = rounded(backgroundColor, 15f)
        layoutParams = LinearLayout.LayoutParams(dp(46), dp(46))
    }

    private fun iconAction(drawable: Int, description: String): ImageView = ImageView(this).apply {
        setImageResource(drawable)
        imageTintList = ColorStateList.valueOf(blue)
        setPadding(dp(13), dp(13), dp(13), dp(13))
        isFocusable = true
        contentDescription = description
        background = RippleDrawable(ColorStateList.valueOf(Color.rgb(210, 223, 241)),
            rounded(Color.rgb(235, 242, 251), 17f), null)
        layoutParams = LinearLayout.LayoutParams(dp(48), dp(48))
    }

    private fun pagination(hasNext: Boolean): LinearLayout = LinearLayout(this).apply {
        gravity = Gravity.CENTER
        if (pageNumber > 1) addView(quietButton("Previous").apply { setOnClickListener { pageNumber--; render() } })
        addView(body("Page $pageNumber").apply { setPadding(dp(14), 0, dp(14), 0) })
        if (hasNext) addView(quietButton("Next").apply { setOnClickListener { pageNumber++; render() } })
    }

    private fun emptyCard(heading: String, text: String): LinearLayout = card().apply {
        gravity = Gravity.CENTER
        setPadding(dp(30), dp(38), dp(30), dp(38))
        addView(iconBadge(R.drawable.ic_phone_outline, blue, Color.rgb(236, 244, 255)))
        addView(space(20))
        addView(sectionTitle(heading).apply { textSize = 21f; gravity = Gravity.CENTER })
        addView(body(text).apply { gravity = Gravity.CENTER })
    }

    private fun setDashboardPage(content: LinearLayout) {
        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(canvas)
        }
        val toolbar = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(68)
            setPadding(dp(20), dp(10), dp(14), dp(8))
        }
        toolbar.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_shvya)
            contentDescription = "SHVYA"
        }, LinearLayout.LayoutParams(dp(32), dp(32)))
        toolbar.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle("SHVYA").apply {
                textSize = 13f
                letterSpacing = .12f
                setPadding(0, 0, 0, 0)
            })
            addView(body("Call Intelligence").apply {
                textSize = 11f
                setPadding(0, dp(3), 0, 0)
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(9) })
        toolbar.addView(iconAction(R.drawable.ic_refresh_outline, "Refresh current page").apply {
            background = RippleDrawable(ColorStateList.valueOf(line), rounded(Color.TRANSPARENT, 24f), null)
            setOnClickListener { render() }
        })
        toolbar.addView(iconAction(R.drawable.ic_settings_outline, "Settings").apply {
            background = RippleDrawable(ColorStateList.valueOf(line), rounded(Color.WHITE, 24f), null)
            setOnClickListener { showSettings() }
        })
        shell.addView(toolbar)
        shell.addView(ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
            addView(content)
        }, LinearLayout.LayoutParams(-1, 0, 1f))
        val nav = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(7), dp(6), dp(7))
            background = roundedStroke(Color.WHITE, 26f, line)
            elevation = dp(3).toFloat()
        }
        listOf(
            Triple("today", "Today", R.drawable.ic_home_outline),
            Triple("calls", "Calls", R.drawable.ic_phone_outline),
            Triple("followups", "Follow-ups", R.drawable.ic_bell_outline),
            Triple("leads", "Leads", R.drawable.ic_people_outline),
        ).forEach { (key, label, drawable) ->
            val active = selectedTab == key
            val item = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = dp(60)
                setPadding(dp(2), dp(6), dp(2), dp(6))
                contentDescription = label
                isSelected = active
                isFocusable = true
                background = RippleDrawable(
                    ColorStateList.valueOf(blueWash),
                    rounded(if (active) blueWash else Color.TRANSPARENT, 20f), null,
                )
                addView(ImageView(this@MainActivity).apply {
                    setImageResource(drawable)
                    imageTintList = ColorStateList.valueOf(if (active) blue else muted)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, LinearLayout.LayoutParams(dp(23), dp(23)))
                addView(TextView(this@MainActivity).apply {
                    text = label
                    textSize = 11f
                    includeFontPadding = false
                    gravity = Gravity.CENTER
                    setPadding(0, dp(6), 0, 0)
                    typeface = if (active) mediumFont else regularFont
                    setTextColor(if (active) blue else muted)
                })
                setOnClickListener {
                    if (selectedTab != key) { selectedTab = key; pageNumber = 1; render() }
                }
            }
            nav.addView(item, LinearLayout.LayoutParams(0, -2, 1f).apply {
                leftMargin = dp(2); rightMargin = dp(2)
            })
        }
        shell.addView(nav, LinearLayout.LayoutParams(-1, -2).apply {
            leftMargin = dp(16); rightMargin = dp(16); topMargin = dp(3); bottomMargin = dp(10)
        })
        ViewCompat.setOnApplyWindowInsetsListener(shell) { view, insets ->
            val bars = safeInsets(insets)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(shell)
    }

    private fun callFilterLabel(): String = when (callFilter) {
        "answered" -> "Answered"
        "missed" -> "Missed"
        "followup" -> "Needs follow-up"
        "incoming" -> "Incoming"
        "outgoing" -> "Outgoing"
        "linked" -> "CRM leads"
        "unknown" -> "No CRM lead"
        else -> "All calls"
    }

    private fun callDateLabel(): String = when {
        dateFrom.isBlank() -> "All dates"
        dateFrom == dateTo -> dateFrom
        else -> dateFrom + " – " + dateTo
    }

    private fun showCallFilterPicker() {
        val options = listOf(
            "all" to "All calls",
            "answered" to "Answered",
            "missed" to "Missed",
            "followup" to "Needs follow-up",
            "incoming" to "Incoming",
            "outgoing" to "Outgoing",
            "linked" to "CRM leads",
            "unknown" to "No CRM lead",
        )
        AlertDialog.Builder(this)
            .setTitle("Filter calls")
            .setItems(options.map { it.second }.toTypedArray()) { _, which ->
                callFilter = options[which].first
                pageNumber = 1
                render()
            }
            .show()
    }

    private fun showCallDatePicker() {
        val options = arrayOf("All dates", "Today", "Last 7 days", "Custom range")
        AlertDialog.Builder(this)
            .setTitle("Call dates")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        dateFrom = ""
                        dateTo = ""
                        pageNumber = 1
                        render()
                    }
                    1 -> {
                        val value = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
                        dateFrom = value
                        dateTo = value
                        pageNumber = 1
                        render()
                    }
                    2 -> {
                        val cal = Calendar.getInstance()
                        dateTo = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                        cal.add(Calendar.DAY_OF_YEAR, -6)
                        dateFrom = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)
                        pageNumber = 1
                        render()
                    }
                    else -> pickDate("From date") { start ->
                        pickDate("To date") { end ->
                            if (end < start) {
                                toast("End date must follow the start date.")
                            } else {
                                dateFrom = start
                                dateTo = end
                                pageNumber = 1
                                render()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun pickDate(label: String, chosen: (String) -> Unit) {
        val now = Calendar.getInstance()
        DatePickerDialog(this, { _, y, m, d -> chosen(String.format(Locale.US, "%04d-%02d-%02d", y, m + 1, d)) }, now.get(Calendar.YEAR), now.get(Calendar.MONTH), now.get(Calendar.DAY_OF_MONTH)).apply { setTitle(label); show() }
    }

    private fun formatDurationSeconds(value: Int): String {
        val seconds = value.coerceAtLeast(0)
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        return when {
            hours > 0 -> hours.toString() + "h " + minutes + "m"
            minutes > 0 -> minutes.toString() + "m"
            else -> seconds.toString() + "s"
        }
    }

    private fun formatDate(value: String): String = try {
        val timestamp = ServerTimestamp.parseMillis(value)
        if (timestamp == null) value else SimpleDateFormat("d MMM, h:mm a", Locale.getDefault()).format(Date(timestamp))
    } catch (_: Exception) { value }

    private fun dial(phone: String) {
        runCatching { startActivity(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", phone, null))) }
            .onFailure { toast("No phone app is available.") }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun essentialPermissionsGranted(): Boolean =
        permissionGranted(Manifest.permission.READ_PHONE_STATE) &&
            permissionGranted(Manifest.permission.READ_CALL_LOG)

    private fun requiredPermissions(): Array<String> {
        val result = mutableListOf(
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.READ_CONTACTS,
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            result += Manifest.permission.READ_PHONE_NUMBERS
        }
        if (Build.VERSION.SDK_INT >= 33) {
            result += Manifest.permission.POST_NOTIFICATIONS
        }
        return result.toTypedArray()
    }

    private fun permissionGranted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

    private fun requestBatteryOptimizationExemption() {
        val power = getSystemService(POWER_SERVICE) as PowerManager
        if (power.isIgnoringBatteryOptimizations(packageName)) return
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:" + packageName)
                }
            )
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }

    private fun safeInsets(insets: WindowInsetsCompat) =
        insets.getInsets(
            WindowInsetsCompat.Type.systemBars() or
                WindowInsetsCompat.Type.displayCutout() or
                WindowInsetsCompat.Type.ime()
        )

    private fun page(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
            setBackgroundColor(canvas)
        }

    private fun setPage(content: LinearLayout) {
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            setBackgroundColor(canvas)
            addView(content)
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = safeInsets(insets)
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(scroll)
    }

    private fun card(): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = roundedStroke(
                color = Color.WHITE,
                radius = 22f,
                strokeColor = line,
            )
            foreground = RippleDrawable(ColorStateList.valueOf(Color.argb(18, 29, 92, 224)), null, rounded(Color.WHITE, 22f))
            elevation = 0f
        }

    private fun dialogContent(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(12), dp(20), dp(24))
        setBackgroundColor(canvas)
    }

    private fun kicker(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 10f
            includeFontPadding = false
            setTextColor(muted)
            typeface = mediumFont
            letterSpacing = .12f
        }

    private fun title(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 34f
            includeFontPadding = false
            setTextColor(ink)
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            letterSpacing = -.035f
            setPadding(0, dp(8), 0, dp(3))
        }

    private fun sectionTitle(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 16f
            includeFontPadding = false
            setTextColor(ink)
            typeface = mediumFont
            letterSpacing = -.01f
            setPadding(0, 0, 0, dp(3))
        }

    private fun body(text: String): TextView =
        TextView(this).apply {
            this.text = text
            textSize = 14f
            includeFontPadding = false
            typeface = regularFont
            setTextColor(muted)
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(4), 0, 0)
        }

    private fun fieldLabel(label: String): TextView = TextView(this).apply {
        text = label
        textSize = 13f
        includeFontPadding = false
        typeface = mediumFont
        setTextColor(ink)
    }

    private fun humanLeadAttributes(lead: JSONObject): List<Pair<String, String>> {
        val result = mutableListOf<Pair<String, String>>()
        val details = lead.optJSONArray("attribute_details")
        if (details != null) {
            for (i in 0 until details.length()) {
                val row = details.optJSONObject(i) ?: continue
                val label = row.optString("name").trim()
                val rawValue = row.optString("value").trim()
                val value = formatLeadAttributeValue(row.optString("field_type"), rawValue)
                if (label.isNotBlank() && value.isNotBlank()) {
                    result.add(label to value)
                }
            }
            return result
        }

        // Backward-compatible fallback for an older backend. Keep it conservative:
        // never show nested JSON or technical/system-looking keys.
        val attributes = lead.optJSONObject("attributes") ?: return result
        val keys = attributes.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (!isHumanLeadAttributeKey(key)) continue
            val raw = attributes.opt(key)
            if (raw is JSONObject || raw is org.json.JSONArray) continue
            val value = raw?.toString()?.trim().orEmpty()
            if (value.isBlank() || value.equals("null", ignoreCase = true)) continue
            if (looksLikeJson(value)) continue
            result.add(humanizeAttributeKey(key) to value)
        }
        return result
    }

    private fun formatLeadAttributeValue(fieldType: String, rawValue: String): String {
        if (rawValue.isBlank() || looksLikeJson(rawValue)) return ""
        return when (fieldType) {
            "date" -> try {
                val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(rawValue)
                if (parsed == null) rawValue else SimpleDateFormat("d MMM yyyy", Locale.getDefault()).format(parsed)
            } catch (_: Exception) {
                rawValue
            }
            "datetime" -> formatDate(rawValue)
            else -> rawValue
        }
    }

    private fun looksLikeJson(value: String): Boolean {
        val trimmed = value.trim()
        if (!(trimmed.startsWith("{") || trimmed.startsWith("["))) return false
        return runCatching {
            if (trimmed.startsWith("{")) JSONObject(trimmed) else org.json.JSONArray(trimmed)
            true
        }.getOrDefault(false)
    }

    private fun isHumanLeadAttributeKey(key: String): Boolean {
        val normalized = key.trim().lowercase(Locale.US)
        if (normalized.isBlank() || normalized.startsWith("_") || normalized.endsWith("_id")) return false
        if (normalized in setOf(
                "id", "uuid", "created_at", "updated_at", "organization_id",
                "pipeline_id", "stage_id", "owner_id", "user_id", "booked_at"
            )) return false
        return listOf("metadata", "payload", "trace", "internal", "raw_json", "system_")
            .none { normalized.contains(it) }
    }

    private fun humanizeAttributeKey(key: String): String =
        key.replace('_', ' ')
            .replace('-', ' ')
            .trim()
            .split(Regex("\\s+"))
            .filter { it.isNotBlank() }
            .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }

    private fun priorityButton(active: Boolean): LinearLayout =
        LinearLayout(this).apply {
            gravity = Gravity.CENTER
            minimumHeight = dp(50)
            isClickable = true
            isFocusable = true
            contentDescription = if (active) "Remove from priority leads" else "Add to priority leads"
            val fill = if (active) Color.rgb(255, 247, 224) else Color.rgb(247, 248, 250)
            val ripple = if (active) Color.rgb(244, 218, 155) else Color.rgb(222, 226, 232)
            background = RippleDrawable(
                ColorStateList.valueOf(ripple),
                roundedStroke(
                    color = fill,
                    radius = 15f,
                    strokeColor = if (active) Color.rgb(239, 205, 121) else Color.rgb(226, 230, 235),
                ),
                null,
            )
            addView(TextView(this@MainActivity).apply {
                text = "★"
                textSize = 23f
                gravity = Gravity.CENTER
                setTextColor(
                    if (active) Color.rgb(224, 154, 25)
                    else Color.rgb(150, 157, 168)
                )
                setPadding(0, 0, dp(7), dp(1))
            })
            addView(TextView(this@MainActivity).apply {
                text = "Priority"
                textSize = 13f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(if (active) Color.rgb(116, 78, 11) else ink)
            })
        }

    private fun detailRow(label: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(12), 0, dp(12))
            addView(body(label).apply {
                textSize = 12f
                setTypeface(typeface, Typeface.BOLD)
                setPadding(0, 0, 0, 0)
            })
            addView(body(value).apply {
                textSize = 15f
                setTextColor(ink)
                setPadding(0, dp(4), 0, 0)
            })
        }

    private fun statusLine(label: String, ok: Boolean): TextView =
        TextView(this).apply {
            text = (if (ok) "✓  " else "○  ") + label
            textSize = 13f
            setTextColor(if (ok) Color.rgb(38, 132, 53) else Color.rgb(125, 125, 130))
            setPadding(0, dp(7), 0, dp(7))
        }

    private fun workspaceStatusCard(): LinearLayout = card().apply {
        val ready = essentialPermissionsGranted()
        val top = LinearLayout(this@MainActivity).apply { gravity = Gravity.CENTER_VERTICAL }
        top.addView(iconBadge(
            if (ready) R.drawable.ic_phone_outline else R.drawable.ic_settings_outline,
            if (ready) Color.rgb(35, 139, 100) else blue,
            if (ready) Color.rgb(235, 248, 242) else Color.rgb(236, 244, 255),
        ))
        top.addView(LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            addView(sectionTitle(if (ready) "Workspace ready" else "Finish mobile setup").apply {
                textSize = 18f
                setPadding(0, 0, 0, 0)
            })
            addView(body(auth.email.ifBlank { "Signed in to SHVYA" }).apply {
                textSize = 12f
                setPadding(0, dp(3), 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(13) })
        top.addView(TextView(this@MainActivity).apply {
            text = if (ready) "Connected" else "Setup"
            textSize = 11f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(if (ready) Color.rgb(35, 139, 100) else blue)
            gravity = Gravity.CENTER
            setPadding(dp(10), 0, dp(10), 0)
            minimumHeight = dp(30)
            background = rounded(
                if (ready) Color.rgb(235, 248, 242) else Color.rgb(236, 244, 255),
                15f,
            )
        })
        addView(top)
        addView(space(16))
        addView(divider())
        addView(space(13))
        addView(body(
            if (ready) "Calls sync securely in the background. Open Reminders anytime to stay on top of follow-ups."
            else "Allow phone and call-log access once. SHVYA will then keep your call activity organized automatically."
        ).apply { setPadding(0, 0, 0, 0) })
    }

    private fun loginTextField(
        hintText: String,
        inputTypeValue: Int,
        autofillHint: String? = null,
    ): Pair<LinearLayout, EditText> {
        val input = EditText(this).apply {
            hint = hintText
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(Color.rgb(142, 150, 162))
            setPadding(dp(16), 0, dp(16), 0)
            inputType = inputTypeValue
            typeface = regularFont
            isSingleLine = true
            background = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && autofillHint != null) {
                setAutofillHints(autofillHint)
            }
        }
        val shell = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            background = roundedStroke(
                color = Color.rgb(248, 249, 251),
                radius = 16f,
                strokeColor = Color.rgb(224, 228, 234),
            )
            addView(input, LinearLayout.LayoutParams(0, dp(56), 1f))
        }
        return shell to input
    }

    private fun passwordField(): Pair<LinearLayout, EditText> {
        val input = EditText(this).apply {
            hint = "Enter your password"
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(Color.rgb(142, 150, 162))
            setPadding(dp(16), 0, dp(6), 0)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            transformationMethod = PasswordTransformationMethod.getInstance()
            typeface = regularFont
            isSingleLine = true
            background = null
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                setAutofillHints(View.AUTOFILL_HINT_PASSWORD)
            }
        }
        val eye = ImageView(this).apply {
            setImageResource(R.drawable.ic_eye_outline)
            imageTintList = ColorStateList.valueOf(muted)
            contentDescription = "Show password"
            setPadding(dp(14), dp(14), dp(14), dp(14))
            isClickable = true
            isFocusable = true
            var visible = false
            setOnClickListener {
                visible = !visible
                input.transformationMethod = if (visible) {
                    HideReturnsTransformationMethod.getInstance()
                } else {
                    PasswordTransformationMethod.getInstance()
                }
                setImageResource(if (visible) R.drawable.ic_eye_off_outline else R.drawable.ic_eye_outline)
                contentDescription = if (visible) "Hide password" else "Show password"
                input.typeface = regularFont
                input.setSelection(input.text.length)
            }
        }
        val shell = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            background = roundedStroke(
                color = Color.rgb(248, 249, 251),
                radius = 16f,
                strokeColor = Color.rgb(224, 228, 234),
            )
            addView(input, LinearLayout.LayoutParams(0, dp(56), 1f))
            addView(eye, LinearLayout.LayoutParams(dp(52), dp(56)))
        }
        return shell to input
    }

    private fun statusDot(color: Int): View = View(this).apply {
        background = rounded(color, 4f)
        layoutParams = LinearLayout.LayoutParams(dp(8), dp(8))
    }

    private fun field(hintText: String): EditText =
        EditText(this).apply {
            hint = hintText
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(Color.rgb(145, 145, 150))
            setPadding(dp(16), 0, dp(16), 0)
            minHeight = dp(54)
            includeFontPadding = false
            typeface = regularFont
            background = roundedStroke(Color.WHITE, 16f, line)
        }

    private fun primaryButton(label: String): Button = actionButton(label, true)

    private fun secondaryButton(label: String): Button = actionButton(label, false)

    private fun actionButton(label: String, primary: Boolean): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        typeface = mediumFont
        includeFontPadding = false
        gravity = Gravity.CENTER
        maxLines = 2
        minHeight = dp(50)
        minimumHeight = dp(50)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(12), dp(11), dp(12), dp(11))
        stateListAnimator = null
        backgroundTintList = null
        setTextColor(ColorStateList(
            arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
            intArrayOf(Color.rgb(147, 157, 174), if (primary) Color.WHITE else blue),
        ))
        val fill = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(-android.R.attr.state_enabled), rounded(Color.rgb(228, 233, 242), 15f))
            addState(intArrayOf(), rounded(if (primary) blue else blueWash, 15f))
        }
        background = RippleDrawable(ColorStateList.valueOf(Color.rgb(182, 207, 250)), fill, null)
    }

    private fun quietButton(label: String): Button = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 13f
        typeface = mediumFont
        includeFontPadding = false
        gravity = Gravity.CENTER
        maxLines = 2
        setTextColor(blue)
        minHeight = dp(48)
        minimumHeight = dp(48)
        minWidth = 0
        minimumWidth = 0
        setPadding(dp(8), dp(9), dp(8), dp(9))
        stateListAnimator = null
        backgroundTintList = null
        background = RippleDrawable(ColorStateList.valueOf(blueWash), rounded(Color.TRANSPARENT, 12f), null)
    }

    private fun rounded(color: Int, radius: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius.toInt()).toFloat()
        }

    private fun roundedStroke(
        color: Int,
        radius: Float,
        strokeColor: Int,
        strokeWidth: Int = 1,
    ): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(radius.toInt()).toFloat()
            setStroke(dp(strokeWidth), strokeColor)
        }

    private fun space(height: Int): View =
        View(this).apply {
            layoutParams = LinearLayout.LayoutParams(1, dp(height))
        }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density).toInt()
}
