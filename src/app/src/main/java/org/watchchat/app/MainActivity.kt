package org.watchchat.app

import android.animation.ValueAnimator
import kotlin.math.abs
import android.Manifest
import android.os.Build
import android.provider.Settings
import android.app.Activity
import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.text.TextUtils
import android.util.LruCache
import android.view.Gravity
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.view.animation.LinearInterpolator
import android.graphics.Rect
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private var pool = Executors.newFixedThreadPool(3)
    @Volatile private var foregroundGeneration = 0
    private val jobGeneration = ThreadLocal<Int>()
    private val jobClient = ThreadLocal<BridgeClient>()
    private var pollFailures = 0
    private val ui = Handler(Looper.getMainLooper())
    private var desktopSetupScreenOn = false
    private val releaseDesktopSetupScreen = Runnable {
        desktopSetupScreenOn = false
        updateWatchScreen()
    }
    private val prefs by lazy { getSharedPreferences("connection", MODE_PRIVATE) }
    private val computers by lazy { ComputerProfiles(prefs) }
    private val watchControl get() = (application as WatchChatApplication).watchControl
    private val backgroundSpeech get() = (application as WatchChatApplication).backgroundSpeech
    private val taskWatch get() = (application as WatchChatApplication).taskWatch
    private var taskWatchPermissionTarget: Pair<String, String>? = null
    private var taskWatchGrantedTarget: Pair<String, String>? = null
    private var automaticAlertsPermissionPending = false
    private var taskWatchButton: TextView? = null
    private val updater = WatchUpdater(this) { refreshUpdateStatus() }
    private var lanDiscovery:LanDiscovery?=null
    private var restartLanScan: (() -> Unit)? = null
    private var pauseLanScan: (() -> Unit)? = null
    private var scanProgressAnimator: ValueAnimator? = null
    private var pairingClient:BridgeClient?=null
    private var pauseInternetConnection: (() -> Unit)?=null
    private var connectionEpoch=0
    private var pauseLanPairing: (() -> Unit)? = null
    private val ink = DragonTheme.INK
    private val muted = DragonTheme.MUTED
    private val accent = DragonTheme.ACCENT
    private val surface = DragonTheme.SURFACE
    private val backdrop = DragonTheme.NIGHT
    private val watchLayout by lazy { resources.displayMetrics.let { WatchLayout(it.widthPixels,it.heightPixels,it.density,resources.configuration.isScreenRound) } }
    private var client: BridgeClient? = null
    private var state = JSONObject()
    private var sessionId = ""
    @Volatile private var resumed = false
    private var fetching = false
    private var sending = false
    private var controlling = false
    private lateinit var headerTitles: LinearLayout
    private var approvalPopupQueued=false
    private val shownApprovals=linkedSetOf<String>()
    private var openApprovalToken = ""
    private var approvalStateLabel: TextView? = null
    private val approvalActions = mutableListOf<TextView>()
    private var editingDraft = false
    private var lastChat = ""
    private var lastSession = ""
    private var localError = ""
    private var recording: VoiceRecorder? = null
    private var voiceBusy = false
    private var player: MediaPlayer? = null
    private var speechPlayback: SpeechPlayback? = null
    private var speechDialog: Dialog? = null
    private var speechStatus: TextView? = null
    private var speechStarted = false
    private var playbackFile: File? = null
    private var playbackGeneration = 0
    private var lastSpoken = ""
    private var mode = "chat"
    private var companionAvatar: CompanionAvatar? = null
    private var companionInput: EditText? = null
    private var recordingInCompanion = false
    private var pauseCompanion: (() -> Unit)? = null
    private var companionMic: GlyphButton? = null
    private lateinit var root: FrameLayout
    private var launchAnimation: LaunchAnimationView? = null
    private var skippingLaunchTouch = false
    private lateinit var chatPage:View
    private var previewPage:View?=null
    private var openingCompanion = false
    private val backMotion by lazy { BackMotion({ overlay ?: chatPage },{
        val previous=panelHistory.peekLast()?.view
        if(previous!=null && previous.parent==null) {
            root.addView(previous,root.indexOfChild(overlay));previewPage=previous
        }
    },{
        previewPage?.let { (it.parent as? ViewGroup)?.removeView(it) }
        previewPage=null
        if (openingCompanion) {
            openingCompanion = false
            if (mode == "companion") closeOverlay()
        }
    },{
        completePageSwipe()
    },{ if(resumed)maybeShowApproval() }) }

    private fun completePageSwipe() {
        if (openingCompanion) {
            openingCompanion = false
            if (resumed) companionAvatar?.start()
            return
        }
        hideKeyboard()
        if(mode=="approval") {
            val pending=state.optJSONArray("approvals") ?: JSONArray()
            for(i in 0 until pending.length())rememberApproval(pending.getJSONObject(i).optString("token"))
        }
        if(overlay!=null)popPanel() else finishAndRemoveTask()
    }
    private data class DetailTarget(val id:String,val data:JSONObject)
    private var detailTarget:DetailTarget?=null
    private var modelsSaving=false
    private var managing=false
    private var modelRequest=0
    private lateinit var titleText: TextView
    private lateinit var statusText: TextView
    private lateinit var clock: TextView
    private lateinit var chatScroll: WatchScrollView
    private lateinit var chat: LinearLayout
    private lateinit var input: EditText
    private lateinit var mic: GlyphButton
    private lateinit var send: GlyphButton
    private lateinit var modelText: TextView
    private lateinit var projectText: TextView
    private var projectPickerCreatesChat = true
    private lateinit var banner: TextView
    private lateinit var latest: TextView
    private var overlay: View? = null
    private var activeScroll: ScrollView? = null
    private var gestureEligible=false
    private var gestureHandled=false
    private var protectedControl=false
    private var doubleTapTriggered=false
    private var shortcutLongPressed=false
    private var swipeStartX=0f
    private var swipeStartY=0f
    private var swipeEligible = false
    private var verticalSwipe: BackMotion.Direction? = null
    private var pageSwipe: BackMotion.Direction? = null
    private var pageSwipeOrigin = 0f
    private data class PanelSnapshot(
        val view: View, val name: String, val scroll: ScrollView?,
        val drawerScroll: WatchScrollView?, val drawerRows: LinearLayout?, val search: EditText?,
        val approvalToken: String, val approvalLabel: TextView?, val approvalButtons: List<TextView>,val detail:DetailTarget?,
        val restartLanScan: (() -> Unit)?
    )
    private val panelHistory = java.util.ArrayDeque<PanelSnapshot>()
    private val touchGestures by lazy {
        GestureDetector(this,object:GestureDetector.SimpleOnGestureListener() {
            override fun onDown(event:MotionEvent)=true
            override fun onDoubleTap(event:MotionEvent):Boolean {
                if(!gestureEligible || mode!="chat" || recording!=null)return false
                doubleTapTriggered=true
                chatScroll.scrollToEnd(); latest.visibility=View.GONE
                return true
            }
        }).apply { setIsLongpressEnabled(false) }
    }
    private var drawerScroll: WatchScrollView? = null
    private var drawerRows: LinearLayout? = null
    private var search: EditText? = null
    private var drawerItems = JSONArray()
    private var drawerTab = "all"
    private var drawerQuery = ""
    private var drawerSearchExpanded = false
    private var drawerCursor: String? = null
    private var drawerRequest = 0
    private var drawerLoading = false
    private var drawerError = ""
    private var usageRequest = 0
    private var projectRequest = 0
    private var chatLinkRequest = 0
    private var drawerProjects = JSONArray()
    private val expandedProjects = mutableSetOf<String>()
    private val drawerStatusLabels = mutableMapOf<String,TextView>()
    private val drawerStatusLater = Runnable { refreshDrawerStatuses() }
    private var models = JSONArray()
    private var selectedModel = ""
    private var selectedEffort = ""
    private data class ImageKey(val sessionId: String, val messageId: String, val id: String, val url: String)
    private class ImageTile(val key: ImageKey, val title: String, val frame: FrameLayout, val preview: ImageView, val status: TextView) {
        var bitmap: Bitmap? = null
        var failed = false
    }
    private data class MessageViews(
        val content: LinearLayout,
        val images: MutableList<ImageTile> = mutableListOf()
    )
    private val messageViews = linkedMapOf<String, MessageViews>()
    private val thumbnails = object : LruCache<ImageKey, Bitmap>(4 * 1024 * 1024) {
        override fun sizeOf(key: ImageKey, value: Bitmap) = value.allocationByteCount
    }
    private var loadingThumbnail: ImageKey? = null
    private val refreshThumbnails = Runnable { updateVisibleImages() }
    private val poll = object : Runnable {
        override fun run() { if (resumed) fetch() }
    }
    private val searchLater = Runnable { if (mode == "drawer") loadDrawer(true) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.setDecorFitsSystemWindows(false)
        computers.migrateLegacy()
        sessionId=computers.getState("sessionId")
        setupClient()
        createLayout()
        restoreDraft()
        updateControls()
        if (savedInstanceState == null && intent?.action == Intent.ACTION_MAIN &&
            intent.hasCategory(Intent.CATEGORY_LAUNCHER) && ValueAnimator.areAnimatorsEnabled() &&
            !getSystemService(AccessibilityManager::class.java).isTouchExplorationEnabled
        ) {
            val intro = LaunchAnimationView(this, ::dismissLaunchAnimation)
            launchAnimation = intro
            addContentView(intro, FrameLayout.LayoutParams(-1, -1))
        }
        window.decorView.post { window.insetsController?.hide(WindowInsets.Type.statusBars()) }
        if (client == null && intent?.action !in setOf("$packageName.SCAN_LAN", "$packageName.SETUP_INTERNET"))
            ui.post { computersPage() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        dismissLaunchAnimation()
        setIntent(intent)
        if (resumed && !openTaskNotification() && !openRequestedInternetSetup()) openRequestedLanScan()
    }

    private fun openTaskNotification(): Boolean {
        val request = intent ?: return false
        if (request.action != TaskWatch.openAction(this)) return false
        setIntent(Intent(this, MainActivity::class.java))
        val route = request.data ?: return true
        val parts = route.pathSegments
        if (route.scheme != "watchchat" || route.authority !in setOf("task", "task-thread") || parts.size != 2) return true
        val (computer, session) = parts
        if (!session.matches(Regex("[A-Za-z0-9_-]{1,100}"))) return true
        val profile = computers.all().firstOrNull { it.id == computer }
        if (profile == null) {
            toast("原对话的电脑连接已不可用")
            return true
        }
        if (computer != computers.activeId()) connectComputer(profile)
        if (route.authority == "task-thread" && session != currentThreadId()) {
            closeOverlay()
            linkChat(session)
        } else if (route.authority == "task-thread" || session == sessionId) {
            closeOverlay()
            fetch()
        } else {
            setSession(JSONObject().put("id", session))
        }
        return true
    }

    private fun openRequestedInternetSetup(): Boolean {
        val request = intent ?: return false
        if (request.action != "$packageName.SETUP_INTERNET") return false
        setIntent(Intent(this, MainActivity::class.java))
        val setup = InternetSetupProvider.take(request.getStringExtra("requestId"))
        if (setup == null) {
            if (client == null && overlay == null) computersPage()
            toast("外网配置信息已失效，请从电脑重新发送")
            return true
        }
        if (overlay == null) computersPage()
        internetConnectionPage(setup = setup)
        return true
    }

    private fun openRequestedLanScan(): Boolean {
        val request=intent ?: return false
        if(request.action!="$packageName.SCAN_LAN")return false
        val computerId=request.getStringExtra("computerId")?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{1,100}")) }
        val address=request.getStringExtra("computerAddress")?.let(ConnectionAddress::lanScanHint)
        setIntent(Intent(this,MainActivity::class.java))
        if(mode!="lan-scan" || computerId!=null) {
            if(overlay==null)computersPage()
            val saved = computers.all().firstOrNull { it.id == computerId && it.address("lan").isNotEmpty() }
            if (saved != null) {
                confirmLanPairing(ConnectionCandidate(saved.id, saved.name, saved.address("lan"), saved.pin),
                    scanOnFailure = true)
            } else {
                lanScanPage(computerId,address)
            }
        }
        return true
    }

    private fun setupClient() {
        client=runCatching { computers.active()?.let { BridgeClient(it.url,it.token,it.pin) } }.getOrNull()
    }
    private fun connectComputer(profile: ComputerProfile) {
        val next=BridgeClient(profile.url,profile.token,profile.pin)
        saveDraft()
        computers.save(profile)
        foregroundGeneration++; ui.removeCallbacksAndMessages(null); approvalPopupQueued=false; shownApprovals.clear()
        loadingThumbnail=null; thumbnails.evictAll()
        client?.setForeground(false); pool.shutdownNow()
        recording?.stop(); recording=null; releasePlayback()
        fetching=false; sending=false; controlling=false; voiceBusy=false; pollFailures=0
        client=next; client?.setForeground(resumed)
        if(resumed)pool=Executors.newFixedThreadPool(3)
        sessionId=computers.getState("sessionId"); state=JSONObject(); localError=""
        lastChat=""; lastSession=""; lastSpoken=""; models=JSONArray()
        selectedModel=""; selectedEffort=""; drawerItems=JSONArray(); drawerCursor=null
        drawerQuery=""; drawerSearchExpanded=false; drawerTab="all"; drawerLoading=false; drawerProjects=JSONArray(); expandedProjects.clear(); drawerStatusLabels.clear()
        restoreDraft(); closeOverlay(); updateMessages(true); updateControls(); fetch()
        watchControl.refresh()
    }
    override fun onResume() {
        super.onResume()
        foregroundGeneration++; resumed=true; pollFailures=0; approvalPopupQueued=false
        if(pool.isShutdown)pool=Executors.newFixedThreadPool(3)
        client?.setForeground(true)
        checkForRelease()
        refreshUpdateStatus()
        updateControls()
        ui.removeCallbacks(poll); ui.post(poll)
        backgroundSpeech.onPlaybackChanged = ::updateSpeechDialog
        watchControl.attach(this)
        updateSpeechDialog()
        updateWatchAuthorizationStatus()
        taskWatchButton?.isEnabled = true
        if(openTaskNotification() || openRequestedInternetSetup() || openRequestedLanScan())return
        startTaskWatchAfterPermission()
        refreshTaskAlertSettings()
        companionAvatar?.start()
        scheduleThumbnails()
        if(mode=="drawer")loadDrawer(true,keepPosition=true)
        else if(mode=="projects")projectPicker(projectPickerCreatesChat)
        else if(mode=="usage")usagePage()
        else if(mode=="models") { if(models.length()==0)openModels() else drawModels() }
    }
    override fun onPause() {
        dismissLaunchAnimation()
        skippingLaunchTouch = false
        pageSwipe = null
        verticalSwipe = null
        swipeEligible = false
        backMotion.cancel();stopScrollFeedback(root)
        panelHistory.forEach { stopScrollFeedback(it.view) }
        overlay?.let { it.animate().cancel();it.alpha=1f;it.translationX=0f;it.translationY=0f }
        stopConnectionTasks()
        pauseCompanion?.invoke()
        companionAvatar?.stop()
        recordingInCompanion = false
        resumed=false; foregroundGeneration++; approvalPopupQueued=false
        backgroundSpeech.onPlaybackChanged = null
        loadingThumbnail=null; chatScroll.removeCallbacks(refreshThumbnails)
        watchControl.detach(this)
        ui.removeCallbacksAndMessages(null); saveDraft(); drawerRequest++
        desktopSetupScreenOn = false
        client?.setForeground(false); pool.shutdownNow()
        fetching=false; sending=false; controlling=false; voiceBusy=false
        managing=false;modelsSaving=false
        recording?.stop(); recording=null
        releasePlayback()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onPause()
    }
    override fun onDestroy() {
        dismissLaunchAnimation()
        backMotion.cancel()
        updater.close()
        stopConnectionTasks()
        ui.removeCallbacksAndMessages(null); client?.setForeground(false); pool.shutdownNow()
        watchControl.detach(this)
        releasePlayback()
        panelHistory.clear()
        super.onDestroy()
    }
    private fun checkForRelease() {
        if (updater.checked) return
        val network = getSystemService(ConnectivityManager::class.java) ?: return
        val capabilities = network.getNetworkCapabilities(network.activeNetwork) ?: return
        if (capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) updater.check()
    }

    private fun refreshUpdateStatus() {
        if (!resumed || isDestroyed) return
        val version = updater.release?.version
        if (version != null && prefs.getString("notifiedRelease", null) != version) {
            prefs.edit().putString("notifiedRelease", version).apply()
            if (mode != "updates") Toast.makeText(this, "发现 v$version，请到设置 → 在线更新", Toast.LENGTH_LONG).show()
        }
        if (mode == "settings") refreshSettingsOverview()
        if (mode != "updates") return
        overlay?.findViewWithTag<TextView>("update-status")?.text = updater.status
        overlay?.findViewWithTag<TextView>("update-primary")?.apply {
            text = updater.button
            isEnabled = updater.enabled
            alpha = if (isEnabled) 1f else 0.6f
        }
        overlay?.findViewWithTag<View>("update-refresh")?.visibility =
            if (updater.enabled && version != null) View.VISIBLE else View.GONE
    }
    private fun schedulePoll() {
        ui.removeCallbacks(poll)
        if(resumed)ui.postDelayed(poll,PollPolicy.delayMillis(
            sending || controlling || state.optBoolean("busy") || state.optBoolean("waitingOnApproval"),
            overlay!=null,pollFailures
        ))
    }
    internal fun updateWatchScreen() {
        val flag = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        if (resumed && (desktopSetupScreenOn || recording != null || voiceBusy || watchControl.measuring || speechPlayback != null)) {
            window.addFlags(flag)
        } else {
            window.clearFlags(flag)
        }
    }
    private fun releasePlayback(finished: Boolean = false) {
        if (!finished) speechPlayback?.cancel()
        speechPlayback=null
        speechStarted = false
        playbackGeneration++; player?.release(); player=null
        playbackFile?.delete(); playbackFile=null
        updateSpeechDialog()
        updateWatchScreen()
    }

    private fun updateSpeechDialog() {
        if (!resumed || isFinishing || isDestroyed || (speechPlayback == null && !backgroundSpeech.playing)) {
            val dialog = speechDialog
            speechDialog = null
            speechStatus = null
            dialog?.dismiss()
            return
        }
        val label = if (speechStarted || backgroundSpeech.started) "正在朗读" else "正在准备朗读…"
        speechStatus?.let { it.text = label; return }

        val dialog = Dialog(this)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val status = text(label, 14f, ink, true).apply {
            gravity = Gravity.CENTER
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(0, dp(6), 0, dp(8))
        }
        val content = column().apply {
            background = shape(surface, 22)
            setPadding(dp(16), dp(12), dp(16), dp(14))
            addView(status, LinearLayout.LayoutParams(-1, -2))
            addView(action("停止朗读", true, ::stopReadAloud))
        }
        dialog.setContentView(content)
        dialog.setCanceledOnTouchOutside(false)
        dialog.setOnCancelListener { stopReadAloud() }
        speechDialog = dialog
        speechStatus = status
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            setDimAmount(.44f)
        }
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * .72f).toInt(), -2)
    }

    private fun stopReadAloud() {
        backgroundSpeech.stopPlayback()
        releasePlayback()
    }
    private fun dp(n: Int) = (n*resources.displayMetrics.density).toInt()
    private fun currentThreadId() = if(state.isNull("threadId"))"" else state.optString("threadId")
    private fun shape(color: Int, radius: Int = 16) = GradientDrawable().apply {
        setColor(color); cornerRadius=dp(radius).toFloat()
    }
    private fun pressable(color:Int,radius:Int=18)=android.graphics.drawable.RippleDrawable(
        android.content.res.ColorStateList.valueOf(0x44D5BEF7),shape(color,radius),shape(Color.WHITE,radius))
    private fun TextView.mark(glyph:String, color:Int=accent, size:Int=14) {
        setCompoundDrawables(GlyphDrawable(glyph,color).apply { setBounds(0,0,dp(size),dp(size)) },null,null,null)
        compoundDrawablePadding=dp(6)
    }
    private fun text(value: String, size: Float = 13f, color: Int = ink, bold: Boolean = false) = TextView(this).apply {
        this.text=value; textSize=size; setTextColor(color); includeFontPadding=false
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }
    private fun column() = LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    private fun row() = LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    private fun icon(glyph: String, name: String, action: () -> Unit) = GlyphButton(this,glyph,ink).apply { contentDescription=name; setOnClickListener { action() } }
    private fun action(label: String, primary: Boolean = false, run: () -> Unit) = text(label,12f,if(primary)backdrop else ink).apply {
        gravity=Gravity.CENTER_VERTICAL or if(primary)Gravity.CENTER_HORIZONTAL else Gravity.START
        minHeight=dp(36); setPadding(dp(14),dp(8),dp(12),dp(8))
        background=pressable(if(primary)accent else surface,14); isClickable=true; isFocusable=true
        DragonGlyphs.forLabel(label)?.let { mark(it,if(primary)backdrop else accent) }
        layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) }
        setOnClickListener { run() }
    }
    private fun navigation(label:String,run:()->Unit)=action(label,run=run).apply {
        setCompoundDrawables(compoundDrawables[0],null,GlyphDrawable("forward",muted).apply { setBounds(0,0,dp(12),dp(12)) },null)
    }
    private fun stopScrollFeedback(view:View) {
        if(view is WatchScrollView)view.stopFeedback()
        if(view is ViewGroup)for(i in 0 until view.childCount)stopScrollFeedback(view.getChildAt(i))
    }
    private fun scrollView() = WatchScrollView(this).apply {
        activeScroll=this
        val host=(overlay as? FrameLayout) ?: root
        feedback=(host.findViewWithTag<View>("scroll-feedback") as? ScrollFeedback) ?: ScrollFeedback(this@MainActivity).also { it.tag="scroll-feedback";host.addView(it,FrameLayout.LayoutParams(-1,-1)) }
        isFillViewport=true; isVerticalScrollBarEnabled=false; overScrollMode=View.OVER_SCROLL_NEVER
        setPadding(0,0,0,dp(24));clipToPadding=false
        // Android fades transparent content toward black, leaving a stripe over the artwork.
        isVerticalFadingEdgeEnabled=false;isHorizontalFadingEdgeEnabled=false;setFadingEdgeLength(0)
        isFocusableInTouchMode=true
        setOnGenericMotionListener { _, event ->
            if (event.action == MotionEvent.ACTION_SCROLL) { rotary(event.getAxisValue(MotionEvent.AXIS_SCROLL)); true } else false
        }
    }
    override fun dispatchGenericMotionEvent(event:MotionEvent):Boolean {
        if(event.action==MotionEvent.ACTION_SCROLL && event.isFromSource(InputDevice.SOURCE_ROTARY_ENCODER)) {
            if(window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime())==true)return super.dispatchGenericMotionEvent(event)
            val target=if(overlay==null)chatScroll else activeScroll
            if(target!=null && target.isAttachedToWindow) {
                val amount=event.getAxisValue(MotionEvent.AXIS_SCROLL)
                if(target is WatchScrollView)target.rotary(amount)
                return true
            }
        }
        return super.dispatchGenericMotionEvent(event)
    }
    private fun onInteractiveControl(view:View,x:Int,y:Int,textOnly:Boolean=false):Boolean {
        val bounds=Rect()
        if(!view.getGlobalVisibleRect(bounds) || !bounds.contains(x,y))return false
        if(view is EditText || (!textOnly && (view is GlyphButton || (view is TextView && view.isClickable))))return true
        if(view is ViewGroup)for(i in view.childCount-1 downTo 0)if(onInteractiveControl(view.getChildAt(i),x,y,textOnly))return true
        return false
    }
    override fun dispatchTouchEvent(event:MotionEvent):Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            skippingLaunchTouch = dismissLaunchAnimation()
        }
        if (skippingLaunchTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                skippingLaunchTouch = false
            }
            return true
        }
        if(!::root.isInitialized || (getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager).isTouchExplorationEnabled)return super.dispatchTouchEvent(event)
        if(backMotion.settling)return true
        val action = event.actionMasked
        if(action==MotionEvent.ACTION_DOWN) {
            gestureHandled=false
            swipeStartX=event.rawX; swipeStartY=event.rawY; pageSwipe=null
            val x=event.rawX.toInt(); val y=event.rawY.toInt()
            val protected=overlay==null && listOf(input,mic,send,modelText).any { onInteractiveControl(it,x,y) }
            protectedControl=protected
            val editing = onInteractiveControl(overlay ?: root,x,y,textOnly=true)
            val keyboardVisible = window.decorView.rootWindowInsets?.isVisible(WindowInsets.Type.ime()) == true
            swipeEligible=recording==null && !keyboardVisible && !protected && !editing
            verticalSwipe = when {
                !swipeEligible -> null
                overlay == null && event.y in dp(6).toFloat()..(watchLayout.chatTop+watchLayout.chatButton+dp(8)).toFloat() ->
                    BackMotion.Direction.DOWN
                mode == "companion" && companionInput?.let { it.parent as? View }
                    ?.let { onInteractiveControl(it,x,y) } != true -> BackMotion.Direction.UP
                else -> null
            }
            gestureEligible=overlay==null && recording==null && !onInteractiveControl(root,x,y) && event.y in chatScroll.top.toFloat()..chatScroll.bottom.toFloat()
        }
        if(event.pointerCount>1) {
            gestureEligible=false; swipeEligible=false; verticalSwipe=null
            if (pageSwipe != null) {
                pageSwipe = null
                backMotion.finish(false)
                gestureHandled = true
            }
        }
        val dx=event.rawX-swipeStartX; val dy=event.rawY-swipeStartY
        if(action==MotionEvent.ACTION_MOVE && protectedControl && !gestureHandled && kotlin.math.hypot(dx,dy)>android.view.ViewConfiguration.get(this).scaledTouchSlop) {
            val cancel=MotionEvent.obtain(event).apply { this.action=MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel);cancel.recycle();gestureHandled=true
        }
        if (pageSwipe == null && swipeEligible && !gestureHandled &&
            (action == MotionEvent.ACTION_MOVE || action == MotionEvent.ACTION_UP)) {
            val threshold = if (action == MotionEvent.ACTION_UP) dp(48) else
                android.view.ViewConfiguration.get(this).scaledTouchSlop
            val direction = when {
                abs(dx) >= threshold && abs(dx) > abs(dy) * 1.35f ->
                    if (dx < 0f) BackMotion.Direction.LEFT else BackMotion.Direction.RIGHT
                abs(dy) >= threshold && abs(dy) > abs(dx) * 1.35f ->
                    verticalSwipe?.takeIf { dy * it.sign > 0f }
                else -> null
            }
            if (direction != null) {
                val cancel = MotionEvent.obtain(event).apply { this.action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                touchGestures.onTouchEvent(cancel)
                cancel.recycle()
                pageSwipe = direction
                gestureEligible = false
                pageSwipeOrigin = if (direction.vertical) dy else dx
                if (direction == BackMotion.Direction.DOWN) {
                    companionPage(swipe = true)
                    openingCompanion = true
                    backMotion.begin(direction, opening = true, extent = root.height.toFloat())
                } else backMotion.begin(direction)
            } else if (abs(dy) >= threshold && abs(dy) >= abs(dx)) {
                // Leave vertical lists and the message viewport in control once scrolling starts.
                swipeEligible = false
            }
        }
        pageSwipe?.let { direction ->
            val distance = if (direction.vertical) dy else dx
            val across = if (direction.vertical) dx else dy
            if (action != MotionEvent.ACTION_CANCEL) backMotion.drag(distance-pageSwipeOrigin)
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                val complete = action == MotionEvent.ACTION_UP && distance * direction.sign >= dp(48) &&
                    abs(distance) > abs(across) * 1.35f
                pageSwipe = null
                swipeEligible = false
                backMotion.finish(complete)
            }
            return true
        }
        if(gestureHandled) { if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL)gestureHandled=false;return true }
        doubleTapTriggered=false
        if(gestureEligible)touchGestures.onTouchEvent(event)
        else if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            val cancel=MotionEvent.obtain(event).apply { this.action=MotionEvent.ACTION_CANCEL }
            touchGestures.onTouchEvent(cancel);cancel.recycle()
        }
        // Horizontal swipes share the same back stack as the back key and header.
        if(doubleTapTriggered && event.actionMasked==MotionEvent.ACTION_DOWN) {
            val cancel=MotionEvent.obtain(event).apply { this.action=MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel);touchGestures.onTouchEvent(cancel);cancel.recycle();gestureHandled=true
            return true
        }
        return super.dispatchTouchEvent(event)
    }
    // Wear's primary stem is reserved by the OS. Only assignable app keys are handled.
    private fun appShortcutKey(code:Int)=code in listOf(KeyEvent.KEYCODE_STEM_1,KeyEvent.KEYCODE_STEM_2,KeyEvent.KEYCODE_STEM_3)
    override fun onKeyDown(keyCode:Int,event:KeyEvent):Boolean {
        if(appShortcutKey(keyCode)) { if(event.repeatCount==0) { shortcutLongPressed=false;event.startTracking() };return true }
        return super.onKeyDown(keyCode,event)
    }
    override fun onKeyLongPress(keyCode:Int,event:KeyEvent):Boolean {
        if(appShortcutKey(keyCode)) { shortcutLongPressed=true;hideKeyboard();if(overlay!=null)navigateBack() else { chatScroll.scrollToEnd();latest.visibility=View.GONE };return true }
        return super.onKeyLongPress(keyCode,event)
    }
    override fun onKeyUp(keyCode:Int,event:KeyEvent):Boolean {
        if(appShortcutKey(keyCode)) { if(!event.isCanceled && !shortcutLongPressed) { if(overlay!=null)closeOverlay();if(mic.isEnabled)toggleRecording() };return true }
        return super.onKeyUp(keyCode,event)
    }
    private fun toast(message: String) { Toast.makeText(this,message,Toast.LENGTH_SHORT).show() }
    private fun requestClient(): BridgeClient {
        if(jobGeneration.get()!=foregroundGeneration || Thread.currentThread().isInterrupted)
            throw java.io.InterruptedIOException("应用已离开前台")
        return jobClient.get() ?: error("连接已结束")
    }
    private fun postResult(result: () -> Unit) {
        val generation=jobGeneration.get() ?: foregroundGeneration
        ui.post { if(resumed && generation==foregroundGeneration && !isFinishing && !isDestroyed)result() }
    }
    private fun work(job: () -> Unit) {
        if(!resumed || pool.isShutdown)return
        val generation=foregroundGeneration; val bridge=client
        pool.execute {
            jobGeneration.set(generation); jobClient.set(bridge)
            try { job() } catch (error: Exception) {
                postResult {
                    sending=false; controlling=false; voiceBusy=false
                    localError=error.message?.take(180) ?: "连接失败，请检查电脑"
                    if(mode=="drawer") { drawerLoading=false; drawDrawerRows() }
                    updateControls(); toast(localError)
                }
            } finally { jobGeneration.remove(); jobClient.remove() }
        }
    }
    private fun hideKeyboard() {
        val field=currentFocus as? EditText ?: input
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken,0)
        field.clearFocus()
    }
    private fun saveDraft() { if (::input.isInitialized) computers.putState("draft:$sessionId",input.text.toString()) }
    private fun restoreDraft() {
        editingDraft=true; input.setText(computers.getState("draft:$sessionId")); input.setSelection(input.text.length); editingDraft=false
    }

    private fun createLayout() {
        root=FrameLayout(this).apply { background=DragonTheme.backdrop(this@MainActivity); isFocusableInTouchMode=true }
        val metrics=watchLayout
        val main=column().apply { setPadding(0,metrics.chatTop,0,metrics.chatBottom) }
        val toolbar=row()
        toolbar.addView(icon("menu","打开历史对话") { openDrawer() },LinearLayout.LayoutParams(metrics.chatButton,metrics.chatButton))
        headerTitles=column().apply {
            gravity=Gravity.CENTER_VERTICAL
            setOnClickListener { conversationInfo() }
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: android.view.accessibility.AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(
                        R.id.open_companion_accessibility, "进入陪伴模式"))
                }

                override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean {
                    if (action != R.id.open_companion_accessibility) return super.performAccessibilityAction(host, action, arguments)
                    if (overlay != null || recording != null) return false
                    companionPage()
                    return true
                }
            }
        }
        titleText=text("新对话",12f,ink,true).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END; gravity=Gravity.CENTER }
        statusText=text("连接中",8f,muted).apply { maxLines=1; ellipsize=TextUtils.TruncateAt.END; gravity=Gravity.CENTER; setPadding(0,dp(2),0,0) }
        headerTitles.addView(titleText,LinearLayout.LayoutParams(-1,-2)); headerTitles.addView(statusText,LinearLayout.LayoutParams(-1,-2))
        toolbar.addView(headerTitles,LinearLayout.LayoutParams(0,-1,1f))
        toolbar.addView(icon("gear","设置") { settingsPage() },LinearLayout.LayoutParams(metrics.chatButton,metrics.chatButton))
        main.addView(toolbar,LinearLayout.LayoutParams(-1,metrics.chatButton).apply { leftMargin=metrics.chatHeaderInset; rightMargin=metrics.chatHeaderInset })
        chatScroll=scrollView().apply { reading=true;contentDescription="聊天消息"; isVerticalFadingEdgeEnabled=false; clipToPadding=true; setPadding(dp(20),0,dp(20),0) }
        chat=column().apply { setPadding(0,dp(2),0,dp(2)) }
        chatScroll.addView(chat,FrameLayout.LayoutParams(-1,-2))
        main.addView(chatScroll,LinearLayout.LayoutParams(-1,0,1f))
        banner=text("",9f,Color.rgb(242,173,146)).apply { gravity=Gravity.CENTER; maxLines=2; ellipsize=TextUtils.TruncateAt.END; visibility=View.GONE; setPadding(dp(38),0,dp(38),dp(2)) }
        main.addView(banner,LinearLayout.LayoutParams(-1,-2))
        val composer=column().apply { gravity=Gravity.CENTER_HORIZONTAL; setPadding(0,metrics.chatComposerGap,0,0) }
        val box=row().apply { background=shape(0xED282236.toInt(),21); setPadding(dp(6),0,dp(3),0) }
        input=EditText(this).apply {
            hint="发消息…"; textSize=13f; setTextColor(ink); setHintTextColor(muted); includeFontPadding=false
            background=null; setPadding(dp(5),dp(3),dp(2),dp(3)); minLines=1; maxLines=2; gravity=Gravity.CENTER_VERTICAL
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            imeOptions=EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            contentDescription="消息输入框"
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) { if(!editingDraft)saveDraft(); if(::send.isInitialized)updateControls() }
                override fun afterTextChanged(s: Editable?) {}
            })
            setOnEditorActionListener { _, action, event -> if(action==EditorInfo.IME_ACTION_SEND || (event?.keyCode==KeyEvent.KEYCODE_ENTER && event.action==KeyEvent.ACTION_DOWN && !event.isShiftPressed)) { if(!replyInProgress())sendMessage(); true } else false }
        }
        box.addView(input,LinearLayout.LayoutParams(0,-1,1f))
        mic=icon("mic","语音输入") { toggleRecording() }.apply { tone=GlyphButton.Tone.QUIET }
        box.addView(mic,LinearLayout.LayoutParams(metrics.chatButton,metrics.chatInputHeight))
        send=icon("send","发送消息") { if(replyInProgress())interruptReply() else sendMessage() }.apply { tone=GlyphButton.Tone.ACCENT;tint=backdrop }
        box.addView(send,LinearLayout.LayoutParams(metrics.chatButton,metrics.chatInputHeight))
        composer.addView(box,LinearLayout.LayoutParams(metrics.chatComposerWidth,metrics.chatInputHeight))
        createContextControls()
        composer.addView(modelText,LinearLayout.LayoutParams(metrics.modelWidth,metrics.modelTouchHeight).apply { topMargin=metrics.chatComposerGap })
        main.addView(composer,LinearLayout.LayoutParams(-1,metrics.chatComposerHeight))
        chatPage=main
        root.addView(main,FrameLayout.LayoutParams(-1,-1))
        root.findViewWithTag<View>("scroll-feedback")?.bringToFront()
        clock=text("",8f,muted).apply { gravity=Gravity.CENTER }
        root.addView(clock,FrameLayout.LayoutParams(dp(60),dp(14),Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin=dp(8) })
        latest=action("↓ 最新消息") { chatScroll.scrollToEnd(); latest.visibility=View.GONE }.apply { textSize=9f; minHeight=0; visibility=View.GONE }
        root.addView(latest,FrameLayout.LayoutParams(dp(82),dp(26),Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply { bottomMargin=metrics.chatBottom+metrics.chatComposerHeight+dp(3) })
        chatScroll.setOnScrollChangeListener { _: View, _: Int, _: Int, _: Int, _: Int ->
            if(atBottom())latest.visibility=View.GONE
            scheduleThumbnails()
        }
        setContentView(root)
        root.requestFocus()
        main.addOnLayoutChangeListener { _,_,_,_,bottom,_,_,_,oldBottom -> if(bottom!=oldBottom && atBottom())chatScroll.post { chatScroll.scrollToEnd() } }
    }

    private fun atBottom() = chat.height-chatScroll.scrollY-chatScroll.height < dp(8)
    private fun dismissLaunchAnimation(): Boolean {
        val intro = launchAnimation ?: return false
        launchAnimation = null
        (intro.parent as? ViewGroup)?.removeView(intro)
        return true
    }

    private fun fetch() {
        val bridge=client ?: return
        if(!resumed || fetching)return
        ui.removeCallbacks(poll)
        val selected=sessionId; fetching=true
        work {
            try {
                val value=bridge.json("/api/state"+if(selected.isEmpty())"" else "?sessionId=$selected")
                postResult {
                    fetching=false; pollFailures=0
                    if(selected==sessionId) {
                        state=value; sessionId=value.getString("id")
                        if(selected!=sessionId)computers.putState("sessionId",sessionId)
                        if(localError.startsWith("电脑离线"))localError=""
                        updateMessages(); updateControls()
                    }
                    schedulePoll()
                }
            } catch(error: Exception) {
                postResult {
                    fetching=false; pollFailures=minOf(pollFailures+1,5)
                    if(selected==sessionId) { localError="电脑离线或连接失败"; updateControls() }
                    schedulePoll()
                }
            }
        }
    }

    private fun updateControls() {
        if(!::send.isInitialized)return
        val connected=client!=null && state.optBoolean("connected") && !localError.startsWith("电脑离线")
        val busy=state.optBoolean("busy")
        titleText.text=(if(state.isNull("title"))"新对话" else state.optString("title","新对话")).removePrefix("手表 · ").ifEmpty { "新对话" }
        clock.text=SimpleDateFormat("HH:mm",Locale.CHINA).format(Date())
        statusText.text=when { recording!=null -> "录音中"; voiceBusy -> "识别中"; !connected -> "未连接"; controlling -> "同步中"; state.optBoolean("waitingOnApproval") -> "待确认"; sending -> "发送中"; busy -> "回复中"; else -> "在线" }
        val approvals=state.optJSONArray("approvals") ?: JSONArray()
        headerTitles.isClickable=true
        headerTitles.contentDescription="查看对话详情"
        if(mode=="approval" && openApprovalToken.isNotEmpty()) {
            val pending=(0 until approvals.length()).any { approvals.getJSONObject(it).optString("token")==openApprovalToken }
            approvalStateLabel?.text=if(!pending)"已处理或已结束" else if(controlling)"正在提交，请稍候…" else "选择后会同步到电脑"
            approvalActions.forEach { it.isEnabled=pending && !controlling; it.alpha=if(it.isEnabled)1f else .4f }
        }
        statusText.setTextColor(if(connected)accent else muted)
        val error=localError.ifEmpty { state.optString("error") }
        banner.text=error; banner.visibility=if(error.isEmpty())View.GONE else View.VISIBLE
        mic.glyph=if(recording!=null)"stop" else "mic"; mic.tint=if(recording!=null)Color.rgb(255,126,126) else ink
        mic.contentDescription=if(recording!=null)"结束录音" else "语音输入"
        mic.isEnabled=connected && !voiceBusy && !sending; mic.invalidate()
        companionMic?.apply {
            glyph = if (recordingInCompanion) "stop" else "mic"
            contentDescription = if (recordingInCompanion) "结束录音" else "对 GPT 娘说话"
            isEnabled = client != null && !voiceBusy
            invalidate()
        }
        companionInput?.isEnabled = !recordingInCompanion && !voiceBusy
        input.isEnabled=recording==null && !voiceBusy
        input.hint=if(recording!=null)"正在聆听…" else if(voiceBusy)"识别中…" else "发消息…"
        val stopping=replyInProgress()
        send.glyph=if(stopping)"stop" else "send"
        send.isEnabled=if(stopping)connected && state.optBoolean("canInterrupt") && !controlling && !sending
            else connected && input.text.toString().isNotBlank() && !sending && recording==null && !voiceBusy && !state.optBoolean("archived")
        send.contentDescription=if(stopping)"停止本次回复" else "发送消息"
        send.alpha=if(send.isEnabled)1f else .42f
        send.invalidate()
        val settings=state.optJSONObject("settings") ?: JSONObject()
        val modelName=settings.optString("model").ifBlank { "跟随电脑" }
        val thinking=settings.optString("thinking").let { if(it.isBlank())"默认" else effortName(it) }
        modelText.text=modelName.removePrefix("gpt-")+" · $thinking ⌄"
        modelText.contentDescription="模型与思考强度：$modelName · $thinking"
        modelText.isEnabled=connected;modelText.alpha=if(connected)1f else .5f
        val projectName=if(state.isNull("projectName"))"" else state.optString("projectName")
        projectText.text=if(projectName.isNotBlank())projectName+(if(currentThreadId().isBlank())" ⌄" else "") else if(currentThreadId().isBlank())"不选项目 ⌄" else "其他聊天"
        projectText.contentDescription="当前项目："+(projectName.ifBlank { "不选项目" })
        projectText.isEnabled=client!=null && !sending
        updateWatchScreen()
        refreshSettingsOverview()
        if(resumed && mode=="chat" && !busy && recording==null && !backgroundSpeech.playing && prefs.getBoolean("autoRead",false)) {
            val id=latestReadableMessage()
            if(id.isNotEmpty() && id!=lastSpoken) {
                lastSpoken=id
                if (backgroundSpeech.claim(sessionId, id)) speak(id)
            }
        }
        maybeShowApproval()
    }

    private fun replyInProgress()=state.optBoolean("busy") || state.optBoolean("canInterrupt")
    private fun rememberApproval(token:String) {
        if(token.isBlank())return
        shownApprovals.add(token)
        if(shownApprovals.size>128)shownApprovals.remove(shownApprovals.first())
    }
    private fun canShowApproval()=resumed && overlay==null && !backMotion.busy &&
        recording==null && !voiceBusy && !sending && !controlling
    private fun maybeShowApproval() {
        val items=state.optJSONArray("approvals") ?: return
        if(approvalPopupQueued || !canShowApproval())return
        val candidate=(0 until items.length()).map { items.getJSONObject(it) }.firstOrNull { it.optString("token").isNotEmpty() && it.optString("token") !in shownApprovals } ?: return
        val selected=sessionId; val token=candidate.getString("token")
        approvalPopupQueued=true
        postResult {
            approvalPopupQueued=false
            val pending=state.optJSONArray("approvals") ?: JSONArray()
            val item=(0 until pending.length()).map { pending.getJSONObject(it) }.firstOrNull { it.optString("token")==token }
            if(selected==sessionId && item!=null && token !in shownApprovals && canShowApproval())approvalPage(item)
        }
    }

    private fun messageText(message: JSONObject) = message.optString("displayText",message.optString("text"))

    private fun latestReadableMessage(): String {
        val messages = state.optJSONArray("messages") ?: return ""
        for (index in messages.length()-1 downTo 0) {
            val reply = messages.getJSONObject(index)
            if (reply.optString("role") == "assistant" && reply.optString("phase") != "commentary" && messageText(reply).isNotBlank()) {
                return reply.optString("id")
            }
        }
        return ""
    }

    private fun updateMessages(force: Boolean=false, older: Boolean=false) {
        val messages=state.optJSONArray("messages") ?: JSONArray()
        val signature=messages.toString()+state.optBoolean("hasOlder")
        val changedSession=lastSession!=sessionId
        if(!force && !changedSession && signature==lastChat)return
        val interacting=chatScroll.interacting || backMotion.busy
        val follow=changedSession || (atBottom() && !interacting)
        val oldY=chatScroll.scrollY; val oldHeight=chat.height
        val ids=(0 until messages.length()).map { messages.getJSONObject(it).getString("id") }
        val existing=messageViews.keys.toList()
        val appendOnly=!force && !changedSession && existing.size<=ids.size && existing==ids.take(existing.size) && existing.isNotEmpty()
        if(!appendOnly) {
            chat.removeAllViews(); messageViews.clear()
            if(state.optBoolean("hasOlder"))chat.addView(action("加载更早的消息") { loadOlder() })
        }
        if(messages.length()==0) {
            chat.addView(text("有什么想聊的？",15f,ink,true).apply { setPadding(0,dp(25),0,dp(8)) },LinearLayout.LayoutParams(dp(110),-2))
            chat.addView(text("在下方输入，\n或点击麦克风。",11f,muted),LinearLayout.LayoutParams(dp(108),-2))
        }
        for(i in 0 until messages.length()) {
            val message=messages.getJSONObject(i); val id=message.getString("id")
            val views=messageViews.getOrPut(id) {
                val user=message.getString("role")=="user"
                val card=column().apply {
                    setPadding(dp(10),dp(8),dp(10),dp(8))
                    background=shape(if(user)0xEB413354.toInt() else 0xD51B182A.toInt(),16)
                    layoutParams=LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6); if(user)leftMargin=dp(26) }
                    setOnLongClickListener { messageMenu(id); true }
                }
                card.addView(text(if(user)"你" else "ChatGPT",8f,if(user)muted else accent).apply {
                    setPadding(0,0,0,dp(4))
                    if(!user)mark("settings",accent,10)
                })
                val content=column()
                card.addView(content,LinearLayout.LayoutParams(-1,-2))
                chat.addView(card)
                MessageViews(content)
            }
            renderMessageContent(id,message,views)
        }
        lastChat=signature; lastSession=sessionId
        val renderedSession=sessionId
        chatScroll.post {
            if(renderedSession!=sessionId || signature!=lastChat)return@post
            when {
                changedSession -> chatScroll.scrollToEnd()
                older -> chatScroll.scrollTo(0,oldY+(chat.height-oldHeight))
                follow && !chatScroll.interacting && !backMotion.busy -> chatScroll.scrollToEnd()
                !appendOnly && !chatScroll.interacting -> chatScroll.scrollTo(0,oldY)
            }
            if(!force && !atBottom())latest.visibility=View.VISIBLE
            scheduleThumbnails()
        }
        if (changedSession) {
            val voiceId = latestReadableMessage()
            lastSpoken = voiceId
            if (state.has("messages")) {
                watchControl.refresh()
                lastSpoken = backgroundSpeech.seed(sessionId, voiceId)
            }
        }
    }

    private fun renderMessageContent(id: String, message: JSONObject, views: MessageViews) {
        val raw=messageText(message)
        val images=message.optJSONArray("images")
        val positions=message.optJSONArray("imagePositions")
        val content=views.content
        val signature=Triple(raw,images?.toString(),positions?.toString())
        if(content.tag==signature)return
        content.tag=signature

        val count=images?.length() ?: 0
        val existingBody=content.getChildAt(0) as? TextView
        if(count==0 && content.childCount==1 && existingBody!=null) {
            existingBody.text=ChatText.format(raw)
            existingBody.visibility=if(raw.isBlank())View.GONE else View.VISIBLE
            return
        }

        val previous=views.images.toList().iterator()
        content.removeAllViews()
        views.images.clear()

        fun addText(value: String) {
            if(value.isBlank())return
            val body=text("",prefs.getInt("fontSize",13).toFloat()).apply {
                text=ChatText.format(value)
                setLineSpacing(dp(2).toFloat(),1f)
                setOnLongClickListener { messageMenu(id); true }
            }
            content.addView(body,LinearLayout.LayoutParams(-1,-2))
        }
        fun addImage(index: Int, image: JSONObject) {
            val imageId=image.optString("id")
            if(imageId.isBlank())return
            val title=image.optString("label").ifBlank { if(count>1)"图片 ${index+1}" else "图片" }
            val key=ImageKey(sessionId,id,imageId,image.optString("url"))
            val old=if(previous.hasNext())previous.next() else null
            val tile=old?.takeIf { it.key==key && it.title==title } ?: imageTile(key,title)
            views.images.add(tile)
            content.addView(tile.frame)
        }

        val used=mutableSetOf<Int>()
        val length=raw.codePointCount(0,raw.length)
        var start=0
        var consumed=0
        for(i in 0 until (positions?.length() ?: 0)) {
            val position=positions?.optJSONObject(i) ?: continue
            val index=position.optInt("imageIndex",-1)
            val offset=position.optInt("offset",-1)
            val image=images?.optJSONObject(index) ?: continue
            if(offset !in consumed..length || image.optString("id").isBlank())continue
            val end=raw.offsetByCodePoints(start,offset-consumed)
            addText(raw.substring(start,end).trim('\r','\n'))
            addImage(index,image)
            used.add(index)
            start=end
            consumed=offset
        }
        addText(if(used.isEmpty())raw else raw.substring(start).trim('\r','\n'))
        for(index in 0 until count) {
            if(index !in used)images?.optJSONObject(index)?.let { addImage(index,it) }
        }
    }

    private fun imageTile(key: ImageKey, title: String): ImageTile {
        val frame=FrameLayout(this).apply {
            layoutParams=LinearLayout.LayoutParams(-1,dp(104)).apply { topMargin=dp(6); bottomMargin=dp(6) }
            background=shape(surface,12)
            clipToOutline=true
        }
        val preview=ImageView(this).apply {
            scaleType=ImageView.ScaleType.FIT_CENTER
            contentDescription="放大图片：$title"
            visibility=View.GONE
            setOnClickListener { previewChatImage(key,title) }
        }
        val status=text("正在加载图片…",11f,muted).apply { gravity=Gravity.CENTER }
        val tile=ImageTile(key,title,frame,preview,status)
        status.setOnClickListener {
            tile.failed=false
            scheduleThumbnails()
        }
        status.isClickable=false
        frame.addView(preview,FrameLayout.LayoutParams(-1,-1))
        frame.addView(status,FrameLayout.LayoutParams(-1,-1))
        return tile
    }

    private fun scheduleThumbnails() {
        if(!::chatScroll.isInitialized)return
        chatScroll.removeCallbacks(refreshThumbnails)
        chatScroll.postOnAnimation(refreshThumbnails)
    }

    private fun updateVisibleImages() {
        val viewport=Rect()
        if(!resumed || client==null || overlay!=null || !chatScroll.getGlobalVisibleRect(viewport))return
        val bounds=Rect()
        var next: ImageTile?=null
        for(views in messageViews.values) {
            for(tile in views.images) {
                val visible=tile.frame.getGlobalVisibleRect(bounds) && Rect.intersects(viewport,bounds)
                val bitmap=if(visible)thumbnails.get(tile.key) ?: tile.bitmap else null
                if(tile.bitmap!==bitmap) {
                    tile.bitmap=bitmap
                    tile.preview.setImageBitmap(bitmap)
                    tile.preview.visibility=if(bitmap==null)View.GONE else View.VISIBLE
                    tile.status.visibility=if(bitmap==null)View.VISIBLE else View.GONE
                }
                if(visible && bitmap==null) {
                    val caption=if(tile.failed)"图片加载失败\n点按重试" else "正在加载图片…"
                    if(tile.status.text!=caption)tile.status.text=caption
                    tile.status.isClickable=tile.failed
                    if(!tile.failed && next==null)next=tile
                }
            }
        }
        val key=next?.key ?: return
        if(loadingThumbnail!=null)return
        loadingThumbnail=key
        work {
            val result=runCatching { decodeChatImage(key,384) }
            postResult {
                loadingThumbnail=null
                result.onSuccess { thumbnails.put(key,it) }.onFailure {
                    messageViews[key.messageId]?.images?.filter { it.key==key }?.forEach { it.failed=true }
                }
                scheduleThumbnails()
            }
        }
    }

    private fun decodeChatImage(key: ImageKey, maxSide: Int): Bitmap {
        val bytes=requestClient().chatImage(key.sessionId,key.messageId,key.id,key.url)
        val options=BitmapFactory.Options().apply { inJustDecodeBounds=true }
        BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)
        require(options.outWidth>0 && options.outHeight>0) { "这张图片无法解码" }
        val largest=maxOf(options.outWidth,options.outHeight)
        options.inSampleSize=1
        while(largest/options.inSampleSize > maxSide)options.inSampleSize*=2
        options.inJustDecodeBounds=false
        return requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size,options)) { "这张图片无法解码" }
    }

    private fun previewChatImage(key: ImageKey, title: String) {
        val page=panel("chat-image")
        pageHeader(page,title)
        val preview=ImageView(this).apply {
            scaleType=ImageView.ScaleType.FIT_CENTER
            contentDescription=title
        }
        page.addView(preview,LinearLayout.LayoutParams(-1,0,1f))
        val source=overlay
        val targetSize=resources.displayMetrics.run { maxOf(widthPixels,heightPixels) }.coerceAtLeast(1)
        var loadingGeneration: Int?=null
        lateinit var button: TextView
        fun load() {
            val generation=foregroundGeneration
            if(loadingGeneration==generation)return
            loadingGeneration=generation
            preview.visibility=View.GONE
            button.text="正在加载…\n点按重试"
            work {
                val result=runCatching { decodeChatImage(key,targetSize*2) }
                postResult {
                    loadingGeneration=null
                    if(overlay!==source || key.sessionId!=sessionId)return@postResult
                    result.onSuccess { bitmap ->
                        preview.setImageBitmap(bitmap)
                        preview.visibility=View.VISIBLE
                        button.visibility=View.GONE
                    }.onFailure { error ->
                        button.text="${error.message?.take(45) ?: "图片加载失败"}\n点按重试"
                    }
                }
            }
        }
        button=action("加载图片") { load() }
        page.addView(button)
        load()
    }

    private fun loadOlder() {
        val selected=sessionId
        work { val value=requestClient().json("/api/history/older",JSONObject().put("sessionId",selected)); postResult { if(selected==sessionId) { state=value; updateMessages(true,true) } } }
    }
    private fun setSession(value: JSONObject) {
        saveDraft(); recording?.stop(); recording=null; releasePlayback()
        sessionId=value.getString("id"); state=value; localError=""; lastSession=""; lastSpoken=""
        computers.putState("sessionId",sessionId); restoreDraft(); closeOverlay(); updateMessages(true); updateControls(); fetch()
    }
    private fun newChat() {
        projectPicker(true)
    }
    private fun projectPicker(create: Boolean) {
        projectPickerCreatesChat=create
        val selected=sessionId
        val page=contentPage("projects","选择项目")
        val picker=overlay
        val generation=++projectRequest
        val list=contentScroll(page).getChildAt(0) as LinearLayout
        val refresh=list.findViewWithTag<TextView>("projects-refresh")
        if(refresh==null) {
            list.removeAllViews()
            list.addView(text("正在读取电脑项目…",11f,muted))
        } else {
            refresh.text="正在刷新…"
            for(i in 0 until list.childCount)list.getChildAt(i).isEnabled=false
        }
        fun current()=overlay===picker && generation==projectRequest
        work {
            val value=try { requestClient().json("/api/projects") } catch(error:Exception) {
                postResult {
                    if(current() && refresh!=null) {
                        refresh.text="重试刷新"
                        for(i in 0 until list.childCount)list.getChildAt(i).isEnabled=true
                        toast(error.message ?: "项目读取失败")
                    } else if(current()) {
                        list.removeAllViews()
                        list.addView(text(error.message ?: "项目读取失败",11f,muted))
                        list.addView(action("重新读取项目") { projectPicker(create) })
                    }
                }
                return@work
            }
            postResult {
                if(!current())return@postResult
                list.removeAllViews()
                list.addView(text("发送第一条消息后创建电脑会话",10f,muted).apply { gravity=Gravity.CENTER; setPadding(0,dp(6),0,dp(5)) })
                var choosing=false
                fun option(id:String?,name:String) {
                    val selectedProject=!create && (if(state.isNull("projectId"))null else state.optString("projectId"))==id
                    val button=action((if(selectedProject)"✓ " else "")+name) {
                        if(!choosing && overlay===picker && selected==sessionId) {
                            choosing=true
                            work {
                                try {
                                    val body=JSONObject().put("projectId",id ?: JSONObject.NULL)
                                    if(!create)body.put("sessionId",selected)
                                    val result=requestClient().json(if(create)"/api/session/new" else "/api/session/project",body)
                                    postResult {
                                        choosing=false
                                        if(overlay===picker && selected==sessionId) {
                                            if(create)setSession(result.getJSONObject("state"))
                                            else { state=result; closeOverlay(); updateControls() }
                                        }
                                    }
                                } catch(error:Exception) { postResult { choosing=false; if(overlay===picker)toast(error.message ?: "选择失败，请重试") } }
                            }
                        }
                    }
                    button.apply {
                        gravity=Gravity.CENTER_VERTICAL or Gravity.START
                        minHeight=dp(42);setPadding(dp(12),dp(8),dp(12),dp(8))
                        mark(if(id==null)"quote" else "folder",accent,17)
                        isSelected=selectedProject
                        if(selectedProject)background=pressable(0xFF493B61.toInt())
                    }
                    list.addView(button)
                }
                val projects=value.getJSONArray("projects")
                for(i in 0 until projects.length()) { val item=projects.getJSONObject(i); option(item.getString("id"),item.getString("name")) }
                option(null,"不选项目")
                list.addView(action("刷新项目") { if(!choosing)projectPicker(create) }.apply { tag="projects-refresh" })
            }
        }
    }
    private fun linkChat(threadId: String) {
        hideKeyboard()
        val source=overlay
        val generation=++chatLinkRequest
        work {
            val value=requestClient().json("/api/session/link",JSONObject().put("threadId",threadId))
            postResult { if(overlay===source && generation==chatLinkRequest)setSession(value) }
        }
    }

    private fun sendMessage() {
        val bridge=client ?: return
        val value=input.text.toString().trim()
        if(value.isEmpty() || sending || recording!=null || voiceBusy || replyInProgress())return
        if(value.length>8000) { toast("消息太长，请分段发送"); return }
        val selected=sessionId
        val key=if(computers.getState("pendingText:$selected")==value)computers.getState("pendingId:$selected").ifEmpty { UUID.randomUUID().toString() } else UUID.randomUUID().toString()
        prefs.edit().putString(computers.stateKey("pendingText:$selected"),value).putString(computers.stateKey("pendingId:$selected"),key).apply()
        sending=true; localError=""; updateControls(); hideKeyboard()
        work {
            val result=bridge.json("/api/message",JSONObject().put("sessionId",selected).put("text",value).put("requestId",key).put("allowFollowup",true))
            postResult {
                prefs.edit().remove(computers.stateKey("pendingText:$selected")).remove(computers.stateKey("pendingId:$selected")).apply(); sending=false
                if(selected==sessionId) {
                    if(input.text.toString().trim()==value)input.setText("")
                    state=result; localError=""; updateMessages(); updateControls(); chatScroll.post { chatScroll.scrollToEnd() }
                }
                schedulePoll()
            }
        }
    }

    private fun detachPanel() {
        if (mode == "companion") {
            companionAvatar?.stop()
            companionAvatar = null
            companionInput = null
            companionMic = null
            pauseCompanion = null
            if (recordingInCompanion) {
                recording?.stop()
                recording = null
                recordingInCompanion = false
                updateWatchScreen()
            }
        }
        openingCompanion = false
        if(backMotion.busy)backMotion.cancel()
        stopConnectionTasks()
        restartLanScan=null
        pauseLanScan=null
        ui.removeCallbacks(searchLater); ui.removeCallbacks(drawerStatusLater); drawerRequest++
        overlay?.let {
            it.animate().cancel();it.alpha=1f
            (it.parent as? ViewGroup)?.removeView(it)
            it.translationX=0f;it.translationY=0f
        }
        overlay=null; drawerRows=null; drawerScroll=null; search=null; mode="chat"
        if (desktopSetupScreenOn) {
            ui.removeCallbacks(releaseDesktopSetupScreen)
            releaseDesktopSetupScreen.run()
        }
        exposeChatAccessibility(true)
        openApprovalToken=""; approvalStateLabel=null; approvalActions.clear()
        activeScroll=if(::chatScroll.isInitialized)chatScroll else null
    }
    private fun closeOverlay() { detachPanel(); panelHistory.clear() }
    private fun popPanel() {
        detachPanel()
        val previous=panelHistory.pollLast() ?: return
        overlay=previous.view; mode=previous.name; activeScroll=previous.scroll
        drawerScroll=previous.drawerScroll; drawerRows=previous.drawerRows; search=previous.search
        openApprovalToken=previous.approvalToken; approvalStateLabel=previous.approvalLabel
        approvalActions.addAll(previous.approvalButtons)
        detailTarget=previous.detail
        restartLanScan=previous.restartLanScan
        if (previous.view === previewPage) previewPage = null
        if (previous.view.parent == null) root.addView(previous.view,FrameLayout.LayoutParams(-1,-1))
        exposeChatAccessibility(false)
        if(mode=="drawer") { if(drawerLoading)loadDrawer(true) else { drawDrawerRows(); ui.post(drawerStatusLater) } }
        updateWatchAuthorizationStatus()
        updateControls()
    }
    private fun navigateBack() {
        hideKeyboard();backMotion.back()
    }
    private fun panel(name: String, animateEntry: Boolean = true): LinearLayout {
        // A chooser returning to its parent refreshes that page without duplicating it.
        if(name!=mode && panelHistory.peekLast()?.name==name)popPanel()
        val current=overlay
        if(current!=null && mode!=name)panelHistory.addLast(PanelSnapshot(
            current,mode,activeScroll,drawerScroll,drawerRows,search,
            openApprovalToken,approvalStateLabel,approvalActions.toList(),detailTarget,restartLanScan
        ))
        detachPanel(); hideKeyboard(); mode=name; activeScroll=null
        val shade=FrameLayout(this).apply {
            background = if (name == "companion") GradientDrawable().apply {
                colors = intArrayOf(0xFF392D50.toInt(), DragonTheme.NIGHT)
                gradientType = GradientDrawable.RADIAL_GRADIENT
                gradientRadius = watchLayout.width * .62f
            } else DragonTheme.backdrop(this@MainActivity,true)
        }
        val page=PanelLayout(this,watchLayout.pageBottom).apply {
            setPadding(watchLayout.pageSide,watchLayout.top,watchLayout.pageSide,watchLayout.pageBottom); isClickable=true
        }
        shade.addView(page,FrameLayout.LayoutParams(-1,-1))
        root.addView(shade,FrameLayout.LayoutParams(-1,-1)); overlay=shade
        exposeChatAccessibility(false)
        if(animateEntry && resumed && backMotion.enabled(shade)) {
            if(name!="approval")shade.alpha=.92f
            shade.translationX=dp(12).toFloat()
            shade.animate().alpha(1f).translationX(0f).setDuration(180).start()
        }

        return page
    }
    private fun exposeChatAccessibility(visible:Boolean) {
        val mode=if(visible)View.IMPORTANT_FOR_ACCESSIBILITY_AUTO else View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        if(::chatPage.isInitialized)chatPage.importantForAccessibility=mode
        if(::latest.isInitialized)latest.importantForAccessibility=mode
        if(visible)scheduleThumbnails()
    }
    private fun headerRow(page:LinearLayout,label:String,left:View,right:View?=null) {
        val top=row()
        top.setPadding(watchLayout.headerInset-watchLayout.pageSide,0,watchLayout.headerInset-watchLayout.pageSide,0)
        top.addView(left,LinearLayout.LayoutParams(watchLayout.button,watchLayout.button))
        top.addView(text(label,13f,ink,true).apply {
            gravity=Gravity.CENTER;maxLines=1;ellipsize=TextUtils.TruncateAt.END
        },LinearLayout.LayoutParams(0,-1,1f))
        top.addView(right ?: View(this),LinearLayout.LayoutParams(watchLayout.button,watchLayout.button))
        page.addView(top,LinearLayout.LayoutParams(-1,watchLayout.button))
    }
    private fun pageHeader(page: LinearLayout, label: String) {
        headerRow(page,label,icon("back","返回上一页") { navigateBack() })
    }
    private fun contentPage(name:String,title:String):LinearLayout =
        (if(mode==name)(overlay as? FrameLayout)?.getChildAt(0) as? LinearLayout else null)
            ?: panel(name).also { pageHeader(it,title) }

    private fun contentScroll(page:LinearLayout):WatchScrollView =
        page.getChildAt(1) as? WatchScrollView ?: scrollView().also { scroll ->
            scroll.addView(column())
            page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        }

    private fun openDrawer() {
        val page=panel("drawer")
        headerRow(page,"聊天",icon("back","关闭历史对话") { closeOverlay() },icon("new","新建对话") { newChat() })
        search=EditText(this).apply {
            setText(drawerQuery); hint="搜索聊天"; textSize=12f; setTextColor(ink); setHintTextColor(muted)
            background=shape(surface,16); setPadding(dp(10),0,dp(8),0); isSingleLine=true; contentDescription="搜索历史对话"
            addTextChangedListener(object:TextWatcher {
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { drawerQuery=s.toString(); ui.removeCallbacks(searchLater); ui.postDelayed(searchLater,400) }
                override fun afterTextChanged(s:Editable?){}
            })
        }
        val field=search!!
        field.visibility=if(drawerSearchExpanded || drawerQuery.isNotBlank())View.VISIBLE else View.GONE
        val tabs=row().apply { background=shape(0xC0252035.toInt(),14);setPadding(dp(2),dp(2),dp(2),dp(2)) }
        fun updateTab(tab:TextView,selected:Boolean) {
            tab.isSelected=selected
            tab.setTextColor(if(selected)accent else muted)
            tab.background=shape(if(selected)0xFF493B61.toInt() else Color.TRANSPARENT,12)
        }
        for((key,label) in listOf("all" to "全部","pinned" to "置顶","archived" to "归档")) {
            tabs.addView(text(label,10f,if(drawerTab==key)accent else muted).apply {
                gravity=Gravity.CENTER; contentDescription="会话分类：$label"; isClickable=true
                updateTab(this,drawerTab==key)
                setOnClickListener {
                    if(drawerTab!=key) {
                        drawerTab=key
                        for(i in 0 until tabs.childCount)updateTab(tabs.getChildAt(i) as TextView,tabs.getChildAt(i)===this)
                        loadDrawer(true)
                    }
                }
            },LinearLayout.LayoutParams(0,dp(28),1f))
        }
        val tools=row()
        tools.addView(tabs,LinearLayout.LayoutParams(0,dp(32),1f))
        val searchButton=icon(if(field.visibility==View.VISIBLE)"close" else "search",if(field.visibility==View.VISIBLE)"清除并关闭搜索" else "搜索聊天") {}
        searchButton.setOnClickListener {
            drawerSearchExpanded=field.visibility!=View.VISIBLE
            field.visibility=if(drawerSearchExpanded)View.VISIBLE else View.GONE
            searchButton.glyph=if(drawerSearchExpanded)"close" else "search"
            searchButton.contentDescription=if(drawerSearchExpanded)"清除并关闭搜索" else "搜索聊天";searchButton.invalidate()
            if(drawerSearchExpanded) {
                field.requestFocus();field.post { (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field,InputMethodManager.SHOW_IMPLICIT) }
            } else { field.setText("");hideKeyboard() }
        }
        tools.addView(searchButton,LinearLayout.LayoutParams(watchLayout.button,watchLayout.button).apply { leftMargin=dp(4) })
        page.addView(tools,LinearLayout.LayoutParams(-1,watchLayout.button).apply { topMargin=dp(4) })
        page.addView(field,LinearLayout.LayoutParams(-1,dp(30)).apply { bottomMargin=dp(4) })
        drawerScroll=scrollView(); drawerRows=column(); drawerScroll!!.addView(drawerRows)
        page.addView(drawerScroll,LinearLayout.LayoutParams(-1,0,1f))
        drawerItems=JSONArray(); drawerCursor=null; loadDrawer(true,locateCurrent=true)
    }
    private fun loadDrawer(reset:Boolean,keepPosition:Boolean=false,locateCurrent:Boolean=false) {
        val query=drawerQuery; val tab=drawerTab; val generation=++drawerRequest
        ui.removeCallbacks(drawerStatusLater)
        if(reset && !keepPosition) {
            drawerItems=JSONArray();drawerCursor=null
            drawerScroll?.scrollTo(0,0)
        }
        drawerError=""
        drawerLoading=true
        if(!keepPosition || drawerItems.length()==0)drawDrawerRows()
        val cursor=if(reset)null else drawerCursor
        val anchor=if(locateCurrent && query.isBlank() && sessionId.isNotBlank()) "&currentSessionId="+URLEncoder.encode(sessionId,"UTF-8") else ""
        work {
            try {
                val path="/api/conversations?tab=$tab&query="+URLEncoder.encode(query,"UTF-8")+(if(cursor==null)"" else "&cursor="+URLEncoder.encode(cursor,"UTF-8"))+anchor
                val value=requestClient().json(path)
                val items=value.getJSONArray("conversations")
                postResult {
                    if(mode!="drawer" || generation!=drawerRequest)return@postResult
                    if(reset)drawerItems=JSONArray()
                    drawerProjects=value.optJSONArray("projects") ?: JSONArray()
                    val seen=(0 until drawerItems.length()).mapTo(mutableSetOf()) { drawerItems.getJSONObject(it).getString("threadId") }
                    for(i in 0 until items.length()) {
                        val item=items.getJSONObject(i)
                        if(seen.add(item.getString("threadId")))drawerItems.put(item)
                    }
                    drawerCursor=if(value.isNull("nextCursor"))null else value.optString("nextCursor").ifEmpty { null }
                    drawerLoading=false; drawDrawerRows()
                    if(locateCurrent && query.isBlank())locateCurrentDrawerRow()
                    ui.postDelayed(drawerStatusLater,5000)
                }
            } catch(error:Exception) {
                postResult {
                    if(mode!="drawer" || generation!=drawerRequest)return@postResult
                    drawerLoading=false
                    drawerError=error.message?.take(100) ?: "无法读取聊天"
                    drawDrawerRows()
                }
            }
        }
    }
    private fun statusColor(item:JSONObject)=when(item.optString("status")) {
        "running"->DragonTheme.RUNNING; "waiting"->DragonTheme.WAITING; "unread"->DragonTheme.UNREAD; else->muted
    }
    private fun setStatusLabel(label:TextView,item:JSONObject) {
        label.text=item.optString("statusLabel","状态未知")+(if(item.optBoolean("unread") && item.optString("status") in listOf("running","waiting"))" · 有新回复" else "")
        label.setTextColor(statusColor(item));label.background=shape((statusColor(item) and 0x00FFFFFF) or 0x20000000,8);label.contentDescription="会话状态：${label.text}"
    }
    private fun refreshDrawerStatuses() {
        if(!resumed || mode!="drawer" || drawerLoading)return
        val generation=drawerRequest; val drawer=overlay
        val ids=JSONArray()
        for(i in 0 until minOf(drawerItems.length(),1000))ids.put(drawerItems.getJSONObject(i).getString("threadId"))
        if(ids.length()==0)return
        work {
            try {
                val result=requestClient().json("/api/conversations/status",JSONObject().put("threadIds",ids)).getJSONObject("states")
                postResult {
                    if(mode!="drawer" || overlay!==drawer || generation!=drawerRequest)return@postResult
                    for(i in 0 until drawerItems.length()) {
                        val item=drawerItems.getJSONObject(i);val id=item.getString("threadId");val update=result.optJSONObject(id) ?: continue
                        for(key in listOf("status","statusLabel","busy","unread"))item.put(key,update.opt(key))
                        drawerStatusLabels[id]?.let { setStatusLabel(it,item) }
                    }
                    ui.postDelayed(drawerStatusLater,5000)
                }
            } catch(error:Exception) {
                postResult {
                    if(mode=="drawer" && overlay===drawer && generation==drawerRequest) {
                        drawerStatusLabels.values.forEach { it.text="状态暂不可刷新"; it.setTextColor(muted) }
                        ui.postDelayed(drawerStatusLater,10000)
                    }
                }
            }
        }
    }
    private fun locateCurrentDrawerRow() {
        val scroll=drawerScroll ?: return
        val current=drawerRows?.findViewWithTag<View>("drawer-current") ?: return
        scroll.centerOnLayout(current)
    }
    private fun drawDrawerRows() {
        val list=drawerRows ?: return
        val compact=prefs.getBoolean("ui.compactList",false)
        list.removeAllViews();drawerStatusLabels.clear()
        val groups=linkedMapOf<String,MutableList<JSONObject>>()
        val names=mutableMapOf<String,String>()
        for(i in 0 until drawerProjects.length()) {
            val project=drawerProjects.getJSONObject(i);val id=project.getString("id")
            groups[id]=mutableListOf();names[id]=project.getString("name")
        }
        for(i in 0 until drawerItems.length()) {
            val item=drawerItems.getJSONObject(i)
            val key=if(item.isNull("projectId"))"" else item.optString("projectId")
            groups.getOrPut(key) { mutableListOf() }.add(item)
            names.putIfAbsent(key,if(key.isEmpty())"其他聊天" else item.optString("projectName","未识别项目"))
        }
        val currentId=currentThreadId()
        for((key,items) in groups) {
            if(items.isEmpty())continue
            val name=names[key] ?: "其他聊天"
            list.addView(text("$name · ${items.size}",12f,accent,true).apply { mark("folder",accent,13);setPadding(dp(4),dp(10),0,dp(6));contentDescription="项目分组：$name" })
            val expanded=expandedProjects.contains(key) || drawerQuery.isNotEmpty()
            val collapsed=items.filterIndexed { index,item -> index<3 || item.getString("threadId")==currentId }
            for(item in if(expanded)items else collapsed) {
                val id=item.getString("threadId");val title=item.getString("title")
                val current=id==currentId
                val itemRow=row().apply {
                    background=pressable(if(current)0xF03B304F.toInt() else 0xC01B182A.toInt(),12)
                    setPadding(dp(7),dp(if(compact)3 else 5),0,dp(if(compact)3 else 5))
                    contentDescription="打开对话：$title"; isSelected=current; isFocusable=true
                    if(current) { tag="drawer-current";stateDescription="当前会话" }
                    setOnClickListener {
                        drawerScroll?.selectionFeedback()
                        if(current)closeOverlay() else linkChat(id)
                    }
                    setOnLongClickListener { showConversationDetail(DetailTarget(id,JSONObject(item.toString()))); true }
                }
                val content=column().apply {
                    minimumHeight=dp(if(compact)34 else 44); gravity=Gravity.CENTER_VERTICAL
                }
                content.addView(text((if(item.optBoolean("pinned"))"★ " else "")+title,12f).apply { maxLines=if(compact)1 else 2;ellipsize=TextUtils.TruncateAt.END })
                val status=text("",9f,muted).apply { setPadding(dp(6),dp(2),dp(6),dp(2)) }
                setStatusLabel(status,item);drawerStatusLabels[id]=status;content.addView(status,LinearLayout.LayoutParams(-2,-2).apply { topMargin=dp(4) })
                itemRow.addView(content,LinearLayout.LayoutParams(0,-2,1f))
                itemRow.addView(icon("more","对话详情：$title") { showConversationDetail(DetailTarget(id,JSONObject(item.toString()))) },LinearLayout.LayoutParams(dp(36),dp(42)))
                list.addView(itemRow,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(3) })
            }
            val hiddenCount=items.size-collapsed.size
            if(hiddenCount>0 && drawerQuery.isEmpty())list.addView(action(if(expanded)"收起 $name" else "展开 $name（$hiddenCount）") {
                if(!expandedProjects.add(key))expandedProjects.remove(key)
                drawDrawerRows()
            })
        }
        if(drawerLoading)list.addView(text("正在读取…",11f,muted).apply { gravity=Gravity.CENTER; setPadding(0,dp(14),0,0) })
        else if(drawerError.isNotEmpty()) {
            list.addView(text(drawerError,11f,muted))
            list.addView(action("重新读取聊天") { loadDrawer(true,keepPosition=true) })
        } else if(drawerItems.length()==0)list.addView(text("没有找到聊天",12f,muted).apply { gravity=Gravity.CENTER; setPadding(0,dp(14),0,0) })
        if(!drawerLoading && drawerError.isEmpty() && drawerCursor!=null)list.addView(action("加载更多") { loadDrawer(false) })
    }

    private fun createContextControls() {
        projectText=action("") { if(currentThreadId().isBlank())projectPicker(false) else toast("当前项目："+state.optString("projectName","其他聊天")) }.apply {
            mark("folder");maxLines=2;ellipsize=TextUtils.TruncateAt.END
        }
        modelText=text("跟随电脑 · 默认 ⌄",10f,muted).apply {
            gravity=Gravity.CENTER;maxLines=1;ellipsize=TextUtils.TruncateAt.END;contentDescription="模型与思考强度"
            isClickable=true;isFocusable=true;setOnClickListener { openModels() }
            background=android.graphics.drawable.RippleDrawable(android.content.res.ColorStateList.valueOf(0x44D5BEF7),null,shape(Color.WHITE,18))
        }
    }
    private fun conversationInfo() {
        showConversationDetail(DetailTarget(currentThreadId(),JSONObject(state.toString())))
    }
    private fun taskWatchLabel(computer: String, session: String) = when {
        taskWatch.watching(computer, session) -> "停止盯这条任务"
        else -> "盯这条任务"
    }

    internal fun updateTaskWatchButton() {
        taskWatchButton?.text = taskWatchLabel(computers.activeId(), sessionId)
        refreshTaskAlertSettings()
    }

    private fun startTaskWatchAfterPermission() {
        if (!resumed) return
        val target = taskWatchGrantedTarget ?: return
        taskWatchGrantedTarget = null
        if (target == (computers.activeId() to sessionId)) toggleTaskWatch(target.first, target.second)
    }

    private fun toggleTaskWatch(computer: String, session: String) {
        if (taskWatch.watching(computer, session)) {
            taskWatch.cancel()
            updateTaskWatchButton()
            return
        }
        if (!taskWatch.notificationsEnabled()) {
            requestTaskNotificationPermission(computer to session)
            return
        }
        val button = taskWatchButton
        button?.isEnabled = false
        work {
            val baseline = runCatching { TaskStatus.read(requestClient(), session) }
            postResult {
                button?.isEnabled = true
                if (computers.activeId() != computer || sessionId != session) return@postResult
                val value = baseline.getOrNull()
                if (value == null) {
                    toast("无法读取任务状态，请检查电脑连接和版本")
                    return@postResult
                }
                taskWatch.start(computer, session, value)
                toast(if (value.active) "开始盯这条任务" else "等待这条对话的下一轮任务")
            }
        }
    }

    private fun requestTaskNotificationPermission(target: Pair<String, String>? = null) {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            (!prefs.getBoolean("taskNotificationAsked", false) ||
                shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS))) {
            taskWatchPermissionTarget = target
            automaticAlertsPermissionPending = target == null
            prefs.edit().putBoolean("taskNotificationAsked", true).apply()
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), TaskWatch.PERMISSION_REQUEST)
        } else {
            openNotificationSettings()
        }
    }

    private fun openNotificationSettings() {
        taskWatch.createChannels()
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun showConversationDetail(target:DetailTarget) {
        val page=panel("context");detailTarget=target;pageHeader(page,"对话详情")
        val scroll=scrollView();val list=column()
        val data=target.data;val current=target.id==currentThreadId()
        list.addView(text(data.optString("title","新对话"),14f,ink,true).apply { setPadding(dp(4),dp(8),dp(4),dp(8)) })
        list.addView(text((computers.active()?.name ?: "未连接电脑")+" · "+if(current)statusText.text else data.optString("statusLabel","历史对话"),10f,muted).apply { setPadding(dp(4),0,dp(4),dp(6)) })
        if(current && (state.optJSONArray("approvals")?.length() ?: 0)>0)list.addView(action("待确认操作",true) { approvalList() })
        val computer = computers.activeId()
        if (current && client != null && computer.isNotEmpty() && sessionId.isNotEmpty()) {
            val session = sessionId
            val button = action(taskWatchLabel(computer, session)) { toggleTaskWatch(computer, session) }
            taskWatchButton = button
            list.addView(button)
        }
        if(current && target.id.isEmpty()) {
            (projectText.parent as? ViewGroup)?.removeView(projectText);list.addView(projectText)
        } else list.addView(text("项目："+data.optString("projectName").ifBlank { "其他聊天" },11f,muted).apply { setPadding(dp(4),dp(4),dp(4),dp(8)) })
        if(target.id.isNotEmpty()) {
            list.addView(action("重命名") { renamePage(target.id,data.optString("title","")) })
            list.addView(action(if(data.optBoolean("pinned"))"取消置顶" else "置顶") { manage(target.id,if(data.optBoolean("pinned"))"unpin" else "pin") })
            list.addView(action(if(data.optBoolean("archived"))"恢复对话" else "归档对话") {
                if(data.optBoolean("archived"))manage(target.id,"restore") else {
                    val confirm=panel("confirm");pageHeader(confirm,"归档对话")
                    confirm.addView(text("归档“${data.optString("title") }”？聊天记录和草稿会保留。",12f,muted))
                    confirm.addView(action("归档",true) { manage(target.id,"archive") })
                    confirm.addView(action("取消") { navigateBack() })
                }
            })
            list.addView(action("在电脑打开") { work { requestClient().json("/api/conversation/open",JSONObject().put("threadId",target.id));postResult { toast("已在电脑打开") } } })
        }
        val error=localError.ifEmpty { state.optString("error") }
        if(error.isNotEmpty())list.addView(text(error,11f,DragonTheme.WAITING))
        scroll.addView(list);page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));updateControls()
    }
    private fun choices(title: String, labels: List<String>, selected: Int? = null, choose: (Int) -> Unit) {
        val page=panel("menu"); pageHeader(page,title)
        val scroll=scrollView(); val list=column()
        val chooser=overlay
        labels.forEachIndexed { index, label ->
            list.addView(action(label) {
                choose(index)
                if (overlay === chooser) popPanel()
            }.apply {
                if (index == selected) {
                    mark("check")
                    isSelected = true
                    contentDescription = "$label，当前选项"
                }
            })
        }
        scroll.addView(list); page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun renamePage(id: String, name: String) {
        val page=panel("rename"); pageHeader(page,"重命名")
        val scroll=scrollView(); val list=column()
        val field=EditText(this).apply {
            setText(name); textSize=12f; setTextColor(ink); setHintTextColor(muted); hint="对话名称"; maxLines=3
            setSelectAllOnFocus(true); contentDescription="对话名称"; background=shape(surface,12); setPadding(dp(10),dp(8),dp(10),dp(8))
            imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        list.addView(field,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(8) })
        list.addView(action("保存名称",true) {
            val title=field.text.toString().trim()
            if(title.isEmpty())toast("请输入名称") else { hideKeyboard();manage(id,"rename",title) }
        })
        scroll.addView(list); page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun manage(id: String, operation: String, title: String?=null) {
        if(!resumed || managing)return
        val source=overlay
        managing=true
        work {
            try { requestClient().json("/api/conversation/action",JSONObject().put("threadId",id).put("action",operation).put("title",title)) }
            catch(error:Exception) { postResult { managing=false;toast(error.message ?: "操作失败，请重试") };return@work }
            postResult {
                managing=false
                toast(when(operation) { "rename"->"名称已同步到电脑"; "pin"->"已置顶"; "unpin"->"已取消置顶"; "archive"->"已归档"; else->"已恢复" })
                detailTarget?.takeIf { it.id==id }?.let { target ->
                    when(operation) { "rename"->target.data.put("title",title);"pin","unpin"->target.data.put("pinned",operation=="pin");"archive","restore"->target.data.put("archived",operation=="archive") }
                    if(overlay===source) {
                        if(operation=="archive" && id==currentThreadId()) { closeOverlay();openDrawer() }
                        else { if(mode!="context")popPanel();showConversationDetail(target) }
                    }
                }
                fetch();if(mode=="drawer")loadDrawer(true,keepPosition=true)
            }
        }
    }
    private fun messageMenu(id: String) {
        val messages=state.optJSONArray("messages") ?: return
        val message=(0 until messages.length()).map { messages.getJSONObject(it) }.firstOrNull { it.optString("id")==id } ?: return
        val assistant=message.optString("role")=="assistant"
        val choices=if(assistant)arrayOf("复制","朗读回复","引用到输入框","重新提问") else arrayOf("复制","放入输入框")
        choices("消息操作",choices.toList()) { option ->
            when {
                option==0 -> { (getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("聊天消息",message.getString("text"))); toast("已复制") }
                assistant && option==1 -> speak(id)
                assistant && option==3 -> {
                    val user=(messages.length()-1 downTo 0).map { messages.getJSONObject(it) }.firstOrNull { it.optString("role")=="user" }
                    if(user!=null)input.setText(user.getString("text"))
                }
                else -> { input.setText(if(assistant)"引用："+message.getString("text")+"\n\n" else message.getString("text")); input.setSelection(input.text.length) }
            }
        }
    }

    private fun openModels() {
        modelsSaving=false
        val generation=++modelRequest
        val settings=state.optJSONObject("settings") ?: JSONObject()
        selectedModel=settings.optString("model"); selectedEffort=settings.optString("thinking")
        val page=contentPage("models","模型与思考")
        val list=contentScroll(page).getChildAt(0) as LinearLayout
        list.removeAllViews()
        list.addView(text("正在读取可用模型…",12f,muted))
        page.getChildAt(2)?.visibility=View.GONE
        work {
            try {
                val result=requestClient().json("/api/models")
                postResult { if(mode=="models" && generation==modelRequest) { models=result.getJSONArray("models");drawModels() } }
            } catch(error:Exception) {
                postResult { if(mode=="models" && generation==modelRequest) {
                    list.removeAllViews()
                    list.addView(text(error.message ?: "模型读取失败",12f,muted))
                    list.addView(action("重新读取模型") { openModels() })
                } }
            }
        }
    }
    private fun effortName(value:String) = when(value) { "low"->"轻量"; "medium"->"均衡"; "high"->"深入"; "xhigh"->"更深入"; "max"->"最高"; "ultra"->"极致"; else->value }
    private fun drawModels() {
        val page=contentPage("models","模型与思考")
        val list=contentScroll(page).getChildAt(0) as LinearLayout
        list.removeAllViews()
        fun selectModel(id:String) {
            if(selectedModel==id)return
            selectedModel=id
            selectedEffort=""
            drawModels()
        }
        list.addView(text("选择后，下次发送生效",10f,muted).apply { gravity=Gravity.CENTER })
        if(models.length()==0)list.addView(text("电脑暂未提供可选模型，仍可跟随电脑。",11f,muted))
        list.addView(action((if(selectedModel.isEmpty())"✓ " else "")+"跟随电脑") { selectModel("") })
        for(i in 0 until models.length()) {
            val model=models.getJSONObject(i); val id=model.getString("id")
            list.addView(action((if(selectedModel==id)"✓ " else "")+model.getString("name")) { selectModel(id) })
        }
        val chosen=(0 until models.length()).map { models.getJSONObject(it) }.firstOrNull { it.getString("id")==selectedModel }
        if(selectedModel.isNotBlank() && chosen==null)list.addView(text("当前模型暂不可选，请选择其他模型或跟随电脑。",11f,muted))
        if(chosen!=null) {
            list.addView(text("思考强度",12f,accent,true).apply { setPadding(0,dp(14),0,dp(3)) })
            list.addView(action((if(selectedEffort.isEmpty())"✓ " else "")+"模型默认") { selectedEffort=""; drawModels() })
            val efforts=chosen.getJSONArray("efforts")
            for(i in 0 until efforts.length()) { val value=efforts.getString(i); list.addView(action((if(selectedEffort==value)"✓ " else "")+effortName(value)) { selectedEffort=value; drawModels() }) }
        }
        for(i in 0 until list.childCount)list.getChildAt(i).isEnabled=!modelsSaving
        val save=page.getChildAt(2) as? TextView ?: action("保存",true) {
            if(modelsSaving)return@action
            val selected=sessionId
            val source=overlay
            val model=selectedModel;val effort=selectedEffort
            modelsSaving=true;drawModels()
            work {
                try {
                    val value=requestClient().json("/api/session/settings",JSONObject().put("sessionId",selected).put("model",model).put("thinking",effort))
                    postResult { modelsSaving=false;if(selected==sessionId) { state=value;if(overlay===source)popPanel();updateControls();toast("已保存，下次发送生效") } }
                } catch(error:Exception) { postResult { modelsSaving=false;if(overlay===source && selected==sessionId) { drawModels();toast(error.message ?: "保存失败，请重试") } } }
            }
        }.also { page.addView(it) }
        save.visibility=View.VISIBLE
        save.text=if(modelsSaving)"正在保存…" else "保存"
        save.isEnabled=!modelsSaving
    }

    private fun settingsList(name: String, title: String): LinearLayout {
        val page = panel(name)
        pageHeader(page, title)
        return contentScroll(page).getChildAt(0) as LinearLayout
    }

    private fun settingSection(list: LinearLayout, title: String) {
        list.addView(text(title, 11f, muted, true).apply {
            isAccessibilityHeading = true
            setPaddingRelative(dp(10), dp(12), dp(10), dp(3))
        })
    }

    private fun settingHint(list: LinearLayout, message: String): TextView =
        text(message, 11f, muted).apply {
            setPaddingRelative(dp(10), dp(5), dp(10), dp(4))
            list.addView(this)
        }

    private inner class SettingLink(
        private val label: String, summary: String, glyph: String, open: () -> Unit
    ) : LinearLayout(this@MainActivity) {
        private val subtitle = text("", 11f, muted).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, dp(2), 0, 0)
        }

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(48)
            setPaddingRelative(dp(10), dp(6), dp(9), dp(6))
            background = pressable(surface, 18)
            isFocusable = true
            layoutParams = LayoutParams(-1, -2).apply { topMargin = dp(5) }
            val margin = dp(7)
            addView(decoration(glyph, accent), LayoutParams(dp(16), dp(16)).apply { marginEnd = margin })
            addView(column().apply {
                addView(text(label, 13f, ink, true))
                addView(subtitle)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }, LayoutParams(0, -2, 1f))
            addView(decoration("forward", muted), LayoutParams(dp(12), dp(12)).apply { marginStart = margin })
            setSummary(summary)
            setOnClickListener { open() }
        }

        private fun decoration(glyph: String, color: Int) = ImageView(this@MainActivity).apply {
            setImageDrawable(GlyphDrawable(glyph, color))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }

        fun setSummary(summary: String) {
            if (subtitle.text.toString() == summary && contentDescription != null) return
            subtitle.text = summary
            contentDescription = "$label，$summary"
        }
    }

    private fun settingsPage() {
        val list = settingsList("settings", "设置")
        list.addView(SettingLink("电脑连接", "未配对", "link", ::computersPage).apply {
            tag = "settings-computer"
        })
        list.addView(SettingLink("账号额度", "剩余用量和重置时间", "usage", { usagePage() }).apply {
            tag = "settings-usage"
        })
        list.addView(SettingLink("语音朗读", "", "speaker", ::speechSettingsPage).apply {
            tag = "settings-speech"
        })
        list.addView(SettingLink("任务提醒", "", "bell", ::taskAlertSettingsPage).apply {
            tag = "settings-task-alerts"
        })
        list.addView(SettingLink("显示与操作", "字号、背景、触感", "palette", ::appearancePage))
        list.addView(SettingLink("设备控制", "", "shield", ::watchControlPage).apply {
            tag = "settings-control"
        })
        list.addView(SettingLink("后台连接", "", "usage", ::backgroundConnectionPage).apply {
            tag = "settings-background"
        })
        list.addView(SettingLink("在线更新", "检查更新", "refresh", ::updatesPage).apply {
            tag = "settings-updates"
        })
        list.addView(SettingLink("关于 WatchChat", BuildConfig.WATCHCHAT_AUTHOR, "shield", ::aboutPage).apply {
            tag = "settings-about"
        })
        val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        val name = applicationInfo.loadLabel(packageManager)
        list.addView(text("$name $version".trimEnd(), 10f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(2))
        })
        refreshSettingsOverview()
    }

    private fun updatesPage() {
        val list = settingsList("updates", "在线更新")
        settingHint(list, "当前版本 v${BuildConfig.VERSION_NAME}")
        settingHint(list, "").tag = "update-status"
        list.addView(action("检查更新", true, updater::proceed).apply { tag = "update-primary" })
        list.addView(action("重新检查", run = updater::check).apply { tag = "update-refresh" })
        settingHint(list, "无法下载或安装时，请用电脑端「安装与更新」通过 ADB 更新。")
        refreshUpdateStatus()
    }

    private fun aboutPage() {
        val list = settingsList("about", "关于 WatchChat")
        val installed = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
        for (line in listOf("WatchChat $installed", "作者：${BuildConfig.WATCHCHAT_AUTHOR}",
            "代码与文档：${BuildConfig.WATCHCHAT_LICENSE}", BuildConfig.WATCHCHAT_REPOSITORY,
            "MIT 允许商用、修改与再分发，分发时保留版权与许可通知。",
            "角色、声音和模型分别遵守原授权；项目并非 OpenAI 官方产品。")) {
            list.addView(text(line, 12f, ink).apply {
                setPadding(dp(10), dp(7), dp(10), dp(7))
                setTextIsSelectable(true)
            })
        }
    }

    private fun refreshSettingsOverview() {
        if (mode != "settings") return
        overlay?.findViewWithTag<SettingLink>("settings-updates")?.setSummary(
            updater.release?.let { "可更新至 v${it.version}" } ?: "当前 v${BuildConfig.VERSION_NAME}")
        val computer = computers.active()
        val online = client != null && state.optBoolean("connected") && !localError.startsWith("电脑离线")
        val connection = when {
            computer == null -> "未配对 · 添加电脑"
            online -> "在线 · ${computer.name}"
            else -> "已配对 · ${computer.name}"
        }
        overlay?.findViewWithTag<SettingLink>("settings-computer")?.setSummary(connection)
        val speech = if (prefs.getBoolean("autoRead", false)) "自动朗读已开启" else "自动朗读已关闭"
        overlay?.findViewWithTag<SettingLink>("settings-speech")?.setSummary(speech)
        val alerts = if (prefs.getBoolean(AutomaticTaskAlerts.ENABLED, false)) "自动提醒已开启" else "可开启自动提醒"
        overlay?.findViewWithTag<SettingLink>("settings-task-alerts")?.setSummary(alerts)
        val control = when {
            computer == null -> "配对后管理授权"
            watchControl.permittedFor(computer) -> "已授权当前电脑"
            else -> "未授权当前电脑"
        }
        overlay?.findViewWithTag<SettingLink>("settings-control")?.setSummary(control)
        val background = if (prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false)) {
            "已开启息屏实时连接"
        } else {
            "息屏联网与电池用量"
        }
        overlay?.findViewWithTag<SettingLink>("settings-background")?.setSummary(background)
    }

    private fun taskAlertSettingsPage() {
        val list = settingsList("task-alert-settings", "任务提醒")
        list.addView(preferenceSwitch(AutomaticTaskAlerts.ENABLED, "自动提醒") {
            watchControl.refresh()
            if (prefs.getBoolean(AutomaticTaskAlerts.ENABLED, false) && !taskWatch.notificationsEnabled()) {
                requestTaskNotificationPermission()
            }
        })
        settingHint(list, "当前配对电脑有任务待回复、待审批或失败时提醒。").apply { tag = "task-alert-scope" }
        list.addView(preferenceSwitch(AutomaticTaskAlerts.COMPLETED, "完成也提醒", default = true))
        list.addView(preferenceSwitch(AutomaticTaskAlerts.RESULT_POPUP, "任务结果弹出横幅") {
            taskWatch.createChannels()
        })
        settingHint(list, "").apply { tag = "task-alert-status" }
        list.addView(action("系统通知设置", run = ::openNotificationSettings))
        list.addView(action("息屏联网设置", run = ::backgroundConnectionPage))
        refreshTaskAlertSettings()
    }

    private fun refreshTaskAlertSettings() {
        val status = overlay?.findViewWithTag<TextView>("task-alert-status") ?: return
        status.text = when {
            !taskWatch.notificationsEnabled() -> "系统通知已关闭"
            !prefs.getBoolean(AutomaticTaskAlerts.ENABLED, false) -> "仍可在对话详情里单独盯一轮任务"
            computers.activeId().isBlank() -> "请先配对电脑"
            else -> taskWatch.automaticStatus.ifBlank { "正在连接电脑…" }
        }
    }

    private fun speechSettingsPage() {
        val list = settingsList("speech-settings", "语音朗读")
        list.addView(preferenceSwitch("autoRead", "自动朗读", onChange = ::refreshReadAloudSettings))
        settingHint(list, "当前对话收到新回复时朗读，亮屏和息屏均可用。")
        list.addView(preferenceSwitch("readOnComputer", "电脑同步播放"))
        settingHint(list, "手表朗读时，也通过电脑扬声器播放。")
    }

    private fun refreshReadAloudSettings() {
        watchControl.refresh()
        if (state.has("messages")) backgroundSpeech.seed(sessionId, lastSpoken)
        updateWatchAuthorizationStatus()
    }

    private fun watchControlPage() {
        val list = settingsList("watch-control", "设备控制")
        val computer = computers.active()
        if (computer == null) {
            settingHint(list, "先配对电脑，再管理这台电脑的控制权限。")
            list.addView(SettingLink("电脑连接", "扫描或添加电脑", "link", ::computersPage))
            return
        }
        settingSection(list, computer.name)
        list.addView(preferenceSwitch(watchControl.preferenceKey(computer), "允许此电脑控制") {
            watchControl.refresh()
            updateWatchAuthorizationStatus()
        })
        settingHint(list, "允许已配对的这台电脑向手表发送控制指令。")
        list.addView(preferenceSwitch(WatchControl.BACKGROUND_PREFERENCE, "允许后台控制") {
            watchControl.refresh()
            updateWatchAuthorizationStatus()
            if (watchControl.backgroundRequested() &&
                prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false)) {
                requestWatchBatteryExemption()
            }
        })
        settingHint(list, "息屏可接收唤醒指令。解锁后才能操作界面。")
        settingHint(list, "读屏与触控需要 WatchChat 无障碍服务。请在电脑客户端安装时启用。").apply {
            tag = "watch-accessibility-status"
        }
        list.addView(action("授权读取心率") {
            requestPermissions(arrayOf(Manifest.permission.BODY_SENSORS), WatchActions.HEART_PERMISSION_REQUEST)
        }.apply {
            tag = "watch-heart-permission"
        })
        updateWatchAuthorizationStatus()
    }

    private fun backgroundConnectionPage() {
        val list = settingsList("background-connection", "后台连接")
        list.addView(preferenceSwitch(WatchConnectionService.REALTIME_PREFERENCE, "息屏实时连接") {
            if (prefs.getBoolean(WatchConnectionService.REALTIME_PREFERENCE, false)) {
                requestWatchBatteryExemption()
            }
            updateWatchAuthorizationStatus()
        })
        settingHint(list, "后台有朗读、任务提醒或设备控制时，保持连接可减少延迟，也会增加耗电。")
        settingSection(list, "系统电池设置")
        settingHint(list, "").apply { tag = "watch-battery-status" }
        list.addView(action("允许息屏联网", run = ::requestWatchBatteryExemption).apply {
            tag = "watch-battery-exemption"
        })
        updateWatchAuthorizationStatus()
    }

    private fun watchControlAllowed() = computers.active()?.let(watchControl::permittedFor) == true

    internal fun updateWatchAuthorizationStatus() {
        val allowed = watchControlAllowed()
        overlay?.findViewWithTag<TextView>("watch-accessibility-status")?.visibility =
            if (allowed && !watchControl.accessibilityConnected) View.VISIBLE else View.GONE
        overlay?.findViewWithTag<TextView>("watch-heart-permission")?.visibility =
            if (allowed && !watchControl.heartPermitted()) View.VISIBLE else View.GONE
        val batteryStatus = overlay?.findViewWithTag<TextView>("watch-battery-status") ?: return
        val needsService = watchControl.connectionServiceRequested()
        val batteryExempt = watchControl.batteryExempt()
        overlay?.findViewWithTag<TextView>("watch-battery-exemption")?.visibility =
            if (needsService && !batteryExempt) View.VISIBLE else View.GONE
        batteryStatus.text = when {
            batteryExempt -> "已允许 WatchChat 在后台联网。"
            needsService -> "系统可能在息屏后暂停联网，导致提醒或指令延迟。"
            else -> "有后台任务时，可在这里授权息屏联网。"
        }
    }

    private fun requestWatchBatteryExemption() {
        if (!watchControl.connectionServiceRequested() || watchControl.batteryExempt()) return
        val request = Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            android.net.Uri.fromParts("package", packageName, null))
        if (runCatching { startActivity(request) }.isSuccess) return
        runCatching { startActivity(Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
            .onFailure { toast("请在系统电池设置中允许 WatchChat 后台运行") }
    }

    private fun preferenceSwitch(
        key: String, label: String, default: Boolean = false, onChange: () -> Unit = {}
    ): android.widget.Switch = android.widget.Switch(this).apply {
        text = label
        textSize = 13f
        setTextColor(ink)
        thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(accent, muted)
        )
        trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(0xFF675484.toInt(), 0xFF494159.toInt())
        )
        gravity = Gravity.CENTER_VERTICAL
        minHeight = dp(48)
        switchPadding = dp(8)
        setPaddingRelative(dp(10), dp(4), dp(10), dp(4))
        background = pressable(surface, 18)
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(5) }
        isChecked = prefs.getBoolean(key, default)
        setOnCheckedChangeListener { _, checked ->
            prefs.edit().putBoolean(key, checked).apply()
            onChange()
        }
    }

    private fun settingChoice(
        list: LinearLayout, label: String, glyph: String, options: List<String>,
        current: () -> Int, save: (Int) -> Unit
    ) {
        lateinit var entry: SettingLink
        entry = SettingLink(label, options[current()], glyph) {
            choices(label, options, selected = current()) { index ->
                save(index)
                entry.setSummary(options[index])
            }
        }
        list.addView(entry)
    }

    private fun refreshAppearance() {
        root.background = DragonTheme.backdrop(this)
        overlay?.background = DragonTheme.backdrop(this, true)
        panelHistory.forEach { it.view.background = DragonTheme.backdrop(this, true) }
    }

    private fun appearancePage() {
        val list = settingsList("appearance", "显示与操作")
        val sizes = listOf(12, 13, 15)
        settingChoice(list, "聊天字号", "type", listOf("较小", "标准", "较大"),
            { sizes.indexOf(prefs.getInt("fontSize", 13)).takeIf { it >= 0 } ?: 1 }
        ) { index ->
            prefs.edit().putInt("fontSize", sizes[index]).apply()
            updateMessages(true)
        }
        settingChoice(list, "聊天背景", "palette", listOf("龙娘插画", "纯净阅读"),
            { if (prefs.getBoolean("ui.quietBackground", false)) 1 else 0 }
        ) { index ->
            prefs.edit().putBoolean("ui.quietBackground", index == 1).apply()
            refreshAppearance()
        }
        list.addView(preferenceSwitch("ui.deepBackground", "加深背景", onChange = ::refreshAppearance))
        list.addView(preferenceSwitch("ui.compactList", "紧凑历史列表"))
        settingSection(list, "操作")
        list.addView(preferenceSwitch("ui.haptics", "触感反馈", default = true))
        list.addView(SettingLink("手势指南", "返回、表冠与长按", "gesture", ::inputHelp))
    }

    private fun inputHelp() {
        val list = settingsList("input-help", "手势指南")
        for((title,description) in listOf(
            "旋转表冠" to "滚动当前聊天、历史列表或面板，无需先点列表。",
            "历史对话" to "只点击左上角菜单打开，横向滑动不会展开。",
            "陪伴模式" to "从聊天页顶栏下滑进入，从陪伴页上拉回聊天。消息区上下滑动用于滚动聊天。",
            "账号额度" to "打开「设置 → 账号额度」查看剩余用量和重置时间。",
            "停止与确认" to "回复中发送位变成停止方块，结束后恢复发送。需要选择时自动弹窗，关闭后可从对话详情重新打开。",
            "滑动返回" to "左滑或右滑逐级返回上一页，聊天首页再滑动才退出。也可点击左上角返回；输入框内滑动不触发返回。",
            "双击聊天区" to "回到最新消息。输入框和操作按钮不触发此手势。",
            "长按消息" to "打开复制、朗读、引用等操作。",
            "表冠按下" to "由手表系统处理，保留返回或应用列表功能。"
        )) { list.addView(text(title,12f,accent,true).apply { setPadding(0,dp(12),0,dp(4)) });list.addView(text(description,11f,muted)) }
    }
    private fun companionPage(swipe: Boolean = false) {
        val page = panel("companion", animateEntry = !swipe)
        pageHeader(page, "陪伴模式")
        val avatar = CompanionAvatar(this).apply {
            tag = "companion-avatar"
            contentDescription = "摸摸 GPT 娘的头"
            isFocusable = true
        }
        companionAvatar = avatar
        page.addView(avatar, LinearLayout.LayoutParams(-1, 0, 1f))
        val caption = text("你好呀，来摸摸我的头。", 11f, ink).apply {
            tag = "companion-caption"
            gravity = Gravity.CENTER
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            setPadding(dp(5), dp(2), dp(5), dp(4))
        }
        page.addView(caption, LinearLayout.LayoutParams(-1, -2))
        avatar.setOnClickListener {
            avatar.play(listOf("pet"))
            caption.text = "好舒服呀。"
        }
        val editor = EditText(this).apply {
            tag = "companion-input"
            hint = "说句话…"
            textSize = 11f
            setTextColor(ink)
            setHintTextColor(muted)
            isSingleLine = true
            setPadding(dp(6), 0, dp(6), 0)
            filters = arrayOf(android.text.InputFilter.LengthFilter(256))
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEND
        }
        companionInput = editor
        val composer = row().apply { background = shape(surface) }
        val mike = icon("mic", "对 GPT 娘说话") { toggleRecording() }
        companionMic = mike
        val sendReply = icon("send", "发送给 GPT 娘") { }
        val size = watchLayout.chatButton
        composer.addView(mike, LinearLayout.LayoutParams(size, size))
        composer.addView(editor, LinearLayout.LayoutParams(0, size, 1f))
        composer.addView(sendReply, LinearLayout.LayoutParams(size, size))
        val bottom = watchLayout.height - watchLayout.pageBottom
        val inset = maxOf(watchLayout.pageSide, watchLayout.insetForBand(bottom-size, bottom))
        val composerWidth = minOf(watchLayout.chatComposerWidth, watchLayout.width - 2*inset).coerceAtLeast(size*2+dp(30))
        page.addView(composer, LinearLayout.LayoutParams(composerWidth, size).apply { gravity = Gravity.CENTER_HORIZONTAL })
        page.isFocusableInTouchMode = true
        page.requestFocus()
        val profile = computers.activeId()
        var activeRequest: String? = null
        pauseCompanion = {
            if (activeRequest != null) caption.text = "已暂停等待。可在电脑查看这次回复。"
            activeRequest = null
            sendReply.isEnabled = true
            avatar.setBase("idle")
        }
        fun validPage() = resumed && companionAvatar === avatar && computers.activeId() == profile
        fun showReply(raw: String) {
            if (!validPage()) return
            activeRequest = null
            sendReply.isEnabled = true
            avatar.setBase("idle")
            val reply = CompanionReply.decode(raw)
            caption.text = reply.text
            avatar.play(reply.actions)
        }
        fun failed(message: String) {
            if (!validPage()) return
            activeRequest = null
            sendReply.isEnabled = true
            avatar.setBase("idle")
            caption.text = message
        }
        fun readReply(id: String, prompt: String, request: String, remaining: Int) {
            if (!validPage() || activeRequest != request) return
            work {
                try {
                    val response = requestClient().json("/api/state?sessionId=$id")
                    val messages = response.optJSONArray("messages") ?: JSONArray()
                    val turn = (0 until messages.length()).mapNotNull { messages.optJSONObject(it) }
                    val userTurn = turn.lastOrNull {
                        it.optString("role") == "user" && it.optString("text") == prompt
                    }?.optString("turnId").orEmpty()
                    val answer = turn.lastOrNull {
                        userTurn.isNotBlank() && it.optString("turnId") == userTurn &&
                            it.optString("role") == "assistant" && it.optString("phase") != "commentary" &&
                            it.optString("text").isNotBlank()
                    }
                    postResult {
                        if (activeRequest != request || !validPage()) return@postResult
                        if (!response.optBoolean("busy") && answer != null) showReply(answer.optString("text"))
                        else if (!response.optBoolean("connected")) failed("电脑暂时离线。")
                        else if (response.optBoolean("waitingOnApproval")) failed("请在电脑处理这次会话。")
                        else if (!response.optBoolean("busy") && response.optString("error").isNotBlank())
                            failed(response.optString("error"))
                        else if (remaining <= 0) failed("这次回复还没回来，请在电脑查看。")
                        else ui.postDelayed({ readReply(id, prompt, request, remaining-1) }, 1500)
                    }
                } catch (error: Exception) {
                    postResult { if (activeRequest == request) failed(error.message ?: "电脑连接失败。") }
                }
            }
        }
        fun sendToCompanion() {
            val message = editor.text.toString().trim()
            if (message.isBlank() || activeRequest != null || recording != null || voiceBusy) return
            val bridge = client
            if (bridge == null) {
                caption.text = "先在设置里连接电脑。"
                return
            }
            val request = UUID.randomUUID().toString()
            val prompt = CompanionReply.prompt(message, request)
            val key = computers.stateKey("companionSessionId", profile)
            val existing = prefs.getString(key, "").orEmpty()
            activeRequest = request
            sendReply.isEnabled = false
            hideKeyboard()
            editor.clearFocus()
            avatar.setBase("think")
            caption.text = "我想一下……"
            work {
                try {
                    val transport = requestClient()
                    val id = existing.ifEmpty {
                        transport.json("/api/session/new", JSONObject().put("projectId", JSONObject.NULL))
                            .getString("sessionId").also { prefs.edit().putString(key, it).apply() }
                    }
                    transport.json("/api/message", JSONObject().put("sessionId", id)
                        .put("text", prompt).put("requestId", request))
                    postResult {
                        if (validPage() && activeRequest == request) {
                            if (editor.text.toString().trim() == message) editor.setText("")
                            readReply(id, prompt, request, 60)
                        }
                    }
                } catch (error: Exception) {
                    postResult { if (activeRequest == request) failed(error.message ?: "消息发送失败。") }
                }
            }
        }
        sendReply.setOnClickListener { sendToCompanion() }
        editor.setOnEditorActionListener { _, action, _ ->
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_SEND) false
            else { sendToCompanion(); true }
        }
        editor.setOnFocusChangeListener { _, focused ->
            if (activeRequest == null && recording == null) avatar.setBase(if (focused) "listen" else "idle")
        }
        updateControls()
        if (resumed && !swipe) avatar.start()
    }

    private fun usagePage(force: Boolean=false) {
        val page=contentPage("usage","账号额度")
        val panelView=overlay
        val generation=++usageRequest
        val list=contentScroll(page).getChildAt(0) as LinearLayout
        val refresh=list.findViewWithTag<TextView>("usage-refresh")
        val loading=text("正在读取电脑账号额度…",11f,muted).apply { gravity=Gravity.CENTER; setPadding(0,dp(24),0,dp(12)) }
        if(refresh==null) {
            list.removeAllViews()
            list.addView(loading)
        } else {
            refresh.text="正在刷新…"
            refresh.isEnabled=false
        }
        fun percent(value:Double)=if(value%1.0==0.0)value.toInt().toString() else String.format(Locale.CHINA,"%.1f",value)
        fun windowName(minutes:Int)=when { minutes==10080->"每周额度"; minutes==300->"5小时额度"; minutes>0 && minutes%1440==0->"${minutes/1440}天额度"; minutes>0 && minutes%60==0->"${minutes/60}小时额度"; minutes>0->"${minutes}分钟额度"; else->"用量额度" }
        fun date(value:Long)=SimpleDateFormat("M月d日 HH:mm",Locale.CHINA).format(Date(value*1000))
        work {
            try {
                val value=requestClient().json("/api/usage"+if(force)"?refresh=1" else "")
                postResult {
                    if(mode!="usage" || overlay!==panelView || generation!=usageRequest)return@postResult
                    list.removeAllViews()
                    if(value.optBoolean("stale"))list.addView(text(value.optString("error"),10f,Color.rgb(242,173,146)).apply { setPadding(0,dp(5),0,dp(8)) })
                    val groups=value.optJSONArray("groups") ?: JSONArray()
                    if(groups.length()==0)list.addView(text("电脑暂未提供额度信息",12f,muted).apply { setPadding(0,dp(16),0,dp(16)) })
                    for(i in 0 until groups.length()) {
                        val group=groups.getJSONObject(i)
                        val plan=when(group.optString("planType")) { "prolite"->"Pro Lite"; "pro"->"Pro"; "plus"->"Plus"; "team"->"Team"; "business"->"Business"; "free"->"Free"; else->"" }
                        list.addView(text(group.optString("name","Codex")+(if(plan.isEmpty())"" else " · $plan"),12f,ink,true).apply { setPadding(0,dp(8),0,dp(6)) })
                        val windows=group.optJSONArray("windows") ?: JSONArray()
                        if(windows.length()==0)list.addView(text("暂无可用额度数据",11f,muted))
                        for(j in 0 until windows.length()) {
                            val window=windows.getJSONObject(j)
                            val card=column().apply { background=shape(surface,14); setPadding(dp(10),dp(10),dp(10),dp(10)) }
                            card.addView(text(windowName(window.optInt("windowDurationMins",0)),10f,muted))
                            card.addView(text(if(window.isNull("remainingPercent"))"剩余额度未知" else "剩余 ${percent(window.getDouble("remainingPercent"))}%",19f,accent,true).apply { setPadding(0,dp(5),0,dp(6)) })
                            if(!window.isNull("usedPercent"))card.addView(text("已用 ${percent(window.getDouble("usedPercent"))}%",10f,muted))
                            if(!window.isNull("resetsAt"))card.addView(text("重置："+date(window.getLong("resetsAt")),10f,ink).apply { setPadding(0,dp(5),0,0) })
                            list.addView(card,LinearLayout.LayoutParams(-1,-2).apply { bottomMargin=dp(8) })
                        }
                        if(group.optBoolean("limitReached"))list.addView(text("当前额度已达上限",11f,Color.rgb(242,173,146)))
                        val credits=group.optJSONObject("credits")
                        if(credits!=null)list.addView(text(if(credits.optBoolean("unlimited"))"额外点数：不限量" else if(credits.isNull("balance"))"额外点数：暂无信息" else "额外点数："+credits.optString("balance"),10f,muted).apply { setPadding(0,dp(3),0,dp(4)) })
                    }
                    if(!value.isNull("availableResetCount"))list.addView(text("可用额度重置：${value.optInt("availableResetCount")}次",10f,muted).apply { setPadding(0,dp(6),0,dp(4)) })
                    val time=runCatching { java.time.Instant.parse(value.optString("updatedAt")).epochSecond }.getOrNull()
                    if(time!=null)list.addView(text("更新："+date(time),9f,muted))
                    list.addView(text("这是账号共享额度，两端用量合并计算。",10f,muted).apply { setPadding(0,dp(9),0,dp(4)) })
                    list.addView(action("刷新额度",true) { usagePage(true) }.apply { tag="usage-refresh" })
                }
            } catch(error:Exception) {
                postResult {
                    if(mode!="usage" || overlay!==panelView || generation!=usageRequest)return@postResult
                    val message=error.message ?: "读取额度失败"
                    if(refresh==null) {
                        loading.text=message
                        list.addView(action("重新读取",true) { usagePage(true) })
                    } else {
                        refresh.text="重试刷新"
                        refresh.isEnabled=true
                        toast(message)
                    }
                }
            }
        }
    }
    private fun interruptReply() {
        if(controlling || !state.optBoolean("canInterrupt"))return
        val selected=sessionId; val turn=state.optString("turnId")
        if(turn.isEmpty() || turn=="null") { fetch(); return }
        controlling=true; localError=""; updateControls()
        work {
            val result=requestClient().json("/api/interrupt",JSONObject().put("sessionId",selected).put("turnId",turn))
            postResult { controlling=false; if(selected==sessionId) { state=result.getJSONObject("state"); localError=""; updateMessages(); updateControls(); toast(if(result.optJSONObject("result")?.optBoolean("alreadyFinished")==true)"这次回复已经结束" else "已停止本次回复") } }
        }
    }
    private fun approvalList() {
        val items=state.optJSONArray("approvals") ?: JSONArray()
        if(items.length()==0) { toast("当前没有待确认操作"); fetch(); return }
        if(items.length()==1) { approvalPage(items.getJSONObject(0)); return }
        choices("待确认操作",(0 until items.length()).map { items.getJSONObject(it).optString("title") }) { approvalPage(items.getJSONObject(it)) }
    }
    private fun approvalPage(item: JSONObject) {
        val selected=sessionId; val token=item.getString("token")
        rememberApproval(token)
        val page=panel("approval"); pageHeader(page,item.optString("title","待确认"))
        val source=overlay
        openApprovalToken=token
        val scroll=scrollView(); val list=column(); val answers=JSONObject()
        val details=item.optString("details")
        if(details.isNotEmpty())list.addView(text(details,11f).apply { setPadding(0,dp(8),0,dp(12)); setTextIsSelectable(true) })
        val questions=item.optJSONArray("questions") ?: JSONArray()
        for(i in 0 until questions.length()) {
            val question=questions.getJSONObject(i); val id=question.getString("id")
            list.addView(text(question.optString("question",question.optString("header")),12f,ink,true).apply { setPadding(0,dp(10),0,dp(5)) })
            val options=question.optJSONArray("options") ?: JSONArray(); val optionViews=mutableListOf<TextView>()
            var field: EditText?=null
            for(j in 0 until options.length()) {
                val option=options.getJSONObject(j); val label=option.getString("label"); val description=option.optString("description")
                val button=action(label+(if(description.isEmpty())"" else "\n"+description)) {
                    answers.put(id,label); field?.setText("")
                    optionViews.forEachIndexed { index,view -> view.setTextColor(if(index==j)accent else ink); view.background=shape(if(index==j)0xFF3B304F.toInt() else surface,18) }
                }
                optionViews.add(button);list.addView(button)
            }
            if(options.length()==0 || question.optBoolean("isOther")) {
                field=EditText(this).apply {
                    textSize=12f; setTextColor(ink); setHintTextColor(muted); hint=if(options.length()>0)"或填写其他回答" else "填写回答"; contentDescription="回答：$id"
                    background=shape(surface,12); setPadding(dp(9),dp(8),dp(9),dp(8)); minLines=1; maxLines=4
                    imeOptions=EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    if(question.optBoolean("isSecret"))inputType=129
                    else if(question.optString("valueType") in listOf("number","integer"))inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED
                    addTextChangedListener(object:TextWatcher {
                        override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                        override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int) { if(!s.isNullOrEmpty()) { answers.put(id,s.toString()); optionViews.forEach { it.setTextColor(ink); it.background=shape(surface,18) } } else if((0 until options.length()).none { options.getJSONObject(it).optString("label")==answers.optString(id) })answers.remove(id) }
                        override fun afterTextChanged(s:Editable?){}
                    })
                }
                list.addView(field,LinearLayout.LayoutParams(-1,-2).apply { topMargin=dp(6) })
            }
        }
        approvalStateLabel=text("选择后会同步到电脑",9f,muted).apply { gravity=Gravity.CENTER; setPadding(0,dp(10),0,dp(5)) }
        list.addView(approvalStateLabel)
        val actions=item.optJSONArray("actions") ?: JSONArray()
        for(i in 0 until actions.length()) {
            val value=actions.getJSONObject(i); val actionId=value.getString("id")
            val button=action(value.getString("label"),actionId=="accept" || actionId=="answer") {
                if(controlling || selected!=sessionId)return@action
                if(actionId=="answer") {
                    val missing=(0 until questions.length()).map { questions.getJSONObject(it) }.any { q -> q.optBoolean("required",true) && answers.optString(q.getString("id")).isBlank() }
                    if(missing) { toast("请完成所有必填问题"); return@action }
                }
                controlling=true; localError=""; hideKeyboard(); updateControls()
                work {
                    try {
                        val response=requestClient().json("/api/approval",JSONObject().put("sessionId",selected).put("token",token).put("action",actionId).put("answers",if(actionId=="answer")answers else JSONObject.NULL))
                        postResult {
                            controlling=false
                            if(selected==sessionId) {
                                state=response.getJSONObject("state"); localError=""
                                if(overlay===source)closeOverlay()
                                updateMessages(); updateControls(); toast("已同步确认结果")
                            }
                        }
                    } catch(error:Exception) {
                        postResult { controlling=false; localError=error.message?.take(180) ?: "提交失败，请刷新"; updateControls(); toast(localError); fetch() }
                    }
                }
            }
            approvalActions.add(button);list.addView(button)
        }
        scroll.addView(list);page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f));updateControls()
    }
    private fun computersPage() {
        val page=panel("computers"); pageHeader(page,"电脑连接")
        val scroll=scrollView(); val list=column()
        list.addView(action("局域网扫描",true) { lanScanPage() })
        list.addView(action("外网连接") { internetConnectionPage() })
        val saved=computers.all()
        if(saved.isNotEmpty()) {
            list.addView(text("已保存的电脑",11f,muted).apply { setPadding(0,dp(8),0,dp(5)) })
        } else {
            list.addView(text("同一 Wi-Fi 下，扫描并选择电脑后，在手表确认配对。",10f,muted)
                .apply { setPadding(0,dp(8),0,0) })
        }
        for(profile in saved) {
            val item=row()
            val host=if(profile.mode=="tunnel")"外网" else "局域网"
            item.addView(action((if(profile.id==computers.activeId())"✓ " else "")+profile.name+"\n"+host) {
                if(profile.mode=="tunnel")internetConnectionPage(profile,reconnect=true)
                else confirmLanPairing(ConnectionCandidate(profile.id, profile.name, profile.url, profile.pin))
            },LinearLayout.LayoutParams(0,-2,1f))
            item.addView(icon("more","编辑电脑：${profile.name}") { connectionSettings(profile) },LinearLayout.LayoutParams(dp(30),dp(40)))
            list.addView(item)
        }
        scroll.addView(list); page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun connectionSettings(profile: ComputerProfile) {
        val page=panel("connection-options");pageHeader(page,profile.name)
        val scroll=scrollView();val list=column()
        list.addView(action("重新扫描局域网",true) { lanScanPage(profile.id) })
        if(profile.address("lan").isNotEmpty()) {
            list.addView(action("使用已保存的局域网地址") {
                confirmLanPairing(ConnectionCandidate(profile.id, profile.name, profile.address("lan"), profile.pin))
            })
        }
        val hasInternetAddress=profile.address("tunnel").isNotEmpty()
        if(hasInternetAddress) {
            list.addView(action("连接已配对的外网地址") { internetConnectionPage(profile,reconnect=true) })
        }
        list.addView(action(if(hasInternetAddress)"更改外网地址" else "添加外网地址") { internetConnectionPage(profile) })
        scroll.addView(list);page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
    }
    private fun connectionField(hint: String, initial: String, type: Int): EditText = EditText(this).apply {
        this.hint=hint; setText(initial); textSize=11f; setTextColor(ink); setHintTextColor(muted)
        inputType=type; isSingleLine=true
        background=shape(surface,12);setPadding(dp(10),dp(8),dp(10),dp(8))
    }
    private fun internetConnectionPage(profile: ComputerProfile?=null,reconnect:Boolean=false,
        setup: DesktopInternetSetup? = null) {
        val page = panel("internet-connect")
        if (setup != null) {
            desktopSetupScreenOn = true
            updateWatchScreen()
            ui.postDelayed(releaseDesktopSetupScreen, 45_000)
        }
        val source = overlay
        pageHeader(page,if(reconnect)"外网重连" else "外网连接")
        val scroll = scrollView()
        val list = column()
        val savedEndpoint = setup?.url ?: if(reconnect)requireNotNull(profile).address("tunnel") else null
        val address = if(savedEndpoint != null)null else connectionField("外网地址（可带端口）",profile?.address("tunnel").orEmpty(),
            android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI)
        // This field masks a one-time device pairing code.
        @android.annotation.SuppressLint("WearPasswordInput")
        val codeField = if(reconnect || setup != null)null else connectionField("外网配对码","",
            android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_VARIATION_PASSWORD).apply {
            val removeSpaces = android.text.InputFilter { input, start, end, _, _, _ ->
                val value = input.subSequence(start,end)
                value.filterNot(Char::isWhitespace).takeIf { it.length != value.length }
            }
            filters = arrayOf(removeSpaces,android.text.InputFilter.LengthFilter(10))
            transformationMethod = android.text.method.PasswordTransformationMethod.getInstance()
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            isSaveEnabled = false
        }
        if(savedEndpoint != null) {
            list.addView(text(setup?.computerName ?: requireNotNull(profile).name,12f,ink,true))
            list.addView(text(savedEndpoint.orEmpty().removePrefix("https://"),10f,muted))
        } else {
            list.addView(requireNotNull(address))
            list.addView(requireNotNull(codeField))
        }
        val message = text(if(setup != null)"确认连接电脑发来的外网地址。"
            else if(reconnect)"正在验证已保存的电脑…"
            else "在电脑 WatchChat 中生成 10 位外网配对码。",10f,muted)
        val label = if(reconnect)"重试连接" else "配对并连接"
        val connect = action(label,true) {}
        list.addView(message)
        list.addView(connect)
        if(reconnect)list.addView(action("使用新配对码") { internetConnectionPage(profile) })
        scroll.addView(list); page.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        fun feedback(value:String) {
            message.text=value
            message.announceForAccessibility(value)
            scroll.post {
                if(overlay===source && message.bottom>scroll.scrollY+scroll.height-scroll.paddingBottom)
                    scroll.smoothScrollTo(0,message.bottom-scroll.height+scroll.paddingBottom)
            }
        }
        connect.setOnClickListener {
            hideKeyboard()
            val (url,code)=runCatching {
                require(setup?.expired() != true) { "外网配置信息已失效，请从电脑重新发送" }
                val endpoint=ConnectionAddress.internetUrl(savedEndpoint ?: requireNotNull(address).text.toString())
                endpoint to (setup?.code ?: codeField?.let { ConnectionAddress.internetCode(it.text.toString()) })
            }.getOrElse {
                feedback(it.message ?: "请检查地址和配对码")
                return@setOnClickListener
            }
            connect.isEnabled=false
            connect.text="正在连接…"
            feedback(if(reconnect)"正在验证已保存的电脑…" else "正在验证电脑和配对码…")
            val savedComputers=computers.all().associateBy { it.id }
            val generation=connectionEpoch
            fun current()=resumed && overlay===source && generation==connectionEpoch
            fun finish(value:String) {
                connect.isEnabled=true
                connect.text=label
                feedback(value)
            }
            fun failed(error:Throwable) {
                if(!current())return
                pauseInternetConnection=null
                pairingClient?.setForeground(false)
                pairingClient=null
                val message=when(error) {
                    is java.net.UnknownHostException -> "找不到此外网域名，请检查地址"
                    is java.net.SocketTimeoutException, is java.net.ConnectException -> "无法连通此地址，请检查穿透服务和端口"
                    is javax.net.ssl.SSLException -> "无法验证电脑证书，请确认穿透直达原电脑"
                    else -> error.message?.take(100) ?: "外网连接失败，请重试"
                }
                finish(message)
            }
            pauseInternetConnection={ finish("连接已暂停，请重试。") }
            fun verify(certificate:String) {
                val pin=certificate.lowercase()
                val transport=runCatching { BridgeClient(url,if(reconnect)requireNotNull(profile).token else "",pin) }
                    .getOrElse { failed(it); return }
                pairingClient=transport
                pool.execute {
                    val result=runCatching {
                        val info=transport.json("/api/connect/info")
                        val computerId=info.getString("computerId")
                        require(computerId.matches(Regex("[A-Za-z0-9_-]{1,100}"))) { "电脑身份信息无效" }
                        val expectedId = setup?.computerId ?: profile?.id
                        require(expectedId==null || expectedId==computerId) { "此地址对应另一台电脑" }
                        require(info.optString("certificateSha256").equals(pin,ignoreCase=true)) { "电脑证书不一致" }
                        val previous=savedComputers[computerId]
                        require(previous==null || previous.pin.equals(pin,ignoreCase=true)) { "电脑证书已变化，请核对原连接" }
                        if(reconnect) {
                            transport.json("/api/sessions")
                            requireNotNull(profile).withAddress("tunnel",url)
                        } else {
                            val pairingCode=requireNotNull(code)
                            require(info.optInt("internetPairingProtocol")==2) { "请先更新并重启电脑伴侣，再生成数字配对码" }
                            val nonce=UUID.randomUUID().toString().replace("-","")
                            val response=transport.json("/api/connect/internet",JSONObject().put("protocol",2).put("nonce",nonce)
                                .put("proof",ConnectionAddress.internetProof(pairingCode,"watch",pin,nonce)))
                            val id=response.getString("computerId")
                            val token=response.getString("token")
                            require(id==computerId && id.matches(Regex("[A-Za-z0-9_-]{1,100}")) && token.length>=32) { "电脑授权无效" }
                            val proof=ConnectionAddress.internetProof(pairingCode,"computer",pin,nonce,id,token)
                            require(java.security.MessageDigest.isEqual(proof.toByteArray(),response.getString("proof").toByteArray())) {
                                "电脑未能证明外网配对码，请核对连接地址"
                            }
                            ComputerProfile(id,response.getString("computerName"),url,token,pin,"tunnel")
                        }
                    }
                    ui.post {
                        if(!current())return@post
                        result.mapCatching { authorized ->
                            val old=computers.all().firstOrNull { it.id==authorized.id }
                            require(old==null || old.pin.equals(authorized.pin,ignoreCase=true)) { "电脑证书已变化，请核对原连接" }
                            pauseInternetConnection=null
                            connectComputer(old?.withAddress("tunnel",url)?.copy(token=authorized.token) ?: authorized)
                        }.onFailure(::failed)
                    }
                }
            }
            if(setup!=null)verify(setup.pin)
            else if(profile!=null)verify(profile.pin)
            else pool.execute {
                val probe=runCatching { BridgeClient.probeLanCertificate(url) }
                ui.post { if(current())probe.onSuccess(::verify).onFailure(::failed) }
            }
        }
        if(reconnect)connect.performClick()
    }

    private fun stopConnectionTasks() {
        connectionEpoch++
        pauseInternetConnection?.invoke()
        pauseInternetConnection=null
        pauseLanPairing?.invoke()
        pauseLanPairing=null
        lanDiscovery?.let {
            it.stop()
            pauseLanScan?.invoke()
        }
        pauseLanScan=null
        lanDiscovery = null
        scanProgressAnimator?.cancel()
        scanProgressAnimator = null
        pairingClient?.setForeground(false)
        pairingClient = null
    }
    private fun lanScanPage(onlyId: String? = null,preferredAddress: String? = null) {
        val page = panel("lan-scan")
        headerRow(page, "局域网扫描", icon("back", "返回上一页") { navigateBack() },
            icon("refresh", "重新扫描") { restartLanScan?.invoke() })

        val summary = column().apply {
            background = shape(surface, 14)
            setPadding(dp(12), dp(6), dp(12), dp(6))
        }
        val title = text("", 12f, ink, true).apply { gravity = Gravity.CENTER; isSingleLine = true }
        val detail = text("", 10f, muted).apply { gravity = Gravity.CENTER; isSingleLine = true }
        val progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = ColorStateList.valueOf(accent)
            progressBackgroundTintList = ColorStateList.valueOf(0x35D5BEF7)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        summary.addView(title)
        summary.addView(detail)
        summary.addView(progress, LinearLayout.LayoutParams(-1, dp(4)).apply { topMargin = dp(4) })
        page.addView(summary, LinearLayout.LayoutParams(-1, -2))

        val scroll = scrollView()
        val list = column()
        val results = column()
        val empty = text("", 11f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(12), dp(8), dp(5))
        }
        list.addView(results)
        list.addView(empty)
        scroll.addView(list)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        restartLanScan = {
            stopConnectionTasks()
            results.removeAllViews()
            scroll.scrollTo(0, 0)
            title.text = "正在扫描局域网"
            detail.text = "已找到 0 台电脑"
            empty.text = "正在寻找同一 Wi-Fi 下的电脑…"
            empty.visibility = View.VISIBLE
            progress.progress = 0

            val generation = connectionEpoch
            val seen = mutableMapOf<String, ConnectionCandidate>()
            pauseLanScan = {
                title.text="扫描已暂停"
                detail.text="已找到 ${seen.size} 台电脑"
                empty.text="点右上角可重新扫描。"
            }
            val saved = computers.all().associateBy { it.id }
            val animate = backMotion.enabled(progress)
            var secondsLeft = LanDiscovery.SCAN_SECONDS
            fun current() = mode == "lan-scan" && generation == connectionEpoch
            fun showProgress() {
                detail.text = "剩 ${secondsLeft} 秒 · 已找到 ${seen.size} 台"
            }

            lanDiscovery = LanDiscovery(this, preferredAddress = preferredAddress, found = { candidate ->
                if (current() && (onlyId == null || candidate.id == onlyId)) {
                    val previous = seen[candidate.id]
                    if (previous != null && (previous.pin != candidate.pin || previous.url != candidate.url ||
                            previous.lanProof.isNotEmpty())) return@LanDiscovery
                    seen[candidate.id] = candidate
                    val old = saved[candidate.id]
                    if (previous == null) {
                        showProgress()
                        empty.visibility = View.GONE
                        val name = old?.name ?: candidate.name
                        val endpoint = candidate.url.removePrefix("https://")
                        val result = navigation("$name\n$endpoint") {
                            confirmLanPairing(seen.getValue(candidate.id))
                        }
                        results.addView(result)
                    }
                    if (onlyId != null && (old != null || candidate.lanProof.isNotEmpty())) {
                        confirmLanPairing(candidate)
                    }
                }
            }, progress = { seconds ->
                if (current()) {
                    secondsLeft = seconds
                    showProgress()
                    if (animate && scanProgressAnimator == null) {
                        scanProgressAnimator = ValueAnimator.ofInt(progress.progress, progress.max).apply {
                            duration = seconds * 1000L
                            interpolator = LinearInterpolator()
                            addUpdateListener { progress.progress = it.animatedValue as Int }
                            start()
                        }
                    } else if (!animate) {
                        progress.progress = (LanDiscovery.SCAN_SECONDS - seconds) * progress.max / LanDiscovery.SCAN_SECONDS
                    }
                }
            }, finished = { error ->
                if (current()) {
                    pauseLanScan=null
                    scanProgressAnimator?.cancel()
                    scanProgressAnimator = null
                    title.text = if (error == null) "扫描完成" else "扫描暂不可用"
                    detail.text = if (seen.isEmpty()) "未找到电脑" else "已找到 ${seen.size} 台电脑"
                    if (seen.isEmpty()) empty.text = error ?:
                        "确认电脑连接服务正在运行，手表已连接同一 Wi-Fi，再点右上角重新扫描。"
                    progress.progress = if (error == null) progress.max else 0
                }
            })
            lanDiscovery?.start()
        }
        restartLanScan?.invoke()
    }

    private fun confirmLanPairing(target: ConnectionCandidate, scanOnFailure: Boolean = false) {
        val page = panel("pair-device")
        pageHeader(page, "连接电脑")
        val scroll = scrollView()
        val list = column()
        val title = text(target.name, 14f, ink, true).apply { gravity = Gravity.CENTER }
        val endpoint = text(target.url.removePrefix("https://"), 10f, muted).apply { gravity = Gravity.CENTER }
        val message = text("正在检查连接…", 11f, muted).apply {
            gravity = Gravity.CENTER
            setPadding(dp(4), dp(6), dp(4), dp(4))
        }
        val primary = action("正在检查…", true) {}
        fun scanAgain() {
            val previousScan = panelHistory.peekLast()?.name == "lan-scan"
            if (previousScan) {
                popPanel()
                restartLanScan?.invoke()
            } else {
                popPanel()
                lanScanPage(target.id)
            }
        }
        val rescan = action("重新扫描", run = ::scanAgain).apply { visibility = View.GONE }
        list.addView(title)
        list.addView(endpoint)
        list.addView(message)
        list.addView(primary)
        list.addView(rescan)
        scroll.addView(list)
        page.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        val source = overlay
        val old = computers.all().firstOrNull { it.id == target.id }
        val claim = UUID.randomUUID().toString() + UUID.randomUUID().toString()
        val requestId = UUID.randomUUID().toString()

        fun showStatus(detail: String, label: String, retry: (() -> Unit)? = null, canScan: Boolean = false) {
            message.text = detail
            primary.text = label
            primary.isEnabled = retry != null
            primary.visibility = if (label.isEmpty()) View.GONE else View.VISIBLE
            primary.setOnClickListener { retry?.invoke() }
            rescan.visibility = if (canScan) View.VISIBLE else View.GONE
        }

        fun <T> runStep(label: String, transport: BridgeClient, work: () -> T, retry: () -> Unit, done: (T) -> Unit) {
            pairingClient?.setForeground(false)
            pairingClient = transport
            val generation = connectionEpoch
            fun current() = resumed && overlay === source && generation == connectionEpoch
            showStatus("请保持手表和电脑在同一局域网。", label)
            pauseLanPairing = { showStatus("连接已暂停。", "继续连接", retry) }
            pool.execute {
                val result = runCatching(work)
                ui.post {
                    if (!current()) return@post
                    pauseLanPairing = null
                    pairingClient?.setForeground(false)
                    pairingClient = null
                    result.mapCatching(done).onFailure { error ->
                        if (scanOnFailure && error is java.io.IOException) {
                            scanAgain()
                            return@onFailure
                        }
                        val detail = when (error) {
                            is java.io.IOException -> if (error is javax.net.ssl.SSLException)
                                "无法验证电脑证书，请核对电脑后重新扫描。"
                            else "无法连接电脑，请检查 Wi-Fi 和电脑连接服务。"
                            else -> error.message?.take(110) ?: "连接失败，请重试。"
                        }
                        showStatus(detail, "重试", retry, canScan = true)
                    }
                }
            }
        }

        fun submit(name: String) {
            val transport = BridgeClient(target.url, claim, target.pin)
            runStep("正在配对…", transport, work = {
                val request = JSONObject().put("requestId", requestId)
                    .put("claimHash", ConnectionAddress.hash(claim))
                    .put("mode", "lan").put("url", target.url)
                    .put("deviceName", "手表 ${android.os.Build.MODEL}").put("confirmation", "watch")
                    .put("lanProof", target.lanProof)
                val created = transport.json("/api/connect/requests", request)
                require(created.optString("state") == "approved") { "电脑未接受配对，请更新连接服务。" }
                val result = transport.json("/api/connect/requests/$requestId")
                require(result.optString("state") == "approved" && result.getString("computerId") == target.id &&
                    result.getString("certificateSha256") == target.pin) { "电脑身份发生变化，请重新扫描。" }
                val token = result.getString("token")
                require(token.length >= 32) { "设备授权无效" }
                old?.withAddress("lan", target.url)?.copy(token = token, name = name)
                    ?: ComputerProfile(target.id, name, target.url, token, target.pin)
            }, retry = { submit(name) }) { profile ->
                connectComputer(profile)
                toast("已配对并连接")
            }
        }

        fun prepare() {
            if (old != null && old.pin != target.pin) {
                showStatus("电脑证书已变化，请核对原连接。", "", canScan = true)
                return
            }
            val transport = runCatching { BridgeClient(target.url, old?.token.orEmpty(), target.pin) }.getOrElse {
                showStatus(it.message ?: "连接信息不正确。", "", canScan = true)
                return
            }
            runStep("正在检查…", transport, work = {
                val authorized = if (old == null) false else try {
                    transport.json("/api/sessions")
                    true
                } catch (error: BridgeClient.HttpError) {
                    if (error.status != 401) throw error
                    false
                }
                if (authorized || (old != null && target.lanProof.isEmpty())) {
                    null to authorized
                } else {
                    val info = transport.json("/api/connect/info")
                    require(info.getString("computerId") == target.id) { "此地址对应另一台电脑，请重新扫描。" }
                    require(info.getString("certificateSha256") == target.pin) { "电脑证书不一致。" }
                    info to authorized
                }
            }, retry = ::prepare) { (info, authorized) ->
                if (authorized) {
                    connectComputer(requireNotNull(old).withAddress("lan", target.url))
                    return@runStep
                }
                if (info == null) {
                    if (scanOnFailure) scanAgain()
                    else showStatus("原配对已失效，请重新扫描电脑。", "", canScan = true)
                    return@runStep
                }
                val name = info.optString("computerName").trim().take(40).ifBlank { target.name }
                title.text = name
                when {
                    !info.optBoolean("watchConfirmation") ->
                        showStatus("请更新并重启电脑连接服务。", "重新检查", ::prepare)
                    info.optBoolean("lanProofRequired") && target.lanProof.isEmpty() ->
                        showStatus("未收到电脑的配对信息，请重新扫描。", "", canScan = true)
                    else -> {
                        val prompt = when {
                            !info.optBoolean("watchPairingOpen") -> "请在电脑的「手表连接」开启局域网配对，然后在这里确认。"
                            old != null -> "原配对已失效。要重新配对这台电脑吗？"
                            else -> "要配对并连接这台电脑吗？"
                        }
                        showStatus(prompt, "确认配对", { submit(name) })
                    }
                }
            }
        }
        prepare()
    }

    private fun toggleRecording() {
        if (voiceBusy) return
        if(recording!=null) { finishRecording(); return }
        if (mode == "companion" && client == null) { toast("先在设置里连接电脑"); return }
        if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO),1); return }
        hideKeyboard(); releasePlayback()
        runCatching { val value=VoiceRecorder(); recording=value; value.start { postResult { if(recording===value)finishRecording() } }; localError="" }.onFailure { recording=null; toast(it.message ?: "无法开始录音") }
        recordingInCompanion = recording != null && mode == "companion"
        if (recordingInCompanion) companionAvatar?.setBase("listen")
        updateControls()
    }
    private fun finishRecording() {
        val value=recording ?: return
        val companionEditor = if (recordingInCompanion) companionInput else null
        val companionProfile = computers.activeId()
        recordingInCompanion = false
        if (companionEditor != null) companionAvatar?.setBase("idle")
        recording=null; val audio=value.stop(); val selected=sessionId
        if(audio.size<9644 || value.error!=null) { toast(value.error ?: "录音太短，请再说一次"); updateControls(); return }
        voiceBusy=true; updateControls()
        work {
            val result=JSONObject(requestClient().bytes("/api/transcribe",audio,"audio/wav").toString(Charsets.UTF_8)).getString("text")
            postResult {
                voiceBusy=false
                if (companionEditor != null) {
                    if (companionInput === companionEditor && computers.activeId() == companionProfile) {
                        if (companionEditor.text.isNotBlank()) companionEditor.append(" ")
                        companionEditor.append(result)
                    }
                } else if(selected==sessionId) { val prefix=input.text.toString(); input.setText(prefix+(if(prefix.isEmpty())"" else " ")+result); input.setSelection(input.text.length); localError="" }
                else { computers.putState("draft:$selected",result); toast("识别文字已保存到原对话草稿") }
                updateControls()
            }
        }
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray) {
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        val granted = grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED
        when (requestCode) {
            1 -> if (granted) toggleRecording() else toast("允许麦克风权限后才能录音")
            TaskWatch.PERMISSION_REQUEST -> {
                val target = taskWatchPermissionTarget
                val automatic = automaticAlertsPermissionPending
                taskWatchPermissionTarget = null
                automaticAlertsPermissionPending = false
                if (!granted) toast("允许通知后才能收到任务提醒")
                else if (automatic) watchControl.refresh()
                else {
                    taskWatchGrantedTarget = target
                    startTaskWatchAfterPermission()
                }
                refreshTaskAlertSettings()
            }
            WatchActions.HEART_PERMISSION_REQUEST -> {
                updateWatchAuthorizationStatus()
                if (!granted) toast("允许传感器权限后才能读取心率")
            }
        }
    }
    private fun speak(id:String) {
        if(id.isEmpty() || !resumed)return
        backgroundSpeech.stopPlayback()
        val selected=sessionId
        val desktop = prefs.getBoolean("readOnComputer", false)
        releasePlayback(); val generation=playbackGeneration
        val requested=SpeechPlayback(System.nanoTime()) {
            postResult {
                if (generation == playbackGeneration) {
                    speechStarted = true
                    updateSpeechDialog()
                }
            }
        }
        speechPlayback=requested
        updateWatchScreen()
        hideKeyboard()
        updateSpeechDialog()
        work {
            try {
                val audio=requestClient().speak(JSONObject().put("sessionId",selected).put("messageId",id),requested,desktop)
                postResult {
                    if(selected!=sessionId || generation!=playbackGeneration)return@postResult
                    if(audio==null) { releasePlayback(finished = true); return@postResult }
                    runCatching {
                        val path=File(cacheDir,"reply-$generation.wav")
                        playbackFile=path
                        path.writeBytes(audio)
                        val playback=MediaPlayer()
                        player=playback
                        playback.apply {
                            setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                            setDataSource(path.absolutePath)
                            setOnPreparedListener {
                                if(player===it && resumed && generation==playbackGeneration) {
                                    it.start()
                                    speechStarted = true
                                    updateSpeechDialog()
                                }
                            }
                            setOnCompletionListener { if(player===it)releasePlayback(finished = true) }
                            setOnErrorListener { failed,_,_ ->
                                if(player===failed) { releasePlayback(); toast("朗读失败，请检查手表音量") }
                                true
                            }
                            prepareAsync()
                        }
                    }.onFailure { releasePlayback(); toast("朗读失败，请检查手表音量") }
                }
            } catch (error: Exception) {
                postResult {
                    if(speechPlayback===requested) {
                        releasePlayback()
                        toast(error.message?.take(180) ?: "朗读失败，请重试")
                    }
                }
            }
        }
    }
    @Deprecated("Platform back navigation")
    override fun onBackPressed() {
        if (!dismissLaunchAnimation()) navigateBack()
    }
}
